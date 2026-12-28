package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.window.WindowState
import com.mediaviewer.ui.slideshow.ApngReaderFrames
import com.mediaviewer.ui.slideshow.GifFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater

/** APNG slideshow playback (todo §13.1) on the desktop's Skia canvas: resume from a key frame, compositing, pixels. */
class ApngReaderFramesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun be32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun be16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(t); update(data) }.value
        return be32(data.size.toLong()) + t + data + be32(crc)
    }

    /** [w]×[h] RGBA pixels of colour [rgba], filter 0, deflated. */
    private fun pixels(w: Int, h: Int, rgba: Int): ByteArray {
        val raw = ByteArrayOutputStream()
        repeat(h) {
            raw.write(0)
            repeat(w) { raw.write(be32(rgba.toLong() and 0xFFFFFFFFL)) }
        }
        val d = Deflater().apply { setInput(raw.toByteArray()); finish() }
        val out = ByteArray(65_536)
        val n = d.deflate(out)
        d.end()
        return out.copyOf(n)
    }

    private class F(val x: Int, val y: Int, val w: Int, val h: Int, val rgba: Int, val over: Boolean = false)

    private fun apng(w: Int, h: Int, plays: Int, vararg frames: F): File {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        out.write(chunk("IHDR", be32(w.toLong()) + be32(h.toLong()) + byteArrayOf(8, 6, 0, 0, 0)))
        out.write(chunk("acTL", be32(frames.size.toLong()) + be32(plays.toLong())))
        var seq = 0
        frames.forEachIndexed { i, f ->
            out.write(
                chunk(
                    "fcTL",
                    be32(seq++.toLong()) + be32(f.w.toLong()) + be32(f.h.toLong()) + be32(f.x.toLong()) + be32(f.y.toLong()) +
                        be16(100) + be16(1000) + byteArrayOf(0, if (f.over) 1 else 0),
                ),
            )
            if (i == 0) out.write(chunk("IDAT", pixels(f.w, f.h, f.rgba)))
            else out.write(chunk("fdAT", be32(seq++.toLong()) + pixels(f.w, f.h, f.rgba)))
        }
        out.write(chunk("IEND", ByteArray(0)))
        return File(tmp.root, "a.png").apply { writeBytes(out.toByteArray()) }
    }

    /** Keeps the pixels handed over, instead of making images. */
    private class Capture : GifFrames {
        var last = IntArray(0)
        override fun put(which: Int, pixels: IntArray, width: Int, height: Int): ImageBitmap {
            last = pixels.copyOf()
            return ImageBitmap(width, height)
        }
    }

    @Test fun resumeCompositesFromTheKeyFrameBefore() {
        val file = apng(
            4, 4, 2,
            F(0, 0, 4, 4, 0xFF0000FF.toInt()),
            F(0, 0, 4, 4, 0x00FF00FF), // full canvas, replaces: a key frame
            F(0, 0, 2, 2, 0x0000FFFF, over = true),
        )
        val p = DesktopSlideshowPlatform(WindowState())
        val buffers = Capture()
        ApngReaderFrames(file, p::apngCanvas).use { r ->
            assertEquals(2, r.plays)
            // 250 ms is in frame 2; decoding starts at frame 1, which starts at 100 ms.
            assertEquals(100L, r.skipBefore(250))
            assertTrue(r.next())
            r.show(0, buffers)
            assertEquals(0xFF00FF00.toInt(), buffers.last[0])
            assertTrue(r.next())
            assertEquals(100, r.delayMs)
            r.show(1, buffers)
            // Frame 2 is drawn over frame 1: blue in its corner, green outside.
            assertEquals(0xFF0000FF.toInt(), buffers.last[0])
            assertEquals(0xFF00FF00.toInt(), buffers.last[15])
            assertFalse(r.next())
        }
    }
}
