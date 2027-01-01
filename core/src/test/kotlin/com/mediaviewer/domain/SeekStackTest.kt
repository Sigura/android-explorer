package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekStackTest {
    private val min10 = 600_000L

    @Test fun quickPressesStackFromTheFirstPosition() {
        val s = SeekStack()
        assertEquals(70_000L, s.press(true, 60_000, min10, 0).targetMs)
        // The player still reports the old position: the stack doesn't count it twice or lose it.
        assertEquals(80_000L, s.press(true, 60_000, min10, 400).targetMs)
        val third = s.press(true, 71_000, min10, 900)
        assertEquals(90_000L, third.targetMs)
        assertEquals(30_000L, third.jumpMs)
    }

    @Test fun aPauseStartsANewJump() {
        val s = SeekStack()
        s.press(true, 60_000, min10, 0)
        val later = s.press(true, 75_000, min10, 2_500)
        assertEquals(85_000L, later.targetMs)
        assertEquals(10_000L, later.jumpMs)
    }

    @Test fun theOtherDirectionStartsOver() {
        val s = SeekStack()
        s.press(true, 60_000, min10, 0)
        s.press(true, 60_000, min10, 300)
        val back = s.press(false, 80_000, min10, 600)
        assertEquals(70_000L, back.targetMs)
        assertEquals(-10_000L, back.jumpMs)
    }

    @Test fun clampsToTheVideo() {
        val s = SeekStack()
        val start = s.press(false, 4_000, min10, 0)
        assertEquals(0L, start.targetMs)
        assertEquals(-4_000L, start.jumpMs)
        val end = s.press(true, min10 - 3_000, min10, 5_000)
        assertEquals(min10, end.targetMs)
        assertEquals(3_000L, end.jumpMs)
    }

    @Test fun resetEndsTheStack() {
        val s = SeekStack()
        s.press(true, 60_000, min10, 0)
        s.reset()
        assertEquals(210_000L, s.press(true, 200_000, min10, 200).targetMs)
    }
}
