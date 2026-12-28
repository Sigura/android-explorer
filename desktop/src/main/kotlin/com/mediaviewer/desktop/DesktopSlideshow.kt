package com.mediaviewer.desktop

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.platform.Log
import com.mediaviewer.ui.slideshow.ApngCanvas
import com.mediaviewer.ui.slideshow.GifFrames
import com.mediaviewer.ui.slideshow.SlideVideo
import com.mediaviewer.ui.slideshow.SlideshowPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image as SkImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.awt.GraphicsEnvironment
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The slideshow on Linux: videos through GStreamer ([GstSlideVideo]), images decoded by Skia,
 * the window full screen while it runs, and the screen kept on through an idle inhibitor.
 */
class DesktopSlideshowPlatform(private val window: WindowState) : SlideshowPlatform {
    /** Decoded slides by file, size and date: the preloaded ones and the one on screen. */
    private val decoded = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > KEPT_SLIDES
    }

    override fun newVideo(): SlideVideo {
        val screen = try {
            GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.let { IntSize(it.width, it.height) }
        } catch (e: java.awt.HeadlessException) {
            IntSize(1920, 1080)
        }
        return GstSlideVideo(max(screen.width, screen.height), max(screen.width, screen.height))
    }

    @Composable
    override fun VideoSurface(video: SlideVideo?, modifier: Modifier) {
        val picture = (video as GstSlideVideo?)?.picture ?: return
        Image(picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
    }

    override suspend fun preloadImage(file: File, size: IntSize): String? = try {
        slide(file, size)
        null
    } catch (e: IOException) {
        e.message ?: "can't read"
    } catch (e: IllegalArgumentException) {
        "can't decode"
    }

    @Composable
    override fun SlideImage(file: File, size: IntSize, description: String, modifier: Modifier, onLoaded: (IntSize) -> Unit, onError: (String) -> Unit) {
        val loaded by rememberUpdatedState(onLoaded)
        val failed by rememberUpdatedState(onError)
        val image by produceState<ImageBitmap?>(cached(file, size), file, size) {
            value = try {
                slide(file, size)
            } catch (e: IOException) {
                failed(e.message ?: "can't read")
                null
            } catch (e: IllegalArgumentException) {
                failed("can't decode")
                null
            }
        }
        val shown = image ?: return
        LaunchedEffect(shown) { loaded(IntSize(shown.width, shown.height)) }
        Image(shown, contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier)
    }

    private fun key(file: File, size: IntSize) = "${file.path}\u0000${file.lastModified()}\u0000${size.width}x${size.height}"

    private fun cached(file: File, size: IntSize): ImageBitmap? = synchronized(decoded) { decoded[key(file, size)] }

    /** [file] decoded and scaled down to fit [size]; never scaled up, as on Android. */
    private suspend fun slide(file: File, size: IntSize): ImageBitmap {
        cached(file, size)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            val image = SkImage.makeFromEncoded(file.readBytes())
            image.use {
                val s = min(1f, min(size.width.toFloat() / it.width, size.height.toFloat() / it.height))
                if (s >= 1f) return@use it.toComposeImageBitmap()
                val w = max(1, (it.width * s).roundToInt())
                val h = max(1, (it.height * s).roundToInt())
                Surface.makeRasterN32Premul(w, h).use { surface ->
                    surface.canvas.drawImageRect(it, Rect.makeWH(it.width.toFloat(), it.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
                    surface.makeImageSnapshot().use { snap -> snap.toComposeImageBitmap() }
                }
            }
        }
        synchronized(decoded) { decoded[key(file, size)] = bitmap }
        return bitmap
    }

    override fun apngCanvas(width: Int, height: Int): ApngCanvas = object : ApngCanvas {
        private val fc = DesktopThumbnails.FrameCanvas(width, height)
        override fun reset() = fc.reset()
        override fun clear(x: Int, y: Int, w: Int, h: Int) = fc.clear(x, y, w, h)
        override fun save() = fc.save()
        override fun restore() = fc.restore()
        override fun draw(png: ByteArray, x: Int, y: Int, replace: Boolean) = fc.draw(png, x, y, replace, "an APNG frame")
        override fun pixels() = fc.pixels()
        override fun close() = fc.close()
    }

    override fun gifFrames(): GifFrames = object : GifFrames {
        // A new image each frame: Compose draws a Skia image as it was made, so one changed in place could show torn.
        override fun put(which: Int, pixels: IntArray, width: Int, height: Int): ImageBitmap = argbBitmap(pixels, width, height)
    }

    @Composable
    override fun Immersive(fullScreen: Boolean) {
        DisposableEffect(Unit) {
            val awake = KeepAwake().apply { start() }
            onDispose { awake.stop() }
        }
        DisposableEffect(fullScreen) {
            if (!fullScreen) return@DisposableEffect onDispose {}
            val before = window.placement
            window.placement = WindowPlacement.Fullscreen
            onDispose { window.placement = before }
        }
    }

    @Composable
    override fun isWindowed(): Boolean = false

    /** The window losing focus saves the session; minimising it counts as leaving the screen. */
    @Composable
    override fun OnLifecycle(onPause: () -> Unit, onVisible: (Boolean) -> Unit) {
        val pause by rememberUpdatedState(onPause)
        val visible by rememberUpdatedState(onVisible)
        val info = LocalWindowInfo.current
        LaunchedEffect(info) {
            snapshotFlow { info.isWindowFocused }.drop(1).collect { focused -> if (!focused) pause() }
        }
        LaunchedEffect(window) {
            snapshotFlow { window.isMinimized }.drop(1).collect { minimized -> visible(!minimized) }
        }
    }

    private companion object {
        /** The slide on screen, the next, the previous and a manual step's target. */
        const val KEPT_SLIDES = 4
    }
}

/** `0xAARRGGBB` pixels, unpremultiplied (GifCodec's canvas), as an image. */
private fun argbBitmap(pixels: IntArray, width: Int, height: Int): ImageBitmap {
    val bytes = ByteArray(pixels.size * 4)
    for (i in pixels.indices) {
        val p = pixels[i]
        bytes[i * 4] = (p and 0xFF).toByte()
        bytes[i * 4 + 1] = (p shr 8 and 0xFF).toByte()
        bytes[i * 4 + 2] = (p shr 16 and 0xFF).toByte()
        bytes[i * 4 + 3] = (p ushr 24).toByte()
    }
    return SkImage.makeRaster(ImageInfo.makeN32(width, height, ColorAlphaType.UNPREMUL), bytes, width * 4).use { it.toComposeImageBitmap() }
}

/**
 * A [SlideVideo] on [GstVideo], with frames scaled to fit [maxWidth] × [maxHeight]. GStreamer has
 * no "ready" of its own here: the video is ready once its first frame at the start position has
 * arrived. Without GStreamer every video fails with a message saying so.
 */
class GstSlideVideo(maxWidth: Int, maxHeight: Int) : SlideVideo {
    private val video = if (GstRuntime.available) GstVideo(maxWidth, maxHeight, audio = true).apply { volume = 0.0 } else null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = ArrayList<Pair<(SlideVideo.State) -> Unit, (String) -> Unit>>()
    private var source: String? = null

    /** Where to seek once the first frame is there, or -1. */
    private var pendingSeekMs = -1L

    /** The frame on screen; empty until the video is at its start position. */
    var picture by mutableStateOf<ImageBitmap?>(null)
        private set

    override var state = SlideVideo.State.IDLE
        private set(s) {
            if (field == s) return
            field = s
            listeners.toList().forEach { it.first(s) }
        }
    override var error: String? = null
        private set
    override val positionMs: Long get() = if (state == SlideVideo.State.IDLE) 0 else video?.positionMs() ?: 0
    override val durationMs: Long get() = if (state == SlideVideo.State.IDLE) 0 else video?.durationMs() ?: 0
    override val videoSize: IntSize get() = picture?.let { IntSize(it.width, it.height) } ?: IntSize.Zero
    override val hasMedia: Boolean get() = source != null
    override var playWhenReady = false
        set(v) {
            field = v
            if (state == SlideVideo.State.READY) if (v) video?.play() else video?.pause()
        }
    override var loop = false

    init {
        video?.let { v ->
            scope.launch { v.frame.collect { f -> if (f != null) onFrame(f) } }
            scope.launch { v.ended.collect { if (it) onEnded() } }
            scope.launch { v.error.collect { e -> if (e != null) fail(e) } }
        }
    }

    private fun onFrame(f: ImageBitmap) {
        if (source == null || error != null) return
        if (state == SlideVideo.State.BUFFERING && pendingSeekMs > 0) {
            // The first frame is at 0: seek to where the video should start, and show the frame there.
            video?.seekTo(pendingSeekMs)
            pendingSeekMs = -1
            return
        }
        picture = f
        if (state == SlideVideo.State.BUFFERING) {
            pendingSeekMs = -1
            state = SlideVideo.State.READY
            if (playWhenReady) video?.play()
        }
    }

    private fun onEnded() {
        if (state != SlideVideo.State.READY) return
        if (loop) {
            video?.seekTo(0)
            video?.play()
        } else {
            state = SlideVideo.State.ENDED
        }
    }

    private fun fail(message: String) {
        if (source == null || error != null) return
        error = message
        state = SlideVideo.State.IDLE
        listeners.toList().forEach { it.second(message) }
    }

    override fun load(source: String, positionMs: Long) {
        this.source = source
        error = null
        picture = null
        pendingSeekMs = positionMs
        val v = video
        if (v == null) {
            // Reported after the caller has set up, as a player's errors come.
            scope.launch { fail("GStreamer isn't installed") }
            return
        }
        try {
            v.open(File(source))
            state = SlideVideo.State.BUFFERING
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Video not opened: $source", e)
            scope.launch { fail(e.message ?: "can't open") }
        }
    }

    override fun prepare() {
        source?.let { load(it, pendingSeekMs.coerceAtLeast(0)) }
    }

    override fun seekTo(ms: Long) {
        when (state) {
            SlideVideo.State.READY, SlideVideo.State.ENDED -> {
                video?.seekTo(ms)
                state = SlideVideo.State.READY
                if (playWhenReady) video?.play()
            }
            else -> pendingSeekMs = ms
        }
    }

    override fun play() {
        playWhenReady = true
        if (state == SlideVideo.State.ENDED) seekTo(0)
    }

    override fun pause() {
        playWhenReady = false
    }

    override fun stop() {
        video?.stop()
        source = null
        error = null
        picture = null
        state = SlideVideo.State.IDLE
    }

    override fun release() {
        scope.cancel()
        video?.close()
    }

    override fun setSound(on: Boolean) {
        video?.volume = if (on) 1.0 else 0.0
    }

    override fun listen(onState: (SlideVideo.State) -> Unit, onError: (String) -> Unit): () -> Unit {
        val l = onState to onError
        listeners += l
        return { listeners -= l }
    }
}

/**
 * Keeps the screen from blanking while a slideshow runs: an idle inhibitor held by a child process
 * (GNOME's `gnome-session-inhibit`, else logind's `systemd-inhibit`) that ends with this app, even
 * if it is killed, because the child waits on `tail --pid`. Started off the UI thread.
 */
class KeepAwake {
    private var process: Process? = null
    private var stopped = false

    fun start() {
        Thread({
            val p = inhibit()
            synchronized(this) { if (stopped) p?.let(::end) else process = p }
        }, "keep-awake").apply { isDaemon = true }.start()
    }

    fun stop() {
        synchronized(this) {
            stopped = true
            process?.let(::end)
            process = null
        }
    }

    private fun end(p: Process) {
        p.descendants().forEach { it.destroy() }
        p.destroy()
    }

    private fun inhibit(): Process? {
        val wait = listOf("tail", "--pid=${ProcessHandle.current().pid()}", "-f", "/dev/null")
        val ways = listOf(
            listOf("gnome-session-inhibit", "--inhibit", "idle", "--app-id", "media-viewer", "--reason", "Slideshow") + wait,
            listOf("systemd-inhibit", "--what=idle", "--who=Media Viewer", "--why=Slideshow", "--mode=block") + wait,
        )
        for (cmd in ways) {
            try {
                val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
                // A tool that is there but can't inhibit (no session bus, say) ends at once.
                if (!p.waitFor(INHIBIT_CHECK_MS, TimeUnit.MILLISECONDS)) return p
            } catch (e: IOException) {
                // Not installed: try the next.
            }
        }
        Log.w(TAG, "No idle inhibitor: the screen may blank during the slideshow")
        return null
    }

    private companion object {
        const val INHIBIT_CHECK_MS = 300L
    }
}
