package com.mediaviewer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopAppsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(name: String, exec: String, mime: String, extra: String = "") =
        "[Desktop Entry]\nType=Application\nName=$name\nName[de]=Anders\nExec=$exec\nMimeType=$mime\n$extra\n[Desktop Action new]\nName=New window\nExec=other\n"

    @Test
    fun execQuotingAndFieldCodes() {
        assertEquals(listOf("app", "--title", "two words", "a\"b\$c"), DesktopApps.splitExec("app  --title \"two words\" \"a\\\"b\\\$c\""))
        val app = DesktopApp("x.desktop", "Viewer", "sh -c \"echo %%\" --file=%f %U %i", emptyList())
        assertEquals(listOf("sh", "-c", "echo %", "--file=/tmp/a b.txt", "file:///tmp/a%20b.txt"), DesktopApps.command(app, "/tmp/a b.txt"))
    }

    /** Several files (todo §14.9): one command when the app takes a list, else one per file (Desktop Entry specification). */
    @Test
    fun severalFilesGoToOneApp() {
        val list = DesktopApp("l.desktop", "Gallery", "gallery %F", emptyList())
        assertEquals(listOf(listOf("gallery", "/a.png", "/b.png")), DesktopApps.commands(list, listOf("/a.png", "/b.png")))
        val uris = DesktopApp("u.desktop", "Player", "player %U", emptyList())
        assertEquals(listOf(listOf("player", "file:///a.mp4", "file:///b.mp4")), DesktopApps.commands(uris, listOf("/a.mp4", "/b.mp4")))
        val one = DesktopApp("o.desktop", "Editor", "editor %f", emptyList())
        assertEquals(listOf(listOf("editor", "/a.txt"), listOf("editor", "/b.txt")), DesktopApps.commands(one, listOf("/a.txt", "/b.txt")))
    }

    @Test
    fun entriesOpenWithCannotOffer() {
        assertEquals("Viewer", DesktopApps.parseEntry("v.desktop", entry("Viewer", "viewer %f", "image/png;"))?.name)
        assertNull(DesktopApps.parseEntry("t.desktop", entry("Vim", "vim %F", "text/plain;", "Terminal=true")))
        assertNull(DesktopApps.parseEntry("h.desktop", entry("Gone", "gone %f", "text/plain;", "Hidden=true")))
        assertNull(DesktopApps.parseEntry("n.desktop", entry("Clock", "clock", "")))
        assertNull(DesktopApps.parseEntry("e.desktop", entry("Missing", "missing %f", "", "TryExec=/nonexistent/missing")))
    }

    @Test
    fun defaultFirstRemovedLeftOutTextGetsPlainTextApps() {
        val user = File(tmp.root, "user").apply { mkdirs() }
        val system = File(tmp.root, "system").apply { mkdirs() }
        File(system, "editor.desktop").writeText(entry("Editor", "editor %F", "text/plain;"))
        File(system, "ide.desktop").writeText(entry("IDE", "ide %f", "text/x-python;"))
        File(system, "viewer.desktop").writeText(entry("Viewer", "viewer %u", "image/png;"))
        File(system, "kde").mkdirs()
        File(system, "kde/okular.desktop").writeText(entry("Okular", "okular %U", "application/pdf;"))
        // The user's copy of an ID hides the system's.
        File(user, "viewer.desktop").writeText(entry("My viewer", "myviewer %f", "image/png;text/x-python;"))
        val apps = DesktopApps.installed(listOf(user, system))
        assertEquals(setOf("viewer.desktop", "editor.desktop", "ide.desktop", "kde-okular.desktop"), apps.keys)
        assertEquals("My viewer", apps.getValue("viewer.desktop").name)

        val assoc = DesktopApps.merge(
            DesktopApps.parseMimeApps("[Default Applications]\ntext/x-python=editor.desktop;\n[Removed Associations]\ntext/x-python=viewer.desktop\n"),
            DesktopApps.parseMimeApps("[Default Applications]\ntext/x-python=ide.desktop\n[Added Associations]\ntext/x-python=kde-okular.desktop;\n"),
        )
        assertEquals(
            listOf("editor.desktop", "ide.desktop", "kde-okular.desktop"),
            DesktopApps.choose("text/x-python", apps, assoc).map { it.id },
        )
    }
}
