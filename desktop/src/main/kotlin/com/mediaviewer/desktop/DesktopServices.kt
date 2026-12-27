package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.FolderWatcher
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.fs.VolumeSource
import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.history.FileRecord
import com.mediaviewer.data.history.FolderHistory
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.mtp.MtpConnection
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.mtp.MtpMirror
import com.mediaviewer.data.settings.SettingsStore
import com.mediaviewer.data.tags.TrackExtras
import com.mediaviewer.domain.BookTimes
import com.mediaviewer.domain.PdfAnchor
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.platform.Log
import com.mediaviewer.playback.BookPlayback
import com.mediaviewer.playback.NowPlaying
import com.mediaviewer.ui.AppServices
import com.mediaviewer.ui.DroppedFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.StandardWatchEventKinds.OVERFLOW
import kotlin.concurrent.thread

/** The files of the app on Linux (docs/LINUX_DESKTOP_SPEC.md §3.5). */
object DesktopPaths {
    private fun xdg(variable: String, fallback: String): File =
        File(System.getenv(variable)?.takeIf { it.startsWith("/") } ?: (System.getProperty("user.home") + "/" + fallback), "media-viewer")

    val config: File get() = xdg("XDG_CONFIG_HOME", ".config")
    val data: File get() = xdg("XDG_DATA_HOME", ".local/share")
    val cache: File get() = xdg("XDG_CACHE_HOME", ".cache")
    val state: File get() = xdg("XDG_STATE_HOME", ".local/state")
}

/** [AppServices] on Linux. History, audiobook playback and MTP devices come with milestones 3, 4 and 6. */
class DesktopServices : AppServices {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val appFilesDir: File = DesktopPaths.data.apply { mkdirs() }
    override val errors = ErrorReporter(appFilesDir, scope)
    override val settings = SettingsStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
            File(DesktopPaths.config.apply { mkdirs() }, "settings.preferences_pb")
        },
        scope,
    )
    override val thumbnails: DesktopThumbnails = DesktopThumbnails(SqliteMetaStore(File(DesktopPaths.cache, "meta.db")), errors)
    override val mtp: MtpDeviceAccess = NoDevices(File(DesktopPaths.cache, "mtp"))
    override val recentFiles: RecentFilesSource = NoRecentFiles
    override val history: HistoryStorage = NoHistory
    override val bookPlayer: BookPlayback<Nothing> = NoBookPlayer
    override val trash: Trash by lazy { Trash(appFilesDir) }
    override val volumes: VolumeSource = LinuxVolumes
    override val folderWatcher: FolderWatcher = NioFolderWatcher

    override fun hasStoragePermission(): Boolean = true

    override fun watchMounts(onChange: () -> Unit): AutoCloseable = LinuxVolumes.watch(onChange)

    override fun backgroundPlaybackSettings(): (() -> Unit)? = null

    // Pictures inside audio files come with the audio library of milestone 4.
    override suspend fun trackCover(path: String, px: Int): ImageBitmap? = null

    override fun clipboardFiles(): DroppedFiles? {
        val clip = Toolkit.getDefaultToolkit().systemClipboard
        if (!clip.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) return null
        @Suppress("UNCHECKED_CAST")
        val files = clip.getData(DataFlavor.javaFileListFlavor) as List<File>
        return LocalFiles(files.map { it.path })
    }
}

/** Files of this computer, dropped or pasted: plain paths, copied or moved like the app's own. */
class LocalFiles(private val paths: List<String>) : DroppedFiles {
    override val count: Int get() = paths.size

    override fun ownPaths(): List<String> = paths

    override suspend fun copyIn(destDir: String, onProgress: (index: Int, total: Int, name: String) -> Unit): FileOps.Result =
        FileOps.transfer(paths, destDir, move = false, onProgress)
}

/** Drives: the home folder, and what is mounted under /media/$USER, /run/media/$USER and /mnt. */
object LinuxVolumes : VolumeSource {
    private val user = System.getProperty("user.name")
    private val roots = listOf("/media/$user", "/run/media/$user", "/mnt")

    override fun list(): List<Volume> {
        val home = File(System.getProperty("user.home"))
        val mounted = mountPoints().filter { p -> roots.any { p.startsWith("$it/") } }.map(::File)
        return listOf(volume(home, "Home", removable = false)) + mounted.filter { it.canRead() }.map { volume(it, it.name, removable = true) }
    }

