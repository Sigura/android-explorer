package com.mediaviewer.data.history

import com.mediaviewer.domain.PdfAnchor

/** Where a book stopped (todo §3.4). */
data class FolderHistory(
    val folder: String,
    val currentPath: String?,
    val positionMs: Long,
    val speed: Float,
    val finished: Boolean,
    val playedAt: Long,
    /** The current file's place in the queue (0-based) and the queue length; -1 / 0 = not saved (v1 rows). */
    val index: Int = -1,
    val total: Int = 0,
    /** The current file's duration; 0 = not known. */
    val durationMs: Long = 0,
    /** Music mode (todo §3.1): shuffled with [seed], [first] pinned at the front of the cycle. */
    val shuffle: Boolean = false,
    val seed: Long = 0,
    val first: String? = null,
    /** Music mode's repeat: `Player.REPEAT_MODE_OFF` (0), `ONE` (1) or `ALL` (2). */
    val repeat: Int = 0,
    /** Lecture override (todo §3.6): [LECTURE_AUTO], [LECTURE_YES] or [LECTURE_NO]. */
    val lecture: Int = LECTURE_AUTO,
    /** Lyrics / subtitle lines shown on the player screen (todo §4.6). */
    val cc: Boolean = true,
)

const val LECTURE_AUTO = 0
const val LECTURE_YES = 1
const val LECTURE_NO = 2

/** One file's saved position. */
data class FileHistory(val path: String, val positionMs: Long, val finished: Boolean)

/** A file a book's history recorded: its name in the folder and its size then. */
data class FileRecord(val name: String, val size: Long)

/**
 * Listening history (todo §3.4) and where PDFs were left (README §3.11): user data, never pruned.
 * Every call blocks on disk: call from `Dispatchers.IO`, never the main thread.
 */
interface HistoryStorage {
    fun docPosition(path: String): PdfAnchor?
    fun saveDocPosition(path: String, a: PdfAnchor)
    fun folder(path: String): FolderHistory?

    /** The most recently played books, newest first (the root screen's "Continue listening"). */
    fun recentFolders(limit: Int): List<FolderHistory>

    /** The books directly inside [parent], by path (one query for a folder view's tiles, todo §10.1). */
    fun foldersIn(parent: String): Map<String, FolderHistory>

    /** Saved positions of the files in [folder] (one query for the whole queue). */
    fun files(folder: String): Map<String, FileHistory>

    /**
     * Saves the current file and position of its book, in one transaction.
     * @param index the file's place in the queue (0-based) of [total] files; [durationMs] its length (0 = unknown).
     */
    fun save(
        folder: String, path: String, size: Long, positionMs: Long, fileFinished: Boolean, speed: Float,
        index: Int = -1, total: Int = 0, durationMs: Long = 0,
    )

    /**
     * Music mode on or off for [folder] (todo §3.1). The order is rebuilt from [seed] and [first];
     * a folder never played gets a row with no current file.
     */
    fun setShuffle(folder: String, on: Boolean, seed: Long, first: String?)

    /** The lecture override of [folder] (todo §3.6): [LECTURE_AUTO], [LECTURE_YES] or [LECTURE_NO]. */
    fun setLecture(folder: String, mode: Int)

    /** Lyrics / subtitle lines on the player screen for [folder] (todo §4.6). */
    fun setCc(folder: String, on: Boolean)

    /** One file's saved position, or null (the slideshow and the external player start there, todo §3.6). */
    fun file(path: String): FileHistory?

    /** A video's position reached in the slideshow (todo §3.6); a long video seen for the first time is added. */
    fun updateFilePosition(path: String, positionMs: Long, finished: Boolean)

    /** Books whose folder is gone, with the files their history recorded: candidates for a moved book (todo §3.4). */
    fun orphans(exists: (String) -> Boolean): List<Pair<FolderHistory, List<FileRecord>>>

    /** A book's history moves from [from] to [to] (renamed or moved folder), files and all, in one transaction. */
    fun moveBook(from: String, to: String)

    /** Music mode's repeat for [folder] (`Player.REPEAT_MODE_*`). */
    fun setRepeat(folder: String, mode: Int)

    /** The last file of the book ended: the next Play asks to start over. */
    fun markBookFinished(folder: String, finished: Boolean)

    /** Start over: forget the book's position and every file's. Music mode and its order stay. */
    fun reset(folder: String)

    /** Marks one file heard to the end, or not heard (the player screen's list, todo §4.1). */
    fun setFileFinished(path: String, finished: Boolean)
}

/**
 * The `history.db` tables and queries, the same on Android and Linux. User data: a newer [VERSION]
 * migrates with [upgrade], never drops. Queries take `?` arguments in the order their columns appear.
 */
object HistorySchema {
    const val VERSION = 4

    private const val CREATE_DOC_FILE =
        "CREATE TABLE doc_file (path TEXT PRIMARY KEY, page INTEGER NOT NULL DEFAULT 0, offset REAL NOT NULL DEFAULT 0, " +
            "x REAL NOT NULL DEFAULT 0.5, zoom REAL NOT NULL DEFAULT 1, read INTEGER NOT NULL DEFAULT 0)"

