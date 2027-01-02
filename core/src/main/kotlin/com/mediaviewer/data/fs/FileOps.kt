package com.mediaviewer.data.fs

import com.mediaviewer.platform.Log
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext

/**
 * Move / copy for selection mode (README §4.6). A move inside one volume is a rename (instant);
 * across volumes it is copy + delete. Name clashes get a " (1)" suffix, nothing is overwritten.
 * Cancellation (Stop) is checked between files and between 1 MB chunks; a partly copied file is
 * removed.
 */
/**
 * Files the app wrote, moved, renamed or deleted, for the media index (`MediaScan`): Android 8–10
 * don't notice changes made through file paths, so galleries and Recent files would go stale. Folder
 * sizes ([FolderSizes]) follow them too.
 * Plain Kotlin here, so this code stays free of Android APIs.
 */
object FileChanges {
    @Volatile var listener: (List<String>) -> Unit = {}

    fun changed(vararg paths: String) {
        if (paths.isEmpty()) return
        listener(paths.toList())
        FolderSizes.shared.changed(paths.toList())
    }
}

/**
 * A file written for the user (copies, unpacking, new archives): synced to the disk every
 * [FileOps.SYNC_BYTES] and when closed. Linux would otherwise hold gigabytes for a slow USB drive in
 * RAM: progress would reach 100 % long before the data is written, and the write-back stalls other apps.
 * Writes for [op] keep to its cap while its drive is hot ([FileOperations.Handle.pace]).
 */
class SyncedFileOutput(file: File, private val op: FileOperations.Handle? = null) : OutputStream() {
    private val out = FileOutputStream(file)
    private var unsynced = 0L

    override fun write(b: Int) {
        out.write(b)
        count(1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        count(len)
    }

    private fun count(n: Int) {
        op?.pace(n.toLong())
        unsynced += n
        if (unsynced >= FileOps.SYNC_BYTES) {
            out.fd.sync()
            unsynced = 0
        }
    }

    override fun close() = out.use { it.fd.sync() }
}

object FileOps {
    /** Copies sync to the disk after this many bytes: Linux keeps unwritten data for a slow drive in RAM. */
    const val SYNC_BYTES = 32L shl 20

    data class Result(val done: Int, val failed: List<Pair<String, String>>)

