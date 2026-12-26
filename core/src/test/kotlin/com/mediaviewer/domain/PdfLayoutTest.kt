package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLayoutTest {
    // Three A-ish pages 100 × 200 pt in a 500 × 800 px window, 10 px gaps: 5 px per point at zoom 1.
    private val three = PdfLayout(List(3) { PageSize(100, 200) }, 500f, 800f, 10f)

    @Test fun fitsTheWidestPageToTheWidth() {
        assertEquals(5f, three.fitScale, 0f)
        assertEquals(Box(0f, 10f, 500f, 1010f), three.pageRect(0, 1f))
        assertEquals(1020f, three.pageTop(1, 1f), 0f)
        assertEquals(3040f, three.contentHeight(1f), 0f)
        assertEquals(2240f, three.maxScrollY(1f), 0f)
        assertEquals(0f, three.maxScrollX(1f), 0f)
        // Twice the zoom: twice as wide, and the gaps stay 10 px.
        assertEquals(1000f, three.contentWidth(2f), 0f)
        assertEquals(2020f, three.pageTop(1, 2f), 0f)
    }

    @Test fun theScrollHandleFollowsTheScrollAndBack() {
        // maxScrollY is 2240 px at zoom 1; a 700 px track.
        assertEquals(0f, three.handleOffset(0f, 1f, 700f), 0f)
        assertEquals(350f, three.handleOffset(1120f, 1f, 700f), 0.01f)
        assertEquals(700f, three.handleOffset(2240f, 1f, 700f), 0f)
        assertEquals(1120f, three.scrollForHandle(350f, 1f, 700f), 0.01f)
        // Dragged past either end, it stops there.
        assertEquals(2240f, three.scrollForHandle(900f, 1f, 700f), 0f)
        assertEquals(0f, three.scrollForHandle(-50f, 1f, 700f), 0f)
        // Content shorter than the window: nothing to scroll.
        val short = PdfLayout(listOf(PageSize(100, 50)), 500f, 800f, 10f)
        assertEquals(0f, short.handleOffset(0f, 1f, 700f), 0f)
        assertEquals(0f, short.scrollForHandle(300f, 1f, 700f), 0f)
    }

    @Test fun narrowerPagesAreCentred() {
        val l = PdfLayout(listOf(PageSize(100, 100), PageSize(50, 100)), 500f, 800f, 0f)
        assertEquals(Box(125f, 500f, 375f, 1000f), l.pageRect(1, 1f))
        // Zoomed out, the content keeps the window's width and the pages stay in the middle.
        assertEquals(500f, l.contentWidth(0.5f), 0f)
        assertEquals(125f, l.pageRect(0, 0.5f).left, 0f)
    }

    @Test fun pageAtAGapIsThePageUnderIt() {
        assertEquals(0, three.pageAt(0f, 1f))
        assertEquals(0, three.pageAt(1009f, 1f))
        assertEquals(1, three.pageAt(1010f, 1f))
        assertEquals(2, three.pageAt(99_999f, 1f))
        assertEquals(0..1, three.visiblePages(900f, 1f))
        assertEquals(1..1, three.visiblePages(1015f, 1f))
        assertEquals(1..2, three.pagesIn(1500f, 2100f, 1f))
    }

    @Test fun currentPageIsInTheMiddleAndTheLastAtTheEnd() {
        assertEquals(0, three.currentPage(0f, 1f))
        assertEquals(1, three.currentPage(700f, 1f))
        assertEquals(2, three.currentPage(three.maxScrollY(1f), 1f))
        assertEquals(1010f, three.scrollToPage(1, 1f), 0f)
        assertEquals(2020f, three.scrollToPage(2, 1f), 0f)
        // Near the end the scroll stops at the bottom.
        val short = PdfLayout(List(3) { PageSize(100, 100) }, 500f, 800f, 10f)
        assertEquals(short.maxScrollY(1f), short.scrollToPage(2, 1f), 0f)
        assertEquals(0f, three.scrollToPage(-5, 1f), 0f)
    }

    @Test fun zoomKeepsThePointUnderTheFingers() {
        val (z, x, y) = three.zoomAround(0f, 1100f, 1f, 3f, 200f, 300f)
        assertEquals(3f, z, 0f)
        // Before: content (200, 1400) is page 1 at (40 pt, 76 pt). After: the same point under (200, 300).
        val r = three.pageRect(1, 3f)
        assertEquals(r.left + 40f * 15f - 200f, x, 0.01f)
        assertEquals(r.top + 76f * 15f - 300f, y, 0.01f)
        // Limits.
        assertEquals(PdfLayout.MAX_ZOOM, three.zoomAround(0f, 0f, 1f, 100f, 0f, 0f).first, 0f)
        assertEquals(PdfLayout.MIN_ZOOM, three.zoomAround(0f, 0f, 1f, 0.01f, 0f, 0f).first, 0f)
        // Zooming out at the end clamps the scroll.
        val (_, _, y2) = three.zoomAround(0f, three.maxScrollY(2f), 2f, 1f, 250f, 400f)
        assertTrue(y2 <= three.maxScrollY(1f))
    }

    @Test fun anAnchorSurvivesAWindowResize() {
        val a = three.anchor(100f, 2500f, 2f)
        assertEquals(1, a.page)
        val wide = PdfLayout(three.sizes, 1000f, 600f, 10f)
        val (x, y) = wide.scrollFor(a)
        val b = wide.anchor(x, y, a.zoom)
        assertEquals(a.page, b.page)
        assertEquals(a.offset, b.offset, 0.001f)
        assertEquals(a.x, b.x, 0.001f)
        // A page number past the end (the file changed) goes to the last page.
        assertEquals(2, three.anchor(0f, three.scrollFor(PdfAnchor(page = 9)).second, 1f).page)
    }

    @Test fun bucketsAreQuarterPowersOfTwo() {
        assertEquals(1f, PdfLayout.bucket(1f), 0f)
        assertEquals(1f, PdfLayout.bucket(1.05f), 0f)
        assertEquals(2f, PdfLayout.bucket(2.1f), 0.0001f)
        assertEquals(1.1892f, PdfLayout.bucket(1.15f), 0.001f)
        assertEquals(1f, PdfLayout.doubleTapZoom(3f), 0f)
        assertEquals(PdfLayout.DOUBLE_TAP_ZOOM, PdfLayout.doubleTapZoom(1f), 0f)
    }

    @Test fun tilesAreCutAtThePageEdge() {
        assertEquals(Box(512f, 1024f, 700f, 1100f), PdfLayout.tileRect(1, 2, 700f, 1100f))
    }

    @Test fun atZoomOneOnlyWholePages() {
        // Page 0 is visible, page 1 is within one screen below; page 2 (from 2030 px) is not.
        val p = three.plan(0f, 0f, 1f, 64L shl 20)
        assertTrue(p.tiles.isEmpty())
        assertEquals(listOf(0, 1), p.pages.map { it.page })
        assertTrue(p.pages.all { it.scale == 5f })
    }

    @Test fun threeHundredPagesRenderOnlyAroundTheViewport() {
        val l = PdfLayout(List(300) { PageSize(612, 792) }, 1080f, 2000f, 16f)
        val y = l.scrollToPage(150, 1f)
        val p = l.plan(0f, y, 1f, 96L shl 20)
        val pages = p.pages.map { it.page }
        assertTrue(pages.containsAll(l.visiblePages(y, 1f).toList()))
        assertTrue(pages.all { it in 146..154 })
        assertTrue(p.pages.sumOf { it.bytes(l.sizes[it.page]) } <= 96L shl 20)
    }

    @Test fun aTightBudgetLowersTheScaleOfVisiblePages() {
        val l = PdfLayout(List(10) { PageSize(612, 792) }, 1080f, 2000f, 16f)
        val budget = 4L shl 20
        val p = l.plan(0f, 0f, 1f, budget)
        assertTrue(p.pages.map { it.page }.containsAll(l.visiblePages(0f, 1f).toList()))
        assertTrue(p.pages.sumOf { it.bytes(l.sizes[it.page]) } <= budget)
        assertTrue(p.pages.all { it.scale < l.fitScale })
    }

    @Test fun twentyTimesZoomUsesTilesOfTheVisibleRegionOnly() {
        val l = PdfLayout(List(300) { PageSize(612, 792) }, 1080f, 2000f, 16f)
        val z = PdfLayout.MAX_ZOOM
        val r = l.pageRect(10, z)
        val x = r.left + r.width / 2
        val y = r.top + r.height / 2
        val p = l.plan(x, y, z, 96L shl 20)
        // Whole pages never at zoom scale: at most 1.5 × the fit width.
        assertTrue(p.pages.all { it.scale <= l.scale(PdfLayout.WHOLE_ZOOM) })
        assertEquals(listOf(10), p.tiles.map { it.page }.distinct())
        assertTrue(p.tiles.all { it.rect.width <= PdfLayout.TILE && it.rect.height <= PdfLayout.TILE })
        // The tiles cover the viewport and not much more: (1080 / 512 + 2) × (2000 / 512 + 2) at most.
        assertTrue(p.tiles.size in 1..(4 * 6))
        val ts = p.tiles[0].scale
        val k = ts / l.scale(z)
        val tl = p.tiles.minBy { it.row * 1000 + it.col }.rect
        val br = p.tiles.maxBy { it.row * 1000 + it.col }.rect
        assertTrue(tl.left <= (x - r.left) * k && tl.top <= (y - r.top) * k)
        assertTrue(br.right >= (x + 1080f - r.left) * k - 1 && br.bottom >= (y + 2000f - r.top) * k - 1)
    }

    @Test fun aHugeScannedPageIsCappedAndTiled() {
        // A 2 × 3 m poster: even at zoom 1 its whole-page bitmap stays under the pixel cap; tiles do the rest.
        val l = PdfLayout(listOf(PageSize(5669, 8504)), 2560f, 1600f, 0f)
        val p = l.plan(0f, 0f, 1f, 256L shl 20)
        assertTrue(p.pages.single().bytes(l.sizes[0]) <= PdfLayout.MAX_PAGE_PIXELS * 4 + 4 * 8504)
        assertTrue(p.tiles.isNotEmpty())
    }

    @Test fun emptyDocument() {
        val l = PdfLayout(emptyList(), 500f, 800f, 10f)
        assertEquals(RenderPlan(emptyList(), emptyList()), l.plan(0f, 0f, 1f, 1L shl 20))
        assertEquals(0f to 0f, l.scrollFor(PdfAnchor(page = 3)))
    }
}
