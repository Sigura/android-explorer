package com.mediaviewer.ui.slideshow

import com.mediaviewer.platform.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.tags.FileSource
import com.mediaviewer.data.thumbs.ApngAnim
import com.mediaviewer.data.thumbs.ApngFrame
import com.mediaviewer.data.thumbs.ApngInfo
import com.mediaviewer.data.thumbs.FrameOps
import com.mediaviewer.data.thumbs.GifCodec
import com.mediaviewer.data.thumbs.GifFormatException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.coroutineContext

/** One pass over the frames of an animation [SlideGif] plays: a GIF ([GifReaderFrames]) or an APNG ([ApngReaderFrames]). */
interface AnimFrames : java.io.Closeable {
    val width: Int
    val height: Int

    /** How many times it plays; 0 = forever. */
    val plays: Int get() = 0

    /** Decodes the next frame; false at the end of the pass. */
    fun next(): Boolean

    /** How long the frame decoded last stays. */
    val delayMs: Int

    /** The frame decoded last, copied into buffer [which]. */
    fun show(which: Int, buffers: GifFrames): ImageBitmap

    /**
     * Before the first [next]: skips the frames that [positionMs] doesn't need decoded, and returns
     * where the first frame [next] decodes starts. A GIF has to decode them all.
     */
    fun skipBefore(positionMs: Long): Long = 0
}

class GifReaderFrames(file: File) : AnimFrames {
    private val g = GifCodec.FrameReader(file)
    override val width get() = g.width
    override val height get() = g.height
    override fun next() = g.next()
    override val delayMs get() = g.delayMs
    override fun show(which: Int, buffers: GifFrames) = buffers.put(which, g.canvas, g.width, g.height)
    override fun close() = g.close()
}

/**
 * An APNG composited frame by frame on a platform [ApngCanvas] (todo §13.1), made on the first
 * [next], so one too big to play is turned down before its canvas is allocated. A start position
 * composites from the key frame before it ([ApngAnim.keyBefore]), not from frame 0.
 */
class ApngReaderFrames(file: File, private val newCanvas: (Int, Int) -> ApngCanvas) : AnimFrames {
    private val src = FileSource(file)
    private val info: ApngInfo = try {
        ApngAnim.scan(src) ?: throw GifFormatException("not an APNG")
    } catch (e: Throwable) {
        src.close()
        throw e
    }
    private var canvas: ApngCanvas? = null
    private var compositor: ApngAnim.Compositor? = null
    private var from = 0
    private var index = -1

    override val width get() = info.width
    override val height get() = info.height
    override val plays get() = info.plays
    override val delayMs get() = info.frames[index.coerceAtLeast(0)].delayMs

    override fun skipBefore(positionMs: Long): Long {
        // Past the end (left in a later pass): the caller wraps it around after one pass.
        if (positionMs <= 0 || positionMs >= info.durationMs) return 0
        from = ApngAnim.keyBefore(info, info.frameAt(positionMs))
        return info.startOf(from)
    }

    override fun next(): Boolean {
        val i = if (index < 0) from else index + 1
        if (i >= info.frames.size) return false
        val comp = compositor ?: run {
            val c = newCanvas(info.width, info.height).also { canvas = it }
            ApngAnim.Compositor(info, object : FrameOps {
                override fun reset() = c.reset()
                override fun clear(x: Int, y: Int, w: Int, h: Int) = c.clear(x, y, w, h)
                override fun save() = c.save()
                override fun restore() = c.restore()
                override fun draw(index: Int, frame: ApngFrame, replace: Boolean) =
                    c.draw(ApngAnim.standalone(src, info, frame), frame.x, frame.y, replace)
                override fun emit(index: Int) = Unit
            }).also { compositor = it }
        }
        // The first frame of a pass is a key frame: it starts on a cleared canvas.
        comp.step(i, reset = index < 0, emit = false)
        index = i
        return true
    }

    override fun show(which: Int, buffers: GifFrames) = buffers.put(which, canvas!!.pixels(), info.width, info.height)

    override fun close() {
        canvas?.close()
        src.close()
    }
}

/**
 * Slideshow GIF and APNG playback (README §5.1) that can start at a position and pause on the
 * current frame: the platform's animated drawables can do neither, they always start at frame 0.
 * Frames are decoded with [open] off the main thread into two bitmaps used in turn ([buffers]).
 */