    val CREATE: List<String> = listOf(
        "CREATE TABLE audio_folder (path TEXT PRIMARY KEY, current TEXT, position INTEGER NOT NULL DEFAULT 0, " +
            "speed REAL NOT NULL DEFAULT 1, shuffle INTEGER NOT NULL DEFAULT 0, seed INTEGER NOT NULL DEFAULT 0, " +
            "finished INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0, " +
            "idx INTEGER NOT NULL DEFAULT -1, total INTEGER NOT NULL DEFAULT 0, duration INTEGER NOT NULL DEFAULT 0, first TEXT, " +
            "repeat INTEGER NOT NULL DEFAULT 0, lecture INTEGER NOT NULL DEFAULT 0, cc INTEGER NOT NULL DEFAULT 1)",
        "CREATE TABLE audio_file (path TEXT PRIMARY KEY, size INTEGER NOT NULL DEFAULT 0, " +
            "position INTEGER NOT NULL DEFAULT 0, finished INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX audio_folder_played ON audio_folder (played)",
        CREATE_DOC_FILE,
    )

    /** The statements that bring a database of version [from] to [VERSION]. */
    fun upgrade(from: Int): List<String> = buildList {
        if (from < 2) {
            // Where we are in the book, for the folder tiles (todo §10.1).
            add("ALTER TABLE audio_folder ADD COLUMN idx INTEGER NOT NULL DEFAULT -1")
            add("ALTER TABLE audio_folder ADD COLUMN total INTEGER NOT NULL DEFAULT 0")
            add("ALTER TABLE audio_folder ADD COLUMN duration INTEGER NOT NULL DEFAULT 0")
        }
        if (from < 3) {
            // The pinned first file of a shuffled cycle (todo §10.4), music mode's repeat and the CC
            // switch (§4.6), the lecture override (§3.6); `shuffle` and `seed` existed from v1.
            add("ALTER TABLE audio_folder ADD COLUMN first TEXT")
            add("ALTER TABLE audio_folder ADD COLUMN repeat INTEGER NOT NULL DEFAULT 0")
            add("ALTER TABLE audio_folder ADD COLUMN lecture INTEGER NOT NULL DEFAULT 0")
            add("ALTER TABLE audio_folder ADD COLUMN cc INTEGER NOT NULL DEFAULT 1")
        }
        if (from < 4) add(CREATE_DOC_FILE)
    }

    /** The columns every folder query returns, in this order. */
    const val FOLDER_COLUMNS = "path, current, position, speed, finished, played, idx, total, duration, shuffle, seed, first, repeat, lecture, cc"

    const val SELECT_DOC = "SELECT page, offset, x, zoom FROM doc_file WHERE path = ?"
    const val SELECT_FOLDER = "SELECT $FOLDER_COLUMNS FROM audio_folder WHERE path = ?"
    const val RECENT_FOLDERS = "SELECT $FOLDER_COLUMNS FROM audio_folder WHERE played > 0 ORDER BY played DESC LIMIT ?"

    /** Arguments: [under]'s two bounds. */
    const val FOLDERS_UNDER = "SELECT $FOLDER_COLUMNS FROM audio_folder WHERE path >= ? AND path < ?"
    const val FILES_UNDER = "SELECT path, position, finished FROM audio_file WHERE path >= ? AND path < ?"
    const val SIZES_UNDER = "SELECT path, size FROM audio_file WHERE path >= ? AND path < ?"
    const val DELETE_FILES_UNDER = "DELETE FROM audio_file WHERE path >= ? AND path < ?"
    const val SELECT_FILE = "SELECT path, position, finished FROM audio_file WHERE path = ?"
    const val STARTED_FOLDERS = "SELECT $FOLDER_COLUMNS FROM audio_folder WHERE current IS NOT NULL"

    /** Arguments: the new prefix, the old prefix's length + 1, then the old prefix's two bounds. */
    const val MOVE_FILES = "UPDATE audio_file SET path = ? || substr(path, ?) WHERE path >= ? AND path < ?"

    /** Arguments: the new folder, the new prefix, the old prefix's length + 1 (twice each), the old folder. */
    const val MOVE_FOLDER = "UPDATE audio_folder SET path = ?, current = CASE WHEN current IS NULL THEN NULL ELSE ? || substr(current, ?) END, " +
        "first = CASE WHEN first IS NULL THEN NULL ELSE ? || substr(first, ?) END WHERE path = ?"

    /** A row with only settings (CC, lecture override) at a book's new path: the moved history wins. */
    const val DELETE_EMPTY_FOLDER = "DELETE FROM audio_folder WHERE path = ? AND current IS NULL"

    /** The bounds of the paths inside [folder] (with `/` after it), for the `*_UNDER` queries. */
    fun under(folder: String): Pair<String, String> {
        val prefix = folder.trimEnd('/') + "/"
        return prefix to prefix.dropLast(1) + "0" // '0' sorts right after '/'
    }

    /** True when [path], inside the prefix [under] gave, is directly inside it. */
    fun isDirectChild(path: String, prefix: String): Boolean = path.indexOf('/', prefix.length) < 0
}
