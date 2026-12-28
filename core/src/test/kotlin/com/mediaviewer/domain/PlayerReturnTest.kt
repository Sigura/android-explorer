package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** External players' results (todo §13.4): the extras each one sets, and what is saved. */
class PlayerReturnTest {
    private val hour = 3_600_000L
    private val longMs = 3 * 60_000L

    @Test fun mxPlayerStoppedByTheUser() {
        val r = PlayerReturn.read(mapOf("position" to 1_234_000, "duration" to 3_600_000, "end_by" to "user"))!!
        assertEquals(1_234_000L, r.positionMs)
        assertEquals(hour, r.durationMs)
        assertEquals(1_234_000L to false, PlayerReturn.toSave(r, null, listened = false, longMs = longMs))
    }

    @Test fun mxPlayerPlayedToTheEnd() {
        // MX Player sends no position when the video ended.
        val r = PlayerReturn.read(mapOf("end_by" to "playback_completion", "duration" to 3_600_000))!!
        assertEquals(0L to true, PlayerReturn.toSave(r, null, listened = true, longMs = longMs))
    }

    @Test fun vlcPositionAndDuration() {
        val r = PlayerReturn.read(mapOf("extra_position" to 600_000L, "extra_duration" to 2 * hour))!!
        assertEquals(600_000L to false, PlayerReturn.toSave(r, null, listened = false, longMs = longMs))
        // Within the book rule's last 30 s: finished.
        val end = PlayerReturn.read(mapOf("extra_position" to 2 * hour - 10_000, "extra_duration" to 2 * hour))!!
        assertEquals(2 * hour - 10_000 to true, PlayerReturn.toSave(end, null, listened = false, longMs = longMs))
    }

    @Test fun aPlayerThatReturnsNothingKeepsTheOldPosition() {
        assertNull(PlayerReturn.read(emptyMap()))
        assertNull(PlayerReturn.read(mapOf("end_by" to "user", "duration" to 1000)))
        assertNull(PlayerReturn.read(mapOf("position" to "12")))
    }

    @Test fun shortVideosAreNotRemembered() {
        val r = PlayerReturn.read(mapOf("position" to 30_000))!!
        // Two minutes long by meta.db: shorter than the long-video setting.
        assertNull(PlayerReturn.toSave(r, 120_000L, listened = false, longMs = longMs))
        // Unless it already has a listening position (a lecture).
        assertEquals(30_000L to false, PlayerReturn.toSave(r, 120_000L, listened = true, longMs = longMs))
        // The duration from meta.db decides when the player doesn't send one.
        assertEquals(30_000L to false, PlayerReturn.toSave(r, hour, listened = false, longMs = longMs))
    }
}
