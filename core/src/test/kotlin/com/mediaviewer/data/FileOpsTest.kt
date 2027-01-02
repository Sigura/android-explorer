package com.mediaviewer.data

import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.Heat
import com.mediaviewer.data.fs.Throttle
import com.mediaviewer.data.fs.Volumes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption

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

    private fun link(at: java.io.File, to: java.io.File) = Files.createSymbolicLink(at.toPath(), to.toPath())

    private fun gone(f: java.io.File) = !Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    @Test
    fun `a copy into its own folder does nothing and makes no numbered copy`() = runBlocking {
        val dir = tmp.newFolder("here")
        val src = File(dir, "a.txt").apply { writeText("x") }
        val r = FileOps.transfer(listOf(src.path), dir.path, move = false, { _, _, _ -> })
        assertEquals(emptyList<Pair<String, String>>(), r.failed)
        assertEquals(listOf("a.txt"), dir.list()!!.sorted())
    }

    @Test
    fun `a moved link to a folder never merges what it leads to, and a link back to the source is left alone`() = runBlocking {
        val real = tmp.newFolder("real").apply { File(this, "keep.txt").writeText("k") }
        val from = tmp.newFolder("links")
        val link = File(from, "A")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val to = tmp.newFolder("dest")
        File(to, "A").mkdirs()
        val r = FileOps.transfer(listOf(link.path), to.path, move = true, { _, _, _ -> })
        assertEquals(listOf(link.path to "a folder of that name is in the way"), r.failed)
        assertEquals(listOf("keep.txt"), real.list()!!.toList())
        assertTrue(Files.isSymbolicLink(link.toPath()))

        val back = tmp.newFolder("back")
        Files.createSymbolicLink(File(back, "real").toPath(), real.toPath())
        val r2 = FileOps.transfer(listOf(real.path), back.path, move = true, { _, _, _ -> })
        assertEquals(emptyList<Pair<String, String>>(), r2.failed)
        assertEquals("k", File(real, "keep.txt").readText())
    }

    @Test
    fun `a folder copied or moved onto one of its name merges into it, and its files replace theirs`() = runBlocking {
        for (move in listOf(false, true)) {
            val from = tmp.newFolder("from-$move")
            File(from, "A").mkdirs()
            File(from, "A/x.txt").writeText("new")
            File(from, "A/z.txt").writeText("z")
            val to = tmp.newFolder("to-$move")
            File(to, "A").mkdirs()
            File(to, "A/x.txt").writeText("old")
            File(to, "A/y.txt").writeText("y")
            val r = FileOps.transfer(listOf(File(from, "A").path), to.path, move = move, { _, _, _ -> })
            assertEquals(1, r.done)
            assertEquals(listOf("x.txt", "y.txt", "z.txt"), File(to, "A").list()!!.sorted())
            assertEquals("new", File(to, "A/x.txt").readText())
            assertEquals(move, !File(from, "A").exists())
        }
    }

    @Test
    fun `a deleted folder takes its links with it, and what they point to stays`() {
        val outside = tmp.newFolder("outside").apply { java.io.File(this, "keep.txt").writeText("k") }
        val outsideFile = tmp.newFile("outside.txt").apply { writeText("f") }
        val victim = tmp.newFolder("victim")
        java.io.File(victim, "sub").mkdir()
        java.io.File(victim, "sub/a.txt").writeText("a")
        link(java.io.File(victim, "to-folder"), outside)
        link(java.io.File(victim, "sub/to-file"), outsideFile)
        link(java.io.File(victim, "dangling"), java.io.File(tmp.root, "missing"))
        link(java.io.File(victim, "sub/loop"), victim)
        assertTrue(FileOps.deleteTree(victim))
        assertTrue(gone(victim))
        assertEquals("k", java.io.File(outside, "keep.txt").readText())
        assertEquals("f", outsideFile.readText())
    }

    @Test
    fun `a link given itself is removed, its folder stays whole`() {
        val outside = tmp.newFolder("outside").apply { java.io.File(this, "keep.txt").writeText("k") }
        val l = java.io.File(tmp.root, "l")
        link(l, outside)
        assertTrue(FileOps.deleteTree(l))
        assertTrue(gone(l))
        assertEquals("k", java.io.File(outside, "keep.txt").readText())
        val dangling = java.io.File(tmp.root, "d")
        link(dangling, java.io.File(tmp.root, "missing"))
        assertTrue(FileOps.deleteTree(dangling))
        assertTrue(gone(dangling))
        assertTrue(FileOps.deleteTree(java.io.File(tmp.root, "never-there")))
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

    @Test
    fun `a second operation to the same drive waits as queued, one to another drive goes on`() = runBlocking {
        val first = FileOperations.start(FileOperations.Kind.COPY, "Copying to a", count = 1) {}
        val second = FileOperations.start(FileOperations.Kind.COPY, "Copying to a again", count = 1) {}
        val other = FileOperations.start(FileOperations.Kind.COPY, "Copying to b", count = 1) {}
        val release = CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun queued(op: FileOperations.Handle) = FileOperations.ops.value.single { it.id == op.id }.queued
        Volumes.roots = listOf("/media/u/a", "/media/u/b")
        try {
            val a = launch(Dispatchers.IO) { first.onDrive("/media/u/a/x") { order += "first"; release.await() } }
            while (order.isEmpty()) delay(5)
            val b = launch(Dispatchers.IO) { second.onDrive("/media/u/a/y") { order += "second" } }
            withTimeout(5000) { other.onDrive("/media/u/b/x") { order += "other" } }
            while (!queued(second)) delay(5)
            assertEquals(listOf("first", "other"), order.toList())
            release.complete(Unit)
            withTimeout(5000) { a.join(); b.join() }
            assertEquals(listOf("first", "other", "second"), order.toList())
            assertFalse(queued(second))
        } finally {
            listOf(first, second, other).forEach { it.finish() }
            Volumes.roots = emptyList()
        }
    }

    @Test
    fun `a paused operation lets the next one on its drive go on, and waits for it when continued`() = runBlocking {
        val paused = FileOperations.start(FileOperations.Kind.COPY, "Copying, paused", count = 1) {}
        val next = FileOperations.start(FileOperations.Kind.COPY, "Copying next", count = 1) {}
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val goOn = CompletableDeferred<Unit>()
        try {
            val a = launch(Dispatchers.IO) {
                paused.onDrive("/media/u/c/x") {
                    FileOperations.pause(paused.id)
                    paused.awaitRunning()
                    order += "paused"
                }
            }
            while (FileOperations.ops.value.none { it.id == paused.id && it.state == FileOperations.State.PAUSED }) delay(5)
            val b = launch(Dispatchers.IO) { next.onDrive("/media/u/c/y") { order += "next"; goOn.await() } }
            while (order.isEmpty()) delay(5)
            FileOperations.resume(paused.id)
            delay(100)
            assertEquals(listOf("next"), order.toList())
            goOn.complete(Unit)
            withTimeout(5000) { a.join(); b.join() }
            assertEquals(listOf("next", "paused"), order.toList())
        } finally {
            paused.finish()
            next.finish()
        }
    }

    @Test
    fun `a copy to a hot drive keeps to its cap`() = runBlocking {
        val op = FileOperations.start(FileOperations.Kind.COPY, "Copying to a hot drive", count = 1) {}
        val mb = 1L shl 20
        FileOperations.throttle(op.id, Throttle(Heat("sda", 58f, warn = 55f, limit = 60f, cool = 50f), cap = 4 * mb, normal = 100 * mb))
        val target = java.io.File(tmp.newFolder(), "hot.bin")
        try {
            val start = System.nanoTime()
            withContext(Dispatchers.IO + FileOperations.Context(op)) { FileOps.copyStream(ByteArray(6 shl 20).inputStream(), target) }
            val ms = (System.nanoTime() - start) / 1_000_000
            // 6 MB at 4 MB a second, the first second's worth not saved up beforehand.
            assertTrue("took $ms ms", ms in 1400..3000)
            assertEquals(6L shl 20, target.length())
        } finally {
            op.finish()
        }
    }
}
