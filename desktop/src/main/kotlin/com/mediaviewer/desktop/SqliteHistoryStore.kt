package com.mediaviewer.desktop

import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.history.FileRecord
import com.mediaviewer.data.history.FolderHistory
import com.mediaviewer.data.history.HistorySchema
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.domain.PdfAnchor
import com.mediaviewer.platform.Log
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException

/**
 * `history.db` on Linux, through sqlite-jdbc, with Android's tables and migrations ([HistorySchema]).
 * User data: never pruned or dropped. One connection, opened on first use, used by one thread at a time.
 * Every call blocks on disk: call from `Dispatchers.IO`.
 */
class SqliteHistoryStore(private val file: File) : HistoryStorage {
    private val db: Connection? by lazy(::open)

    private fun open(): Connection? = try {
        file.parentFile?.mkdirs()
        DriverManager.getConnection("jdbc:sqlite:${file.path}").also { c ->
            c.autoCommit = false
            c.createStatement().use { st ->
                // user_version is where Android's SQLiteOpenHelper keeps the schema version.
                val version = st.executeQuery("PRAGMA user_version").use { if (it.next()) it.getInt(1) else 0 }
                if (version > HistorySchema.VERSION) throw SQLException("history.db is version $version, newer than this app")
                if (version < HistorySchema.VERSION) {
                    (if (version == 0) HistorySchema.CREATE else HistorySchema.upgrade(version)).forEach(st::execute)
                    st.execute("PRAGMA user_version = ${HistorySchema.VERSION}")
                }
            }
            c.commit()
        }
    } catch (e: SQLException) {
        Log.w(TAG, "Can't open $file", e)
        null
    }

    private fun <T> query(sql: String, vararg args: Any?, read: (ResultSet) -> T): T? {
        val c = db ?: return null
        return try {
            synchronized(c) { c.prepareStatement(sql).use { st -> bind(st, args); st.executeQuery().use(read) } }
        } catch (e: SQLException) {
            Log.w(TAG, "History read failed", e)
            null
        }
    }

    /** Runs [block] in one transaction; a failure rolls it all back. */
    private fun write(block: Tx.() -> Unit) {
        val c = db ?: return
        try {
            synchronized(c) {
                try {
                    Tx(c).block()
                    c.commit()
                } catch (e: SQLException) {
                    c.rollback()
                    throw e
                }
            }
        } catch (e: SQLException) {
            Log.w(TAG, "History write failed", e)
        }
    }

    private class Tx(val c: Connection) {
        fun exec(sql: String, vararg args: Any?): Int = c.prepareStatement(sql).use { bind(it, args); it.executeUpdate() }
    }

    private fun readFolder(r: ResultSet) = FolderHistory(
        r.getString(1), r.getString(2), r.getLong(3), r.getFloat(4), r.getInt(5) != 0, r.getLong(6),
        index = r.getInt(7), total = r.getInt(8), durationMs = r.getLong(9),
        shuffle = r.getInt(10) != 0, seed = r.getLong(11), first = r.getString(12), repeat = r.getInt(13),
        lecture = r.getInt(14), cc = r.getInt(15) != 0,
    )

    private fun readFile(r: ResultSet) = FileHistory(r.getString(1), r.getLong(2), r.getInt(3) != 0)

    override fun docPosition(path: String): PdfAnchor? = query(HistorySchema.SELECT_DOC, path) { r ->
        if (r.next()) PdfAnchor(r.getInt(1), r.getFloat(2), r.getFloat(3), r.getFloat(4)) else null
    }

    override fun saveDocPosition(path: String, a: PdfAnchor) = write {
        exec(
            "INSERT OR REPLACE INTO doc_file (path, page, offset, x, zoom, read) VALUES (?, ?, ?, ?, ?, ?)",
            path, a.page, a.offset, a.x, a.zoom, System.currentTimeMillis(),
        )
    }

    override fun folder(path: String): FolderHistory? = query(HistorySchema.SELECT_FOLDER, path) { r ->
        if (r.next()) readFolder(r) else null
    }

    override fun recentFolders(limit: Int): List<FolderHistory> = query(HistorySchema.RECENT_FOLDERS, limit) { r ->
        buildList { while (r.next()) add(readFolder(r)) }
    } ?: emptyList()

    override fun foldersIn(parent: String): Map<String, FolderHistory> {
        val (prefix, end) = HistorySchema.under(parent)
        return query(HistorySchema.FOLDERS_UNDER, prefix, end) { r ->
            buildMap {
                while (r.next()) {
                    val h = readFolder(r)
                    if (HistorySchema.isDirectChild(h.folder, prefix)) put(h.folder, h)
                }
            }
        } ?: emptyMap()
    }

    override fun files(folder: String): Map<String, FileHistory> {
        val (prefix, end) = HistorySchema.under(folder)
        return query(HistorySchema.FILES_UNDER, prefix, end) { r ->
            buildMap {
                while (r.next()) {
                    val h = readFile(r)
                    if (HistorySchema.isDirectChild(h.path, prefix)) put(h.path, h)
                }
            }
        } ?: emptyMap()
    }

