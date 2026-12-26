package com.mediaviewer.data

import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOps
import kotlinx.coroutines.runBlocking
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
}
