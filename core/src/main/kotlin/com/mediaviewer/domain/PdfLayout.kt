package com.mediaviewer.domain

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A page's size in PDF points. */
data class PageSize(val width: Int, val height: Int)

/** A rectangle in px; [right] and [bottom] are exclusive. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun intersects(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/** Where the viewer stood, independent of the window size: kept in history.db and through rotation. */
data class PdfAnchor(
    val page: Int = 0,
    /** The viewport's top inside [page], as a fraction of its height (negative in the gap above it). */
    val offset: Float = 0f,
    /** The viewport's horizontal middle, as a fraction of the content width. */
    val x: Float = 0.5f,
    val zoom: Float = 1f,
)

/** A whole page rendered at [scale] px per point. */
data class PageJob(val page: Int, val scale: Float) {
    fun bytes(size: PageSize): Long = PdfLayout.bitmapBytes(size, scale)
}

/** One tile of [page] at [scale]: [col], [row] of the [PdfLayout.TILE] px grid; [rect] in page px at that scale. */
data class TileJob(val page: Int, val scale: Float, val col: Int, val row: Int, val rect: Box)

/** What to render for one viewport: whole pages, then sharper tiles over the visible part of zoomed pages. */
data class RenderPlan(val pages: List<PageJob>, val tiles: List<TileJob>)

/**
 * Geometry of the PDF viewer (README §3.11): pages one under another with [gap] px between them,
 * all at one scale, so that at zoom 1 the widest page fills [viewW]. Scroll offsets are the
 * content position at the viewport's top left, in px. Pure Kotlin, tested in `PdfLayoutTest`.
 */
class PdfLayout(val sizes: List<PageSize>, val viewW: Float, val viewH: Float, val gap: Float) {
    private val maxW: Int = max(1, sizes.maxOfOrNull { it.width } ?: 1)

    /** Page tops at scale 1, without gaps: [sumH]`[i]` = height of the pages before i. */
    private val sumH = LongArray(sizes.size + 1).also { a -> for (i in sizes.indices) a[i + 1] = a[i] + max(1, sizes[i].height) }

    val count: Int get() = sizes.size

    /** Px per point at zoom 1: the widest page fits the width. */
    val fitScale: Float get() = viewW / maxW

    fun scale(zoom: Float): Float = fitScale * zoom

    fun contentWidth(zoom: Float): Float = max(viewW, maxW * scale(zoom))

    fun contentHeight(zoom: Float): Float = sumH[count] * scale(zoom) + gap * (count + 1)

    fun pageTop(i: Int, zoom: Float): Float = sumH[i] * scale(zoom) + gap * (i + 1)

    /** Page [i] in content px; narrower pages are centred. */
    fun pageRect(i: Int, zoom: Float): Box {
        val s = scale(zoom)
        val w = max(1, sizes[i].width) * s
        val left = (contentWidth(zoom) - w) / 2
        val top = pageTop(i, zoom)
        return Box(left, top, left + w, top + max(1, sizes[i].height) * s)
    }

