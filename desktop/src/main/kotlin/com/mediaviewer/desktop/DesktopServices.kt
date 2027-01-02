package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.FolderWatcher
import com.mediaviewer.data.fs.GitMarks
import com.mediaviewer.data.fs.GitStatusSource
import com.mediaviewer.data.fs.Heat
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.TrashBin
import com.mediaviewer.data.fs.DriveReaders
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.ThermalSource
import com.mediaviewer.data.fs.TrashPlace
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.fs.VolumeSource
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.mtp.MtpConnection
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.mtp.MtpMirror
import com.mediaviewer.data.settings.SettingsStore
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.platform.Log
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
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.DataFlavor
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.withContext
import java.nio.charset.Charset
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.data.tags.TrackExtrasReader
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

/** [AppServices] on Linux. Phones and cameras are the folders gvfs mounts ([LinuxVolumes]), not MTP devices of the app's own. */
class DesktopServices : AppServices {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val appFilesDir: File = DesktopPaths.data.apply { mkdirs() }
    override val errors = ErrorReporter(DesktopPaths.state.apply { mkdirs() }, scope)
    override val settings = SettingsStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
            File(DesktopPaths.config.apply { mkdirs() }, "settings.preferences_pb")
        },
        scope,
    )
    override val thumbnails: DesktopThumbnails = DesktopThumbnails(SqliteMetaStore(File(DesktopPaths.cache, "meta.db")), errors)
    override val mtp: MtpDeviceAccess = NoDevices(File(DesktopPaths.cache, "mtp"))
    override val recentFiles: RecentFilesSource = NoRecentFiles
    override val hasRecentFiles = false
    override val history: HistoryStorage = SqliteHistoryStore(File(DesktopPaths.data, "history.db"))
    override val bookPlayer = GstBookPlayer(history, settings, thumbnails, ::legacyCharset, notify = { text, path -> errors.notify(text, path) })
    private val freedesktopTrash by lazy {
        FreedesktopTrash(DesktopPaths.data.parentFile, drives = { LinuxVolumes.list().filter { it.mounted }.map { it.path } })
    }
    override val trash: Trash by lazy { Trash(DesktopPaths.data) }
    override val systemTrash: TrashBin get() = freedesktopTrash
    override val trashPlace: TrashPlace get() = freedesktopTrash
    /** SSH hosts mounted with sshfs (spec §5.2 item 8). */
    val ssh = SshHosts()
    override val remoteHosts: SshHosts get() = ssh

    /** Docker containers of this computer and the SSH hosts (spec §5.2 item 9). */
    override val docker = DockerHosts(mounts = ssh.takeIf { it.available })

    /** AWS profiles, their instances and buckets through the AWS CLI (spec §5.2 item 10). */
    override val aws = AwsProfiles(mounts = ssh.takeIf { it.available })

    override val git: GitStatusSource? = if (!ProcessSshRunner.has("git")) null else GitStatusSource { dir ->
        // GIT_OPTIONAL_LOCKS=0: looking must not write the index, or take its lock from a git the user runs meanwhile.
        fun git(vararg args: String) =
            ProcessSshRunner.run(listOf("git", "-C", dir) + args, 5_000, mapOf("GIT_OPTIONAL_LOCKS" to "0"))?.takeIf { it.exit == 0 }?.out
        val prefix = git("rev-parse", "--show-prefix")?.removeSuffix("\n") ?: return@GitStatusSource emptyMap()
        val status = git("status", "--porcelain", "-z", "--ignored", "--untracked-files=normal", "--", ".") ?: return@GitStatusSource emptyMap()
        GitMarks.parse(status, prefix)
    }

    /** Drives, and the mounted SSH hosts, so the location bar names the host and Up stops at its home folder. */
    override val volumes: VolumeSource = object : VolumeSource {
        override fun list(): List<Volume> = LinuxVolumes.list() + ssh.volumes()
        override fun canUnmount(v: Volume): Boolean = v.remoteHost || LinuxVolumes.canUnmount(v)
        override fun mount(v: Volume): String = LinuxVolumes.mount(v)
        override fun unmount(v: Volume) = if (v.remoteHost) ssh.unmount(v.label) else LinuxVolumes.unmount(v)
    }

    /** inotify, except on SSH hosts, where folders are listed again instead. */
    override val folderWatcher: FolderWatcher = ssh.watcher
    override val thermal: ThermalSource = HwmonThermal()
    override val driveReaders: DriveReaders = SysfsReaders()

    init {
        if (ssh.available) {
            thread(isDaemon = true, name = "ssh-stale") { ssh.cleanStale() }
            // Also on a kill: the mounts would outlive the app otherwise.
            Runtime.getRuntime().addShutdownHook(Thread(ssh::unmountAll, "ssh-unmount"))
        }
        Runtime.getRuntime().addShutdownHook(Thread(aws::close, "aws-sign-in"))
    }

    override fun hasStoragePermission(): Boolean = true

    override fun watchMounts(onChange: () -> Unit): AutoCloseable = LinuxVolumes.watch(onChange)

    override fun backgroundPlaybackSettings(): (() -> Unit)? = null

    override suspend fun trackCover(path: String, px: Int): ImageBitmap? = withContext(Dispatchers.IO) { trackPictures.cover(path, px) }

    private val trackPictures = TrackExtrasReader(DesktopTrackPictures)

    fun legacyCharset(): Charset = try {
        Charset.forName(settings.settings.value.textCharset.ifEmpty { TextDecode.defaultLegacyCharset() })
    } catch (e: IllegalArgumentException) {
        Charsets.ISO_8859_1
    }

    override fun clipboardFiles(): DroppedFiles? {
        val clip = Toolkit.getDefaultToolkit().systemClipboard
        val contents = clip.getContents(null)
        ArchivedSelection.pathsIn(contents)?.let { return ArchivedFiles(it) }
        // A cut in another window of this app: moved here, then the clipboard is emptied, which ends the cut there
        // too. One this window's own paste already took (it takes its cut first) finds its files gone.
        if ((contents as? FileSelection)?.cut == true) {
            val cut = (contents.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>().filter { it.exists() }
            return if (cut.isEmpty()) null else LocalFiles(cut.map { it.path }, move = true)
        }
        if (!clip.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) return null
        @Suppress("UNCHECKED_CAST")
        val files = clip.getData(DataFlavor.javaFileListFlavor) as List<File>
        // Cut in Dolphin: moved, as Dolphin itself would.
        return LocalFiles(files.map { it.path }, move = FileSelection.kdeCut(contents))
    }

    override fun clipboardHoldsCut(paths: List<String>): Boolean {
        // Only real files go on the clipboard ([DesktopPlatform.cutFiles]); a cut of archive entries is the app's own.
        val files = paths.filter { File(it).exists() }.toSet()
        if (files.isEmpty()) return true
        val contents = Toolkit.getDefaultToolkit().systemClipboard.getContents(null) as? FileSelection ?: return false
        return contents.cut && contents.files.map { it.path }.toSet() == files
    }
}

