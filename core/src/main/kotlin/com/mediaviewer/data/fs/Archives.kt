package com.mediaviewer.data.fs

import com.github.junrar.Archive as RarArchive
import com.mediaviewer.data.fs.FolderScanner.Event
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.platform.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import com.mediaviewer.data.thumbs.DocCovers
import com.mediaviewer.domain.NaturalOrder

/**
 * Archives open like folders (todo §14.1); all but RAR can be changed (§14.12). A path inside one is the archive's own path
 * followed by the entry's: `/Download/trip.zip/day 1/IMG_1.jpg`, so breadcrumbs, Up and recent folders
 * need nothing of their own. The format comes from the first bytes, not the name. An archive's list of
 * entries is read once and kept; previews read single entries, up to [PREVIEW_MAX] bytes; the slideshow
 * and other apps get entries unpacked into [cacheDir].
 */
object Archives {
    enum class Format { ZIP, SEVEN_Z, RAR, TAR, TAR_GZ, TAR_XZ, TAR_BZ2 }

    /** One entry: its path inside the archive (no leading or trailing `/`). */
    class Item(val name: String, val dir: Boolean, val size: Long, val mtime: Long)

    private class Index(val format: Format, val length: Long, val modified: Long, val items: Map<String, Item>, val children: Map<String, List<Item>>)

    /** Where entries are unpacked for the slideshow and other apps; set by the app at start. */
    @Volatile var cacheDir: File? = null

    /** Previews read entries up to this size; larger pictures keep their icon. */
    const val PREVIEW_MAX = 24L * 1024 * 1024

    /** Entries listed at most: a bigger archive is cut there rather than filling the memory. */
    private const val MAX_ITEMS = 200_000

    /** Archives with their unpacked entries kept in [cacheDir]; the oldest are removed beyond this. */
    private const val KEPT_ARCHIVES = 8

