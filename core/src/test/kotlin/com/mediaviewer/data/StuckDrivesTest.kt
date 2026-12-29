package com.mediaviewer.data

import com.mediaviewer.data.fs.Volumes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StuckDrivesTest {
    @After
    fun reset() {
        Volumes.roots = emptyList()
    }

    @Test
    fun `a path belongs to the longest volume root it is under, else to its usual mount folder`() {
        Volumes.roots = listOf("/storage/emulated/0", "/storage/1234-ABCD", "/media/u/usb")
        assertEquals("/storage/1234-ABCD", Volumes.driveOf("/storage/1234-ABCD/DCIM/a.jpg"))
        assertEquals("/media/u/usb", Volumes.driveOf("/media/u/usb"))
        assertEquals("/media/u/usb2", Volumes.driveOf("/media/u/usb2/a.jpg"))
        assertEquals("/run/media/u/usb3", Volumes.driveOf("/run/media/u/usb3/DCIM/a.jpg"))
        assertEquals("/home/u", Volumes.driveOf("/home/u/Pictures/a.jpg"))
        assertEquals("mtp://dev", Volumes.driveOf("mtp://dev/storage/a.jpg"))
        Volumes.roots = emptyList()
        assertEquals("/storage/emulated/0", Volumes.driveOf("/storage/emulated/0/x/a.jpg"))
        assertEquals("/storage/1234-ABCD", Volumes.driveOf("/storage/1234-ABCD/DCIM/a.jpg"))
    }

    @Test
    fun `a drive with two stuck calls fails fast until one of them ends`() {
        Volumes.roots = listOf("/media/u/dead")
        val one = Job()
        val two = Job()
        StuckDrives.timedOut("/media/u/dead/a.jpg", one)
        assertFalse(StuckDrives.isStuck("/media/u/dead/b.jpg"))
        StuckDrives.timedOut("/media/u/dead/c.jpg", two)
        assertTrue(StuckDrives.isStuck("/media/u/dead/b.jpg"))
        assertFalse(StuckDrives.isStuck("/media/u/other/b.jpg"))
        one.complete()
        assertFalse(StuckDrives.isStuck("/media/u/dead/b.jpg"))
        two.complete()
    }

    @Test
    fun `a call that ended before it was counted doesn't count`() {
        Volumes.roots = listOf("/media/u/ok")
        val done = CompletableDeferred(Unit)
        repeat(3) { StuckDrives.timedOut("/media/u/ok/a.jpg", done) }
        assertFalse(StuckDrives.isStuck("/media/u/ok/a.jpg"))
    }
}
