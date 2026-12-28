package com.mediaviewer.data

import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class FileOpsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `a finished copy is under its name, with no part file left`() = runBlocking {
        val dir = tmp.newFolder()
        val target = java.io.File(dir, "a.bin")
        FileOps.copyStream(ByteArray(3_000_000) { it.toByte() }.inputStream(), target)
        assertEquals(3_000_000L, target.length())
        assertEquals(listOf("a.bin"), dir.list()!!.toList())
    }

    @Test
    fun `a copy that fails partway leaves nothing under the name or as a part file, and none while it runs`() = runBlocking {
        val dir = tmp.newFolder()
        val target = java.io.File(dir, "a.bin")
        var seenMidway = true
        // Gives 1 MB, then fails, as a read from an unplugged card would. An app killed at that point
        // must not leave a file under the final name.
        val failing = object : InputStream() {
            var left = 1 shl 20
            override fun read(): Int = throw IOException("gone")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0) {
                    seenMidway = target.exists()
                    throw IOException("gone")
                }
                val n = minOf(len, left)
                left -= n
                return n
            }
        }
        try {
            FileOps.copyStream(failing, target)
        } catch (e: IOException) {
        }
        assertFalse(seenMidway)
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun `a name near the length limit still copies`() = runBlocking {
        val dir = tmp.newFolder()
        val target = java.io.File(dir, "n".repeat(251) + ".txt")
        FileOps.copyStream("text".byteInputStream(), target)
        assertEquals("text", target.readText())
        assertEquals(listOf(target.name), dir.list()!!.toList())
    }

    @Test
    fun `copies and moves report what changed, for the media index`() = runBlocking {
        val changed = ArrayList<String>()
        FileChanges.listener = { changed.addAll(it) }
        try {
            val from = tmp.newFolder("from")
            val to = tmp.newFolder("to")
            val a = java.io.File(from, "a.jpg").apply { writeText("a") }
            val b = java.io.File(from, "b.jpg").apply { writeText("b") }
            FileOps.transfer(listOf(a.path), to.path, move = false, onProgress = { _, _, _ -> })
            assertEquals(listOf(java.io.File(to, "a.jpg").path), changed)
            changed.clear()
            FileOps.transfer(listOf(b.path), to.path, move = true, onProgress = { _, _, _ -> })
            assertEquals(listOf(b.path, java.io.File(to, "b.jpg").path), changed)
        } finally {
            FileChanges.listener = {}
        }
    }

    @Test
    fun `a paused copy holds between chunks, counts its bytes and goes on when continued`() = runBlocking {
        val src = tmp.newFolder("src")
        java.io.File(src, "big.bin").writeBytes(ByteArray(5_000_000) { it.toByte() })
        val dest = tmp.newFolder("dest")
        var now = 0L
        FileOperations.clock = { now }
        val ops = FileOperations
        val op = ops.start(FileOperations.Kind.COPY, "Copying 1 item to dest", count = 1, bytesTotal = 5_000_000L) {}
        try {
            ops.pause(op.id)
            val job = launch(Dispatchers.IO + FileOperations.Context(op)) { FileOps.transfer(listOf(java.io.File(src, "big.bin").path), dest.path, move = false, { _, _, _ -> }) }
            Thread.sleep(300)
            // Held at the first pause point, before a byte is written.
            assertEquals(0L, ops.ops.value.single { it.id == op.id }.bytesDone)
            assertTrue(job.isActive)
            now = 2_000
            ops.resume(op.id)
            job.join()
            val done = ops.ops.value.single { it.id == op.id }
            assertEquals(5_000_000L, done.bytesDone)
            assertEquals(1f, done.fraction)
            assertEquals(5_000_000L, java.io.File(dest, "big.bin").length())
            // Paused time doesn't count: none of the 2 s passed while running.
            assertEquals(0L, done.activeMs)
        } finally {
            op.finish()
            ops.clock = { System.nanoTime() / 1_000_000 }
        }
    }

    @Test
    fun `time left and speed follow the running time`() {
        val ops = FileOperations
        val op = FileOperations.Op(1, FileOperations.Kind.COPY, "x", count = 10, index = 2, bytesDone = 40_000_000, bytesTotal = 100_000_000, activeMs = 20_000)
        assertEquals(0.4f, op.fraction)
        assertEquals(2_000_000L, op.speed)
        assertEquals(30_000L, op.leftMs)
        // Files count when the bytes aren't known.
        assertEquals(0.2f, op.copy(bytesTotal = null).fraction)
    }

    @Test
    fun `a move by rename moves the bar by its bytes, and speeds are measured once per percent`() = runBlocking {
        val src = tmp.newFolder("msrc")
        java.io.File(src, "Album").mkdir()
        java.io.File(src, "Album/a.bin").writeBytes(ByteArray(1000))
        java.io.File(src, "b.bin").writeBytes(ByteArray(3000))
        val dest = tmp.newFolder("mdest")
        val op = FileOperations.start(FileOperations.Kind.MOVE, "Moving 2 items to mdest", count = 2, bytesTotal = 4000L) {}
        try {
            withContext(FileOperations.Context(op)) {
                FileOps.transfer(listOf(java.io.File(src, "Album").path, java.io.File(src, "b.bin").path), dest.path, move = true, { _, _, _ -> })
            }
            assertEquals(4000L, FileOperations.ops.value.single { it.id == op.id }.bytesDone)
        } finally {
            op.finish()
        }

        var now = 0L
        FileOperations.clock = { now }
        val copy = FileOperations.start(FileOperations.Kind.COPY, "Copying", count = 1, bytesTotal = 1000L) {}
        try {
            // 0.5 s at 100 B/s, then 0.5 s at 300 B/s, then a short burst within the same window.
            now = 500; copy.addBytes(50)
            now = 1000; copy.addBytes(150)
            now = 1200; copy.addBytes(10)
            val o = FileOperations.ops.value.single { it.id == copy.id }
            assertEquals(listOf(FileOperations.Sample(0.05f, 100), FileOperations.Sample(0.2f, 300)), o.samples)
            assertEquals(300L, o.speed)
            // The bytes left at the current speed: 790 B at 300 B/s.
            assertEquals(2633L, o.leftMs)
        } finally {
            copy.finish()
            FileOperations.clock = { System.nanoTime() / 1_000_000 }
        }
    }
}
