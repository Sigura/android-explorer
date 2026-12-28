package com.mediaviewer.desktop

import androidx.compose.ui.graphics.toPixelMap
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.thumbs.Thumb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopThumbnailsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun thumbs() = DesktopThumbnails(SqliteMetaStore(File(tmp.newFolder("cache"), "meta.db")), ErrorReporter(tmp.newFolder("state"), CoroutineScope(Dispatchers.IO)))

    private fun png(file: File, w: Int, h: Int): File {
        Surface.makeRasterN32Premul(w, h).use { s ->
            s.canvas.clear(Color.WHITE)
            s.canvas.drawRect(Rect.makeXYWH(0f, 0f, w / 2f, h.toFloat()), Paint().apply { color = Color.RED })
            file.writeBytes(s.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        return file
    }

    private fun load(t: DesktopThumbnails, f: File, w: Int = 320, h: Int = 240) =
        runBlocking { t.load(FolderScanner.entryFor(f, showHidden = false)!!, w, h).toList() }

    /** A 96 × 64, 3 s H.264 clip tagged to be shown turned by 90° (made with ffmpeg's testsrc2). */
    private fun rotatedClip(): File = File(tmp.root, "rotated.mp4").apply { writeBytes(DesktopThumbnailsTest::class.java.getResource("/rotated.mp4")!!.readBytes()) }

    @Test
    fun videoTileHasUprightFramesItsSizeAndLength() {
        assertTrue("GStreamer must be installed for this test", GstRuntime.available)
        // A tile smaller than the video: the size kept is the video's, not the frames'.
        val strip = load(thumbs(), rotatedClip(), 40, 30).last() as Thumb.Strip
        assertEquals(64, strip.srcWidth)
        assertEquals(96, strip.srcHeight)
        assertEquals(3_000.0, strip.durationMs!!.toDouble(), 100.0)
        assertTrue(strip.complete)
        assertTrue("${strip.frames.size} frames", strip.frames.size >= 2)
        assertTrue(strip.frames.all { it.height > it.width })
    }

    @Test
    fun stillIsScaledToCoverTheTileAndKeepsItsSourceSize() {
        val thumb = load(thumbs(), png(File(tmp.root, "photo.png"), 1600, 1200)).last() as Thumb.Image
        assertEquals(1600, thumb.still.srcWidth)
        assertEquals(1200, thumb.still.srcHeight)
        assertEquals(320, thumb.still.image.width)
        assertEquals(240, thumb.still.image.height)
    }

    @Test
    fun textFileGetsAPreview() {
        val f = File(tmp.root, "notes.txt").apply { writeText((1..40).joinToString("\n") { "Line $it of the notes" }) }
        assertTrue(load(thumbs(), f).last() is Thumb.Text)
    }

    @Test
    fun svgIsDrawnIntoTheTile() {
        val f = File(tmp.root, "logo.svg").apply {
            writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="100" height="50"><rect width="100" height="50" fill="#0a0"/></svg>""")
        }
        val cover = load(thumbs(), f).last() as Thumb.Cover
        assertEquals(100, cover.still.srcWidth)
        assertEquals(50, cover.still.srcHeight)
    }

    @Test
    fun folderGetsACollageOfItsPictures() {
        val dir = tmp.newFolder("Trip")
        repeat(3) { png(File(dir, "img$it.png"), 400, 300) }
        val folder = load(thumbs(), dir).last() as Thumb.Folder
        assertEquals(3, folder.itemCount)
        assertEquals(3, folder.groups[0]!!.size)
    }

    @Test
    fun audioTileShowsThePictureInsideAndTheLength() {
        assertTrue("GStreamer must be installed for this test", GstRuntime.available)
        val png = png(File(tmp.root, "art.png"), 40, 20).readBytes()
        fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        val apic = byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + png
        val frame = "APIC".toByteArray() + be32(apic.size) + byteArrayOf(0, 0) + apic
        val syncsafe = byteArrayOf((frame.size ushr 21 and 0x7F).toByte(), (frame.size ushr 14 and 0x7F).toByte(), (frame.size ushr 7 and 0x7F).toByte(), (frame.size and 0x7F).toByte())
        // A 2 s silent WAV behind the ID3 tag: GStreamer strips the tag and finds the WAV.
        val rate = 8_000
        val pcm = 2 * rate * 2
        fun le(v: Int, n: Int) = ByteArray(n) { (v ushr (8 * it)).toByte() }
        val wav = "RIFF".toByteArray() + le(36 + pcm, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
            le(rate, 4) + le(rate * 2, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(pcm, 4) + ByteArray(pcm)
        val f = File(tmp.root, "song.wav").apply { writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncsafe + frame + wav) }
        val cover = load(thumbs(), f).last() as Thumb.Cover
        assertEquals(40, cover.still.srcWidth)
        assertEquals(20, cover.still.srcHeight)
        assertEquals("0:02", cover.badge)
    }

    @Test
    fun fontShowsASample() {
        val f = File("../app/src/main/res/font/jetbrains_mono_regular.ttf").copyTo(File(tmp.root, "mono.ttf"))
        val t = thumbs()
        val text = load(t, f).last() as Thumb.Text
        assertEquals(320, text.image.width)
        val pixels = text.image.toPixelMap()
        val inked = (0 until pixels.width).count { x -> pixels[x, pixels.height / 2].alpha > 0.5f }
        assertTrue("$inked inked px across the middle", inked > 20)
        val broken = File(tmp.root, "broken.ttf").apply { writeBytes(ByteArray(64)) }
        assertTrue(load(t, broken).none { it is Thumb.Text })
    }
}
