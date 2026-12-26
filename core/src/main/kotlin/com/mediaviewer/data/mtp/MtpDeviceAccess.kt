package com.mediaviewer.data.mtp

import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.domain.model.FileEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Cameras, phones and players connected over USB as MTP or PTP devices (todo §9), shown on the home screen with
 * their storages. Files on them have [MtpPaths]; media are copied into [mirror] to be shown.
 */
interface MtpDeviceAccess {
    enum class State { NO_ACCESS, OPENING, READY, FAILED }

    data class Device(
        /** The USB device id: this connection only. */
        val id: Int,
        val name: String,
        val state: State,
        val storages: List<Volume> = emptyList(),
        /** Why the device can't be browsed, or a hint ("Unlock the phone…"). */
        val message: String? = null,
        /** Its key in paths (`MtpPaths.deviceKey`), known once it is open. */
        val key: String? = null,
    )

    val devices: StateFlow<List<Device>>

    /**
     * The app is on screen (todo §11.4): only then does a remembered device ask for access by
     * itself when it is plugged in; otherwise the prompt would cover another app.
     */
    var foreground: Boolean

    /** Local copies of device files. */
    val mirror: MtpMirror

    /** Registers for plug events and lists what is connected. Copies left from the last run are removed. */
    fun start()

    /** Re-reads the connected devices; ones that were already opened keep their state. */
    fun refresh()

    /** Tapping a device: the system permission prompt, or a new attempt after a failure. */
    fun requestAccess(id: Int)

    /**
     * A tap on a folder of a device that isn't open (todo §11.4): plugged in without access → the
     * permission prompt; else false (it isn't plugged in).
     */
    fun requestAccessFor(path: String): Boolean

    /** The name of the device [path] is on, connected or remembered; null for other paths. */
    fun nameOf(path: String): String?

    /** The device [path] is on is connected and open. */
    fun isReady(path: String): Boolean
    fun isConnected(path: String): Boolean

    /** The open connection of the device [path] is on, found by its key. */
    fun connection(path: String): MtpConnection?
    fun scan(dir: String, showHidden: Boolean): Flow<FolderScanner.Event>

    /**
     * Live updates of the open device folder [dir] (todo §9.8 item 3), from the device's events.
     * Hidden files are left out unless [showHidden].
     */
    fun watch(dir: String, showHidden: Boolean): Flow<FolderListing.Change>

    /** A device file's thumbnail: the one the device made, or for small images without one the file itself. */
    suspend fun thumbnail(entry: FileEntry): ByteArray?

    /** Folder collage candidates on a device (todo §9.8 item 5) and the folder's item count. */
    suspend fun folderPreview(dir: String): Pair<List<FileEntry>, Int>

    /** Whether a device file can play straight from the device (todo §11.4) instead of from a copy. */
    fun streams(path: String): Boolean

    /** Everything in a device folder, hidden files too, for *Search files*. */
    suspend fun list(dir: String): List<FileEntry>

    /** Subfolders of a device folder, for the folder picker. */
    suspend fun subfolders(dir: String): List<FileEntry>

    /** *New folder* on a device (todo §9.8 item 2); returns its path. */
    suspend fun mkdir(dir: String, name: String): String

    /** Deletes a device file or folder for good (todo §9.8 item 1), and its copy in the mirror. */
    suspend fun delete(path: String)
    fun isMirror(path: String): Boolean

    /** The device path of a mirrored file or folder. */
    fun remoteOf(localPath: String): String?

    /**
     * *Copy to…* / *Move to…* with a device on either side (todo §9.5, §9.8 item 2): files and
     * whole folders, `(1)` names for clashes, progress per file and Stop.
     */
    suspend fun transfer(
        entries: List<FileEntry>,
        destDir: String,
        move: Boolean,
        onProgress: (index: Int, total: Int, name: String) -> Unit,
        onMoved: (String) -> Unit,
    ): FileOps.Result
}
