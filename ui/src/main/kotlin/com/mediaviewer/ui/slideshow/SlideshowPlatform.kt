package com.mediaviewer.ui.slideshow

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import java.io.File

/**
 * One of the slideshow's video players: ExoPlayer on Android, GStreamer on Linux. Main thread only.
 * [SlidePlayers] keeps two of them.
 */
interface SlideVideo {
    enum class State { IDLE, BUFFERING, READY, ENDED }

    val state: State

    /** Why the video failed (an error code or GStreamer's message); null while it hasn't. */
    val error: String?
    val positionMs: Long

    /** 0 while not known. */
    val durationMs: Long

    /** The size the picture is shown at, turned upright; zero while not known. */
    val videoSize: IntSize

    /** It holds a video, loaded or failed. */
    val hasMedia: Boolean
    var playWhenReady: Boolean

    /** Plays again from the start at its end instead of ending. */
    var loop: Boolean

    /**
     * Loads [source] paused at [positionMs]: a local file's path, or a device file's own path
     * when it streams (`MtpPaths`).
     */
    fun load(source: String, positionMs: Long)

    /** Loads again what it holds, after it went idle. */
    fun prepare()
    fun seekTo(ms: Long)
    fun play()
    fun pause()

    /** Stops and lets go of the video. */
    fun stop()
    fun release()

    /** With sound on, Android also takes audio focus, so a playing book pauses (todo §3.3). */
    fun setSound(on: Boolean)

    /** Calls [onState] on each change of [state] and [onError] when it fails; the result removes them. */
    fun listen(onState: (State) -> Unit, onError: (String) -> Unit): () -> Unit
}

/** Two reused frames for GIF playback ([SlideGif]); [put] copies `0xAARRGGBB` pixels into frame [which] (0 or 1). */
interface GifFrames {
    fun put(which: Int, pixels: IntArray, width: Int, height: Int): ImageBitmap
}

/** A full-size canvas APNG frames are composited on for the slideshow ([ApngReaderFrames]). */
interface ApngCanvas : AutoCloseable {
    /** Cleared to transparent. */
    fun reset()
    fun clear(x: Int, y: Int, w: Int, h: Int)
    /** Keeps a copy of the canvas for [restore] (dispose to previous). */
    fun save()
    fun restore()
    /** Decodes [png] and draws it at [x], [y]; with [replace] its pixels replace the canvas's. */
    fun draw(png: ByteArray, x: Int, y: Int, replace: Boolean)
    /** The canvas as `0xAARRGGBB` pixels (not premultiplied), row by row. */
    fun pixels(): IntArray
}

/** What the slideshow needs from the system it runs on. */
interface SlideshowPlatform {
    fun newVideo(): SlideVideo

    /** The picture of [video], fitted and centred; empty while there is none. */
    @Composable
    fun VideoSurface(video: SlideVideo?, modifier: Modifier)

    /**
     * Decodes [file] for a slide of [size] ahead of its step (README §5.3), so its [SlideImage]
     * shows at once; the reason when it can't be decoded.
     */
    suspend fun preloadImage(file: File, size: IntSize): String?

    /** A still image (or the first frame of an animation this app can't play), fitted into a slide of [size]. */
    @Composable
    fun SlideImage(file: File, size: IntSize, description: String, modifier: Modifier, onLoaded: (IntSize) -> Unit, onError: (String) -> Unit)

    fun gifFrames(): GifFrames

    fun apngCanvas(width: Int, height: Int): ApngCanvas

    /** While in composition: the screen kept on, and with [fullScreen] full screen without system bars (README §5.3). */
    @Composable
    fun Immersive(fullScreen: Boolean)

    /** The app runs in a window smaller than the screen that it can't make full screen itself (README §3.9). */
    @Composable
    fun isWindowed(): Boolean

    /**
     * [onPause]: the app may be stopped soon, so the session is saved. [onVisible]: the app left
     * the screen or came back; a visible window without focus counts as visible (README §3.9).
     */
    @Composable
    fun OnLifecycle(onPause: () -> Unit, onVisible: (Boolean) -> Unit)
}

val LocalSlideshowPlatform = staticCompositionLocalOf<SlideshowPlatform> { error("no SlideshowPlatform") }
