package com.mediaviewer.data.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.mediaviewer.domain.PageSize
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Why a PDF can't be shown (README §3.11). */
class PdfError(val kind: Kind, cause: Throwable? = null) : IOException(kind.text, cause) {
    enum class Kind(val text: String) {
        /** Encrypted; [PdfFile.extended] says whether a password can be given on this device. */
        PASSWORD("This PDF is protected by a password"),
        WRONG_PASSWORD("Wrong password"),
        DAMAGED("This PDF is damaged or not a PDF"),
        EMPTY("This PDF has no pages"),
        /** The app closed while this file was being rendered ([PdfGuard]). */
        CRASHED("This PDF closed the app the last time it was opened"),
        TIMEOUT("This PDF takes too long to render"),
        TOO_LARGE("A page of this PDF is too large to show"),
    }
}

/** Page 1 of a file for its tile. */
class FirstPage(val bitmap: Bitmap, val size: PageSize, val pageCount: Int)

/** A link on a page: a web or mail address, or a page of the same file. Rectangles in page points. */
sealed class PdfLink(val bounds: List<RectF>) {
    class Web(bounds: List<RectF>, val uri: String) : PdfLink(bounds)
    class Page(bounds: List<RectF>, val page: Int, val y: Float) : PdfLink(bounds)
}

/** Selected text and its rectangles in page points. */
class PdfSelection(val page: Int, val text: String, val bounds: List<RectF>)

/**
 * One open PDF (README §3.11): `PdfRenderer`, or on Android 12–14 with the PDF module update
 * `PdfRendererPreV`, which adds passwords, text, search, selection and links. Shared by the
 * thumbnails ([firstPage]) and the viewer. Not thread-safe, like the renderers: the viewer makes
 * every call on one thread. Every native call runs inside [PdfGuard], so a file that crashes the
 * app in native code is known at the next start.
 */
class PdfFile private constructor(val path: String, private val fd: ParcelFileDescriptor, private val engine: Engine) : Closeable {
    val pageCount: Int get() = engine.pageCount

    /** Every page's size in points, read on first use (on the renderer's thread, like every call). */
    /** All pages' sizes, under one marker: a marker per page made long files slow to open. */
    val sizes: List<PageSize> by lazy { PdfGuard.guard(path) { List(engine.pageCount) { i -> engine.size(i) } } }

    fun size(page: Int): PageSize = PdfGuard.guard(path) { engine.size(page) }

    /** Text, search, selection and links work on this file. */
    val extended: Boolean get() = engine.extended

    /**
     * Renders the part of page [page] that starts at ([left], [top]) px, at [scale] px per point,
     * into [bmp] (ARGB_8888), on white.
     */
    fun render(page: Int, bmp: Bitmap, scale: Float, left: Float = 0f, top: Float = 0f) {
        bmp.eraseColor(Color.WHITE)
        val m = Matrix().apply {
            setScale(scale, scale)
            postTranslate(-left, -top)
        }
        PdfGuard.guard(path) { engine.render(page, bmp, m) }
    }

    /** Matches of [query] on [page]: each match's rectangles in points. Empty where [extended] is false. */
    fun search(page: Int, query: String): List<List<RectF>> = if (!extended || query.isEmpty()) emptyList() else PdfGuard.guard(path) { engine.search(page, query) }

    fun links(page: Int): List<PdfLink> = if (!extended) emptyList() else PdfGuard.guard(path) { engine.links(page) }

    /** The text between two points of [page] (points; the same point = the word there); null when there is none. */
    fun select(page: Int, from: Point, to: Point): PdfSelection? = if (!extended) null else PdfGuard.guard(path) { engine.select(page, from, to) }

    /** All the text of [page], for *Copy page text*. */
    fun text(page: Int): String = if (!extended) "" else PdfGuard.guard(path) { engine.text(page) }

    override fun close() {
        try {
            engine.close()
        } finally {
            fd.close()
        }
    }

