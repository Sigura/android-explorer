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

    @Test
    fun moveShownSkipsHiddenSections() {
        val order = listOf("a", "h", "b", "c")
        assertEquals(listOf("b", "a", "h", "c"), HomeOrder.moveShown(order, setOf("h"), "b", 0))
        assertEquals(listOf("h", "b", "a", "c"), HomeOrder.moveShown(order, setOf("h"), "a", 1))
        assertEquals(listOf("h", "b", "c", "a"), HomeOrder.moveShown(order, setOf("h"), "a", 2))
    }

    @Test
    fun moveShownOutOfRangeChangesNothing() {
        val order = listOf("a", "b")
        assertEquals(order, HomeOrder.moveShown(order, emptySet(), "a", 2))
        assertEquals(order, HomeOrder.moveShown(order, emptySet(), "a", -1))
        assertEquals(order, HomeOrder.moveShown(order, emptySet(), "x", 0))
    }
}
