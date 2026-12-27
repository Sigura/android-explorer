package com.mediaviewer.desktop

import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.data.meta.MetaSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.DriverManager

class SqliteMetaStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = File(tmp.root, "cache/meta.db")
    private val gif = MediaMeta(320, 240, 48, 3_960)

    @Test
    fun keptAcrossRestartsForTheSameSizeAndTime() {
        SqliteMetaStore(file).put("/m/a.gif", 1000, 5, gif)
        val reopened = SqliteMetaStore(file)
        assertEquals(gif, reopened.get("/m/a.gif", 1000, 5))
        assertNull(reopened.get("/m/a.gif", 1000, 6))
        assertNull(reopened.get("/m/b.gif", 1000, 5))
    }

    @Test
    fun oldEntriesPrunedAndOtherSchemaVersionsDropped() {
        SqliteMetaStore(file).apply {
            put("/m/old.gif", 1, 1, gif)
            put("/m/new.gif", 1, 1, gif)
        }
        sql("UPDATE meta SET used = ${MetaSchema.pruneBefore(System.currentTimeMillis()) - 1000} WHERE path = '/m/old.gif'")
        SqliteMetaStore(file).apply {
            assertNull(get("/m/old.gif", 1, 1))
            assertEquals(gif, get("/m/new.gif", 1, 1))
        }

        sql("PRAGMA user_version = ${MetaSchema.VERSION + 1}")
        assertNull(SqliteMetaStore(file).get("/m/new.gif", 1, 1))
        assertEquals(MetaSchema.VERSION, query("PRAGMA user_version"))
    }

    private fun sql(s: String) = DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c -> c.createStatement().use { it.execute(s) } }

    private fun query(s: String): Int = DriverManager.getConnection("jdbc:sqlite:${file.path}").use { c ->
        c.createStatement().use { st -> st.executeQuery(s).use { it.next(); it.getInt(1) } }
    }
}
