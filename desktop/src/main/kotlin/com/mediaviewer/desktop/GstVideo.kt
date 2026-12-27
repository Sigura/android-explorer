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
import java.io.File
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** The system GStreamer, started once; null when its libraries aren't installed. */
object GstRuntime {
    val available: Boolean by lazy {
        try {
            Gst.init(Version.of(1, 16), "media-viewer")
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
 * [maxWidth] × [maxHeight] (keeping the aspect ratio) and land in [frame], decoded off the UI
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
    private var pixels = ByteArray(0)

    private val bin = Gst.parseBinFromDescription(
        "videoconvert n-threads=0 ! videoscale n-threads=0 ! capsfilter name=size ! " +
            "appsink name=frames emit-signals=true max-buffers=1 drop=true qos=true",
        true,
    )

    private val sink = (bin.getElementByName("frames") as AppSink).apply {
        // Late frames are dropped by the sink (qos), which is what "dropped frames" counts.
        caps = Caps("video/x-raw, format=BGRx, pixel-aspect-ratio=1/1")
        connect(AppSink.NEW_SAMPLE { s -> onSample(s) })
    }

    private val playbin = PlayBin("video").apply {
        setVideoSink(bin)
        if (!audio) {
            // GST_PLAY_FLAG_VIDEO | GST_PLAY_FLAG_SOFT_VOLUME | GST_PLAY_FLAG_DEINTERLACE: no audio decoding at all.
            set("flags", 0x1 or 0x10 or 0x200)
        }
        bus.connect(Bus.EOS { _ -> _ended.value = true })
        bus.connect(Bus.ERROR { _, _, message ->
            Log.w(TAG, "GStreamer: $message")
            _error.value = message
        })
    }

    private fun onSample(appSink: AppSink): FlowReturn {
        val sample = appSink.pullSample() ?: return FlowReturn.EOS
        try {
            val s = sample.caps.getStructure(0)
            val w = s.getInteger("width")
            val h = s.getInteger("height")
            val buffer = sample.buffer
            val data = buffer.map(false) ?: return FlowReturn.OK
            try {
                val size = w * h * 4
                if (pixels.size != size) pixels = ByteArray(size)
                data.get(pixels, 0, minOf(size, data.remaining()))
            } finally {
                buffer.unmap()
            }
            val image = Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), pixels, w * 4)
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
        (bin.getElementByName("size"))?.set("caps", Caps("video/x-raw, width=(int)[1,$maxWidth], height=(int)[1,$maxHeight], pixel-aspect-ratio=1/1"))
        playbin.setURI(file.toURI())
        playbin.pause()
    }

    fun play() = playbin.play()
    fun pause() = playbin.pause()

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
