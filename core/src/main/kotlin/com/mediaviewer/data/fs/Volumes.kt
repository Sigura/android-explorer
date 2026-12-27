package com.mediaviewer.data.fs

data class Volume(
    val path: String,
    val label: String,
    val removable: Boolean,
    val freeBytes: Long,
    val totalBytes: Long,
    /** A storage of an MTP / PTP device (todo §9): an `mtp://` path, or on Linux the folder GNOME mounted it in. */
    val device: Boolean = false,
    /** The partition behind it (`/dev/sdb1`), where the system can mount and unmount it. */
    val blockDevice: String? = null,
    /** False for a drive plugged in but not mounted: [path] is then its [blockDevice], and opening it mounts it. */
    val mounted: Boolean = true,
    /** A USB drive or card reader: after unmounting it can be powered off, so it is safe to pull out. */
    val ejectable: Boolean = false,
)

/** The storage roots the root screen shows (README §4 "Root"). Blocking: call off the main thread. */
interface VolumeSource {
    fun list(): List<Volume>

    /** Whether [v] can be unmounted from the app. */
    fun canUnmount(v: Volume): Boolean = false

    /** Mounts [v] and returns its folder. Blocking; throws IOException with the system's reason. */
    fun mount(v: Volume): String = throw java.io.IOException("Drives can't be mounted here")

    /** Unmounts [v], then powers it off when it is [Volume.ejectable]. Blocking; throws IOException with the system's reason. */
    fun unmount(v: Volume): Unit = throw java.io.IOException("Drives can't be unmounted here")
}

object Volumes {
    /** The volume root containing [path], or null if it is on none of them. */
    fun rootOf(path: String, volumes: List<Volume>): Volume? =
        volumes.filter { path == it.path || path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
}
