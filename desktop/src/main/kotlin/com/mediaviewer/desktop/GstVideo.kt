package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.freedesktop.gstreamer.Bus
import org.freedesktop.gstreamer.Caps
import org.freedesktop.gstreamer.ClockTime
import org.freedesktop.gstreamer.FlowReturn
import org.freedesktop.gstreamer.Format
import org.freedesktop.gstreamer.Gst
import org.freedesktop.gstreamer.Registry
import org.freedesktop.gstreamer.Sample
import org.freedesktop.gstreamer.event.SeekFlags
import org.freedesktop.gstreamer.State
import org.freedesktop.gstreamer.Structure
import org.freedesktop.gstreamer.Version
import org.freedesktop.gstreamer.elements.AppSink
import org.freedesktop.gstreamer.elements.PlayBin
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import com.mediaviewer.data.meta.MediaMeta
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** The system GStreamer, started once; null when its libraries aren't installed. */
object GstRuntime {
    val available: Boolean by lazy {
        try {
            Gst.init(Version.of(1, 16), "media-viewer")
            // NVIDIA's nvcodec segfaults the JVM in libnvrtc once playback loads it (gst-inspect-1.0 loads it
            // fine). Out of the registry before anything plays, decodebin never picks it.
            Registry.get().findPlugin("nvcodec")?.let { Registry.get().removePlugin(it) }
            true
        } catch (e: Throwable) {
            // UnsatisfiedLinkError or JNA's own errors when libgstreamer-1.0 is missing or too old.
            Log.w(TAG, "GStreamer not available", e)
            false
        }
    }
}

/**
 * One video through GStreamer's `playbin`: frames are converted and scaled by GStreamer to at most
 * [maxWidth] × [maxHeight] (keeping the aspect ratio, turned upright by the rotation tag) and land in [frame], decoded off the UI
 * thread. Each frame becomes its own immutable Skia image, so a frame being drawn is never written to.
 * Without [audio] the audio track isn't decoded at all (tiles). Call [close] when done.
 */
class GstVideo(private val maxWidth: Int, private val maxHeight: Int, private val audio: Boolean) : AutoCloseable {
    private val _frame = MutableStateFlow<ImageBitmap?>(null)
    val frame: StateFlow<ImageBitmap?> = _frame.asStateFlow()
    private val _ended = MutableStateFlow(false)
    val ended: StateFlow<Boolean> = _ended.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Frames delivered so far (the measurement of docs/LINUX_DESKTOP_SPEC.md §4.2). */
    val framesDelivered = AtomicLong()

    /** The last frames; the oldest is freed when a new one comes, as it can no longer be on screen. */
    private val recent = ArrayDeque<Image>()

    private val bin = Gst.parseBinFromDescription(
        "videoflip video-direction=auto ! videoconvert n-threads=0 ! videoscale n-threads=0 ! capsfilter name=size ! " +
            "appsink name=frames emit-signals=true max-buffers=1 drop=true qos=true",
        true,
    )

    private val sink = (bin.getElementByName("frames") as AppSink).apply {
        // Late frames are dropped by the sink (qos), which is what "dropped frames" counts.
        caps = Caps("video/x-raw, format=BGRx, pixel-aspect-ratio=1/1")
        connect(AppSink.NEW_SAMPLE { s -> onSample(s.pullSample()) })
        // While paused (just opened, or after a seek) the frame comes as the preroll, not as a sample.
        connect(AppSink.NEW_PREROLL { s -> onSample(s.pullPreroll()) })
    }

    private val playbin = PlayBin("video").apply {
        setVideoSink(bin)
        if (!audio) {
            // GST_PLAY_FLAG_VIDEO | SOFT_VOLUME | NATIVE_VIDEO | DEINTERLACE: no audio decoding at all, and
            // frames go to our bin as decoded, which scales them once.
            set("flags", 0x1 or 0x10 or 0x40 or 0x200)
        }
        bus.connect(Bus.EOS { _ -> _ended.value = true })
        bus.connect(Bus.ERROR { _, _, message ->
            Log.w(TAG, "GStreamer: $message")
            _error.value = message
        })
    }

    private fun onSample(pulled: Sample?): FlowReturn {
        val sample = pulled ?: return FlowReturn.EOS
        try {
            val image = sample.toImage() ?: return FlowReturn.OK
            recent.addLast(image)
            if (recent.size > KEPT_FRAMES) recent.removeFirst().close()
            _frame.value = image.toComposeImageBitmap()
            framesDelivered.incrementAndGet()
        } finally {
            sample.dispose()
        }
        return FlowReturn.OK
    }

    /** Opens [file] and shows its first frame, scaled to fit the size given at construction. */
    fun open(file: File) {
        playbin.stop()
        _ended.value = false
        _error.value = null
        (bin.getElementByName("size"))?.set("caps", Caps("video/x-raw, width=(int)[1,${maxWidth.coerceAtLeast(2)}], height=(int)[1,${maxHeight.coerceAtLeast(2)}], pixel-aspect-ratio=1/1"))
        playbin.setURI(file.toURI())
        playbin.pause()
    }

    fun play() = playbin.play()
    fun pause() = playbin.pause()

