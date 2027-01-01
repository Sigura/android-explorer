package com.mediaviewer.domain

import kotlin.math.max

/**
 * Room around the folder's tiles for the focused one, which grows by [FOCUS_SCALE] about its centre with its border
 * inside it: without room the next tile, drawn after it, hides its right and bottom edges (owner, 2027-01-01).
 * Sizes in dp.
 */
object TileSpacing {
    const val FOCUS_SCALE = 1.05f

    /**
     * The margin inside each grid cell of [cellDp] (gap [gapDp] between cells): a tile of `cell − 2m`, grown, sticks
     * out by `(cell − 2m)(s − 1)/2`, which must fit in the `2m + gap` to the next tile, so
     * `m ≥ (cell(s − 1)/2 − gap) / (s + 1)`. About 1 dp for a 200 dp cell.
     */
    fun margin(cellDp: Float, gapDp: Float, scale: Float = FOCUS_SCALE): Float =
        max(0f, (cellDp * (scale - 1) / 2 - gapDp) / (scale + 1))

    /** The grid's outer padding, at least [minDp], so the grown tiles of the first and last columns aren't cut off. */
    fun edge(cellDp: Float, marginDp: Float, minDp: Float, scale: Float = FOCUS_SCALE): Float =
        max(minDp, (cellDp - 2 * marginDp) * (scale - 1) / 2 - marginDp)
}