    private fun volume(f: File, label: String, removable: Boolean) = Volume(f.path, label, removable, f.usableSpace, f.totalSpace)

    /** Mount points from /proc/self/mounts; spaces in them are written as `\040`. */
    private fun mountPoints(): List<String> = try {
        File("/proc/self/mounts").readLines().mapNotNull { it.split(' ').getOrNull(1)?.replace("\\040", " ") }
    } catch (e: IOException) {
        Log.w(TAG, "Can't read the mounts", e)
        emptyList()
    }

    /** Polls the mount table every 2 s: inotify doesn't report /proc changes. */
    fun watch(onChange: () -> Unit): AutoCloseable {
        val worker = thread(isDaemon = true, name = "mounts") {
            var last = mountPoints()
            while (true) {
                try {
                    Thread.sleep(2_000)
                } catch (e: InterruptedException) {
                    return@thread
                }
                val now = mountPoints()
                if (now != last) {
                    last = now
                    onChange()
                }
            }
        }
        return AutoCloseable { worker.interrupt() }
    }
}

/** inotify through java.nio's WatchService; one service per watched folder. */
object NioFolderWatcher : FolderWatcher {
    override fun watch(path: String, onEvent: (FolderWatcher.Event) -> Unit): FolderWatcher.Watch {
        val dir = Path.of(path)
        val service = try {
            FileSystems.getDefault().newWatchService().also { dir.register(it, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY) }
        } catch (e: IOException) {
            Log.w(TAG, "Can't watch $path", e)
            return FolderWatcher.Watch {}
        }
        thread(isDaemon = true, name = "watch $path") {
            try {
                while (true) {
                    val key = service.take()
                    for (ev in key.pollEvents()) {
                        val name = (ev.context() as? Path)?.toString() ?: continue
                        when (ev.kind()) {
                            OVERFLOW -> Unit
                            ENTRY_DELETE -> onEvent(FolderWatcher.Event.Removed(name))
                            ENTRY_CREATE -> onEvent(FolderWatcher.Event.Added(name, replaces = false))
                            ENTRY_MODIFY -> onEvent(FolderWatcher.Event.Added(name, replaces = true))
                        }
                    }
                    if (!key.reset()) {
                        onEvent(FolderWatcher.Event.Gone)
                        return@thread
                    }
                }
            } catch (e: ClosedWatchServiceException) {
                // Stopped.
            } catch (e: InterruptedException) {
                // Stopped.
            }
        }
        return FolderWatcher.Watch { service.close() }
    }
}

/** No phones or cameras until the MTP milestone: GNOME mounts them as folders meanwhile (spec §4). */
private class NoDevices(mirrorRoot: File) : MtpDeviceAccess {
    override val devices: StateFlow<List<MtpDeviceAccess.Device>> = MutableStateFlow(emptyList())
    override var foreground: Boolean = false
    override val mirror = MtpMirror(mirrorRoot, { null })

    override fun start() = Unit
    override fun refresh() = Unit
    override fun requestAccess(id: Int) = Unit
    override fun requestAccessFor(path: String): Boolean = false
    override fun nameOf(path: String): String? = null
    override fun isReady(path: String): Boolean = false
    override fun isConnected(path: String): Boolean = false
    override fun connection(path: String): MtpConnection? = null
    override fun scan(dir: String, showHidden: Boolean): Flow<FolderScanner.Event> = emptyFlow()
    override fun watch(dir: String, showHidden: Boolean): Flow<FolderListing.Change> = emptyFlow()
    override suspend fun thumbnail(entry: FileEntry): ByteArray? = null
    override suspend fun folderPreview(dir: String): Pair<List<FileEntry>, Int> = emptyList<FileEntry>() to 0
    override fun streams(path: String): Boolean = false
    override suspend fun list(dir: String): List<FileEntry> = emptyList()
    override suspend fun subfolders(dir: String): List<FileEntry> = emptyList()
    override suspend fun mkdir(dir: String, name: String): String = throw IOException("No devices on this computer")
    override suspend fun delete(path: String) = throw IOException("No devices on this computer")
    override fun isMirror(path: String): Boolean = false
    override fun remoteOf(localPath: String): String? = null