    companion object {
        /** `PdfRendererPreV` and the extended `PdfRenderer` calls (api-versions.xml: API 35, or extension S / T / U 13). */
        val extendedSupported: Boolean =
            Build.VERSION.SDK_INT >= 35 || (Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

        /**
         * Opens [file]. Throws [PdfError]: [PdfError.Kind.PASSWORD] when it is encrypted ([password]
         * given: [PdfError.Kind.WRONG_PASSWORD]), [PdfError.Kind.EMPTY], [PdfError.Kind.CRASHED] for
         * a file that took the app down before, [PdfError.Kind.DAMAGED] for anything else.
         */
        fun open(file: File, password: String? = null): PdfFile {
            if (PdfGuard.isCrashed(file)) throw PdfError(PdfError.Kind.CRASHED)
            val fd = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: IOException) {
                throw PdfError(PdfError.Kind.DAMAGED, e)
            }
            try {
                val engine = PdfGuard.guard(file.path) { openEngine(fd, password) }
                if (engine.pageCount <= 0) {
                    engine.close()
                    throw PdfError(PdfError.Kind.EMPTY)
                }
                return PdfFile(file.path, fd, engine)
            } catch (e: PdfError) {
                fd.close()
                throw e
            } catch (e: SecurityException) {
                // Below API 35 (and without the module update) this is all PdfRenderer says about encryption.
                fd.close()
                throw PdfError(if (password != null) PdfError.Kind.WRONG_PASSWORD else PdfError.Kind.PASSWORD, e)
            } catch (e: IOException) {
                fd.close()
                throw PdfError(PdfError.Kind.DAMAGED, e)
            } catch (e: RuntimeException) {
                // Native errors surface as IllegalStateException / IllegalArgumentException.
                fd.close()
                throw PdfError(PdfError.Kind.DAMAGED, e)
            }
        }

        private fun openEngine(fd: ParcelFileDescriptor, password: String?): Engine = when {
            Build.VERSION.SDK_INT >= 35 -> Platform35(fd, password)
            extendedSupported -> PreV(fd, password)
            else -> Platform(PdfRenderer(fd))
        }

        /**
         * A tile's picture: page 1 on white, filling [w] from the top, at most [h] tall, with its
         * size in points and the page count. Blocking: the caller runs it under its watchdog.
         */
        fun firstPage(file: File, w: Int, h: Int): FirstPage = open(file).use { pdf ->
            val size = pdf.size(0)
            val scale = w.toFloat() / max(1, size.width)
            val bw = max(1, w)
            val bh = max(1, min(h, (size.height * scale).roundToInt()))
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            pdf.render(0, bmp, scale)
            FirstPage(bmp, size, pdf.pageCount)
        }
    }
}

private interface Engine : Closeable {
    val pageCount: Int
    val extended: Boolean
    fun size(i: Int): PageSize
    fun render(i: Int, bmp: Bitmap, m: Matrix)
    fun search(i: Int, q: String): List<List<RectF>> = emptyList()
    fun links(i: Int): List<PdfLink> = emptyList()
    fun select(i: Int, a: Point, b: Point): PdfSelection? = null
    fun text(i: Int): String = ""
}

/** Pages and rendering only: API 26–34 without the module update. */
private open class Platform(protected val r: PdfRenderer) : Engine {
    override val pageCount: Int get() = r.pageCount
    override val extended: Boolean get() = false
    override fun size(i: Int): PageSize = r.openPage(i).use { PageSize(it.width, it.height) }
    override fun render(i: Int, bmp: Bitmap, m: Matrix) = r.openPage(i).use { it.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    override fun close() = r.close()
}

@RequiresApi(35)
private class Platform35(fd: ParcelFileDescriptor, password: String?) :
    Platform(if (password != null) PdfRenderer(fd, LoadParams.Builder().setPassword(password).build()) else PdfRenderer(fd)) {
    override val extended: Boolean get() = true
    override fun search(i: Int, q: String) = r.openPage(i).use { p -> p.searchText(q).map { it.bounds } }
    override fun links(i: Int) = r.openPage(i).use { p ->
        p.linkContents.map { PdfLink.Web(it.bounds, it.uri.toString()) } +
            p.gotoLinks.map { PdfLink.Page(it.bounds, it.destination.pageNumber, it.destination.yCoordinate) }
    }
    override fun select(i: Int, a: Point, b: Point) = r.openPage(i).use { p ->
        p.selectContent(SelectionBoundary(a), SelectionBoundary(b))?.let { s -> selection(i, s.selectedTextContents.map { it.text to it.bounds }) }
    }
    override fun text(i: Int) = r.openPage(i).use { p -> p.textContents.joinToString("\n") { it.text } }
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private class PreV(fd: ParcelFileDescriptor, password: String?) : Engine {
    private val r = if (password != null) PdfRendererPreV(fd, LoadParams.Builder().setPassword(password).build()) else PdfRendererPreV(fd)
    override val pageCount: Int get() = r.pageCount
    override val extended: Boolean get() = true
    override fun size(i: Int): PageSize = r.openPage(i).use { PageSize(it.width, it.height) }
    override fun render(i: Int, bmp: Bitmap, m: Matrix) =
        r.openPage(i).use { it.render(bmp, null, m, RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build()) }
    override fun search(i: Int, q: String) = r.openPage(i).use { p -> p.searchText(q).map { it.bounds } }
    override fun links(i: Int) = r.openPage(i).use { p ->
        p.linkContents.map { PdfLink.Web(it.bounds, it.uri.toString()) } +
            p.gotoLinks.map { PdfLink.Page(it.bounds, it.destination.pageNumber, it.destination.yCoordinate) }
    }
    override fun select(i: Int, a: Point, b: Point) = r.openPage(i).use { p ->
        p.selectContent(SelectionBoundary(a), SelectionBoundary(b))?.let { s -> selection(i, s.selectedTextContents.map { it.text to it.bounds }) }
    }
    override fun text(i: Int) = r.openPage(i).use { p -> p.textContents.joinToString("\n") { it.text } }
    override fun close() = r.close()
}

private fun selection(page: Int, parts: List<Pair<String, List<RectF>>>): PdfSelection? {
    val text = parts.joinToString("") { it.first }
    return if (text.isBlank()) null else PdfSelection(page, text, parts.flatMap { it.second })
}
