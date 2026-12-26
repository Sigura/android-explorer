package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenWithTest {
    @Test fun sameTypeKeepsIt() {
        assertEquals("image/gif", OpenWith.sharedMime(listOf("image/gif", "image/gif", "image/gif")))
        assertEquals("video/mp4", OpenWith.sharedMime(listOf("video/mp4", "video/mp4")))
    }

    @Test fun mixedVideosAreVideoAny() {
        assertEquals("video/*", OpenWith.sharedMime(listOf("video/mp4", "video/x-matroska", "video/webm")))
    }

    @Test fun videosAndGifsAreAnything() {
        assertEquals("*/*", OpenWith.sharedMime(listOf("video/mp4", "image/gif")))
        assertEquals("*/*", OpenWith.sharedMime(listOf("*/*", "application/pdf")))
        assertEquals("*/*", OpenWith.sharedMime(emptyList()))
    }

    @Test fun sendKeepsTheOrderGiven() {
        val s = OpenWith.send(listOf("content://c.mp4" to "video/mp4", "content://a.mkv" to "video/x-matroska", "content://b.mp4" to "video/mp4"))
        assertEquals(listOf("content://c.mp4", "content://a.mkv", "content://b.mp4"), s.uris)
        assertEquals("video/*", s.mime)
    }

    @Test fun selectionOrderNotListingOrder() {
        val listing = listOf("/d/a.mp4", "/d/b.gif", "/d/c.mp4", "/d/d.mp4")
        val picked = linkedSetOf("/d/c.mp4", "/d/a.mp4", "/d/gone.mp4", "/d/b.gif")
        assertEquals(listOf("/d/c.mp4", "/d/a.mp4", "/d/b.gif"), OpenWith.inSelectionOrder(picked, listing) { it })
    }
}
