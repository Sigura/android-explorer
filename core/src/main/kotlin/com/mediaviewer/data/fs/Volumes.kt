package com.mediaviewer.data.fs

data class Volume(
    val path: String,
    val label: String,
    val removable: Boolean,
    val freeBytes: Long,
    val totalBytes: Long,
    /** A storage of an MTP / PTP device (todo §9); [path] is an `mtp://` path. */
    val device: Boolean = false,
)

/** The storage roots the root screen shows (README §4 "Root"). Blocking: call off the main thread. */
interface VolumeSource {
    fun list(): List<Volume>
}

object Volumes {
    /** The volume root containing [path], or null if it is on none of them. */
    fun rootOf(path: String, volumes: List<Volume>): Volume? =
        volumes.filter { path == it.path || path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
}