    /** Lets go of the file; [open] starts again. */
    fun stop() {
        playbin.stop()
        _ended.value = false
        _error.value = null
    }

    /** Accurate seeks are slower; scrubbing uses key frames. */
    fun seekTo(ms: Long, accurate: Boolean = true) {
        val flags = EnumSet.of(SeekFlags.FLUSH, if (accurate) SeekFlags.ACCURATE else SeekFlags.KEY_UNIT)
        playbin.seekSimple(Format.TIME, flags, TimeUnit.MILLISECONDS.toNanos(ms))
        _ended.value = false
    }

    fun positionMs(): Long = playbin.queryPosition(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) }
    fun durationMs(): Long = playbin.queryDuration(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) }
    val isPlaying: Boolean get() = playbin.isPlaying

    var volume: Double
        get() = playbin.volume
        set(v) {
            playbin.volume = v
        }

    /** Frames the sink dropped because they came too late (GstBaseSink's `stats`). */
    fun framesDropped(): Long = try {
        (sink.get("stats") as? Structure)?.getValue("dropped")?.toString()?.toLongOrNull() ?: 0L
    } catch (e: IllegalArgumentException) {
        0L
    }

    override fun close() {
        playbin.setState(State.NULL)
        playbin.getState(ClockTime.fromSeconds(2))
        // The last frames may still be on screen: the garbage collector frees them.
        playbin.dispose()
    }

    private companion object {
        const val KEPT_FRAMES = 3
    }
}

/** A BGRx sample as a Skia image (the pixels are copied). */
private fun Sample.toImage(): Image? {
    val s = caps.getStructure(0)
    val w = s.getInteger("width")
    val h = s.getInteger("height")
    val stride = w * 4
    val buffer = buffer
    val data = buffer.map(false) ?: return null
    return try {
        if (data.remaining() < stride * h) return null
        val pixels = ByteArray(stride * h)
        data.get(pixels)
        Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), pixels, stride)
    } finally {
        buffer.unmap()
    }
}

/**
 * Still frames of a video for its tile, at most [maxWidth] × [maxHeight] and turned upright by its
 * rotation tag. Every wait has a time limit, so a file GStreamer can't read fails instead of
 * hanging the decode thread. Blocking: call under the thumbnail watchdog, and close it.
 */
class GstFrames(file: File, width: Int, height: Int) : AutoCloseable {
    // A range needs two different ends: a [1,1] range makes the description fail to parse, and
    // gst1-java-core 1.4 then reads the freed parse error and crashes the process.
    private val maxWidth = width.coerceAtLeast(2)
    private val maxHeight = height.coerceAtLeast(2)

    private val prerolled = LinkedBlockingQueue<Image>(1)

    private val bin = Gst.parseBinFromDescription(
        "videoflip name=flip video-direction=auto ! videoconvert ! videoscale ! " +
            "capsfilter caps=\"video/x-raw, width=(int)[1,$maxWidth], height=(int)[1,$maxHeight], pixel-aspect-ratio=1/1\" ! " +
            "appsink name=frames emit-signals=true sync=false max-buffers=1",
        true,
    )

    private val sink = (bin.getElementByName("frames") as AppSink).apply {
        caps = Caps("video/x-raw, format=BGRx")
        connect(AppSink.NEW_PREROLL { s ->
            s.pullPreroll()?.let { sample ->
                try {
                    sample.toImage()?.let { prerolled.offer(it) }
                } finally {
                    sample.dispose()
                }
            }
            FlowReturn.OK
        })
    }

    private val playbin = PlayBin("frames").apply {
        setVideoSink(bin)
        // Video only (no audio decoding), native video: playbin's own conversion would scale the
        // frames before [bin] and hide the video's size.
        set("flags", 0x1 or 0x40 or 0x200)
        setURI(file.toURI())
    }

    private val firstFrame: Image

    /** Size upright, before scaling; duration; frame count unknown (0). */
    val meta: MediaMeta

    init {
        try {
            playbin.pause()
            firstFrame = prerolled.poll(WAIT_MS, TimeUnit.MILLISECONDS) ?: throw IOException("no video frame in ${file.name}")
            // Upright, before scaling: videoconvert scales too (GStreamer 1.22+), so not after it.
            val caps = bin.getElementByName("flip")?.getStaticPad("src")?.currentCaps?.getStructure(0)
            val w = caps?.getInteger("width") ?: firstFrame.width
            val h = caps?.getInteger("height") ?: firstFrame.height
            meta = MediaMeta(w, h, 0, playbin.queryDuration(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) })
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** The key frame at or before [ms] (the first frame for 0). */
    fun frameAt(ms: Long): Image? {
        if (ms <= 0) return firstFrame
        prerolled.clear()
        if (!playbin.seekSimple(Format.TIME, EnumSet.of(SeekFlags.FLUSH, SeekFlags.KEY_UNIT), TimeUnit.MILLISECONDS.toNanos(ms))) return null
        return prerolled.poll(WAIT_MS, TimeUnit.MILLISECONDS)
    }

    override fun close() {
        playbin.setState(State.NULL)
        playbin.dispose()
    }

    private companion object {
        const val WAIT_MS = 2_500L
    }
}
