package com.mediaviewer.data.thumbs

import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class HeavyWorkTest {
    private val mb = 1024L * 1024L

    @Test
    fun onAndOffIgnoreTheSpeed() {
        for (h in Heavy.entries) {
            assertTrue(HeavyWork.allows(h, HeavyMode.ON, speed = 1.0, size = 500 * mb))
            assertFalse(HeavyWork.allows(h, HeavyMode.OFF, speed = 100_000.0, size = 1))
        }
    }

    @Test
    fun autoBeforeAnythingWasReadAllowsAll() {
        for (h in Heavy.entries) assertTrue(HeavyWork.allows(h, HeavyMode.AUTO, speed = null, size = 500 * mb))
    }

    @Test
    fun autoOnARemoteSourceNotYetMeasuredAllowsOnlySmallPreviews() {
        for (h in Heavy.entries) assertFalse(HeavyWork.allows(h, HeavyMode.AUTO, speed = null, size = 500 * mb, remote = true))
        assertTrue(HeavyWork.allows(Heavy.BIG_PREVIEWS, HeavyMode.AUTO, speed = null, size = mb, remote = true))
        assertTrue(HeavyWork.allows(Heavy.VIDEO_THUMBS, HeavyMode.AUTO, speed = 2_000.0, remote = true))
        assertTrue(HeavyWork.allows(Heavy.COLLAGES, HeavyMode.ON, speed = null, remote = true))
    }

    @Test
    fun autoFollowsTheSpeed() {
        // 2 MB/s ≈ 2 000 bytes per ms.
        assertTrue(HeavyWork.allows(Heavy.VIDEO_THUMBS, HeavyMode.AUTO, speed = 2_000.0))
        assertFalse(HeavyWork.allows(Heavy.VIDEO_THUMBS, HeavyMode.AUTO, speed = 1_999.0))
        assertFalse(HeavyWork.allows(Heavy.COLLAGES, HeavyMode.AUTO, speed = 500.0))
        assertFalse(HeavyWork.allows(Heavy.DISK_USAGE, HeavyMode.AUTO, speed = 500.0))
        assertTrue(HeavyWork.allows(Heavy.LIVE_VIDEO, HeavyMode.AUTO, speed = 50_000.0))
    }

    @Test
    fun bigPreviewsFitTheTimeBudget() {
        // 500 kB/s: 1 MB always, 1 MB (2 s) fits, 2 MB (4 s) doesn't.
        assertTrue(HeavyWork.allows(Heavy.BIG_PREVIEWS, HeavyMode.AUTO, speed = 500.0, size = mb))
        assertTrue(HeavyWork.allows(Heavy.BIG_PREVIEWS, HeavyMode.AUTO, speed = 600.0, size = 1_200_000))
        assertFalse(HeavyWork.allows(Heavy.BIG_PREVIEWS, HeavyMode.AUTO, speed = 500.0, size = 2 * mb))
        // A local SSD: 500 MB/s takes a 50 MB RAW file in 0.1 s.
        assertTrue(HeavyWork.allows(Heavy.BIG_PREVIEWS, HeavyMode.AUTO, speed = 500_000.0, size = 50 * mb))
    }

    @Test
    fun speedsAreAMovingAveragePerSource() {
        val s = ReadSpeeds()
        assertNull(s.of("/media/u/usb"))
        s.add("/media/u/usb", 100_000, 1) // too small to count
        assertNull(s.of("/media/u/usb"))
        s.add("/media/u/usb", 4 * mb, 1_000)
        assertEquals(4 * mb / 1000.0, s.of("/media/u/usb")!!, 0.01)
        s.add("/media/u/usb", 4 * mb, 4_000)
        // 0.7 × 4 194 + 0.3 × 1 049
        assertEquals(0.7 * 4 * mb / 1000.0 + 0.3 * 4 * mb / 4000.0, s.of("/media/u/usb")!!, 0.01)
        assertNull(s.of("/home/u"))
        // A read timed at 0 ms counts as 1 ms.
        s.add("/home/u", mb, 0)
        assertEquals(mb.toDouble(), s.of("/home/u")!!, 0.01)
    }

    @Test
    fun sampleIsAPlainReadOfBigFilesOnly() {
        val dir = java.nio.file.Files.createTempDirectory("speeds").toFile()
        try {
            val s = ReadSpeeds()
            s.sample("small", java.io.File(dir, "small.jpg").apply { writeBytes(ByteArray(100_000)) })
            assertNull(s.of("small"))
            s.sample("big", java.io.File(dir, "big.jpg").apply { writeBytes(ByteArray(3 * mb.toInt())) })
            assertTrue(s.of("big")!! > 0)
            // A file that can't be read counts nothing.
            s.sample("gone", java.io.File(dir, "gone.jpg"))
            assertNull(s.of("gone"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun priorityPicturesFirstThenSmallerFiles() {
        val order = listOf(
            "video 1 MB" to HeavyWork.priority(MediaType.VIDEO, mb),
            "photo 8 MB" to HeavyWork.priority(MediaType.IMAGE, 8 * mb),
            "pdf 10 kB" to HeavyWork.priority(MediaType.OTHER, 10_000),
            "gif 200 kB" to HeavyWork.priority(MediaType.ANIMATED, 200_000),
            "folder" to HeavyWork.priority(MediaType.FOLDER, 4096),
            "photo 2 MB" to HeavyWork.priority(MediaType.IMAGE, 2 * mb),
        ).sortedBy { it.second }.map { it.first }
        assertEquals(listOf("gif 200 kB", "photo 2 MB", "photo 8 MB", "folder", "video 1 MB", "pdf 10 kB"), order)
        // A huge file stays within its group.
        assertTrue(HeavyWork.priority(MediaType.IMAGE, Long.MAX_VALUE) < HeavyWork.priority(MediaType.FOLDER, 0))
    }

    @Test
    fun savedModes() {
        val modes = mapOf(Heavy.VIDEO_THUMBS to HeavyMode.OFF, Heavy.DISK_USAGE to HeavyMode.ON, Heavy.COLLAGES to HeavyMode.AUTO)
        val saved = HeavyWork.save(modes)
        assertEquals(setOf("video_thumbs=OFF", "disk_usage=ON"), saved)
        assertEquals(modes - Heavy.COLLAGES, HeavyWork.parse(saved + "unknown=ON" + "collages=MAYBE"))
    }

    @Test
    fun gateLetsWaitersInByPriority() = runBlocking {
        val gate = PriorityGate(1)
        gate.acquire(0)
        val order = Collections.synchronizedList(ArrayList<Long>())
        val waiters = listOf(30L, 10L, 20L, 10L).map { p -> async { gate.acquire(p); order.add(p); gate.release() } }
        repeat(5) { yield() }
        assertEquals(emptyList<Long>(), order)
        gate.release()
        waiters.forEach { it.await() }
        assertEquals(listOf(10L, 10L, 20L, 30L), order)
    }

    @Test
    fun cancelledWaiterGivesWayAndPermitsAreKept() = runBlocking {
        val gate = PriorityGate(1)
        gate.acquire(0)
        val gone = async { gate.acquire(1) }
        val next = async { gate.acquire(2); true }
        repeat(5) { yield() }
        gone.cancel()
        gate.release()
        assertTrue(next.await())
        gate.release()
        // The single permit is back: one acquire goes through at once.
        gate.acquire(5)
        gate.release()
    }
}