    override fun save(
        folder: String, path: String, size: Long, positionMs: Long, fileFinished: Boolean, speed: Float,
        index: Int, total: Int, durationMs: Long,
    ) {
        val now = System.currentTimeMillis()
        write {
            exec(
                "INSERT OR REPLACE INTO audio_file (path, size, position, finished, played) VALUES (?, ?, ?, ?, ?)",
                path, size, if (fileFinished) 0L else positionMs, if (fileFinished) 1 else 0, now,
            )
            val set = "current = ?, position = ?, speed = ?, finished = 0, played = ?, idx = ?, total = ?, duration = ?"
            val values = arrayOf<Any?>(path, positionMs, speed, now, index, total, durationMs)
            if (exec("UPDATE audio_folder SET $set WHERE path = ?", *values, folder) == 0) {
                exec(
                    "INSERT INTO audio_folder (current, position, speed, finished, played, idx, total, duration, path) " +
                        "VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?)",
                    *values, folder,
                )
            }
        }
    }

    /** Sets columns of [folder]'s row, creating a row (no current file: nothing heard) when there is none. */
    private fun Tx.setFolder(folder: String, columns: List<String>, values: List<Any?>) {
        val set = columns.joinToString { "$it = ?" }
        if (exec("UPDATE audio_folder SET $set WHERE path = ?", *values.toTypedArray(), folder) == 0) {
            exec(
                "INSERT INTO audio_folder (${columns.joinToString()}, path) VALUES (${columns.joinToString { "?" }}, ?)",
                *values.toTypedArray(), folder,
            )
        }
    }

    override fun setShuffle(folder: String, on: Boolean, seed: Long, first: String?) = write {
        // Books never repeat.
        val columns = listOf("shuffle", "seed", "first") + if (on) emptyList() else listOf("repeat")
        val values = listOf<Any?>(if (on) 1 else 0, seed, first) + if (on) emptyList() else listOf(0)
        setFolder(folder, columns, values)
    }

    override fun setLecture(folder: String, mode: Int) = write { setFolder(folder, listOf("lecture"), listOf(mode)) }

    override fun setCc(folder: String, on: Boolean) = write { setFolder(folder, listOf("cc"), listOf(if (on) 1 else 0)) }

    override fun file(path: String): FileHistory? = query(HistorySchema.SELECT_FILE, path) { r ->
        if (r.next()) readFile(r) else null
    }

    override fun updateFilePosition(path: String, positionMs: Long, finished: Boolean) = write {
        val position = if (finished) 0L else positionMs
        val done = if (finished) 1 else 0
        val now = System.currentTimeMillis()
        // A long video watched in the slideshow gets its first row here.
        if (exec("UPDATE audio_file SET position = ?, finished = ?, played = ? WHERE path = ?", position, done, now, path) == 0) {
            exec(
                "INSERT INTO audio_file (path, size, position, finished, played) VALUES (?, ?, ?, ?, ?)",
                path, File(path).length(), position, done, now,
            )
        }
    }

    override fun orphans(exists: (String) -> Boolean): List<Pair<FolderHistory, List<FileRecord>>> {
        val gone = query(HistorySchema.STARTED_FOLDERS) { r -> buildList { while (r.next()) add(readFolder(r)) } }
            ?.filterNot { exists(it.folder) } ?: return emptyList()
        return gone.map { h ->
            val (prefix, end) = HistorySchema.under(h.folder)
            val files = query(HistorySchema.SIZES_UNDER, prefix, end) { r ->
                buildList {
                    while (r.next()) {
                        val p = r.getString(1)
                        if (HistorySchema.isDirectChild(p, prefix)) add(FileRecord(p.substring(prefix.length), r.getLong(2)))
                    }
                }
            }.orEmpty()
            h to files
        }
    }

    override fun moveBook(from: String, to: String) = write {
        val (old, oldEnd) = HistorySchema.under(from)
        val new = HistorySchema.under(to).first
        exec(HistorySchema.DELETE_EMPTY_FOLDER, to)
        exec(HistorySchema.MOVE_FILES, new, old.length + 1, old, oldEnd)
        exec(HistorySchema.MOVE_FOLDER, to, new, old.length + 1, new, old.length + 1, from)
    }

    override fun setRepeat(folder: String, mode: Int) = write {
        exec("UPDATE audio_folder SET repeat = ? WHERE path = ?", mode, folder)
    }

    override fun markBookFinished(folder: String, finished: Boolean) = write {
        exec("UPDATE audio_folder SET finished = ? WHERE path = ?", if (finished) 1 else 0, folder)
    }

    override fun reset(folder: String) = write {
        val (prefix, end) = HistorySchema.under(folder)
        exec(HistorySchema.DELETE_FILES_UNDER, prefix, end)
        exec("UPDATE audio_folder SET current = NULL, position = 0, finished = 0, idx = -1, duration = 0 WHERE path = ?", folder)
    }

    override fun setFileFinished(path: String, finished: Boolean) = write {
        exec(
            "INSERT OR REPLACE INTO audio_file (path, size, position, finished, played) VALUES (?, ?, 0, ?, ?)",
            path, File(path).length(), if (finished) 1 else 0, System.currentTimeMillis(),
        )
    }

    private companion object {
        fun bind(st: PreparedStatement, args: Array<out Any?>) = args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
    }
}