/**
 * Files of this computer, dropped or pasted: plain paths, copied or moved like the app's own. Ones already in the
 * folder are left alone; a [move] is a cut pasted from another window.
 */
class LocalFiles(private val paths: List<String>, private val move: Boolean = false) : DroppedFiles {
    override val count: Int get() = paths.size

    override val moves: Boolean get() = move

    override fun ownPaths(): List<String> = paths

    private fun toCopy(destDir: String): List<String> = paths.filter { File(it).parentFile?.canonicalPath != File(destDir).canonicalPath }

    override suspend fun bytes(destDir: String): Long = toCopy(destDir).sumOf { p -> File(p).walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    override suspend fun copyIn(destDir: String, onProgress: (index: Int, total: Int, name: String) -> Unit): FileOps.Result {
        val r = FileOps.transfer(toCopy(destDir), destDir, move = move, onProgress)
        if (move) withContext(Dispatchers.Main) { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(""), null) }
        return r
    }
}

/** Entries of one archive copied or dragged in this app ([ArchivedSelection]): unpacked into the folder they're pasted in. */
class ArchivedFiles(private val paths: List<String>) : DroppedFiles {
    override val count: Int get() = paths.size

    override fun ownPaths(): List<String>? = null

    override suspend fun bytes(destDir: String): Long = paths.sumOf { Archives.sizeOf(it) ?: 0L }

    override suspend fun copyIn(destDir: String, onProgress: (index: Int, total: Int, name: String) -> Unit): FileOps.Result =
        Archives.unpack(paths, File(destDir), onProgress)
}

/**
 * Drives, as Dolphin's *Devices*: the home folder, the file system, the partitions `lsblk` reports
 * (USB drives and cards also when not mounted, so a click mounts them), and other mounts under
 * /media/$USER, /run/media/$USER and /mnt. Mounting and unmounting go through `udisksctl`, which
 * needs no root for the user's own drives.
 */
