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

    /** The disk usage view: folders' counted bytes go into the size, with "counting…" until they are done. */
    @Test fun folderStatusWithCountedFolders() {
        val dir = FileEntry("/d/Trips", "Trips", MediaType.FOLDER, 4096, 0)
        val a = FileEntry("/d/a.jpg", "a.jpg", MediaType.IMAGE, 3 * 1024 * 1024, 0)
        val bytes = { e: FileEntry -> if (e.isFolder) 7L * 1024 * 1024 else e.size }
        assertEquals("1 folder, 1 file: 10.0 MB", TextFormat.folderStatus(listOf(dir, a), emptySet(), 2, bytes))
        assertEquals("1 folder, 1 file: 10.0 MB, counting…", TextFormat.folderStatus(listOf(dir, a), emptySet(), 2, bytes) { it.isFolder })
        assertEquals("1 of 2 selected: 1 folder: 7.0 MB", TextFormat.folderStatus(listOf(dir, a), setOf(dir.path), 2, bytes))
        assertEquals("Nothing here", TextFormat.folderStatus(emptyList(), emptySet(), 0, bytes))
    }

    @Test fun agoInWords() {
        val now = 1_000_000_000_000L
        assertEquals("0 s ago", TextFormat.ago(now - 400, now))
        assertEquals("59 s ago", TextFormat.ago(now - 59_999, now))
        assertEquals("1 min ago", TextFormat.ago(now - 60_000, now))
        assertEquals("59 min ago", TextFormat.ago(now - 3_599_999, now))
        assertEquals("3 h ago", TextFormat.ago(now - 3 * 3_600_000L - 5, now))
        assertEquals("1 day ago", TextFormat.ago(now - 30 * 3_600_000L, now))
        assertEquals("6 days ago", TextFormat.ago(now - 6 * 86_400_000L, now))
        assertEquals(null, TextFormat.ago(now - 7 * 86_400_000L, now))
        // A clock a few seconds ahead still reads as now; much further ahead, the date.
        assertEquals("0 s ago", TextFormat.ago(now + 5_000, now))
        assertEquals(null, TextFormat.ago(now + 120_000, now))
    }

    @Test fun theNextChangeIsTheNearestOne() {
        val now = 1_000_000_000_000L
        // 12.3 s old: its label changes in 0.7 s, before the 5 min old one's (in 1 min).
        assertEquals(700L, TextFormat.nextAgoChange(listOf(now - 300_000, now - 12_300), now))
        assertEquals(60_000L, TextFormat.nextAgoChange(listOf(now - 300_000), now))
        // 6 days and 23 h old: the date replaces the words in an hour.
        assertEquals(3_600_000L, TextFormat.nextAgoChange(listOf(now - 7 * 86_400_000L + 3_600_000L), now))
        assertEquals(null, TextFormat.nextAgoChange(listOf(now - 30 * 86_400_000L), now))
        assertEquals(null, TextFormat.nextAgoChange(emptyList(), now))
    }

    @Test fun timeLeft() {
        assertEquals("1 s left", TextFormat.left(1))
        assertEquals("59 s left", TextFormat.left(59_000))
        assertEquals("2 min left", TextFormat.left(61_000))
        // 59:59 rounds up to the hour.
        assertEquals("1 h 0 min left", TextFormat.left(3_599_000))
        assertEquals("1 h 0 min left", TextFormat.left(3_600_000))
        assertEquals("2 h 0 min left", TextFormat.left(7_199_000))
    }
}
