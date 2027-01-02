package com.mediaviewer.ui

import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderWatcher
import com.mediaviewer.data.fs.GitStatusSource
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.DriveReaders
import com.mediaviewer.data.fs.ThermalSource
import com.mediaviewer.data.fs.TrashBin
import com.mediaviewer.data.fs.TrashPlace
import com.mediaviewer.data.fs.VolumeSource
import com.mediaviewer.data.aws.AwsSource
import com.mediaviewer.data.docker.DockerSource
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.ssh.RemoteHosts
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.playback.BookPlayback
import java.io.File

/** What [AppViewModel] needs from the platform: the app object on Android, the desktop app's on Linux. */
interface AppServices {
    /** Private app files: drafts, the trash list, the error log. */
    val appFilesDir: File
    val settings: SettingsStorage
    val errors: ErrorReporter
    val thumbnails: ThumbnailSource<ImageBitmap, *>
    val mtp: MtpDeviceAccess
    val recentFiles: RecentFilesSource

    /** [recentFiles] finds files (MediaStore on Android); false hides the section and its settings. */
    val hasRecentFiles: Boolean
    val history: HistoryStorage
    val bookPlayer: BookPlayback<ImageBitmap>

    /**
     * Delete (Del): files leave the folder at once and go for good when the Undo message closes.
     * Purges leftovers from disk on creation: first touch it off the main thread.
     */
    val trash: TrashBin

    /** *Move to trash*: a trash other apps can restore from (Linux's), or null where the screen does it ([UiPlatform.moveToTrash]). */
    val systemTrash: TrashBin? get() = null

    /** The system trash as a place on the home view, or null where there is none to open (Android). */
    val trashPlace: TrashPlace? get() = null
    val volumes: VolumeSource
    val folderWatcher: FolderWatcher

    /** Drive temperatures, to slow down writes to a hot drive; null where there are none. */
    val thermal: ThermalSource? get() = null

    /** SSH hosts mounted as folders (Linux); null where there are none (Android). */
    val remoteHosts: RemoteHosts? get() = null

    /** Docker containers of this computer and the SSH hosts (Linux); null where there are none (Android). */
    val docker: DockerSource? get() = null

    /** AWS profiles through the AWS CLI (Linux); null where there are none (Android). */
    val aws: AwsSource? get() = null

    /** Git marks in the folders of a repository (Linux); null where there is no git (Android). */
    val git: GitStatusSource? get() = null

    /** How many folders of a drive the disk usage view reads at once. */
    val driveReaders: DriveReaders get() = DriveReaders { 1 }

    /** Whether the app may read all files (Android's all-files access). */
    fun hasStoragePermission(): Boolean

    /** Calls [onChange] when a drive or card is mounted or removed, until closed. */
    fun watchMounts(onChange: () -> Unit): AutoCloseable

    /** Opens the system's battery settings, when this device is known to stop background playback and the app isn't exempt; else null. */
    fun backgroundPlaybackSettings(): (() -> Unit)?

    /** An audio file's picture, else its folder's cover image, about [px] wide; null when there is none. */
    suspend fun trackCover(path: String, px: Int): ImageBitmap?

    /** The files on the clipboard, or null when it holds none. */
    fun clipboardFiles(): DroppedFiles?

    /** Whether the clipboard still holds this app's cut of [paths]; false once anything else was copied since. */
    fun clipboardHoldsCut(paths: List<String>): Boolean = true
}

/** Files dropped or pasted into the app, from another app or this one. */
interface DroppedFiles {
    val count: Int

    /** The paths of this app's own files among them, or null when any of them is another app's. */
    fun ownPaths(): List<String>?

    /** The bytes [copyIn] will write into [destDir], folders included; null when the app they come from doesn't tell. Blocking. */
    suspend fun bytes(destDir: String): Long?

    suspend fun copyIn(destDir: String, onProgress: (index: Int, total: Int, name: String) -> Unit): FileOps.Result

    /** [copyIn] moves them (a cut pasted here), so the summary says "Moved". */
    val moves: Boolean get() = false
}

/** Values kept through process death (Android's `SavedStateHandle`). */
interface SavedValues {
    operator fun <T> get(key: String): T?
    operator fun set(key: String, value: Any?)
}
