package com.mediaviewer.desktop

import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.history.HistorySchema
import com.mediaviewer.data.history.LECTURE_YES
import com.mediaviewer.domain.PdfAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.DriverManager

class SqliteHistoryStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = File(tmp.root, "data/history.db")

    @Test
    fun bookSurvivesRestartAtItsPosition() {
        SqliteHistoryStore(file).apply {
            save("/b/Book", "/b/Book/01.mp3", 100, 5_000, fileFinished = true, speed = 1f, index = 0, total = 3, durationMs = 5_000)
            save("/b/Book", "/b/Book/02.mp3", 200, 61_500, fileFinished = false, speed = 1.25f, index = 1, total = 3, durationMs = 90_000)
            setLecture("/b/Book", LECTURE_YES)
            saveDocPosition("/d/a.pdf", PdfAnchor(4, 0.25f, 0.5f, 2f))
        }
        SqliteHistoryStore(file).apply {
            val h = folder("/b/Book")!!
            assertEquals("/b/Book/02.mp3", h.currentPath)
            assertEquals(61_500L, h.positionMs)
            assertEquals(1.25f, h.speed)
            assertEquals(1, h.index)
            assertEquals(3, h.total)
            assertEquals(LECTURE_YES, h.lecture)
            assertEquals(
                mapOf(
                    "/b/Book/01.mp3" to FileHistory("/b/Book/01.mp3", 0, true),
                    "/b/Book/02.mp3" to FileHistory("/b/Book/02.mp3", 61_500, false),
                ),
                files("/b/Book"),
            )
            assertEquals(listOf("/b/Book"), recentFolders(5).map { it.folder })
            assertEquals(PdfAnchor(4, 0.25f, 0.5f, 2f), docPosition("/d/a.pdf"))
        }
    }

    @Test
    fun foldersInListsOnlyDirectChildren() {
        SqliteHistoryStore(file).apply {
            save("/b/One", "/b/One/a.mp3", 1, 1, false, 1f)
            save("/b/One/Inner", "/b/One/Inner/a.mp3", 1, 1, false, 1f)
            save("/b/One0", "/b/One0/a.mp3", 1, 1, false, 1f)
            assertEquals(setOf("/b/One", "/b/One0"), foldersIn("/b").keys)
            assertEquals(setOf("/b/One/a.mp3"), files("/b/One").keys)
        }
    }

    @Test
    fun movedBookKeepsItsFilesAndResetForgetsThem() {
        val store = SqliteHistoryStore(file)
        store.save("/b/Old", "/b/Old/02.mp3", 200, 7_000, false, 1f, index = 1, total = 2)
        store.setCc("/b/New", false)
        assertEquals("/b/Old", store.orphans { it != "/b/Old" }.single().first.folder)

        store.moveBook("/b/Old", "/b/New")
        assertNull(store.folder("/b/Old"))
        assertEquals("/b/New/02.mp3", store.folder("/b/New")!!.currentPath)
        assertEquals(7_000L, store.file("/b/New/02.mp3")!!.positionMs)

        store.reset("/b/New")
        assertNull(store.folder("/b/New")!!.currentPath)
        assertTrue(store.files("/b/New").isEmpty())
    }

    @Test
    fun olderDatabaseMigratesWithoutLosingRows() {
        file.parentFile.mkdirs()
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { st ->
                // Version 1 of the schema, as the first Android releases created it.
                st.execute(
                    "CREATE TABLE audio_folder (path TEXT PRIMARY KEY, current TEXT, position INTEGER NOT NULL DEFAULT 0, " +
                        "speed REAL NOT NULL DEFAULT 1, shuffle INTEGER NOT NULL DEFAULT 0, seed INTEGER NOT NULL DEFAULT 0, " +
                        "finished INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)",
                )
                st.execute("CREATE TABLE audio_file (path TEXT PRIMARY KEY, size INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0, finished INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)")
                st.execute("INSERT INTO audio_folder (path, current, position, played) VALUES ('/b/A', '/b/A/1.mp3', 42, 9)")
                st.execute("PRAGMA user_version = 1")
            }
        }
        val h = SqliteHistoryStore(file).folder("/b/A")!!
        assertEquals(42L, h.positionMs)
        assertEquals(-1, h.index)
        assertTrue(h.cc)
        assertFalse(h.shuffle)
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
            c.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { it.next(); assertEquals(HistorySchema.VERSION, it.getInt(1)) } }
        }
    }
}
