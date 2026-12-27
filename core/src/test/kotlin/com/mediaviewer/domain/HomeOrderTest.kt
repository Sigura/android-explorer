package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeOrderTest {
    @Test
    fun noSavedOrderKeepsTheDefault() {
        assertEquals(listOf("/a", "/b"), HomeOrder.apply(null, listOf("/a", "/b")))
    }

    @Test
    fun savedOrderComesFirstNewItemsFollowGoneOnesAreDropped() {
        assertEquals(listOf("/c", "/a", "/b", "/d"), HomeOrder.apply(listOf("/c", "/gone", "/a"), listOf("/a", "/b", "/c", "/d")))
    }
}
