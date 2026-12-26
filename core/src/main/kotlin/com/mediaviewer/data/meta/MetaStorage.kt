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
