package com.mediaviewer.domain

import com.mediaviewer.domain.RecentSources.Group
import com.mediaviewer.domain.RecentSources.Source
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentSourcesTest {
    private val rules = RecentSources.parse(RecentSources.DEFAULT_TABLE).rules
    private fun of(folder: String, owner: String? = null) = RecentSources.classify(folder, owner, rules)

    @Test fun defaultTableParsesWithoutErrors() {
        val p = RecentSources.parse(RecentSources.DEFAULT_TABLE)
        assertEquals(emptyList<String>(), p.errors)
        assertTrue(p.rules.size > 20)
    }

    @Test fun mineByPath() {
        assertEquals(Source("Camera", Group.MINE), of("DCIM/Camera/", "com.sec.android.app.camera"))
        assertEquals(Source("Camera", Group.MINE), of("dcim/camera/"))
        assertEquals(Source("Screenshots", Group.MINE), of("Pictures/Screenshots/", "com.android.systemui"))
        assertEquals(Source("Screenshots", Group.MINE), of("DCIM/Screenshots/"))
        assertEquals(Source("Recordings", Group.MINE), of("Recordings/Voice Recorder/"))
        assertEquals(Source("Downloads", Group.MINE), of("Download/", "com.android.chrome"))
        assertEquals(Source("Downloads", Group.MINE), of("Download/papers/"))
    }

    @Test fun filesMadeInThisAppAreMine() {
        assertEquals(Source("This app", Group.MINE), of("Pictures/", "com.mediaviewer"))
    }

    @Test fun messengersComeFromApps() {
        assertEquals(Source("Telegram", Group.APPS), of("Telegram/Telegram Images/"))
        assertEquals(Source("Telegram", Group.APPS), of("Download/Telegram/"))
        assertEquals(Source("Telegram", Group.APPS), of("Pictures/Telegram/"))
        assertEquals(Source("Telegram", Group.APPS), of("Android/media/org.telegram.messenger/Telegram/"))
        // The owner package wins over the Download folder.
        assertEquals(Source("Telegram", Group.APPS), of("Download/", "org.telegram.messenger.web"))
        assertEquals(Source("WhatsApp", Group.APPS), of("Android/media/com.whatsapp/WhatsApp/Media/"))
    }

    @Test fun otherAppsByMediaFolderOrPackage() {
        assertEquals(Source("com.example.notes", Group.APPS), of("Android/media/com.example.notes/"))
        assertEquals(Source("com.termux", Group.APPS), of("Documents/out/", "com.termux"))
    }

    @Test fun noRuleMeansUnknownFromApps() {
        assertEquals(RecentSources.UNKNOWN, of("Documents/out/"))
        assertEquals(RecentSources.UNKNOWN, of("", ""))
        assertEquals(Group.APPS, RecentSources.UNKNOWN.group)
    }

    @Test fun userRuleForAnMcpFolder() {
        val own = RecentSources.parse("path | Documents/mcp/ | MCP | apps\n" + RecentSources.DEFAULT_TABLE).rules
        assertEquals(Source("MCP", Group.APPS), RecentSources.classify("Documents/mcp/run 3/", null, own))
        assertEquals(RecentSources.UNKNOWN, RecentSources.classify("Documents/", null, own))
    }

    @Test fun firstMatchWins() {
        val r = RecentSources.parse("path | Download/ | Mine | mine\npath | Download/Telegram/ | Telegram | apps").rules
        assertEquals(Source("Mine", Group.MINE), RecentSources.classify("Download/Telegram/", null, r))
    }

    @Test fun packagePatterns() {
        val r = RecentSources.parse("package | org.app | Exact | apps\npackage | com.a.* | Prefix | mine").rules
        assertEquals("Exact", RecentSources.classify("", "org.app", r).name)
        assertEquals(RecentSources.UNKNOWN, RecentSources.classify("", "org.app.beta", r))
        assertEquals("Prefix", RecentSources.classify("", "com.a.b", r).name)
        assertEquals(RecentSources.UNKNOWN, RecentSources.classify("", null, r))
    }

    @Test fun wrongLinesAreNamed() {
        val p = RecentSources.parse("# comment\n\npath | DCIM/ | Camera | mine\nfolder | x | y | mine\npath | x | y\npath | x | | apps\npath | x | y | others")
        assertEquals(1, p.rules.size)
        assertEquals(
            listOf("line 4: starts with package or path", "line 5: needs 4 parts separated by |", "line 6: no source name", "line 7: ends with mine or apps"),
            p.errors,
        )
    }

    @Test fun emptyTableFallsBackToTheDefault() {
        assertEquals(rules, RecentSources.rulesOf("# nothing\n"))
    }

    @Test fun relativeFolder() {
        val roots = listOf("/storage/emulated/0", "/storage/1234-ABCD/")
        assertEquals("DCIM/Camera/", RecentSources.relativeFolder("/storage/emulated/0/DCIM/Camera/a.jpg", roots))
        assertEquals("Download/", RecentSources.relativeFolder("/storage/1234-ABCD/Download/b.pdf", roots))
        assertEquals("", RecentSources.relativeFolder("/storage/emulated/0/c.txt", roots))
        assertEquals("mnt/x/", RecentSources.relativeFolder("/mnt/x/d.txt", roots))
        // A volume root that is a prefix of another folder name is not its root.
        assertEquals("storage/emulated/01/", RecentSources.relativeFolder("/storage/emulated/01/e.txt", roots))
    }

    @Test fun commonFolder() {
        val roots = listOf("/storage/emulated/0", "/storage/1234-ABCD/")
        val cam = "/storage/emulated/0/DCIM/Camera"
        assertEquals(cam, RecentSources.commonFolder(listOf("$cam/a.jpg", "$cam/b.mp4"), roots))
        val tg = "/storage/emulated/0/Android/media/org.telegram.messenger/Telegram"
        assertEquals(tg, RecentSources.commonFolder(listOf("$tg/Telegram Images/a.jpg", "$tg/Telegram Video/b.mp4"), roots))
        // A folder whose name starts like another is not their common folder.
        assertEquals("/storage/emulated/0/DCIM", RecentSources.commonFolder(listOf("$cam/a.jpg", "${cam}2/b.jpg"), roots))
        assertNull(RecentSources.commonFolder(listOf("/storage/emulated/0/a.jpg", "$cam/b.jpg"), roots))
        assertNull(RecentSources.commonFolder(listOf("$cam/a.jpg", "/storage/1234-ABCD/DCIM/b.jpg"), roots))
        assertNull(RecentSources.commonFolder(listOf("/storage/1234-ABCD/c.jpg"), roots))
        assertNull(RecentSources.commonFolder(emptyList(), roots))
    }

    @Test fun changes() {
        fun e(name: String, mtime: Long = 1) = FileEntry("/s/$name", name, MediaType.IMAGE, 1, mtime)
        val (changed, removed) = RecentSources.changes(listOf(e("a"), e("b"), e("c")), listOf(e("d"), e("a"), e("c", 2)))
        assertEquals(listOf(e("d"), e("c", 2)), changed)
        assertEquals(listOf("/s/b"), removed)
    }

    @Test fun hiddenPaths() {
        assertTrue(RecentSources.isHidden("/storage/emulated/0/.thumbnails/a.jpg"))
        assertTrue(RecentSources.isHidden("/storage/emulated/0/DCIM/.pending-1-a.jpg"))
        assertFalse(RecentSources.isHidden("/storage/emulated/0/DCIM/Camera/a.jpg"))
    }

    @Test fun pickKeepsTheNewestPerGroupAndChecksOnlyWhatFits() {
        data class F(val name: String, val group: Group)
        val items = listOf(F("a", Group.MINE), F("gone", Group.MINE), F("b", Group.APPS), F("c", Group.MINE), F("d", Group.MINE), F("e", Group.APPS))
        val checked = ArrayList<String>()
        val g = RecentSources.pick(items.asSequence(), { it.group }, { checked += it.name; it.name != "gone" }, limit = 2)
        assertEquals(listOf("a", "c"), g.getValue(Group.MINE).map { it.name })
        assertEquals(listOf("b", "e"), g.getValue(Group.APPS).map { it.name })
        // "d" came after Mine was full; the walk ended at "e", when both were.
        assertEquals(listOf("a", "gone", "b", "c", "e"), checked)
        assertEquals(mapOf(Group.APPS to listOf(F("b", Group.APPS))), RecentSources.pick(sequenceOf(F("b", Group.APPS)), { it.group }, { true }, 5))
        assertEquals(listOf("Camera", "Telegram", "Downloads"), RecentSources.sourcesInOrder(listOf("Camera", "Telegram", "Camera", "Downloads")) { it })
    }

    @Test fun age() {
        val now = 10L * 24 * 3_600_000
        assertEquals("just now", RecentSources.age(now, now - 59_000))
        assertEquals("just now", RecentSources.age(now, now + 5_000))
        assertEquals("5 min ago", RecentSources.age(now, now - 5 * 60_000))
        assertEquals("3 h ago", RecentSources.age(now, now - 3 * 3_600_000 - 60_000))
        assertEquals("yesterday", RecentSources.age(now, now - 30 * 3_600_000))
        assertEquals("2 days ago", RecentSources.age(now, now - 48 * 3_600_000))
    }

    @Test fun paths() {
        assertEquals("recent://mine", RecentPaths.of(Group.MINE))
        assertEquals("recent://apps/a_b", RecentPaths.of(Group.APPS, "a/b"))
        assertEquals(Group.APPS, RecentPaths.groupOf("recent://apps/Telegram"))
        assertEquals("Telegram", RecentPaths.sourceOf("recent://apps/Telegram"))
        assertNull(RecentPaths.sourceOf("recent://apps"))
        assertEquals("recent://apps", RecentPaths.parent("recent://apps/Telegram"))
        assertNull(RecentPaths.parent("recent://apps"))
        assertNull(RecentPaths.groupOf("recent://other"))
        assertNull(RecentPaths.groupOf("/storage/emulated/0"))
    }
}