    private val indexes = object : LinkedHashMap<String, Index>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Index>) = size > 8
    }

    /** Archives listed this run: inside paths are recognised without touching the disk. */
    private val known: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** A file whose content is a supported archive, from its first bytes. Never throws. */
    fun formatOf(file: File): Format? {
        val h = ByteArray(512)
        val n = try {
            RandomAccessFile(file, "r").use { it.read(h) }
        } catch (e: IOException) {
            return null
        }
        if (n < 6) return null
        fun u(i: Int) = h[i].toInt() and 0xff
        fun at(off: Int, s: String) = n >= off + s.length && s.indices.all { h[off + it] == s[it].code.toByte() }
        return when {
            at(0, "PK") && (u(2) == 3 && u(3) == 4 || u(2) == 5 && u(3) == 6) -> Format.ZIP
            at(0, "7z") && u(2) == 0xBC && u(3) == 0xAF && u(4) == 0x27 && u(5) == 0x1C -> Format.SEVEN_Z
            at(0, "Rar!") && u(4) == 0x1A && u(5) == 0x07 -> Format.RAR
            at(257, "ustar") -> Format.TAR
            // A compressed stream is an archive only when a tar is inside.
            u(0) == 0x1F && u(1) == 0x8B -> Format.TAR_GZ.takeIf { tarInside(file, it) }
            u(0) == 0xFD && at(1, "7zXZ") -> Format.TAR_XZ.takeIf { tarInside(file, it) }
            at(0, "BZh") -> Format.TAR_BZ2.takeIf { tarInside(file, it) }
            else -> null
        }
    }

    private fun tarInside(file: File, format: Format): Boolean = try {
        decompressed(file, format).use { s ->
            val h = s.readNBytes(512)
            h.size >= 262 && String(h, 257, 5, Charsets.US_ASCII) == "ustar"
        }
    } catch (e: IOException) {
        false
    }

    private fun decompressed(file: File, format: Format): InputStream {
        val raw = BufferedInputStream(file.inputStream(), 64 * 1024)
        return try {
            when (format) {
                Format.TAR -> raw
                Format.TAR_GZ -> GzipCompressorInputStream(raw, true)
                Format.TAR_XZ -> XZCompressorInputStream(raw)
                Format.TAR_BZ2 -> BZip2CompressorInputStream(raw)
                else -> throw IOException("not a tar")
            }
        } catch (e: IOException) {
            raw.close()
            throw e
        }
    }

    /** An archive in the folder view: opened as a folder when its content is one this app reads. */
    fun isArchive(e: FileEntry): Boolean = e.type == MediaType.OTHER && e.other == OtherKind.ARCHIVE

    /**
     * Splits a path inside an archive into the archive file and the entry path ("" for its root); null for a
     * path outside any archive. A plain folder costs one `isDirectory`.
     */
    fun split(path: String): Pair<String, String>? {
        if (path.isEmpty() || path.contains("://")) return null
        var cut = path.length
        while (cut > 0) {
            val head = path.substring(0, cut)
            if (head in known) return head to path.substring(cut).trimStart('/')
            val f = File(head)
            if (f.isDirectory) return null
            if (f.isFile) return if (formatOf(f) != null) head.also { known += it } to path.substring(cut).trimStart('/') else null
            cut = head.lastIndexOf('/')
        }
        return null
    }

    /** Inside (or the root of) an archive listed this run; no disk access, for the thumbnail and file paths. */
    fun isKnown(path: String): Boolean {
        if (path in known) return true
        var cut = path.lastIndexOf('/')
        while (cut > 0) {
            if (path.substring(0, cut) in known) return true
            cut = path.lastIndexOf('/', cut - 1)
        }
        return false
    }

    /** Inside an archive listed this run, not the archive itself. */
    fun isInside(path: String): Boolean = path !in known && isKnown(path)

    private fun index(archive: String): Index {
        val f = File(archive)
        synchronized(indexes) {
            indexes[archive]?.let { if (it.length == f.length() && it.modified == f.lastModified()) return it }
        }
        val format = formatOf(f) ?: throw IOException("Not an archive this app can read")
        val raw = ArrayList<Item>()
        fun add(name: String, dir: Boolean, size: Long, mtime: Long) {
            val n = clean(name) ?: return
            if (raw.size < MAX_ITEMS) raw += Item(n, dir, size.coerceAtLeast(0), mtime)
        }
        when (format) {
            Format.ZIP -> ZipFile.builder().setFile(f).get().use { z ->
                for (e in z.entries) add(e.name, e.isDirectory, e.size, e.time)
            }
            Format.SEVEN_Z -> SevenZFile.builder().setFile(f).get().use { z ->
                for (e in z.entries) add(e.name, e.isDirectory, e.size, if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L)
            }
            Format.RAR -> rar(f) { r -> for (h in r.fileHeaders) add(h.fileName, h.isDirectory, h.fullUnpackSize, h.mTime?.time ?: 0L) }
            else -> TarArchiveInputStream(decompressed(f, format)).use { t ->
                while (true) {
                    val e = t.nextEntry ?: break
                    add(e.name, e.isDirectory, e.size, e.modTime.time)
                }
            }
        }
        val items = LinkedHashMap<String, Item>()
        for (i in raw) items[i.name] = i
        // Folders that only appear in their files' paths.
        for (i in raw) {
            var p = i.name.substringBeforeLast('/', "")
            while (p.isNotEmpty() && p !in items) {
                items[p] = Item(p, true, 0, i.mtime)
                p = p.substringBeforeLast('/', "")
            }
        }
        val children = items.values.groupBy { it.name.substringBeforeLast('/', "") }
        val index = Index(format, f.length(), f.lastModified(), items, children)
        synchronized(indexes) { indexes[archive] = index }
        known += archive
        return index
    }

    /** `a\b`, `./a/b/`, `/a//b` → `a/b`; entries that climb out (`../`) are left out. */
    internal fun clean(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || ".." in parts) return null
        return parts.joinToString("/")
    }

    private inline fun <T> rar(f: File, use: (RarArchive) -> T): T {
        val r = try {
            RarArchive(f)
        } catch (e: Exception) {
            // junrar throws its own checked exceptions, and RAR 5 archives it can't read.
            throw IOException(e.message ?: "Can't read ${f.name}", e)
        }
        return r.use(use)
    }

    /** The folder view's listing of [path], an archive or a folder in one ([com.mediaviewer.data.fs.FolderListing]). */
    fun scan(path: String, showHidden: Boolean): Flow<Event> = flow {
        val (archive, inner) = split(path) ?: return@flow emit(Event.Failed("Not an archive"))
        val index = try {
            index(archive)
        } catch (e: Exception) {
            Log.w(TAG, "Can't read $archive", e)
            return@flow emit(Event.Failed(e.message ?: "Can't read the archive"))
        }
        val list = index.children[inner].orEmpty()
            .filter { showHidden || !it.name.substringAfterLast('/').startsWith(".") }
            .map { entryOf(archive, it) }
        emit(Event.Batch(list))
    }

    private fun entryOf(archive: String, i: Item): FileEntry {
        val name = i.name.substringAfterLast('/')
        val path = "$archive/${i.name}"
        if (i.dir) return FileEntry(path, name, MediaType.FOLDER, 0, i.mtime)
        val kind = FileTypes.byExtension(name) ?: FileTypes.Kind(MediaType.OTHER, OtherKind.UNKNOWN)
        return FileEntry(path, name, kind.type, i.size, i.mtime, kind.other)
    }

    /**
     * A folder in an archive (or its root) for a tile's collage: up to 8 pictures small enough to read,
     * and how many items it holds. Null when it can't be read.
     */
    fun folderPreview(path: String): Pair<List<FileEntry>, Int>? {
        val (archive, inner) = split(path) ?: return null
        val index = try {
            index(archive)
        } catch (e: Exception) {
            return null
        }
        val items = index.children[inner].orEmpty()
        val pictures = items.asSequence().filter { !it.dir && it.size in 1..PREVIEW_MAX }
            .map { entryOf(archive, it) }.filter { it.type == MediaType.IMAGE }.take(8).toList()
        return pictures to items.size
    }

    /** A row of [tree]: an entry, how deep it is (0 = at the top) and its size, a folder's being all it holds. */
    class TreeRow(val item: Item, val depth: Int, val size: Long)

    /**
     * Everything in [archive] as a tree for the information panel: each folder followed by what it holds, folders
     * first, then by name; at most [max] rows. Null when it can't be read.
     */
    fun tree(archive: String, max: Int = 20_000): List<TreeRow>? {
        val index = try {
            index(archive)
        } catch (e: Exception) {
            Log.w(TAG, "Can't read $archive", e)
            return null
        }
        val sizes = HashMap<String, Long>()
        for (i in index.items.values) {
            if (i.dir) continue
            var p = i.name.substringBeforeLast('/', "")
            while (p.isNotEmpty()) {
                sizes[p] = (sizes[p] ?: 0L) + i.size
                p = p.substringBeforeLast('/', "")
            }
        }
        val order = compareBy<Item>({ !it.dir }, { it.name.substringAfterLast('/').lowercase() })
        val out = ArrayList<TreeRow>()
        fun walk(dir: String, depth: Int) {
            for (i in index.children[dir].orEmpty().sortedWith(order)) {
                if (out.size >= max) return
                out += TreeRow(i, depth, if (i.dir) sizes[i.name] ?: 0L else i.size)
                if (i.dir) walk(i.name, depth + 1)
            }
        }
        walk("", 0)
        return out
    }

    /**
     * A comic book's cover (CBR, or a CBZ that is really a RAR or 7z): the first picture in natural order,
     * folders inside counting by their full path, as [com.mediaviewer.data.thumbs.DocCovers.cbzCover]. Null when there is none.
     */
    fun comicCover(archive: String): ByteArray? {
        if (split(archive)?.second != "") return null
        val first = index(archive).items.values
            .filter { !it.dir && it.size in 1..PREVIEW_MAX && DocCovers.isImage(it.name) && !it.name.startsWith("__MACOSX/") && !it.name.substringAfterLast('/').startsWith(".") }
            .minWithOrNull { a, b -> NaturalOrder.compare(a.name, b.name) } ?: return null
        return read("$archive/${first.name}")
    }

    /** The bytes of a file in an archive, if it is at most [max] bytes; null otherwise. */
    fun read(path: String, max: Long = PREVIEW_MAX): ByteArray? {
        val (archive, inner) = split(path) ?: return null
        val item = index(archive).items[inner]?.takeIf { !it.dir && it.size <= max } ?: return null
        val out = ByteArrayOutputStream(item.size.toInt().coerceAtLeast(32))
        copyEntry(archive, inner, out, max)
        return out.toByteArray()
    }

    /**
     * The entry unpacked into [cacheDir], for the slideshow and other apps; kept while the archive is
     * unchanged. Throws when it can't be.
     */
    fun extract(path: String): File {
        val (archive, inner) = split(path) ?: throw IOException("Not in an archive")
        val index = index(archive)
        val item = index.items[inner]?.takeIf { !it.dir } ?: throw IOException("Not in the archive: $inner")
        val root = File(cacheDir ?: throw IOException("No cache folder"), "archives")
        val dir = File(root, key(archive, index))
        val out = File(dir, inner)
        if (out.isFile && out.length() == item.size) return out
        if (!dir.isDirectory) prune(root)
        out.parentFile?.mkdirs()
        // Its own temporary file: the slideshow and Open with… may unpack the same entry at once.
        val part = File.createTempFile(out.name.take(40).padEnd(3, '_'), ".part", out.parentFile)
        try {
            part.outputStream().buffered().use { copyEntry(archive, inner, it, Long.MAX_VALUE) }
            if (!part.renameTo(out)) throw IOException("Can't write ${out.path}")
        } finally {
            part.delete()
        }
        dir.setLastModified(System.currentTimeMillis())
        return out
    }

    /**
     * *Copy to…* out of an archive (todo §14.12): the entries [paths] (folders with what is in them) of
     * one archive, unpacked into [destDir] in one pass over it. Name clashes get ` (1)`, as in
     * [FileOps.transfer]. Stop between files removes the file being written; what is done stays.
     * [onUnpacked] gets each source and where it went, once all of it is out.
     */
    suspend fun unpack(
        paths: List<String>,
        destDir: File,
        onProgress: (index: Int, total: Int, name: String) -> Unit,
        onUnpacked: (source: String, target: File) -> Unit = { _, _ -> },
    ): FileOps.Result {
        val parts = paths.map { split(it) ?: throw IOException("Not in an archive: $it") }
        val archive = parts.first().first
        if (parts.any { it.first != archive || it.second.isEmpty() }) throw IOException("Not all in one archive")
        val job = coroutineContext[Job]
        val index = index(archive)
        val failed = ArrayList<Pair<String, String>>()
        // Entry → file, and entry → the source it belongs to.
        val wanted = LinkedHashMap<String, File>()
        val owner = HashMap<String, String>()
        val roots = LinkedHashMap<String, File>()
        for ((path, inner) in paths.zip(parts.map { it.second })) {
            val item = index.items[inner]
            if (item == null) {
                failed += path to "gone from the archive"
                continue
            }
            // A name that is taken is merged into: a folder takes the entries, a file is replaced (owner, 2027-01-02).
            val root = File(destDir, inner.substringAfterLast('/'))
            if (root.exists() && root.isDirectory != item.dir) {
                failed += path to if (root.isDirectory) "a folder of that name is in the way" else "a file of that name is in the way"
                continue
            }
            roots[path] = root
            if (!item.dir) {
                wanted[inner] = root
                owner[inner] = path
                continue
            }
            if (!root.isDirectory && !root.mkdirs()) {
                failed += path to "can't create ${root.name}"
                roots -= path
                continue
            }
            for (i in index.items.values) {
                if (!i.name.startsWith("$inner/")) continue
                val f = File(root, i.name.removePrefix("$inner/"))
                if (i.dir) f.mkdirs() else {
                    wanted[i.name] = f
                    owner[i.name] = path
                }
            }
        }
        val bad = HashSet<String>()
        var n = 0
        val total = wanted.size
        val op = FileOperations.current()
        if (wanted.isNotEmpty()) eachEntry(archive, wanted.keys) { inner, input ->
            job?.ensureActive()
            op?.holdWhilePaused(job)
            job?.ensureActive()
            val out = wanted.getValue(inner)
            onProgress(n++, total, out.name)
            try {
                out.parentFile?.mkdirs()
                SyncedFileOutput(out, op).buffered().use { copy(input, it, Long.MAX_VALUE) }
                op?.addBytes(out.length())
            } catch (e: Exception) {
                out.delete()
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Can't unpack $inner", e)
                if (bad.add(owner.getValue(inner))) failed += owner.getValue(inner) to (e.message ?: e.javaClass.simpleName)
            }
            wanted.remove(inner)
        }
        // What the pass never met (a changed archive) counts against its source.
        for (inner in wanted.keys) if (bad.add(owner.getValue(inner))) failed += owner.getValue(inner) to "not found in the archive"
        var done = 0
        for ((path, root) in roots) {
            if (path in bad) continue
            done++
            FileChanges.changed(root.path)
            onUnpacked(path, root)
        }
        return FileOps.Result(done, failed)
    }

    /** Calls [use] with each entry of [archive] named in [names], in the archive's order. */
    private fun eachEntry(archive: String, names: Set<String>, use: (String, InputStream) -> Unit) {
        val f = File(archive)
        when (val format = index(archive).format) {
            Format.ZIP -> ZipFile.builder().setFile(f).get().use { z ->
                for (e in z.entries) clean(e.name)?.takeIf { !e.isDirectory && it in names }?.let { n -> z.getInputStream(e).use { use(n, it) } }
            }
            Format.SEVEN_Z -> SevenZFile.builder().setFile(f).get().use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    clean(e.name)?.takeIf { !e.isDirectory && it in names }?.let { n -> use(n, z.getInputStream(e)) }
                }
            }
            Format.RAR -> rar(f) { r ->
                for (h in r.fileHeaders) clean(h.fileName)?.takeIf { !h.isDirectory && it in names }?.let { n -> r.getInputStream(h).use { use(n, it) } }
            }
            else -> TarArchiveInputStream(decompressed(f, format)).use { t ->
                while (true) {
                    val e = t.nextEntry ?: break
                    clean(e.name)?.takeIf { !e.isDirectory && it in names }?.let { use(it, t) }
                }
            }
        }
    }

    private fun key(archive: String, index: Index): String {
        val d = MessageDigest.getInstance("SHA-1").digest("$archive|${index.length}|${index.modified}".toByteArray())
        return d.take(8).joinToString("") { "%02x".format(it) }
    }

    /** Keeps the unpacked entries of the [KEPT_ARCHIVES] archives used last. */
    private fun prune(root: File) {
        val dirs = root.listFiles { f -> f.isDirectory }?.sortedByDescending { it.lastModified() } ?: return
        dirs.drop(KEPT_ARCHIVES - 1).forEach { it.deleteRecursively() }
    }

    private fun copyEntry(archive: String, inner: String, out: OutputStream, max: Long) {
        val f = File(archive)
        when (val format = index(archive).format) {
            Format.ZIP -> ZipFile.builder().setFile(f).get().use { z ->
                val e = z.entries.asSequence().firstOrNull { clean(it.name) == inner } ?: throw IOException("Not in the archive: $inner")
                z.getInputStream(e).use { copy(it, out, max) }
            }
            Format.SEVEN_Z -> SevenZFile.builder().setFile(f).get().use { z ->
                val e = z.entries.firstOrNull { clean(it.name) == inner } ?: throw IOException("Not in the archive: $inner")
                z.getInputStream(e).use { copy(it, out, max) }
            }
            Format.RAR -> rar(f) { r ->
                val h = r.fileHeaders.firstOrNull { clean(it.fileName) == inner } ?: throw IOException("Not in the archive: $inner")
                try {
                    r.getInputStream(h).use { copy(it, out, max) }
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    throw IOException(e.message ?: "Can't unpack ${h.fileName}", e)
                }
            }
            else -> TarArchiveInputStream(decompressed(f, format)).use { t ->
                while (true) {
                    val e = t.nextEntry ?: throw IOException("Not in the archive: $inner")
                    if (clean(e.name) == inner) return copy(t, out, max)
                }
            }
        }
    }

    private fun copy(input: InputStream, out: OutputStream, max: Long) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return
            total += n
            if (total > max) throw IOException("Larger than ${max / (1024 * 1024)} MB")
            out.write(buf, 0, n)
        }
    }

    // ------------------------------------------------------------------ writing (todo §14.12)

    /** The archive as it was before a change, kept beside it until [discard]; [restore] puts it back. */
    class Backup internal constructor(val archive: String, internal val file: File)

    /** The newest [Backup] of each archive: an older one can't be restored over later changes. */
    private val backups = ConcurrentHashMap<String, Backup>()

    /** Called with the archive's path after it was rewritten or restored, from the thread that did it. */
    val onChanged = CopyOnWriteArrayList<(String) -> Unit>()

    /** Whether [path] is in (or is) an archive this app can rewrite: any format but RAR, in a folder it can write to. */
    fun isWritable(path: String): Boolean {
        val (archive, _) = split(path) ?: return false
        val f = File(archive)
        if (!f.canWrite() || f.parentFile?.canWrite() != true) return false
        return try {
            index(archive).format != Format.RAR
        } catch (e: IOException) {
            false
        }
    }

    /** The bytes of all files in [archive], unpacked: about what a rewrite of it handles. */
    fun contentSize(archive: String): Long = index(archive).items.values.sumOf { if (it.dir) 0L else it.size }

    /** The bytes of the entry [path], a folder's with what is in it; null when it isn't one. */
    fun sizeOf(path: String): Long? {
        val (archive, inner) = split(path) ?: return null
        val items = index(archive).items
        val item = items[inner] ?: return null
        return if (!item.dir) item.size else items.values.sumOf { if (!it.dir && it.name.startsWith("$inner/")) it.size else 0L }
    }

    /** An entry's size and date, or null when [path] isn't one. */
    fun stat(path: String): Item? {
        val (archive, inner) = split(path) ?: return null
        return index(archive).items[inner]
    }

    /** Writes [bytes] as the file [path] in its archive, new or replacing the one there. */
    fun write(path: String, bytes: ByteArray): Backup {
        val (archive, inner) = split(path) ?: throw IOException("Not in an archive")
        if (inner.isEmpty() || index(archive).items[inner]?.dir == true) throw IOException("Not a file")
        return rewrite(archive, listOf(Change.Data(inner, bytes)))
    }

    /**
     * [files] (folders with what is in them) into the folder [dir] of an archive; an entry of the same name is replaced.
     * [check] runs before each entry is written and throws to stop; the archive then stays as it was.
     */
    fun add(dir: String, files: List<File>, check: () -> Unit = {}, written: (Long) -> Unit = {}): Backup {
        val (archive, inner) = split(dir) ?: throw IOException("Not in an archive")
        if (inner.isNotEmpty() && index(archive).items[inner]?.dir != true) throw IOException("Not a folder")
        return rewrite(archive, files.map { Change.Put(join(inner, it.name), it) }, check, written)
    }

    /** Removes [paths], folders with what is in them, all in one archive; [check] as in [add]. */
    fun delete(paths: List<String>, check: () -> Unit = {}, written: (Long) -> Unit = {}): Backup {
        val parts = paths.map { split(it) ?: throw IOException("Not in an archive: $it") }
        val archive = parts.first().first
        if (parts.any { it.first != archive || it.second.isEmpty() }) throw IOException("Not all in one archive")
        return rewrite(archive, parts.map { Change.Delete(it.second) }, check, written)
    }

    /** Renames the entry [path] (a folder with what is in it) to [name]; never over another entry. */
    fun rename(path: String, name: String): Backup {
        val (archive, inner) = split(path) ?: throw IOException("Not in an archive")
        val index = index(archive)
        if (inner !in index.items) throw IOException("${inner.substringAfterLast('/')} is gone")
        val to = join(inner.substringBeforeLast('/', ""), name)
        if (to in index.items) throw IOException("$name already exists")
        return rewrite(archive, listOf(Change.Rename(inner, to)))
    }

    /**
     * Moves the entries [paths] into the folder [dir] of the same archive in one rewrite, keeping their names;
     * an entry already there of the same name is never replaced. [check] as in [add].
     */
    fun move(paths: List<String>, dir: String, check: () -> Unit = {}, written: (Long) -> Unit = {}): Backup {
        val (archive, to) = split(dir) ?: throw IOException("Not in an archive")
        val index = index(archive)
        if (to.isNotEmpty() && index.items[to]?.dir != true) throw IOException("Not a folder")
        val renames = paths.map { p ->
            val (a, inner) = split(p) ?: throw IOException("Not in an archive: $p")
            if (a != archive || inner.isEmpty()) throw IOException("Not in the same archive")
            if (inner !in index.items) throw IOException("${inner.substringAfterLast('/')} is gone")
            if (to == inner || to.startsWith("$inner/")) throw IOException("Can't move ${inner.substringAfterLast('/')} into itself")
            val target = join(to, inner.substringAfterLast('/'))
            if (target in index.items) throw IOException("${target.substringAfterLast('/')} already exists there")
            Change.Rename(inner, target)
        }
        return rewrite(archive, renames, check, written)
    }

    /** A new, empty folder [path] in its archive. */
    fun mkdir(path: String): Backup {
        val (archive, inner) = split(path) ?: throw IOException("Not in an archive")
        if (inner.isEmpty() || inner in index(archive).items) throw IOException("${inner.substringAfterLast('/')} already exists")
        return rewrite(archive, listOf(Change.Mkdir(inner)))
    }

    /** Puts the archive back as it was before the change [b] made; false when a later change came since. */
    fun restore(b: Backup): Boolean {
        if (!backups.remove(b.archive, b) || !b.file.isFile) return false
        val f = File(b.archive)
        // The current archive goes aside first, so a failed rename leaves one of the two in place.
        val aside = File(f.parentFile, ".${f.name.take(200)}.${System.nanoTime()}.part")
        if (!f.renameTo(aside)) return false
        if (!b.file.renameTo(f)) {
            aside.renameTo(f)
            return false
        }
        aside.delete()
        synchronized(indexes) { indexes.remove(b.archive) }
        FileChanges.changed(b.archive)
        onChanged.forEach { it(b.archive) }
        return true
    }

    /** The change [b] made stays: its copy of the old archive goes. */
    fun discard(b: Backup) {
        backups.remove(b.archive, b)
        b.file.delete()
    }

    private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private sealed interface Change {
        /** A file, or a folder and everything in it. */
        class Put(val name: String, val file: File) : Change
        class Data(val name: String, val bytes: ByteArray) : Change
        class Delete(val name: String) : Change
        class Rename(val from: String, val to: String) : Change
        class Mkdir(val name: String) : Change
    }

    /** An entry to write after the kept ones: a folder, a file's content or bytes. */
    private class New(val name: String, val dir: Boolean, val mtime: Long, val file: File? = null, val bytes: ByteArray? = null) {
        val size: Long get() = bytes?.size?.toLong() ?: file?.length() ?: 0L
        fun open(): InputStream = bytes?.inputStream() ?: file!!.inputStream()
    }

    /**
     * Writes the archive again with [changes]: kept entries are copied (ZIP entries without unpacking them),
     * new ones go at the end. The new archive is written next to the old one, which stays as the [Backup].
     */
    private fun rewrite(archive: String, changes: List<Change>, check: () -> Unit = {}, written: (Long) -> Unit = {}): Backup {
        val f = File(archive)
        val format = index(archive).format
        if (format == Format.RAR) throw IOException("RAR archives can't be changed")
        val adds = ArrayList<New>()
        fun put(name: String, file: File) {
            if (file.isDirectory) {
                adds += New(name, true, file.lastModified())
                file.listFiles()?.sortedBy { it.name }?.forEach { put("$name/${it.name}", it) }
            } else if (file.isFile) {
                adds += New(name, false, file.lastModified(), file = file)
            }
        }
        for (c in changes) when (c) {
            is Change.Put -> put(c.name, c.file)
            is Change.Data -> adds += New(c.name, false, System.currentTimeMillis(), bytes = c.bytes)
            is Change.Mkdir -> adds += New(c.name, true, System.currentTimeMillis())
            else -> Unit
        }
        val deleted = changes.filterIsInstance<Change.Delete>().map { it.name }
        val renamed = changes.filterIsInstance<Change.Rename>()
        val replaced = adds.filter { !it.dir }.map { it.name }.toSet()
        // The new name of a kept entry; null drops it.
        fun target(name: String): String? {
            if (deleted.any { name == it || name.startsWith("$it/") }) return null
            var n = name
            for (r in renamed) if (n == r.from || n.startsWith("${r.from}/")) n = r.to + n.substring(r.from.length)
            return n.takeIf { it !in replaced }
        }
        val tmp = File(f.parentFile, ".${f.name.take(200)}.${System.nanoTime()}.part")
        val old = File(f.parentFile, ".${f.name.take(200)}.${System.nanoTime()}.undo")
        try {
            when (format) {
                Format.ZIP -> rewriteZip(f, tmp, adds, ::target, check, written)
                Format.SEVEN_Z -> rewrite7z(f, tmp, adds, ::target, check, written)
                else -> rewriteTar(f, format, tmp, adds, ::target, check, written)
            }
            FileChannel.open(tmp.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            if (!f.renameTo(old)) throw IOException("Can't replace ${f.name}")
            if (!tmp.renameTo(f)) {
                old.renameTo(f)
                throw IOException("Can't replace ${f.name}")
            }
        } finally {
            tmp.delete()
        }
        synchronized(indexes) { indexes.remove(archive) }
        val backup = Backup(archive, old)
        backups.put(archive, backup)?.file?.delete()
        FileChanges.changed(archive)
        onChanged.forEach { it(archive) }
        return backup
    }

    private fun rewriteZip(f: File, tmp: File, adds: List<New>, target: (String) -> String?, check: () -> Unit, wrote: (Long) -> Unit) {
        val written = HashSet<String>()
        ZipFile.builder().setFile(f).get().use { z ->
            ZipArchiveOutputStream(tmp).use { out ->
                for (e in z.entries) {
                    check()
                    val name = clean(e.name)
                    // Entries this app doesn't list (`../`) are kept as they are.
                    val to = if (name == null) e.name else target(name) ?: continue
                    if (name == null || to == name) {
                        out.addRawArchiveEntry(e, z.getRawInputStream(e))
                    } else {
                        out.putArchiveEntry(ZipArchiveEntry(if (e.isDirectory) "$to/" else to).also { it.time = e.time })
                        if (!e.isDirectory) z.getInputStream(e).use { it.copyTo(out) }
                        out.closeArchiveEntry()
                    }
                    if (!e.isDirectory && e.size > 0) wrote(e.size)
                    written += to
                }
                for (n in adds) {
                    check()
                    if (n.dir && n.name in written) continue
                    out.putArchiveEntry(ZipArchiveEntry(if (n.dir) "${n.name}/" else n.name).also { it.time = n.mtime })
                    if (!n.dir) n.open().use { it.copyTo(out) }
                    out.closeArchiveEntry()
                    if (!n.dir) wrote(n.size)
                }
            }
        }
    }

    private fun rewrite7z(f: File, tmp: File, adds: List<New>, target: (String) -> String?, check: () -> Unit, wrote: (Long) -> Unit) {
        val written = HashSet<String>()
        val buf = ByteArray(64 * 1024)
        SevenZFile.builder().setFile(f).get().use { z ->
            SevenZOutputFile(tmp).use { out ->
                fun entry(name: String, dir: Boolean, stream: Boolean, mtime: Date?) = SevenZArchiveEntry().also {
                    it.name = name
                    it.setDirectory(dir)
                    it.setHasStream(stream)
                    if (mtime != null) it.lastModifiedDate = mtime
                }
                while (true) {
                    val e = z.nextEntry ?: break
                    check()
                    val name = clean(e.name)
                    val to = if (name == null) e.name else target(name) ?: continue
                    out.putArchiveEntry(entry(to, e.isDirectory, e.hasStream(), if (e.hasLastModifiedDate) e.lastModifiedDate else null))
                    if (e.hasStream()) {
                        while (true) {
                            val n = z.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    out.closeArchiveEntry()
                    if (e.hasStream()) wrote(e.size)
                    written += to
                }
                for (n in adds) {
                    check()
                    if (n.dir && n.name in written) continue
                    out.putArchiveEntry(entry(n.name, n.dir, !n.dir && n.size > 0, Date(n.mtime)))
                    if (!n.dir) n.open().use { input ->
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            out.write(buf, 0, r)
                        }
                    }
                    out.closeArchiveEntry()
                    if (!n.dir) wrote(n.size)
                }
            }
        }
    }

    private fun rewriteTar(f: File, format: Format, tmp: File, adds: List<New>, target: (String) -> String?, check: () -> Unit, wrote: (Long) -> Unit) {
        val written = HashSet<String>()
        val raw = BufferedOutputStream(SyncedFileOutput(tmp), 64 * 1024)
        val compressed: OutputStream = when (format) {
            Format.TAR_GZ -> GzipCompressorOutputStream(raw)
            Format.TAR_XZ -> XZCompressorOutputStream(raw)
            Format.TAR_BZ2 -> BZip2CompressorOutputStream(raw)
            else -> raw
        }
        TarArchiveInputStream(decompressed(f, format)).use { input ->
            TarArchiveOutputStream(compressed).use { out ->
                out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                out.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                while (true) {
                    val e = input.nextEntry ?: break
                    check()
                    val name = clean(e.name)
                    val to = if (name == null) e.name else target(name) ?: continue
                    if (name != null && to != name) e.name = if (e.isDirectory) "$to/" else to
                    out.putArchiveEntry(e)
                    if (e.isFile) input.copyTo(out)
                    out.closeArchiveEntry()
                    if (e.isFile) wrote(e.size)
                    written += to
                }
                for (n in adds) {
                    check()
                    if (n.dir && n.name in written) continue
                    val e = TarArchiveEntry(if (n.dir) "${n.name}/" else n.name)
                    e.setModTime(n.mtime)
                    if (!n.dir) e.size = n.size
                    out.putArchiveEntry(e)
                    if (!n.dir) n.open().use { it.copyTo(out) }
                    out.closeArchiveEntry()
                    if (!n.dir) wrote(n.size)
                }
            }
        }
    }
}
