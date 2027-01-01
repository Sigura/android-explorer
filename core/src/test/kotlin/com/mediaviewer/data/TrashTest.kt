package com.mediaviewer.data

import com.mediaviewer.data.fs.Trash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrashTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `a deleted file leaves the folder at once and comes back on Undo`() {
        val app = tmp.newFolder()
        val dir = tmp.newFolder()
        val f = File(dir, "a.jpg").apply { writeText("x") }
        val bin = Trash(app)
        val t = bin.moveToTrash(f.path)!!
        assertFalse(f.exists())
        assertTrue(bin.restore(t))
        assertEquals("x", f.readText())
        assertEquals(listOf("a.jpg"), dir.list()!!.toList())
    }

    @Test
    fun `files still waiting for their Undo go for good when the app closes, with the hidden folder`() {
        val app = tmp.newFolder()
        val dir = tmp.newFolder()
        val a = File(dir, "a.jpg").apply { writeText("x") }
        val b = File(dir, "b").apply { mkdir(); File(this, "c.txt").writeText("y") }
        val bin = Trash(app)
        bin.moveToTrash(a.path)!!
        bin.moveToTrash(b.path)!!
        bin.purgePending()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a purged folder takes its links with it, not what they point to`() {
        val app = tmp.newFolder()
        val dir = tmp.newFolder()
        val outside = tmp.newFolder("outside").apply { File(this, "keep.txt").writeText("k") }
        val victim = File(dir, "victim").apply { mkdir() }
        java.nio.file.Files.createSymbolicLink(File(victim, "link").toPath(), outside.toPath())
        val bin = Trash(app)
        bin.moveToTrash(victim.path)!!
        bin.purgePending()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertEquals("k", File(outside, "keep.txt").readText())
    }

    @Test
    fun `a file left by a killed app goes on the next start`() {
        val app = tmp.newFolder()
        val dir = tmp.newFolder()
        val a = File(dir, "a.jpg").apply { writeText("x") }
        Trash(app).moveToTrash(a.path)!!
        Trash(app)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }
}
