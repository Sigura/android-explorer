package com.mediaviewer.domain

import kotlin.math.max
import kotlin.math.min

/**
 * Night reading inverts a page, which would turn its photos into negatives. The renderer can't say
 * where images are (`PdfPageImageContent` has only alt text), so they are found in the rendered
 * page: [CELL] px cells whose pixels are mostly mid-tones or colour, joined with their neighbours.
 * Text is ink on paper, near black and near white with few edge pixels between, so it stays
 * inverted; so do flat fills, whose cells don't vary.
 */
object NightPhotos {
    const val CELL = 8

    /** The share of photo-like pixels that makes a cell part of a photo. */
    private const val CELL_SHARE = 0.6f

    /** Lightness spread below which a cell is a flat fill (a coloured box, grey paper), not a photo. */
    private const val MIN_SPREAD = 24

    /** Regions narrower or lower than this many cells (icons, bullets, coloured words) stay inverted. */
    private const val MIN_CELLS = 3

    /**
     * [argb] is a [w] × [h] sample of the page (transparent = paper). Returns the photos as
     * fractions of the page, merged where they overlap.
     */
    fun find(argb: IntArray, w: Int, h: Int): List<Box> {
        if (w <= 0 || h <= 0) return emptyList()
        val cols = (w + CELL - 1) / CELL
        val rows = (h + CELL - 1) / CELL
        val photo = BooleanArray(cols * rows)
        for (cy in 0 until rows) for (cx in 0 until cols) {
            var like = 0
            var all = 0
            var lo = 255
            var hi = 0
            for (y in cy * CELL until min(h, (cy + 1) * CELL)) for (x in cx * CELL until min(w, (cx + 1) * CELL)) {
                val l = pixel(argb[y * w + x])
                all++
                if (l >= 0) like++
                val lum = if (l >= 0) l else -1 - l
                lo = min(lo, lum)
                hi = max(hi, lum)
            }
            photo[cy * cols + cx] = like >= all * CELL_SHARE && hi - lo >= MIN_SPREAD
        }

        val boxes = ArrayList<IntArray>()
        val seen = BooleanArray(photo.size)
        val stack = ArrayDeque<Int>()
        for (start in photo.indices) {
            if (!photo[start] || seen[start]) continue
            val b = intArrayOf(cols, rows, -1, -1)
            seen[start] = true
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                val x = i % cols
                val y = i / cols
                b[0] = min(b[0], x)
                b[1] = min(b[1], y)
                b[2] = max(b[2], x)
                b[3] = max(b[3], y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) continue
                    val n = ny * cols + nx
                    if (photo[n] && !seen[n]) {
                        seen[n] = true
                        stack.addLast(n)
                    }
                }
            }
            if (b[2] - b[0] + 1 >= MIN_CELLS && b[3] - b[1] + 1 >= MIN_CELLS) boxes += b
        }

        // Parts of one photo around a light area (sky, a white shirt) have overlapping bounds: one region.
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in boxes.indices) for (j in i + 1 until boxes.size) {
                val a = boxes[i]
                val c = boxes[j]
                if (a[0] <= c[2] && c[0] <= a[2] && a[1] <= c[3] && c[1] <= a[3]) {
                    boxes[i] = intArrayOf(min(a[0], c[0]), min(a[1], c[1]), max(a[2], c[2]), max(a[3], c[3]))
                    boxes.removeAt(j)
                    merged = true
                    break@loop
                }
            }
        }
        return boxes.map {
            Box(
                it[0] * CELL / w.toFloat(),
                it[1] * CELL / h.toFloat(),
                min(w, (it[2] + 1) * CELL) / w.toFloat(),
                min(h, (it[3] + 1) * CELL) / h.toFloat(),
            )
        }
    }

    /** The pixel's lightness over white paper: as is when it looks like a photo, else as `-1 - lightness`. */
    private fun pixel(c: Int): Int {
        val a = c ushr 24
        // Over white: what the page shows where the renderer left the pixel partly transparent.
        fun over(v: Int) = (v * a + 255 * (255 - a)) / 255
        val r = over(c shr 16 and 0xFF)
        val g = over(c shr 8 and 0xFF)
        val b = over(c and 0xFF)
        val lum = (299 * r + 587 * g + 114 * b) / 1000
        val sat = max(r, max(g, b)) - min(r, min(g, b))
        val like = lum in MID_LO..MID_HI || (sat >= MIN_SATURATION && lum < MID_HI)
        return if (like) lum else -1 - lum
    }

    private const val MID_LO = 48
    private const val MID_HI = 208
    private const val MIN_SATURATION = 40
}
