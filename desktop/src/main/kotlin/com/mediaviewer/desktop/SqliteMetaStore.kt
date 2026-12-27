package com.mediaviewer.desktop

import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.data.meta.MetaSchema
import com.mediaviewer.data.meta.MetaStorage
import com.mediaviewer.platform.Log
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.ConcurrentHashMap

/**
 * `meta.db` on Linux, through sqlite-jdbc, with Android's schema and rules ([MetaSchema]). Opened on
 * first use, off the main thread; one connection, used by one thread at a time. A cache only:
 * errors are logged and the value is computed again.
 */
class SqliteMetaStore(private val file: File) : MetaStorage {
    private val memory = ConcurrentHashMap<String, MediaMeta>()
    private val db: Connection? by lazy(::open)

    private fun open(): Connection? = try {
        file.parentFile?.mkdirs()
        DriverManager.getConnection("jdbc:sqlite:${file.path}").also { c ->
            c.createStatement().use { st ->
                // user_version is where Android's SQLiteOpenHelper keeps the schema version.
                val version = st.executeQuery("PRAGMA user_version").use { if (it.next()) it.getInt(1) else 0 }
                if (version != MetaSchema.VERSION) {
                    st.execute(MetaSchema.DROP)
                    st.execute("PRAGMA user_version = ${MetaSchema.VERSION}")
                }
                st.execute(MetaSchema.CREATE)
            }
            c.prepareStatement(MetaSchema.PRUNE).use {
                it.setLong(1, MetaSchema.pruneBefore(System.currentTimeMillis()))
                it.executeUpdate()
            }
        }
    } catch (e: SQLException) {
        Log.w(TAG, "Can't open $file", e)
        null
    }

    private fun memKey(path: String, size: Long, mtime: Long) = "$path|$size|$mtime"

    override fun get(path: String, size: Long, mtime: Long): MediaMeta? {
        memory[memKey(path, size, mtime)]?.let { return it }
        val c = db ?: return null
        return try {
            synchronized(c) {
                val meta = c.prepareStatement(MetaSchema.SELECT).use { st ->
                    st.setString(1, path)
                    st.setLong(2, size)
                    st.setLong(3, mtime)
                    st.executeQuery().use { r -> if (r.next()) MediaMeta(r.getInt(1), r.getInt(2), r.getInt(3), r.getLong(4)) else null }
                } ?: return null
                c.prepareStatement(MetaSchema.TOUCH).use { st ->
                    st.setLong(1, System.currentTimeMillis())
                    st.setString(2, path)
                    st.executeUpdate()
                }
                meta
            }.also { memory[memKey(path, size, mtime)] = it }
        } catch (e: SQLException) {
            Log.w(TAG, "meta.db read failed", e)
            null
        }
    }

    override fun put(path: String, size: Long, mtime: Long, meta: MediaMeta) {
        memory[memKey(path, size, mtime)] = meta
        val c = db ?: return
        try {
            synchronized(c) {
                c.prepareStatement("INSERT OR REPLACE INTO meta (path, size, mtime, w, h, frames, duration, used) VALUES (?, ?, ?, ?, ?, ?, ?, ?)").use { st ->
                    st.setString(1, path)
                    st.setLong(2, size)
                    st.setLong(3, mtime)
                    st.setInt(4, meta.width)
                    st.setInt(5, meta.height)
                    st.setInt(6, meta.frameCount)
                    st.setLong(7, meta.durationMs)
                    st.setLong(8, System.currentTimeMillis())
                    st.executeUpdate()
                }
            }
        } catch (e: SQLException) {
            Log.w(TAG, "meta.db write failed", e)
        }
    }
}
