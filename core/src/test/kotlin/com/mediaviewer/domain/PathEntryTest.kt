package com.mediaviewer.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class PathEntryTest {
    @Test
    fun typedTextToPaths() {
        assertEquals("/home/u/Pictures", PathEntry.resolve("~/Pictures", "/srv", "/home/u"))
        assertEquals("/home/u", PathEntry.resolve(" ~ ", "/srv", "/home/u"))
        assertEquals("/srv/media/x", PathEntry.resolve("media/x", "/srv", "/home/u"))
        assertEquals("/srv", PathEntry.resolve("/srv/media/..", "/", "/home/u"))
        assertEquals("/srv/media/", PathEntry.resolve("/srv//media/", "/", "/home/u"))
        assertEquals("/", PathEntry.resolve("/", "/srv", "/home/u"))
    }

    @Test
    fun foldersCompletingTheTypedName() {
        assertEquals("/home/u" to "Pi", PathEntry.split("/home/u/Pi"))
        assertEquals("/home/u" to "", PathEntry.split("/home/u/"))
        assertEquals("/" to "ho", PathEntry.split("/ho"))
        val names = listOf("pics", "Pictures", "Pi2", "Pi10", ".private", "Music")
        assertEquals(listOf("/m/Pi2", "/m/Pi10", "/m/Pictures", "/m/pics"), PathEntry.suggestions("/m", "Pi", names))
        assertEquals(listOf("/m/.private"), PathEntry.suggestions("/m", ".p", names))
        assertEquals(listOf("/Music"), PathEntry.suggestions("/", "Mu", names))
        assertEquals(5, PathEntry.suggestions("/m", "", names).size)
    }
}
