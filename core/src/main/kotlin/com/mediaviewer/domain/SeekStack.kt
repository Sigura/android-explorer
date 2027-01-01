package com.mediaviewer.domain

/**
 * ← / → in a long slideshow video: 10 s a press, stacked as YouTube stacks its double-tap seeks.
 * Presses in one direction, each within [windowMs] of the one before, make one jump counted from
 * where the first press found the video: the player may not report its new position yet when the
 * next press comes, and the count shown (`+30 s`) stays the jump made. The other direction, or a
 * press after a pause, starts a new jump from the position then.
 */
class SeekStack(private val stepMs: Long = 10_000, private val windowMs: Long = 1_000) {
    /** Go to [targetMs]; [jumpMs] from where the stack started, negative back, after the clamp to the video. */
    class Seek(val targetMs: Long, val jumpMs: Long)

    private var anchorMs = 0L
    private var steps = 0
    private var lastAt = 0L

    /** [durationMs] 0 while not known: no upper limit. */
    fun press(forward: Boolean, positionMs: Long, durationMs: Long, nowMs: Long): Seek {
        val dir = if (forward) 1 else -1
        if (steps == 0 || (steps > 0) != forward || nowMs - lastAt > windowMs) {
            anchorMs = positionMs
            steps = 0
        }
        steps += dir
        lastAt = nowMs
        val raw = (anchorMs + steps * stepMs).coerceAtLeast(0)
        val target = if (durationMs > 0) raw.coerceAtMost(durationMs) else raw
        return Seek(target, target - anchorMs)
    }

    /** A seek made another way (the timeline): the next press starts over. */
    fun reset() {
        steps = 0
    }
}
