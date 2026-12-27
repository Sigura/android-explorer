package com.mediaviewer.desktop

import androidx.compose.ui.unit.IntSize
import com.mediaviewer.ui.slideshow.SlideVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class GstSlideVideoTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The 96 × 64, 3 s clip of [DesktopThumbnailsTest], shown turned by 90°. */
    private fun clip(): File = File(tmp.root, "rotated.mp4").apply { writeBytes(GstSlideVideoTest::class.java.getResource("/rotated.mp4")!!.readBytes()) }

    private suspend fun SlideVideo.waitFor(s: SlideVideo.State, ms: Long = 10_000) = withTimeout(ms) { while (state != s) delay(20) }

    private fun onMain(block: suspend () -> Unit) {
        assertTrue("GStreamer must be installed for this test", GstRuntime.available)
        runBlocking(Dispatchers.Main) { block() }
    }

    @Test
    fun readyAtItsStartPositionThenEnds() = onMain {
        val v = GstSlideVideo(320, 320)
        val states = ArrayList<SlideVideo.State>()
        val errors = ArrayList<String>()
        v.listen({ states += it }, { errors += it })
        v.load(clip().path, 2_000)
        v.waitFor(SlideVideo.State.READY)
        assertTrue("at ${v.positionMs} ms", abs(v.positionMs - 2_000) < 300)
        assertEquals(IntSize(64, 96), v.videoSize)
        assertEquals(3_000.0, v.durationMs.toDouble(), 100.0)
        v.play()
        v.waitFor(SlideVideo.State.ENDED)
        assertEquals(listOf(SlideVideo.State.BUFFERING, SlideVideo.State.READY, SlideVideo.State.ENDED), states)
        assertEquals(emptyList<String>(), errors)
        v.release()
    }

    @Test
    fun loopsInsteadOfEnding() = onMain {
        val v = GstSlideVideo(320, 320)
        v.loop = true
        v.load(clip().path, 2_500)
        v.waitFor(SlideVideo.State.READY)
        v.play()
        // Past the end it starts again, and never reports the end.
        withTimeout(5_000) { while (v.positionMs > 1_000 || v.positionMs == 0L) delay(20) }
        assertEquals(SlideVideo.State.READY, v.state)
        v.stop()
        assertEquals(SlideVideo.State.IDLE, v.state)
        assertTrue(!v.hasMedia)
        v.release()
    }

    @Test
    fun unreadableFileFails() = onMain {
        val v = GstSlideVideo(320, 320)
        val errors = ArrayList<String>()
        v.listen({}, { errors += it })
        val bad = File(tmp.root, "bad.mp4").apply { writeText("not a video") }
        v.load(bad.path, 0)
        withTimeout(10_000) { while (errors.isEmpty()) delay(20) }
        assertTrue(v.error != null)
        v.release()
    }
}
