package com.mediaviewer.data.meta

/** Duration and size of an animated image or video. */
data class MediaMeta(
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val durationMs: Long,
)

/** Cache of GIF block scans and video metadata (README §4.3 and §7.4), keyed by path + size + mtime. */
interface MetaStorage {
    fun get(path: String, size: Long, mtime: Long): MediaMeta?
    fun put(path: String, size: Long, mtime: Long, meta: MediaMeta)
}

/** The `meta.db` table, the same on Android and Linux. */
object MetaSchema {
    const val VERSION = 1
    const val CREATE = "CREATE TABLE IF NOT EXISTS meta (path TEXT PRIMARY KEY, size INTEGER, mtime INTEGER, " +
        "w INTEGER, h INTEGER, frames INTEGER, duration INTEGER, used INTEGER)"
    const val DROP = "DROP TABLE IF EXISTS meta"
    const val SELECT = "SELECT w, h, frames, duration FROM meta WHERE path = ? AND size = ? AND mtime = ?"
    const val TOUCH = "UPDATE meta SET used = ? WHERE path = ?"
    const val PRUNE = "DELETE FROM meta WHERE used < ?"

    /** Entries not used for 90 days are pruned when the database opens. */
    fun pruneBefore(now: Long): Long = now - 90L * 24 * 3600 * 1000
}