    /** The page at content height [y]; a gap belongs to the page under it. */
    fun pageAt(y: Float, zoom: Float): Int {
        if (count == 0) return 0
        var lo = 0
        var hi = count - 1
        // The last page whose top - gap ≤ y.
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (pageTop(mid, zoom) - gap <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Pages that cross content heights [from, to). */
    fun pagesIn(from: Float, to: Float, zoom: Float): IntRange {
        if (count == 0) return IntRange.EMPTY
        val first = pageAt(from, zoom).let { if (pageRect(it, zoom).bottom <= from && it < count - 1) it + 1 else it }
        val last = pageAt(max(from, to - 0.01f), zoom)
        return first..max(first, last)
    }

    fun visiblePages(scrollY: Float, zoom: Float): IntRange = pagesIn(scrollY, scrollY + viewH, zoom)

    fun maxScrollX(zoom: Float): Float = max(0f, contentWidth(zoom) - viewW)

    fun maxScrollY(zoom: Float): Float = max(0f, contentHeight(zoom) - viewH)

    fun clampX(x: Float, zoom: Float): Float = x.coerceIn(0f, maxScrollX(zoom))

    fun clampY(y: Float, zoom: Float): Float = y.coerceIn(0f, maxScrollY(zoom))

    /** Where the scroll handle sits on a [track] px long (its own height left out) for [scrollY]. */
    fun handleOffset(scrollY: Float, zoom: Float, track: Float): Float {
        val m = maxScrollY(zoom)
        return if (m <= 0f || track <= 0f) 0f else (scrollY / m).coerceIn(0f, 1f) * track
    }

    /** The scroll position for the handle dragged to [offset] on a [track] px long. */
    fun scrollForHandle(offset: Float, zoom: Float, track: Float): Float =
        if (track <= 0f) 0f else clampY(offset / track * maxScrollY(zoom), zoom)

    /** The page shown as "Page n / N": the one at the middle of the viewport, the last one at the end. */
    fun currentPage(scrollY: Float, zoom: Float): Int =
        if (count > 0 && scrollY >= maxScrollY(zoom) - 0.5f && maxScrollY(zoom) > 0) count - 1 else pageAt(scrollY + viewH / 2, zoom)

    /** The scroll offset that puts page [i]'s top just under the viewport's top. */
    fun scrollToPage(i: Int, zoom: Float): Float = clampY(pageTop(i.coerceIn(0, max(0, count - 1)), zoom) - gap, zoom)

    /**
     * Zooming from [oldZoom] to [newZoom] (clamped) around viewport point ([fx], [fy]): the
     * content under it stays under it. Returns the new zoom and scroll offsets.
     */
    fun zoomAround(scrollX: Float, scrollY: Float, oldZoom: Float, newZoom: Float, fx: Float, fy: Float): Triple<Float, Float, Float> {
        val z = clampZoom(newZoom)
        if (count == 0) return Triple(z, 0f, 0f)
        val cx = scrollX + fx
        val cy = scrollY + fy
        val p = pageAt(cy, oldZoom)
        val r0 = pageRect(p, oldZoom)
        val s0 = scale(oldZoom)
        val lx = (cx - r0.left) / s0
        val ly = (cy - r0.top) / s0
        val r1 = pageRect(p, z)
        val s1 = scale(z)
        return Triple(z, clampX(r1.left + lx * s1 - fx, z), clampY(r1.top + ly * s1 - fy, z))
    }

    fun anchor(scrollX: Float, scrollY: Float, zoom: Float): PdfAnchor {
        if (count == 0) return PdfAnchor(zoom = zoom)
        val p = pageAt(scrollY, zoom)
        val r = pageRect(p, zoom)
        return PdfAnchor(p, (scrollY - r.top) / r.height, (scrollX + viewW / 2) / contentWidth(zoom), zoom)
    }

    /** Scroll offsets for [a] in this window: (x, y), clamped; [a]'s zoom is used as is (after clamping). */
    fun scrollFor(a: PdfAnchor): Pair<Float, Float> {
        if (count == 0) return 0f to 0f
        val z = clampZoom(a.zoom)
        val r = pageRect(a.page.coerceIn(0, count - 1), z)
        return clampX(a.x * contentWidth(z) - viewW / 2, z) to clampY(r.top + a.offset * r.height, z)
    }

    /**
     * What to render at this scroll and zoom (README §3.11): whole pages for the visible pages
     * and one screen each way, at the size shown but never above [WHOLE_ZOOM] × the fit width
     * or [MAX_PAGE_PIXELS]; then, when the page is shown larger than that, [TILE] px tiles of
     * the visible region at the size shown. Whole pages are fitted into [budgetBytes]: visible
     * ones first (at a lower scale if even they don't fit), then the nearest prefetch pages.
     */
    fun plan(scrollX: Float, scrollY: Float, zoom: Float, budgetBytes: Long): RenderPlan {
        if (count == 0 || viewW <= 0 || viewH <= 0) return RenderPlan(emptyList(), emptyList())
        val shown = scale(zoom)
        val visible = visiblePages(scrollY, zoom)
        val around = pagesIn(scrollY - viewH, scrollY + 2 * viewH, zoom)
        fun wholeScale(p: Int): Float {
            // Buckets of the zoom, not of the scale: at zoom 1 the page is rendered exactly at the fit width.
            return min(scale(min(bucket(zoom), WHOLE_ZOOM)), pixelCap(sizes[p]))
        }
        var factor = 1f
        val visibleBytes = visible.sumOf { bitmapBytes(sizes[it], wholeScale(it)) }
        if (visibleBytes > budgetBytes) factor = sqrt(budgetBytes.toFloat() / visibleBytes) * 0.98f
        val pages = ArrayList<PageJob>()
        var used = 0L
        for (p in visible) {
            val j = PageJob(p, wholeScale(p) * factor)
            pages += j
            used += j.bytes(sizes[p])
        }
        // Prefetch, nearest first, while the budget lasts.
        val rest = around.filter { it !in visible }.sortedBy { if (it < visible.first) visible.first - it else it - visible.last }
        for (p in rest) {
            val j = PageJob(p, wholeScale(p) * factor)
            val b = j.bytes(sizes[p])
            if (used + b > budgetBytes) break
            pages += j
            used += b
        }
        val tiles = ArrayList<TileJob>()
        val view = Box(scrollX, scrollY, scrollX + viewW, scrollY + viewH)
        for (p in visible) {
            val whole = pages.first { it.page == p }.scale
            if (shown <= whole * TILE_ABOVE) continue
            val ts = scale(bucket(zoom))
            val r = pageRect(p, zoom)
            // The visible part of the page, in page px at the tile scale.
            val k = ts / shown
            val vx0 = (max(view.left, r.left) - r.left) * k
            val vy0 = (max(view.top, r.top) - r.top) * k
            val vx1 = (min(view.right, r.right) - r.left) * k
            val vy1 = (min(view.bottom, r.bottom) - r.top) * k
            if (vx1 <= vx0 || vy1 <= vy0) continue
            val pw = max(1, sizes[p].width) * ts
            val ph = max(1, sizes[p].height) * ts
            for (row in floor(vy0 / TILE).toInt()..floor((vy1 - 0.01f) / TILE).toInt()) {
                for (col in floor(vx0 / TILE).toInt()..floor((vx1 - 0.01f) / TILE).toInt()) {
                    tiles += TileJob(p, ts, col, row, tileRect(col, row, pw, ph))
                }
            }
        }
        return RenderPlan(pages, tiles)
    }

    companion object {
        const val MIN_ZOOM = 0.25f
        const val MAX_ZOOM = 20f

        /** Whole pages are rendered up to this zoom; beyond it, tiles. */
        const val WHOLE_ZOOM = 1.5f

        /** Tiles start once the page is shown this much larger than its whole-page bitmap. */
        const val TILE_ABOVE = 1.1f
        const val TILE = 512

        /** One page bitmap at most (32 MB in ARGB_8888). */
        const val MAX_PAGE_PIXELS = 8_000_000L

        /** One step of `+` / `-` and of the zoom buttons. */
        const val ZOOM_STEP = 1.25f

        /** Double tap: to this zoom, or back to 1 from above [DOUBLE_TAP_BACK]. */
        const val DOUBLE_TAP_ZOOM = 2.5f
        const val DOUBLE_TAP_BACK = 1.9f

        fun clampZoom(z: Float): Float = if (z.isNaN()) 1f else z.coerceIn(MIN_ZOOM, MAX_ZOOM)

        fun doubleTapZoom(z: Float): Float = if (z >= DOUBLE_TAP_BACK) 1f else DOUBLE_TAP_ZOOM

        /** Zoom [s] rounded to quarter steps of a power of two, so small zoom changes reuse the bitmaps they have. */
        fun bucket(s: Float): Float {
            if (s <= 0f) return s
            val e = (ln(s.toDouble()) / ln(2.0) * 4).roundToInt() / 4.0
            return 2.0.pow(e).toFloat()
        }

        fun bitmapBytes(size: PageSize, scale: Float): Long {
            val w = max(1, (max(1, size.width) * scale).roundToInt())
            val h = max(1, (max(1, size.height) * scale).roundToInt())
            return w.toLong() * h * 4
        }

        /** The largest scale that keeps one page under [MAX_PAGE_PIXELS]. */
        fun pixelCap(size: PageSize): Float =
            sqrt(MAX_PAGE_PIXELS.toDouble() / (max(1, size.width).toDouble() * max(1, size.height))).toFloat()

        /** Tile ([col], [row]) of a page [pw] × [ph] px: [TILE] squares, the last ones cut at the page's edge. */
        fun tileRect(col: Int, row: Int, pw: Float, ph: Float): Box {
            val l = col * TILE.toFloat()
            val t = row * TILE.toFloat()
            return Box(l, t, min(pw, l + TILE), min(ph, t + TILE))
        }
    }
}
