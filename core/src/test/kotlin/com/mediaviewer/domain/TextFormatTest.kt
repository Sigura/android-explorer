package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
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

    @Test fun folderStatus() {
        val dir = FileEntry("/d/Trips", "Trips", MediaType.FOLDER, 4096, 0)
        val a = FileEntry("/d/a.jpg", "a.jpg", MediaType.IMAGE, 3 * 1024 * 1024, 0)
        val b = FileEntry("/d/b.jpg", "b.jpg", MediaType.IMAGE, 1024 * 1024, 0)
        assertEquals("1 folder, 2 files (4.0 MB)", TextFormat.folderStatus(listOf(dir, a, b), emptySet(), 3))
        assertEquals("2 of 3 selected: 1 folder, 1 file (1.0 MB)", TextFormat.folderStatus(listOf(dir, a, b), setOf(dir.path, b.path), 3))
        assertEquals("1 file (3.0 MB), 1 of 3 shown", TextFormat.folderStatus(listOf(a), emptySet(), 3))
        assertEquals("Nothing here", TextFormat.folderStatus(emptyList(), emptySet(), 0))
    }
}