    override suspend fun transfer(
        entries: List<FileEntry>,
        destDir: String,
        move: Boolean,
        onProgress: (index: Int, total: Int, name: String) -> Unit,
        onMoved: (String) -> Unit,
    ): FileOps.Result = throw IOException("No devices on this computer")
}

/** The home screen's recent files come from Android's media index; Linux has none yet. */
private object NoRecentFiles : RecentFilesSource {
    override fun load() = RecentFilesSource.Result(emptyMap(), emptyList())
    override fun scan(path: String): Flow<FolderScanner.Event> = emptyFlow()
    override fun changes(): Flow<Unit> = emptyFlow()
    override fun watch(path: String): Flow<FolderListing.Change> = emptyFlow()
    override fun preview(path: String): Pair<List<FileEntry>, Int>? = null
    override fun filesOf(path: String): List<String> = emptyList()
    override fun realFolder(path: String): String? = null
    override fun titleOf(path: String): String = File(path).name
}

/** Listening history and PDF places are kept in SQLite from milestone 3; until then nothing is kept. */
private object NoHistory : HistoryStorage {
    override fun docPosition(path: String): PdfAnchor? = null
    override fun saveDocPosition(path: String, a: PdfAnchor) = Unit
    override fun folder(path: String): FolderHistory? = null
    override fun recentFolders(limit: Int): List<FolderHistory> = emptyList()
    override fun foldersIn(parent: String): Map<String, FolderHistory> = emptyMap()
    override fun files(folder: String): Map<String, FileHistory> = emptyMap()
    override fun save(folder: String, path: String, size: Long, positionMs: Long, fileFinished: Boolean, speed: Float, index: Int, total: Int, durationMs: Long) = Unit
    override fun setShuffle(folder: String, on: Boolean, seed: Long, first: String?) = Unit
    override fun setLecture(folder: String, mode: Int) = Unit
    override fun setCc(folder: String, on: Boolean) = Unit
    override fun file(path: String): FileHistory? = null
    override fun updateFilePosition(path: String, positionMs: Long, finished: Boolean) = Unit
    override fun orphans(exists: (String) -> Boolean): List<Pair<FolderHistory, List<FileRecord>>> = emptyList()
    override fun moveBook(from: String, to: String) = Unit
    override fun setRepeat(folder: String, mode: Int) = Unit
    override fun markBookFinished(folder: String, finished: Boolean) = Unit
    override fun reset(folder: String) = Unit
    override fun setFileFinished(path: String, finished: Boolean) = Unit
}

/** Audiobook playback comes with milestone 4; until then Play finds nothing to play. */
private object NoBookPlayer : BookPlayback<Nothing> {
    override val state: StateFlow<NowPlaying?> = MutableStateFlow(null)
    override val times: StateFlow<BookTimes?> = MutableStateFlow(null)
    override val extras: StateFlow<TrackExtras<Nothing>?> = MutableStateFlow(null)

    override fun connectIfRunning() = Unit
    override suspend fun play(folder: String): String? = null
    override suspend fun playFrom(path: String): Boolean = false
    override suspend fun isFinished(folder: String): Boolean = false
    override fun togglePlay() = Unit
    override fun skipBack() = Unit
    override fun skipForward() = Unit
    override fun setCc(on: Boolean) = Unit
    override fun cycleRepeat() = Unit
    override fun previous() = Unit
    override fun next() = Unit
    override fun positionMs(): Long? = null
    override fun seekTo(positionMs: Long) = Unit
    override fun playFile(index: Int, positionMs: Long) = Unit
    override fun setSpeed(speed: Float) = Unit
    override fun setShuffle(on: Boolean) = Unit
    override fun sleepIn(minutes: Int) = Unit
    override fun sleepAtEndOfFile() = Unit
    override fun sleepAtEndOfChapter() = Unit
    override fun extendSleep() = Unit
    override fun cancelSleep() = Unit
    override suspend fun fileHistory(folder: String): Map<String, FileHistory> = emptyMap()
    override suspend fun setFileFinished(path: String, finished: Boolean) = Unit
    override fun startOver() = Unit
    override fun markFinished() = Unit
    override fun stop() = Unit
    override fun refresh() = Unit
}
