package com.mediaviewer.ui.slideshow

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.size.Scale
import com.mediaviewer.data.mtp.MediaSources
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.ui.AppViewModel
import java.io.File
import java.io.IOException

/** The slideshow on Android: ExoPlayer, Coil, the window's flags and the activity's lifecycle. */
class AndroidSlideshowPlatform(private val activity: Activity, private val vm: AppViewModel) : SlideshowPlatform {
    override fun newVideo(): SlideVideo {
        // Platform decoders first; the bundled FFmpeg extension when the device has none.
        val renderers = DefaultRenderersFactory(activity)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val player = ExoPlayer.Builder(activity, renderers)
            // Videos on a camera or phone over USB stream from it (todo §11.4).
            .setMediaSourceFactory(MediaSources.factory(activity, vm.mtp::connection))
            .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(SLIDE_BUFFER_BYTES).build())
            .build().apply { volume = 0f }
        return ExoSlideVideo(player)
    }

    @Composable
    override fun VideoSurface(video: SlideVideo?, modifier: Modifier) {
        val player = (video as ExoSlideVideo?)?.player
        AndroidView(
            factory = { context -> SlideVideoView(context).also { it.player = player } },
            update = { it.player = player },
            onRelease = { it.player = null },
            modifier = modifier,
        )
    }

    override suspend fun preloadImage(file: File, size: IntSize): String? =
        (SingletonImageLoader.get(activity).execute(slideRequest(file, size)) as? ErrorResult)?.let { it.throwable.message ?: "can't decode" }

    @Composable
    override fun SlideImage(file: File, size: IntSize, description: String, modifier: Modifier, onLoaded: (IntSize) -> Unit, onError: (String) -> Unit) {
        val request = remember(file, size) { slideRequest(file, size) }
        AsyncImage(
            model = request,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = modifier,
            onSuccess = { s -> onLoaded(IntSize(s.result.image.width, s.result.image.height)) },
            onError = { s -> onError(s.result.throwable.message ?: "can't decode") },
        )
    }

    /**
     * The slide's image request. The preload builds the same one, so the slide finds the decoded
     * bitmap in Coil's memory cache; an animation isn't preloaded, it would be decoded twice.
     */
    private fun slideRequest(file: File, size: IntSize): ImageRequest =
        ImageRequest.Builder(activity).data(file).size(size.width, size.height).scale(Scale.FIT).build()

    override fun gifFrames(): GifFrames = BitmapFrames()

    override fun apngCanvas(width: Int, height: Int): ApngCanvas = BitmapApngCanvas(width, height)

    @Composable
    override fun Immersive(fullScreen: Boolean) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            val window = activity.window
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        DisposableEffect(fullScreen) {
            if (!fullScreen) return@DisposableEffect onDispose {}
            val ctl = WindowCompat.getInsetsController(activity.window, view)
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { ctl.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }

    /** A window smaller than the screen: DeX, Chromebooks, split screen. */
    @Composable
    override fun isWindowed(): Boolean {
        val cfg = LocalConfiguration.current
        return remember(cfg) {
            if (Build.VERSION.SDK_INT >= 30) {
                val wm = activity.windowManager
                wm.currentWindowMetrics.bounds != wm.maximumWindowMetrics.bounds
            } else {
                activity.isInMultiWindowMode
            }
        }
    }

    /**
     * Stop, not pause, means hidden: in DeX and split screen (Android 9) a visible window is paused
     * as soon as another window gets focus.
     */
    @Composable
    override fun OnLifecycle(onPause: () -> Unit, onVisible: (Boolean) -> Unit) {
        val pause by rememberUpdatedState(onPause)
        val visible by rememberUpdatedState(onVisible)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle) {
            val obs = LifecycleEventObserver { _, ev ->
                when (ev) {
                    Lifecycle.Event.ON_PAUSE -> pause()
                    Lifecycle.Event.ON_STOP -> visible(false)
                    Lifecycle.Event.ON_START -> visible(true)
                    else -> Unit
                }
            }
            lifecycle.addObserver(obs)
            onDispose { lifecycle.removeObserver(obs) }
        }
    }

    private companion object {
        /**
         * Read-ahead of each slideshow player. The default for a video is up to 144 MB in the Java heap,
         * so the two players of a high-bitrate video ran out of the 256 MB heap.
         */
        const val SLIDE_BUFFER_BYTES = 32 * 1024 * 1024
    }
}

