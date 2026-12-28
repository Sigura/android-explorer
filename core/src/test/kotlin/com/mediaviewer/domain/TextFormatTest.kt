package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class TextFormatTest {
    @Test fun duration() {
        assertEquals("0:00", TextFormat.duration(-5))
        assertEquals("59:59", TextFormat.duration(3_599_999))
        assertEquals("1:02:05", TextFormat.duration(3_725_000))
    }

    @Test fun size() {
        assertEquals("0 B", TextFormat.size(0))
        assertEquals("1023 B", TextFormat.size(1023))
        assertEquals("2 KB", TextFormat.size(2048))
    }
}
