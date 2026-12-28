package com.mediaviewer.data.fs

import com.github.junrar.Archive as RarArchive
import com.mediaviewer.data.fs.FolderScanner.Event
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.platform.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import com.mediaviewer.data.thumbs.DocCovers
import com.mediaviewer.domain.NaturalOrder

/**
 * Archives open like folders (todo §14.1), read-only. A path inside one is the archive's own path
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
}
