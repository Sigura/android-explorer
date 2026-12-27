package com.mediaviewer.desktop

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.WindowState
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopSlideshowTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun imagesDecodeAheadAndBrokenOnesSayWhy() = runBlocking {
        val p = DesktopSlideshowPlatform(WindowState())
        val png = File(tmp.root, "a.png").apply {
            Surface.makeRasterN32Premul(400, 200).use { s ->
                s.canvas.clear(Color.RED)
                writeBytes(s.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
        assertEquals(null, p.preloadImage(png, IntSize(100, 100)))
        assertNotNull(p.preloadImage(File(tmp.root, "broken.jpg").apply { writeText("not a picture") }, IntSize(100, 100)))
        assertNotNull(p.preloadImage(File(tmp.root, "gone.jpg"), IntSize(100, 100)))
    }
}