class ExoSlideVideo(val player: ExoPlayer) : SlideVideo {
    override val state: SlideVideo.State
        get() = stateOf(player.playbackState)
    override val error: String? get() = player.playerError?.errorCodeName
    override val positionMs: Long get() = player.currentPosition
    override val durationMs: Long get() = player.duration.coerceAtLeast(0)
    override val videoSize: IntSize get() = player.shownVideoSize().let { IntSize(it.width, it.height) }
    override val hasMedia: Boolean get() = player.mediaItemCount > 0
    override var playWhenReady: Boolean
        get() = player.playWhenReady
        set(v) {
            player.playWhenReady = v
        }
    override var loop: Boolean
        get() = player.repeatMode == Player.REPEAT_MODE_ONE
        set(v) {
            player.repeatMode = if (v) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }

    override fun load(source: String, positionMs: Long) {
        player.setMediaItem(MediaItem.fromUri(if (MtpPaths.isMtp(source)) Uri.parse(source) else Uri.fromFile(File(source))))
        player.prepare()
        if (positionMs > 0) player.seekTo(positionMs)
    }

    override fun prepare() = player.prepare()
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun play() = player.play()
    override fun pause() = player.pause()

    override fun stop() {
        player.stop()
        player.clearMediaItems()
    }

    override fun release() = player.release()

    override fun setSound(on: Boolean) {
        player.volume = if (on) 1f else 0f
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), on)
    }

    override fun listen(onState: (SlideVideo.State) -> Unit, onError: (String) -> Unit): () -> Unit {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) = onState(stateOf(state))
            override fun onPlayerError(error: PlaybackException) = onError(error.errorCodeName)
        }
        player.addListener(l)
        return { player.removeListener(l) }
    }

    private fun stateOf(s: Int) = when (s) {
        Player.STATE_BUFFERING -> SlideVideo.State.BUFFERING
        Player.STATE_READY -> SlideVideo.State.READY
        Player.STATE_ENDED -> SlideVideo.State.ENDED
        else -> SlideVideo.State.IDLE
    }
}

private class BitmapApngCanvas(private val width: Int, private val height: Int) : ApngCanvas {
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val erase = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private var backup: Bitmap? = null
    private val pixels = IntArray(width * height)

    override fun reset() = bitmap.eraseColor(Color.TRANSPARENT)

    override fun clear(x: Int, y: Int, w: Int, h: Int) =
        canvas.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), erase)

    override fun save() {
        backup?.recycle()
        backup = bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }

    override fun restore() {
        backup?.let { canvas.drawBitmap(it, 0f, 0f, replace) }
    }

    override fun draw(png: ByteArray, x: Int, y: Int, replace: Boolean) {
        val frame = BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw IOException("an APNG frame can't be decoded")
        canvas.drawBitmap(frame, x.toFloat(), y.toFloat(), if (replace) this.replace else null)
        frame.recycle()
    }

    override fun pixels(): IntArray {
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels
    }

    override fun close() {
        backup?.recycle()
        bitmap.recycle()
    }
}

private class BitmapFrames : GifFrames {
    private val bitmaps = arrayOfNulls<Bitmap>(2)
    private val images = arrayOfNulls<ImageBitmap>(2)

    override fun put(which: Int, pixels: IntArray, width: Int, height: Int): ImageBitmap {
        val b = bitmaps[which]?.takeIf { it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                bitmaps[which] = it
                images[which] = it.asImageBitmap()
            }
        b.setPixels(pixels, 0, width, 0, 0, width, height)
        return images[which]!!
    }
}