    /**
     * Deletes [root] and what it holds without following symbolic links: a link is removed, never what it points to
     * (`File.deleteRecursively()` walks into a linked folder and empties it, wherever it points). Goes on past what it
     * can't delete; true when nothing of [root] is left.
     */
    fun deleteTree(root: File): Boolean {
        val start = root.toPath()
        if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return true
        var failed = false
        fun remove(p: Path): FileVisitResult {
            try {
                Files.deleteIfExists(p)
            } catch (e: IOException) {
                failed = true
            }
            return FileVisitResult.CONTINUE
        }
        try {
            Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes) = remove(file)
                override fun visitFileFailed(file: Path, exc: IOException) = remove(file)
                override fun postVisitDirectory(dir: Path, exc: IOException?) = remove(dir)
            })
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't delete ${root.path}", e)
            return false
        }
        return !failed
    }

    suspend fun transfer(
        sources: List<String>,
        destDir: String,
        move: Boolean,
        onProgress: (index: Int, total: Int, name: String) -> Unit,
        /** A moved source and where it is now (todo §11.3: *Undo* of a move moves it back). */
        onMoved: (source: String, target: File) -> Unit = { _, _ -> },
    ): Result {
        val dest = File(destDir)
        val failed = ArrayList<Pair<String, String>>()
        var done = 0
        for ((i, path) in sources.withIndex()) {
            FileOperations.pausePoint()
            coroutineContext.ensureActive()
            val src = File(path)
            onProgress(i, sources.size, src.name)
            try {
                if (dest.canonicalPath == src.canonicalPath || dest.canonicalPath.startsWith(src.canonicalPath + "/")) {
                    failed.add(path to "can't put a folder inside itself")
                    continue
                }
                // Already here (a paste or drop into its own folder): nothing to do.
                if (src.parentFile?.canonicalPath == dest.canonicalPath) continue
                // A name that is taken is merged into (owner, 2027-01-02): folders take what they don't have, files are
                // replaced; never a `name (1)` copy. Only a file and a folder of one name can't be merged.
                val target = File(dest, src.name)
                // A link in the destination that leads back to the source: it's already there.
                if (target.exists() && target.canonicalPath == src.canonicalPath) continue
                if (target.exists() && realDir(target) != realDir(src)) {
                    failed.add(path to if (realDir(target)) "a folder of that name is in the way" else "a file or link of that name is in the way")
                    continue
                }
                val bytes = if (move) src.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
                if (move && renameMerging(src, target)) {
                    // Nothing was written, but the bytes are where they go: the operation's bar moves on.
                    FileOperations.wrote(bytes)
                    FileChanges.changed(path, target.path)
                    onMoved(path, target)
                    done++
                    continue
                }
                copyRecursively(src, target)
                if (move) {
                    if (deleteTree(src)) {
                        FileChanges.changed(path)
                        onMoved(path, target)
                    } else {
                        failed.add(path to "copied, but the original couldn't be deleted")
                    }
                }
                done++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Transfer failed: $path", e)
                failed.add(path to (e.message ?: e.javaClass.simpleName))
            }
        }
        return Result(done, failed)
    }

    fun freeName(dir: File, name: String): File = File(dir, freeName(name) { File(dir, it).exists() })

    /** [name], or `name (1).ext`, `name (2).ext`… : the first one that isn't [taken]. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 1
        while (true) {
            val candidate = "$base (${n++})$ext"
            if (!taken(candidate)) return candidate
        }
    }

    /**
     * [src] to [target] by renames on one drive: into a folder that is there already, one entry at a time, and over a
     * file of the name. False when a rename fails (another drive); what moved stays moved, and the rest is still in [src].
     */
    private fun renameMerging(src: File, target: File): Boolean {
        // A link moves as the link, never as what it leads to.
        if (!target.exists() || !realDir(src) && !realDir(target)) return src.renameTo(target)
        if (!realDir(src) || !realDir(target)) return false
        for (child in src.listFiles() ?: return false) if (!renameMerging(child, File(target, child.name))) return false
        return src.delete()
    }

    /** A folder, not a link to one. */
    private fun realDir(f: File): Boolean = Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** [src] copied to [target]: merged into a folder that is there, over a file that is there. */
    private suspend fun copyRecursively(src: File, target: File) {
        if (target.exists() && target.canonicalPath == src.canonicalPath) return
        if (src.isDirectory) {
            if (!target.isDirectory && !target.mkdirs()) throw IllegalStateException("can't create ${target.name}")
            for (child in src.listFiles() ?: emptyArray()) copyRecursively(child, File(target, child.name))
            return
        }
        if (target.isDirectory) throw IllegalStateException("a folder named ${target.name} is in the way")
        src.inputStream().use { copyStream(it, target) }
        target.setLastModified(src.lastModified())
    }

    /**
     * Writes [input] to [target] in 1 MB chunks, checking for Stop between them, and syncs it to the disk
     * every 32 MB and at the end. It is written under a hidden `.part` name and renamed at the end, so
     * an app killed mid-copy or an unplugged drive leaves no file that looks complete; a partial file
     * is removed.
     */
    /** The hidden `.name.part` file [target] is written under; a name near the 255-byte limit has no room for it, so a short one then. */
    fun partOf(target: File): File =
        File(target.parentFile, ".${target.name}.part".takeIf { it.toByteArray().size <= 255 } ?: ".${target.name.hashCode().toUInt()}.part")

    suspend fun copyStream(input: InputStream, target: File) {
        val part = partOf(target)
        try {
            SyncedFileOutput(part, FileOperations.current()).use { out ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    FileOperations.wrote(n.toLong())
                    FileOperations.pausePoint()
                }
            }
            // A rename over a file replaces it on Linux and Android; where it doesn't, the old file goes first.
            if (!part.renameTo(target) && !(target.isFile && target.delete() && part.renameTo(target))) throw IOException("can't create ${target.name}")
            FileChanges.changed(target.path)
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }
}
