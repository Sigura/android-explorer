package com.mediaviewer.desktop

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
}