object LinuxVolumes : VolumeSource {
    private val user = System.getProperty("user.name")
    private val roots = listOf("/media/$user", "/run/media/$user", "/mnt")

    /** A partition as `lsblk` lists it. */
    data class Block(
        val path: String,
        val parent: String?,
        val label: String?,
        val mountpoint: String?,
        val removable: Boolean,
        val hotplug: Boolean,
        val size: Long,
        val fstype: String?,
        val type: String,
        val model: String?,
    )

    override fun list(): List<Volume> {
        val home = File(System.getProperty("user.home"))
        val blocks = blocks()
        val fromBlocks = volumes(blocks) { File(it).let { f -> f.usableSpace to f.totalSpace } }
        val known = fromBlocks.map { it.path }.toSet()
        val mounted = mountPoints().filter { p -> p !in known && roots.any { p.startsWith("$it/") } }.map(::File)
        return listOf(volume(home, "Home", removable = false), volume(File("/"), "File system", removable = false)) +
            fromBlocks + mounted.filter { it.canRead() }.map { volume(it, it.name, removable = true) } + phones()
    }

    /** GNOME's gvfs folder, where it mounts phones and cameras (MTP, PTP) for every app. */
    private val gvfs: File by lazy {
        val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.startsWith("/") }
            ?: uid()?.let { "/run/user/$it" }
        File(runtime ?: "/nonexistent", "gvfs")
    }

    private fun uid(): String? = try {
        File("/proc/self/status").readLines().firstOrNull { it.startsWith("Uid:") }?.split(Regex("\\s+"))?.getOrNull(1)
    } catch (e: IOException) {
        null
    }

    /** Phones and cameras GNOME has mounted: plain folders, removed when unplugged, so no Unmount. */
    private fun phones(): List<Volume> =
        gvfs.listFiles().orEmpty().filter { it.isDirectory && phoneLabel(it.name) != null }.sortedBy { it.name }
            .map { Volume(it.path, phoneLabel(it.name)!!, removable = true, freeBytes = 0, totalBytes = 0, device = true) }

    /** `mtp:host=SAMSUNG_Android_R58M12345` → `SAMSUNG Android R58M12345`; null for other gvfs mounts (network shares). */
    fun phoneLabel(dir: String): String? {
        val scheme = dir.substringBefore(':')
        if (scheme != "mtp" && scheme != "gphoto2") return null
        val host = dir.substringAfter("host=", "").substringBefore(',')
        val name = java.net.URLDecoder.decode(host, Charsets.UTF_8).replace('_', ' ').trim()
        // Older gvfs names a camera by its USB port, `[usb:001,004]`.
        return name.takeIf { it.isNotEmpty() && !it.startsWith("[") } ?: if (scheme == "mtp") "Phone" else "Camera"
    }

    private fun volume(f: File, label: String, removable: Boolean) = Volume(f.path, label, removable, f.usableSpace, f.totalSpace)

    /**
     * The partitions worth showing: file systems other than swap, outside the system's own mount
     * points; unmounted ones only on removable drives. [space] gives free and total bytes of a folder.
     */
    fun volumes(blocks: List<Block>, space: (String) -> Pair<Long, Long>): List<Volume> {
        val parents = blocks.associateBy { it.path }
        return blocks.mapNotNull { b ->
            if (b.fstype == null || b.fstype == "swap" || b.type == "loop") return@mapNotNull null
            val drive = b.parent?.let(parents::get)
            val removable = b.removable || b.hotplug || drive?.removable == true || drive?.hotplug == true
            val label = b.label ?: drive?.model?.trim()?.takeIf { it.isNotEmpty() } ?: "${formatBytes(b.size)} drive"
            val mp = b.mountpoint
            when {
                mp == null -> if (removable) Volume(b.path, label, true, 0, b.size, blockDevice = b.path, mounted = false, ejectable = removable) else null
                isSystem(mp) -> null
                else -> space(mp).let { (free, total) -> Volume(mp, label, removable, free, total, blockDevice = b.path, ejectable = removable) }
            }
        }
    }

    private fun isSystem(mp: String) =
        mp == "/" || mp == "/home" || mp == "[SWAP]" || mp.startsWith("/boot") || mp == "/efi" || mp.startsWith("/snap") || mp.startsWith("/var/") || mp.startsWith("/usr")

    private fun formatBytes(n: Long): String {
        val gb = n / 1e9
        return if (gb >= 1) "%.0f GB".format(gb) else "%.0f MB".format(n / 1e6)
    }

    /** `lsblk -J -l` output, as [Block]s. */
    fun parseLsblk(json: String): List<Block> {
        val arr = JSONObject(json).optJSONArray("blockdevices") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            fun str(k: String) = o.optString(k).takeIf { !o.isNull(k) && it.isNotEmpty() }
            Block(
                path = o.getString("path"),
                parent = str("pkname")?.let { if (it.startsWith("/")) it else "/dev/$it" },
                label = str("label"),
                mountpoint = str("mountpoint"),
                removable = o.optBoolean("rm"),
                hotplug = o.optBoolean("hotplug"),
                size = o.optLong("size"),
                fstype = str("fstype"),
                type = o.optString("type"),
                model = str("model"),
            )
        }
    }

    private fun blocks(): List<Block> = try {
        val p = ProcessBuilder("lsblk", "-J", "-l", "-b", "-o", "PATH,PKNAME,LABEL,MOUNTPOINT,RM,HOTPLUG,SIZE,FSTYPE,TYPE,MODEL").start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() == 0) parseLsblk(out) else emptyList()
    } catch (e: IOException) {
        Log.w(TAG, "No lsblk", e)
        emptyList()
    } catch (e: org.json.JSONException) {
        Log.w(TAG, "lsblk output not understood", e)
        emptyList()
    }

    override fun canUnmount(v: Volume): Boolean = v.blockDevice != null && v.mounted && v.removable

    override fun mount(v: Volume): String {
        val dev = v.blockDevice ?: throw IOException("${v.label} isn't a drive")
        udisks("mount", "-b", dev)
        return blocks().firstOrNull { it.path == dev }?.mountpoint ?: throw IOException("${v.label} was mounted, but its folder wasn't found")
    }

    override fun unmount(v: Volume) {
        val dev = v.blockDevice ?: throw IOException("${v.label} isn't a drive")
        udisks("unmount", "-b", dev)
        if (!v.ejectable) return
        // The drive itself, once none of its partitions is mounted.
        val blocks = blocks()
        val drive = blocks.firstOrNull { it.path == dev }?.parent ?: dev
        if (blocks.none { it.parent == drive && it.mountpoint != null }) udisks("power-off", "-b", drive)
    }

    /** Runs `udisksctl`; its message on failure. */
    private fun udisks(vararg args: String) {
        val p = try {
            ProcessBuilder(listOf("udisksctl") + args).redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException("this needs udisksctl (the udisks2 package)", e)
        }
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() != 0) throw IOException(out.lineSequence().lastOrNull { it.isNotBlank() }?.removePrefix("Error ")?.take(200) ?: "udisksctl failed")
    }

    /** Mount points from /proc/self/mounts; spaces in them are written as `\040`. */
    private fun mountPoints(): List<String> = try {
        File("/proc/self/mounts").readLines().mapNotNull { it.split(' ').getOrNull(1)?.replace("\\040", " ") }
    } catch (e: IOException) {
        Log.w(TAG, "Can't read the mounts", e)
        emptyList()
    }

    /** Polls the mount table, gvfs and the plugged-in disks every 2 s: inotify doesn't report /proc changes. */
    fun watch(onChange: () -> Unit): AutoCloseable {
        val worker = thread(isDaemon = true, name = "mounts") {
            fun snapshot() = mountPoints() + phones().map { it.path } + File("/dev/disk/by-id").list().orEmpty().sorted()
            var last = snapshot()
            while (true) {
                try {
                    Thread.sleep(2_000)
                } catch (e: InterruptedException) {
                    return@thread
                }
                val now = snapshot()
                if (now != last) {
                    last = now
                    onChange()
                }
            }
        }
        return AutoCloseable { worker.interrupt() }
    }
}

