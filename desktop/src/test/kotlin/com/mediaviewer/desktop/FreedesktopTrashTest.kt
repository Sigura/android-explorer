package com.mediaviewer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Path
import java.time.LocalDateTime

class FreedesktopTrashTest {
    @get:Rule val tmp = TemporaryFolder()

    private val time = LocalDateTime.of(2026, 12, 27, 18, 5, 9, 500)

    /** Two "drives": home/ and usb/ under the temporary folder. */
    private fun trash(): FreedesktopTrash {
        val home = File(tmp.root, "home").apply { mkdirs() }
        val usb = File(tmp.root, "usb").apply { mkdirs() }
        return FreedesktopTrash(File(home, ".local/share"), uid = "1000", topOf = { p ->
            if (p.startsWith(usb.toPath())) usb.toPath() else home.toPath()
        }, now = { time }, drives = { listOf(usb.path) })
    }

    @Test
    fun placeListsBothDrivesAndRestoresOrDeletes() {
        val t = trash()
        val photo = File(tmp.root, "home/Pictures/\u043a\u043e\u0442 \ud83d\udc08.jpg").apply { parentFile.mkdirs(); writeText("xy") }
        val clip = File(tmp.root, "usb/Clips/a.mp4").apply { parentFile.mkdirs(); writeText("x") }
        t.moveToTrash(photo.path)!!
        t.moveToTrash(clip.path)!!
        photo.parentFile.deleteRecursively()

        val items = t.list().sortedBy { it.name }
        assertEquals(listOf("a.mp4", photo.name), items.map { it.name })
        assertEquals(listOf(clip.path, photo.path), items.map { it.original })
        assertEquals(2L, items[1].size)
        assertTrue(items.all { it.deletedAt > 0 })

        // The folder it came from is gone: restoring makes it again.
        assertEquals(null, t.restore(items[1]))
        assertEquals("xy", photo.readText())
        clip.writeText("new")
        assertTrue(t.restore(items[0])!!.contains("already has"))
        assertTrue(t.delete(items[0]))
        assertTrue(t.list().isEmpty())
        assertEquals("new", clip.readText())
    }

    @Test
    fun homeFilesGoToTheHomeTrashWithInfoAndComeBackOnUndo() {
        val t = trash()
        val f = File(tmp.root, "home/Pictures/a b%.jpg").apply { parentFile.mkdirs(); writeText("x") }
        File(tmp.root, "home/Pictures/other").apply { mkdirs() }
        val ticket = t.moveToTrash(f.path)!!
        val trashDir = File(tmp.root, "home/.local/share/Trash")
        assertEquals(File(trashDir, "files/a b%.jpg").path, ticket.trashed)
        assertFalse(f.exists())
        assertEquals(
            "[Trash Info]\nPath=${FreedesktopTrash.encode(f.path)}\nDeletionDate=2026-12-27T18:05:09\n",
            File(trashDir, "info/a b%.jpg.trashinfo").readText(),
        )
        assertTrue(FreedesktopTrash.encode(f.path).endsWith("/Pictures/a%20b%25.jpg"))

        // The same name again gets a number before the extension.
        f.writeText("y")
        assertEquals(File(trashDir, "files/a b%.1.jpg").path, t.moveToTrash(f.path)!!.trashed)
        f.delete()

        assertTrue(t.restore(ticket))
        assertEquals("x", f.readText())
        assertFalse(File(trashDir, "info/a b%.jpg.trashinfo").exists())
        // Purge keeps what is in the trash.
        t.purge(ticket)
        assertTrue(File(trashDir, "files/a b%.1.jpg").exists())
    }

    @Test
    fun otherDrivesUseTheirOwnTrashWithRelativePaths() {
        val t = trash()
        val f = File(tmp.root, "usb/DCIM/clip.mp4").apply { parentFile.mkdirs(); writeText("v") }
        val ticket = t.moveToTrash(f.path)!!
        assertEquals(File(tmp.root, "usb/.Trash-1000/files/clip.mp4").path, ticket.trashed)
        assertTrue(File(tmp.root, "usb/.Trash-1000/info/clip.mp4.trashinfo").readText().contains("\nPath=DCIM/clip.mp4\n"))
    }

    @Test
    fun mountPointOfATemporaryFolder() {
        val p: Path = tmp.root.toPath()
        assertTrue(p.startsWith(FreedesktopTrash.mountPointOf(p)))
    }
}
