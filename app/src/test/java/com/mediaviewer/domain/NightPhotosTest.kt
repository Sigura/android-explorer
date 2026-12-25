package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class NightPhotosTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun grey(l: Int) = (0xFF shl 24) or (l shl 16) or (l shl 8) or l

    /** A 400 × 560 px page sample. */
    private fun page(fill: Int = white) = IntArray(W * H) { fill }

    /** A photo-like block: greys that vary from pixel to pixel, like a photo's detail. */
    private fun photo(px: IntArray, x0: Int, y0: Int, x1: Int, y1: Int) {
        for (y in y0 until y1) for (x in x0 until x1) px[y * W + x] = grey(60 + (x * 7 + y * 13) % 140)
    }

    /** Lines of text: 2 px black strokes every 6 px with an anti-aliased grey edge. */
    private fun text(px: IntArray, y0: Int, y1: Int) {
        for (y in y0 until y1) for (x in 0 until W) {
            px[y * W + x] = when ((x + y) % 6) {
                0, 1 -> black
                2 -> grey(128)
                else -> white
            }
        }
    }

    @Test fun textAloneHasNoPhotos() {
        val px = page()
        text(px, 40, 520)
        assertEquals(emptyList<Box>(), NightPhotos.find(px, W, H))
    }

    @Test fun aPhotoAmongTextIsFoundOnItsCells() {
        val px = page()
        text(px, 0, 160)
        photo(px, 80, 200, 320, 360)
        text(px, 400, 560)
        assertEquals(listOf(Box(80f / W, 200f / H, 320f / W, 360f / H)), NightPhotos.find(px, W, H))
    }

    @Test fun twoPhotosApartStayTwo() {
        val px = page()
        photo(px, 16, 16, 160, 120)
        photo(px, 240, 400, 384, 544)
        assertEquals(
            setOf(Box(16f / W, 16f / H, 160f / W, 120f / H), Box(240f / W, 400f / H, 384f / W, 544f / H)),
            NightPhotos.find(px, W, H).toSet(),
        )
    }

    @Test fun partsAroundALightAreaAreOnePhoto() {
        // An L of photo with white in its corner: one region over both arms.
        val px = page()
        photo(px, 40, 40, 200, 80)
        photo(px, 40, 80, 80, 240)
        assertEquals(listOf(Box(40f / W, 40f / H, 200f / W, 240f / H)), NightPhotos.find(px, W, H))
    }

    @Test fun flatFillsAndSmallIconsStayInverted() {
        val px = page()
        // A grey box, a coloured box and a 16 px photo-like icon.
        for (y in 40 until 200) for (x in 40 until 200) px[y * W + x] = grey(150)
        for (y in 240 until 400) for (x in 40 until 200) px[y * W + x] = 0xFF3366CC.toInt()
        photo(px, 300, 300, 316, 316)
        assertEquals(emptyList<Box>(), NightPhotos.find(px, W, H))
    }

    @Test fun aFullPagePhotoIsTheWholePage() {
        val px = page()
        photo(px, 0, 0, W, H)
        assertEquals(listOf(Box(0f, 0f, 1f, 1f)), NightPhotos.find(px, W, H))
    }

    @Test fun transparentIsPaper() {
        // The renderer leaves unpainted pixels transparent; partly transparent black is grey ink's edge.
        val px = page(0)
        for (y in 100 until 300) for (x in 0 until W) px[y * W + x] = when (x % 6) {
            0, 1 -> black
            2 -> 0x80000000.toInt()
            else -> 0
        }
        assertEquals(emptyList<Box>(), NightPhotos.find(px, W, H))
    }

    @Test fun anEmptySampleHasNoPhotos() {
        assertEquals(emptyList<Box>(), NightPhotos.find(IntArray(0), 0, 0))
    }

    private companion object {
        const val W = 400
        const val H = 560
    }
}