/**
 * Drive temperatures from hwmon: `drivetemp` for SATA (the module must be loaded), `nvme` for NVMe.
 * A folder's drive is found through the mount table: its partition, the disk it's on (through
 * device-mapper for LUKS and LVM), then the hwmon whose device is that disk's. USB sticks and most
 * USB cases have no sensor. The limit is the drive's own `temp1_max`, else 5 °C under `temp1_crit`,
 * else 55 °C for a SATA drive and 70 °C for NVMe.
 */
class HwmonThermal(private val sys: File = File("/sys"), mounts: File = File("/proc/self/mounts")) : ThermalSource {
    private val disks = BlockDisks(sys, mounts)

    override fun read(root: String): Heat? {
        val disk = disks.of(root) ?: return null
        val hw = hwmonOf(disk) ?: return null
        val c = milli(File(hw, "temp1_input")) ?: return null
        val plausible = 30f..120f
        val limit = milli(File(hw, "temp1_max"))?.takeIf { it in plausible }
            ?: milli(File(hw, "temp1_crit"))?.takeIf { it in plausible }?.minus(5)
            ?: if (File(hw, "name").readText().trim() == "nvme") 70f else 55f
        return Heat(disk, c, warn = limit - 5, limit = limit, cool = limit - 10)
    }

