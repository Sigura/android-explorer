package com.mediaviewer.data.fs

import com.mediaviewer.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.TreeSet

/** How many folders of a drive may be read at once: 1 for a spinning disk, a stick or a card, where more only seek; more for an SSD. */
fun interface DriveReaders {
    fun of(drive: String): Int
}

/**
 * Sizes of folders with everything in them, for the disk usage view (owner, 2026-12-29). Folders are
 * read on threads of their own, at the lowest priority, a few per drive at most ([readers]); a drive
 * that an operation writes to waits for it, and a hot one is read slower, or not at all past its limit.
 * The folder on screen ([show]) and what is in it go first. Only folders are kept, not files.
 *
 * Symlinks aren't followed, other file systems mounted inside aren't entered, and a file with several
 * hard links counts once (where the platform tells, `unix` attributes).
 */
class FolderSizes(
    @Volatile var readers: DriveReaders = DriveReaders { 1 },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Size(val bytes: Long, val files: Long, val done: Boolean)

    private class Node(val path: String, var parent: Node?, val dev: Any?) {
        /** Files directly in it. */
        var own = 0L
        var ownFiles = 0L
        /** The whole tree as far as it has been read. */
        var bytes = 0L
        var files = 0L
        /** Folders of the tree not read yet, itself included: done at 0. */
        var left = 1
        var listed = false
        /** The folder's modified time when it was read: a change to its own entries changes it. */
        var mtime = 0L
        val children = HashMap<String, Node>()
    }

    private class Heat(var readMs: Long? = null, var warm: Boolean = false, var hot: Boolean = false)

    private val lock = Any()
    /** One write of [store] at a time; taken before [lock], never inside it. */
    private val saveLock = Any()
    private val nodes = HashMap<String, Node>()
    /** Folders waiting to be read, by drive; sorted by path, so a folder's tree is one range. */
    private val pending = HashMap<String, TreeSet<String>>()
    private val running = HashMap<String, Int>()
    private val heat = HashMap<String, Heat>()
    /** Hard-linked files counted already, as `dev:ino`, with the folder they are counted in. */
    private val links = HashMap<String, String>()
    private var focus: String? = null
    @Volatile private var on = false
    @Volatile private var tickMs = 0L

    /** Where the counts are kept between runs: written each time reading stops, read by [load]. */
    @Volatile private var store: File? = null

    /** Drive temperatures; null: reading never slows down for heat. */
    @Volatile var thermal: ThermalSource? = null

    private val _version = MutableStateFlow(0L)

    /** Goes up as sizes change, at most every [TICK_MS] while folders are read. */
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Starts reading what waits, or ([on] false) stops after the folders being read; what was counted stays. */
    private var users = 0

    /**
     * A window turns its disk usage view on or ([on] false) off: reading goes on while any window has it
     * on, so turning it off in one Linux window doesn't stop the count another one shows.
     */
    fun use(on: Boolean) {
        val any = synchronized(lock) {
            users = (users + if (on) 1 else -1).coerceAtLeast(0)
            users > 0
        }
        enable(any)
    }

    fun enable(on: Boolean) {
        val drives = synchronized(lock) {
            this.on = on
            if (on) pending.filterValues { it.isNotEmpty() }.keys.toList() else emptyList()
        }
        drives.forEach(::spawn)
        // Turned off (the last window closing, too): a save waiting for its 30 s is written now.
        if (!on && saveQueued) Thread({ save() }, "folder sizes save").apply { isDaemon = true }.start()
    }

    /**
     * The folder on screen: it is read first if it isn't known, and its tree goes before others. Known,
     * it and its folders are read again where their modified time changed: their own entries only.
     */
    fun show(path: String) {
        val known = synchronized(lock) {
            focus = path
            nodes[path]?.let { n -> listOf(n) + n.children.values }
        }
        if (known == null) {
            synchronized(lock) {
                if (nodes[path] == null) {
                    val parent = nodes[File(path).parent ?: ""]?.takeIf { it.listed }
                    val node = Node(path, null, devOf(Paths.get(path)))
                    nodes[path] = node
                    if (parent != null) attach(parent, File(path).name, node)
                    queue(path)
                }
            }
        } else {
            // Off the lock: a stat each, on the caller's thread, as the listing on screen did a moment ago.
            val stale = known.filter { it.listed && mtimeOf(it.path) != it.mtime }.map { it.path }
            synchronized(lock) { stale.filter { it in nodes }.forEach(::queue) }
        }
        spawnAll()
    }

    /**
     * [paths] were written, moved, renamed or deleted (by the app, or as the folder watcher saw): the
     * folders they are in are read again, and a folder among them too. Only those folders' own entries
     * are read; sizes change up their parents.
     */
    fun changed(paths: List<String>) {
        synchronized(lock) {
            for (p in paths) {
                File(p).parent?.takeIf { nodes[it]?.listed == true }?.let(::queue)
                if (nodes[p]?.listed == true) queue(p)
            }
        }
        spawnAll()
    }

    /**
     * Takes the counts kept in [file] from an earlier run, and keeps them there from now on. They are
     * checked as folders are shown again ([show]): a folder whose modified time changed is read again.
     * Blocking.
     */
    fun load(file: File) {
        // Held through the read and the merge: a save meanwhile would write over the file with less.
        synchronized(saveLock) { loadLocked(file) }
        tick(force = true)
    }

    private fun loadLocked(file: File) {
        // Another window of this run loaded it already.
        if (store == file) return
        store = file
        if (!file.exists()) return
        val read = try {
            java.io.DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != STORE_VERSION) return
                List(input.readInt()) {
                    val n = Node(input.readUTF(), null, input.readLong().takeIf { it != NO_DEV })
                    n.own = input.readLong()
                    n.ownFiles = input.readLong()
                    n.mtime = input.readLong()
                    n.listed = input.readBoolean()
                    n
                }
            }
        } catch (e: IOException) {
            Log.w("FolderSizes", "Can't read the kept folder sizes from $file", e)
            return
        }
        synchronized(lock) {
            val fresh = read.filter { it.path !in nodes }
            fresh.forEach { nodes[it.path] = it }
            for (n in fresh) {
                n.bytes = n.own
                n.files = n.ownFiles
                n.left = if (n.listed) 0 else 1
                if (!n.listed) queue(n.path)
            }
            // The deepest first, so each folder's tree is summed before it is added to its parent.
            for (n in fresh.sortedByDescending { p -> p.path.count { it == '/' } }) {
                val parent = nodes[File(n.path).parent ?: continue]?.takeIf { it.listed } ?: continue
                n.parent = parent
                parent.children[File(n.path).name] = n
                add(parent, n.bytes, n.files, n.left)
            }
        }
    }

    @Volatile private var savedMs: Long? = null
    @Volatile private var saveQueued = false

    /**
     * [save] now, or at most once every [SAVE_MS]: with the view on, every finished copy reads a folder
     * again, and the whole cache would be written each time.
     */
    private fun saveSoon() {
        val wait = savedMs?.let { SAVE_MS - (clock() - it) } ?: 0
        if (wait <= 0) {
            savedMs = clock()
            save()
            return
        }
        synchronized(saveLock) {
            if (saveQueued) return
            saveQueued = true
        }
        Thread({
            Thread.sleep(wait)
            synchronized(saveLock) { saveQueued = false }
            savedMs = clock()
            save()
        }, "folder sizes save").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private class Saved(val path: String, val dev: Long, val own: Long, val files: Long, val mtime: Long, val listed: Boolean)

    private fun save(): Unit = synchronized(saveLock) {
        val file = store ?: return
        val all = synchronized(lock) { nodes.values.map { Saved(it.path, it.dev as? Long ?: NO_DEV, it.own, it.ownFiles, it.mtime, it.listed) } }
        val tmp = File(file.path + ".part")
        try {
            java.io.DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(STORE_VERSION)
                out.writeInt(all.size)
                for (r in all) {
                    out.writeUTF(r.path)
                    out.writeLong(r.dev)
                    out.writeLong(r.own)
                    out.writeLong(r.files)
                    out.writeLong(r.mtime)
                    out.writeBoolean(r.listed)
                }
            }
            if (!tmp.renameTo(file)) throw IOException("Can't rename $tmp")
        } catch (e: IOException) {
            Log.w("FolderSizes", "Can't keep the folder sizes in $file", e)
            tmp.delete()
        }
    }

    fun size(path: String): Size? = synchronized(lock) { nodes[path]?.let { Size(it.bytes, it.files, it.left == 0) } }

    /** True when nothing waits or is being read; for tests. */
    fun idle(): Boolean = synchronized(lock) { pending.values.all { it.isEmpty() } && running.values.all { it == 0 } }

    private fun nodeDrive(path: String) = Volumes.driveOf(path)

    private fun queue(path: String) {
        pending.getOrPut(nodeDrive(path)) { TreeSet() }.add(path)
    }

    /** [child] goes under [parent] as [name], with what was counted of it. */
    private fun attach(parent: Node, name: String, child: Node) {
        child.parent = parent
        parent.children[name] = child
        add(parent, child.bytes, child.files, child.left)
    }

    private fun add(from: Node, bytes: Long, files: Long, left: Int) {
        var n: Node? = from
        while (n != null) {
            n.bytes += bytes
            n.files += files
            n.left += left
            n = n.parent
        }
    }

    private fun spawnAll() {
        synchronized(lock) { pending.filterValues { it.isNotEmpty() }.keys.toList() }.forEach(::spawn)
    }

    private fun spawn(drive: String) {
        val start = synchronized(lock) {
            val want = minOf(readers.of(drive).coerceAtLeast(1), pending[drive]?.size ?: 0)
            val now = running[drive] ?: 0
            if (!on || now >= want) 0 else (want - now).also { running[drive] = want }
        }
        repeat(start) {
            Thread({ work(drive) }, "folder sizes $drive").apply {
                isDaemon = true
                // On Android this is nice 19, the background level; the JVM on Linux ignores it without root.
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    private fun work(drive: String) {
        try {
            while (true) {
                pace(drive)
                val path = synchronized(lock) { if (on) take(drive) else null } ?: break
                read(path)
                tick(force = false)
                // The folder's subfolders wait now: more readers may start, on this drive or another.
                spawnAll()
            }
        } finally {
            val last = synchronized(lock) {
                running[drive] = (running[drive] ?: 1) - 1
                running.values.all { it == 0 }
            }
            tick(force = true)
            if (last) saveSoon()
        }
    }

    /** The next folder of [drive]: the one on screen, else the first in its tree, else the first of all. */
    private fun take(drive: String): String? {
        val set = pending[drive] ?: return null
        val f = focus
        if (f != null) {
            if (set.remove(f)) return f
            set.ceiling("$f/")?.takeIf { it.startsWith("$f/") }?.let { set.remove(it); return it }
        }
        return set.pollFirst()
    }

    private fun tick(force: Boolean) {
        val now = clock()
        if (!force && now - tickMs < TICK_MS) return
        tickMs = now
        _version.value++
    }

    /** Waits while an operation writes to [drive], and while it is past its heat limit; slows down while it is warm. */
    private fun pace(drive: String) {
        while (on && FileOperations.ops.value.any { it.drive == drive && it.state == FileOperations.State.RUNNING && !it.queued }) {
            Thread.sleep(OPERATION_WAIT_MS)
        }
        while (true) {
            val h = readHeat(drive) ?: return
            if (!h.hot) {
                if (h.warm) Thread.sleep(WARM_PAUSE_MS)
                return
            }
            if (!on) return
            Thread.sleep(OPERATION_WAIT_MS)
        }
    }

    private fun readHeat(drive: String): Heat? {
        val source = thermal ?: return null
        val h = synchronized(lock) { heat.getOrPut(drive) { Heat() } }
        synchronized(h) {
            val now = clock()
            h.readMs?.let { if (now - it < FileOperations.HEAT_POLL_MS) return h }
            h.readMs = now
            val t = try {
                source.read(drive)
            } catch (e: IOException) {
                Log.w("FolderSizes", "Can't read the temperature of $drive", e)
                null
            }
            if (t == null) {
                h.warm = false
                h.hot = false
            } else {
                h.hot = t.value >= t.limit || h.hot && t.value > t.cool
                h.warm = t.value >= t.warn
            }
            return h
        }
    }

    private class Listing(val own: Long, val files: Long, val dirs: Map<String, Any?>, val mtime: Long)

    /** Reads [path]'s own entries and puts them in the tree: files into its size, new folders in the queue, gone ones out. */
    private fun read(path: String) {
        val listing = list(path)
        synchronized(lock) {
            val node = nodes[path] ?: return
            apply(node, listing)
        }
    }

    private fun apply(node: Node, l: Listing?) {
        val wasListed = node.listed
        node.listed = true
        if (l == null) {
            // Unreadable (no permission, gone): counted as empty, so its parent can be done.
            if (!wasListed) add(node, 0, 0, -1)
            return
        }
        add(node, l.own - node.own, l.files - node.ownFiles, if (wasListed) 0 else -1)
        node.own = l.own
        node.ownFiles = l.files
        node.mtime = l.mtime
        for (name in node.children.keys - l.dirs.keys) drop(node.children.getValue(name))
        for ((name, dev) in l.dirs) {
            if (name in node.children) continue
            val childPath = if (node.path == "/") "/$name" else "${node.path}/$name"
            // A folder read before its parent (opened first, then Up): it joins with what it has.
            val known = nodes[childPath]
            if (known != null && known.parent == null) {
                attach(node, name, known)
                continue
            }
            val child = Node(childPath, null, dev)
            nodes[childPath] = child
            attach(node, name, child)
            queue(childPath)
        }
    }

    /** Takes [node] and its tree out of the counts, the cache and the queue. */
    private fun drop(node: Node) {
        node.parent?.let { p ->
            p.children.values.remove(node)
            add(p, -node.bytes, -node.files, -node.left)
        }
        val gone = HashSet<String>()
        val stack = ArrayDeque(listOf(node))
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            gone += n.path
            nodes.remove(n.path)
            pending[nodeDrive(n.path)]?.remove(n.path)
            stack.addAll(n.children.values)
        }
        if (links.isNotEmpty()) links.values.removeAll(gone)
    }

    private fun list(path: String): Listing? {
        val dir = Paths.get(path)
        val parentDev = synchronized(lock) { nodes[path]?.dev }
        var own = 0L
        var files = 0L
        val dirs = HashMap<String, Any?>()
        try {
            val mtime = Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toMillis()
            Files.newDirectoryStream(dir).use { stream ->
                for (p in stream) {
                    val e = try {
                        entry(p)
                    } catch (e: IOException) {
                        // Gone between the listing and the look at it, or not readable: not counted.
                        continue
                    }
                    when {
                        e.dir -> if (parentDev == null || e.dev == null || e.dev == parentDev) dirs[p.fileName.toString()] = e.dev
                        e.file -> {
                            if (e.link == null || synchronized(lock) { links.getOrPut(e.link) { path } == path }) {
                                own += e.size
                                files++
                            }
                        }
                    }
                }
            }
            return Listing(own, files, dirs, mtime)
        } catch (e: IOException) {
            Log.w("FolderSizes", "Can't read $path", e)
            return null
        } catch (e: SecurityException) {
            Log.w("FolderSizes", "Can't read $path", e)
            return null
        }
    }

    private class Entry(val dir: Boolean, val file: Boolean, val size: Long, val dev: Any?, val link: String?)

    private fun entry(p: Path): Entry {
        if (!UNIX) {
            val a = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            return Entry(a.isDirectory, a.isRegularFile, a.size(), null, null)
        }
        val a = Files.readAttributes(p, "unix:isDirectory,isRegularFile,size,dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
        val dev = a["dev"]
        val link = if ((a["nlink"] as? Int ?: 1) > 1 && a["isRegularFile"] == true) "$dev:${a["ino"]}" else null
        return Entry(a["isDirectory"] == true, a["isRegularFile"] == true, a["size"] as Long, dev, link)
    }

    private fun mtimeOf(path: String): Long = try {
        Files.getLastModifiedTime(Paths.get(path), LinkOption.NOFOLLOW_LINKS).toMillis()
    } catch (e: IOException) {
        // Gone: read again, so it leaves the tree.
        -1
    }

    private fun devOf(p: Path): Any? = if (!UNIX) null else try {
        Files.getAttribute(p, "unix:dev", LinkOption.NOFOLLOW_LINKS)
    } catch (e: IOException) {
        null
    }

    companion object {
        /** One for the app: every window shows the same counts. */
        val shared = FolderSizes()

        const val TICK_MS = 150L
        /** The cache is written at most this often. */
        const val SAVE_MS = 30_000L
        /** How often a drive an operation writes to, or a hot one, is looked at again. */
        const val OPERATION_WAIT_MS = 500L
        /** The pause after each folder while the drive is warm. */
        const val WARM_PAUSE_MS = 50L

        private val UNIX = "unix" in FileSystems.getDefault().supportedFileAttributeViews()
        private const val STORE_VERSION = 1
        private const val NO_DEV = Long.MIN_VALUE
    }
}