@Stable
class SlideGif(
    val file: File,
    val startMs: Long,
    private val buffers: GifFrames,
    private val open: (File) -> AnimFrames = ::GifReaderFrames,
) {
    enum class State { LOADING, PLAYING, UNSUPPORTED, FAILED }

    var state by mutableStateOf(State.LOADING)
        private set
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var error: String? = null
        private set

    /** Position in the animation of the frame on screen, in ms. */
    @Volatile var positionMs = startMs
        private set

    /** False while prepared ahead of its slide: the first frame stays. */
    val running = MutableStateFlow(true)

    private var job: Job? = null

    /** Still decoding its first frame. */
    val loading: Boolean get() = state == State.LOADING && job?.isActive == true

    /** Plays in [scope] until [stop], unless it already does: a GIF prepared ahead plays on in its slide. */
    fun start(scope: CoroutineScope) {
        if (job == null) job = scope.launch { play() }
    }

    fun stop() {
        job?.cancel()
    }

    /** Plays until cancelled. A file that isn't a GIF, or is too big, ends as [State.UNSUPPORTED]. */
    suspend fun play() = withContext(Dispatchers.Default) {
        try {
            loop()
        } catch (e: GifFormatException) {
            // Not a GIF inside (a renamed PNG, say): the platform decoder may still show it.
            if (state == State.LOADING) state = State.UNSUPPORTED
        } catch (e: OutOfMemoryError) {
            if (state == State.LOADING) state = State.UNSUPPORTED
        } catch (e: java.io.IOException) {
            if (state == State.LOADING) {
                error = e.message ?: "can't read"
                state = State.FAILED
            }
        }
    }

    private suspend fun loop() {
        var which = 0
        var skipTo = startMs
        /** Time left for the frame on screen when the next one is ready. */
        var leftMs = 0L
        var passes = 0
        while (coroutineContext.isActive) {
            var passMs = 0L
            var frames = 0
            var plays = 0
            var skipped = 0L
            open(file).use { g ->
                if (g.width.toLong() * g.height > MAX_PIXELS) throw GifFormatException("too big to play here")
                plays = g.plays
                if (skipTo > 0) {
                    skipped = g.skipBefore(skipTo)
                    passMs = skipped
                }
                while (coroutineContext.isActive) {
                    val decodeStart = SystemClock.uptimeMillis()
                    if (!g.next()) break
                    frames++
                    val frameStart = passMs
                    passMs += g.delayMs
                    // Frames before the start position are decoded, not shown.
                    if (passMs <= skipTo) continue
                    val image = g.show(which, buffers)
                    // Decoding this frame used up part of the previous frame's time.
                    if (running.value) leftMs -= SystemClock.uptimeMillis() - decodeStart
                    waitPlaying(leftMs)
                    val shownAt = maxOf(frameStart, skipTo)
                    withContext(Dispatchers.Main) {
                        frame = image
                        state = State.PLAYING
                    }
                    positionMs = shownAt
                    leftMs = passMs - shownAt
                    skipTo = 0
                    which = 1 - which
                }
            }
            // A still GIF has nothing more to show.
            if (passMs == 0L || (frames == 1 && skipped == 0L && skipTo == 0L)) return
            // An APNG that plays a set number of times stays on its last frame.
            if (skipTo == 0L && plays > 0 && ++passes >= plays) return
            // A start position past the end (the GIF was left in a later loop) wraps around.
            if (skipTo > 0) skipTo %= passMs
        }
    }

    /** Waits until [ms] of playing time have passed; time while not [running] doesn't count. */
    private suspend fun waitPlaying(ms: Long) {
        var left = ms
        while (left > 0) {
            running.first { it }
            val start = SystemClock.uptimeMillis()
            withTimeoutOrNull(left) { running.first { !it } }
            left -= SystemClock.uptimeMillis() - start
        }
    }

    private companion object {
        /** Two ARGB frames of up to 4 MP (32 MB); bigger GIFs are left to the platform decoder. */
        const val MAX_PIXELS = 4_000_000L
    }
}

/**
 * GIFs and APNGs got ready for a step (todo §11.1): decoded up to the frame they start on and held there, so
 * the slide moves in with its picture instead of an empty frame. The slide takes its GIF from here
 * ([take]); ones never shown are dropped, the oldest first. Main thread only.
 */
class PreparedGifs(private val scope: CoroutineScope, private val frames: () -> GifFrames) {
    private val gifs = LinkedHashMap<String, SlideGif>()

    /** Decodes [path] from [startMs] up to its first frame; returns once it is shown or can't be. */
    suspend fun prepare(path: String, file: File, startMs: Long, open: (File) -> AnimFrames = ::GifReaderFrames) {
        val gif = gifs[path]?.takeIf { it.file == file && it.startMs == startMs } ?: SlideGif(file, startMs, frames(), open).also { g ->
            gifs.remove(path)?.stop()
            g.running.value = false
            g.start(scope)
            gifs[path] = g
            while (gifs.size > MAX) gifs.remove(gifs.keys.first())?.stop()
        }
        while (gif.loading) delay(POLL_MS)
    }

    /** The GIF prepared for [path] from [startMs], now the slide's; null when there is none. */
    fun take(path: String, file: File, startMs: Long): SlideGif? {
        val g = gifs.remove(path) ?: return null
        if (g.file == file && g.startMs == startMs) return g
        g.stop()
        return null
    }

    private companion object {
        /** Next, previous and a manual step's target. */
        const val MAX = 3
        const val POLL_MS = 20L
    }
}