    private fun hwmonOf(disk: String): File? {
        val device = File(sys, "block/$disk/device").takeIf { it.exists() }?.canonicalFile ?: return null
        // With NVMe multipath, a disk's device is its subsystem, which links to its controllers.
        val devices = setOf(device) + device.listFiles { f -> f.name.matches(Regex("nvme\\d+")) }.orEmpty().map { it.canonicalFile }
        return File(sys, "class/hwmon").listFiles().orEmpty().firstOrNull { hw ->
            File(hw, "name").takeIf { it.exists() }?.readText()?.trim() in setOf("drivetemp", "nvme") &&
                File(hw, "device").takeIf { it.exists() }?.canonicalFile in devices
        }
    }

    private fun milli(f: File): Float? = if (f.exists()) f.readText().trim().toLongOrNull()?.let { it / 1000f } else null
}

/** The disk a folder is on, from the mount table and sysfs: `sda`, `nvme0n1`; null for tmpfs, network shares and FUSE. */
class BlockDisks(private val sys: File = File("/sys"), private val mounts: File = File("/proc/self/mounts")) {
    fun of(root: String): String? = deviceOf(root)?.let(::diskOf)

    /** The partition [root] is mounted from: `nvme0n1p2`, `dm-0`, `sdb1`. */
    private fun deviceOf(root: String): String? {
        val mount = mounts.readLines().mapNotNull { line ->
            val f = line.split(' ')
            if (f.size < 2) null else unescape(f[0]) to unescape(f[1])
        }.filter { (_, mp) -> root == mp || root.startsWith(if (mp == "/") mp else "$mp/") }.maxByOrNull { it.second.length }
        // tmpfs, network shares, FUSE: no drive.
        return mount?.first?.takeIf { it.startsWith("/dev/") }?.let { File(it).canonicalFile.name }
    }

    // The mount table writes spaces, tabs and backslashes in octal: `\040`.
    private fun unescape(s: String) = s.replace(Regex("""\\([0-7]{3})""")) { it.groupValues[1].toInt(8).toChar().toString() }

    /** Through partitions and device-mapper (LUKS, LVM) down to the disk. */
    private fun diskOf(name: String): String? {
        val block = File(sys, "class/block/$name")
        if (!block.exists()) return null
        File(block, "slaves").listFiles()?.firstOrNull()?.let { return diskOf(it.name) }
        return if (File(block, "partition").exists()) block.canonicalFile.parentFile.name else name
    }
}

/**
 * Folders read at once for the disk usage view: half the cores, 2 to 4, on an SSD inside the computer;
 * 1 on a spinning disk, a USB drive, a card, or anything without a disk (network shares, FUSE), where
 * more readers only make it seek.
 */
class SysfsReaders(private val sys: File = File("/sys"), mounts: File = File("/proc/self/mounts")) : DriveReaders {
    private val disks = BlockDisks(sys, mounts)

    override fun of(drive: String): Int {
        val disk = try {
            disks.of(drive)
        } catch (e: java.io.IOException) {
            com.mediaviewer.platform.Log.w("SysfsReaders", "Can't find the disk of $drive", e)
            null
        } ?: return 1
        val queue = File(sys, "block/$disk")
        fun flag(name: String) = File(queue, name).takeIf { it.exists() }?.readText()?.trim() == "1"
        val usb = "/usb" in queue.canonicalPath
        if (flag("queue/rotational") || flag("removable") || usb) return 1
        return (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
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

/** No MTP devices of the app's own: GNOME mounts phones and cameras as folders, which [LinuxVolumes] lists (spec §4.2). */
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

