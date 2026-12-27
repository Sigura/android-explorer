package com.mediaviewer.ui.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.pdf.PdfError
import com.mediaviewer.data.pdf.PdfDocument
import com.mediaviewer.data.pdf.PdfRendering
import com.mediaviewer.data.pdf.PdfSelection
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.Box
import com.mediaviewer.domain.PdfAnchor
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.Executors

/** A match of *Find* on a page: its rectangles in page points. */
class PdfMatch(val page: Int, val rects: List<Box>)

/**
 * The PDF viewer's state that outlives the screen (README §3.11): kept in the view model, so it
 * survives rotation and DeX switches; the position is also in history.db for the next visit
 * and for process death. The open file itself ([PdfSession]) belongs to the screen.
 */
@Stable
class PdfState(private val vm: AppViewModel, val screen: Screen.Pdf) {
    val entry get() = screen.entry
    val file = File(screen.entry.path)

    /** Where the viewer stands; null until read from history.db. */
    var anchor by mutableStateOf<PdfAnchor?>(null)

    /** The password typed for this file, kept only while the app runs. */
    var password: String? = null

    var error by mutableStateOf<PdfError.Kind?>(null)
    var pageCount by mutableIntStateOf(0)
    var extended by mutableStateOf(false)

    /** Bumped by *Try again* and a password: the screen opens the file again. */
    var attempt by mutableIntStateOf(0)
        private set

    var findOpen by mutableStateOf(false)
    var query by mutableStateOf("")
    val matches = mutableStateListOf<PdfMatch>()
    var current by mutableIntStateOf(-1)
    var searching by mutableStateOf(false)

    var selection by mutableStateOf<PdfSelection?>(null)
    var pagesOpen by mutableStateOf(false)

    /** A touch tap on the page hides the top bar for reading, and the next one brings it back. */
    var barsHidden by mutableStateOf(false)
    var goTo by mutableStateOf(false)

    suspend fun loadAnchor() {
        if (anchor == null) anchor = vm.docPosition(file.path) ?: PdfAnchor()
    }

    fun save(a: PdfAnchor) {
        if (a == anchor) return
        anchor = a
        vm.saveDocPosition(file.path, a)
    }

    fun retry(password: String? = this.password) {
        this.password = password
        error = null
        attempt++
    }

    fun closeFind() {
        findOpen = false
        matches.clear()
        current = -1
    }
}

/** A rendered page or tile, the scale (px per point) it was rendered at, and the bitmap under it. */
class Rendered(val image: ImageBitmap, val width: Int, val height: Int, val scale: Float, private val freeBitmap: () -> Unit, private val readRow: (Int, IntArray) -> Boolean) {
    fun free() = freeBitmap()

    /** Row [y] as `0xAARRGGBB` into [out]; false once freed. Main thread. */
    fun row(y: Int, out: IntArray): Boolean = readRow(y, out)
}

/**
 * One open PDF for the viewer: the [PdfDocument] and the single thread every call on it runs on
 * (`PdfRenderer` and PDFBox are not thread-safe). Each call is under the thumbnails' decode watchdog, counted
 * from when it starts; a call that times out leaves its thread behind and marks the session stuck,
 * so the screen shows the message instead of queueing more work behind it.
 */
class PdfSession<B>(private val platform: PdfPlatform<B>, private val file: File, private val password: String?) {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
    private var pdf: PdfDocument<B>? = null

    @Volatile private var stuck = false
    private var closed = false

    /** Opens the file and reads each page's size here, on the renderer's thread (more time for long files). */
    suspend fun open(): PdfDocument<*> = run(OPEN_MS) { platform.rendering.open(file, password).also { pdf = it; it.sizes } }

    suspend fun <T> call(block: (PdfDocument<*>) -> T): T = run(ThumbnailSource.DECODE_MS) { block(doc()) }

    /** The part of [page] at ([left], [top]) px, [width] × [height] px at [scale] px per point. */
    suspend fun render(page: Int, width: Int, height: Int, scale: Float, left: Float = 0f, top: Float = 0f): Rendered {
        val (b, image) = run(ThumbnailSource.DECODE_MS) {
            val b = platform.bitmap(width, height)
            doc().render(page, b, scale, left, top)
            b to platform.image(b)
        }
        return Rendered(image, width, height, scale, { platform.free(b) }, { y, out -> platform.row(b, y, out) })
    }

    private fun doc(): PdfDocument<B> = pdf ?: throw PdfError(PdfError.Kind.DAMAGED)
    private suspend fun <T> run(ms: Long, block: () -> T): T {
        if (stuck) throw PdfError(PdfError.Kind.TIMEOUT)
        val started = CompletableDeferred<Unit>()
        val job: Deferred<T> = scope.async {
            started.complete(Unit)
            runInterruptible {
                // A page the renderer can't read throws its own exceptions; a page too large for memory, OOM.
                try {
                    block()
                } catch (e: PdfError) {
                    throw e
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    throw PdfError(PdfError.Kind.TOO_LARGE, e)
                } catch (e: RuntimeException) {
                    throw PdfError(PdfError.Kind.DAMAGED, e)
                }
            }
        }
        return try {
            started.await()
            withTimeout(ms) { job.await() }
        } catch (e: TimeoutCancellationException) {
            stuck = true
            job.cancel()
            throw PdfError(PdfError.Kind.TIMEOUT, e)
        } catch (e: kotlinx.coroutines.CancellationException) {
            job.cancel()
            throw e
        }
    }

    /**
     * Closes the renderer on its own thread, after the calls already queued: an open still running
     * when the viewer leaves is closed once it finishes.
     */
    fun close() {
        if (closed) return
        closed = true
        executor.execute {
            val p = pdf
            pdf = null
            try {
                p?.close()
            } catch (e: Exception) {
                com.mediaviewer.platform.Log.w("MediaViewer", "Closing ${file.path}", e)
            }
        }
        scope.cancel()
        executor.shutdown()
    }

    private companion object {
        const val OPEN_MS = ThumbnailSource.DECODE_MS * 3
    }
}
