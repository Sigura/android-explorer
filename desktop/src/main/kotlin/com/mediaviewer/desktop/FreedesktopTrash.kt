package com.mediaviewer.desktop

import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.TrashBin
import com.mediaviewer.data.fs.TrashPlace
import com.mediaviewer.data.fs.TrashedFile
import com.mediaviewer.platform.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * The desktop's trash (freedesktop.org Trash specification 1.0), shared with Files, Dolphin and
 * `gio trash`. Files on the home file system go to `$XDG_DATA_HOME/Trash`; files on another drive
 * go to its `.Trash/$uid` when the administrator made one, else to `.Trash-$uid` at its top. Each
 * file gets an `info/NAME.trashinfo` with its old path and the time, written before the file moves.
 * The move is a rename, so a file never leaves its drive. Undo moves it back; after that it stays
 * in the trash, which is what [purge] means here. As a [TrashPlace] it lists, restores and deletes
 * what any app put in these trash folders.
 */
class FreedesktopTrash(
    dataHome: File,
    private val uid: String = uid() ?: "0",
    /** The mount point of the drive [path] is on. */
    private val topOf: (Path) -> Path = ::mountPointOf,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    /** The mount points of the drives whose trash folders [list] reads, besides the home one. */
    private val drives: () -> List<String> = { emptyList() },
) : TrashBin, TrashPlace {
    private val home = File(dataHome, "Trash")
    private val homeTop: Path? by lazy { topOf(dataHome.toPath().toAbsolutePath()) }

    override val isSystemTrash: Boolean = true

    @Synchronized
    override fun moveToTrash(path: String): Trash.Ticket? {
        val src = File(path).absoluteFile
        val top = try {
            topOf(src.toPath().parent ?: src.toPath())
        } catch (e: IOException) {
            Log.w(TAG, "No drive found for $path", e)
            return null
        }
        val (dir, relativeTo) = if (top == homeTop) home to null else (topTrash(top) ?: return null.also { Log.w(TAG, "No trash on $top for $path") }) to top
        val files = File(dir, "files")
        val info = File(dir, "info")
        if (!files.isDirectory && !files.mkdirs() || !info.isDirectory && !info.mkdirs()) {
            Log.w(TAG, "Can't make the trash folders in $dir")
            return null
        }
        // The .trashinfo is created exclusively first: that reserves the name against other apps.
        val (name, infoFile) = generateSequence(0) { it + 1 }
            .map { n -> candidate(src.name, n).let { it to File(info, "$it.trashinfo") } }
            .first { (name, f) -> !File(files, name).exists() && createNew(f) }
        val shown = relativeTo?.relativize(src.toPath())?.toString() ?: src.path
        try {
            infoFile.writeText("[Trash Info]\nPath=${encode(shown)}\nDeletionDate=${now().truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)}\n")
        } catch (e: IOException) {
            Log.w(TAG, "Can't write $infoFile", e)
            infoFile.delete()
            return null
        }
        val dst = File(files, name)
        if (!src.renameTo(dst)) {
            Log.w(TAG, "Can't move $path to the trash")
            infoFile.delete()
            return null
        }
        FileChanges.changed(path)
        return Trash.Ticket(path, dst.path)
    }

    /** `photo.jpg`, then `photo.1.jpg`, `photo.2.jpg`… */
    private fun candidate(name: String, n: Int): String {
        if (n == 0) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: return "$name.$n"
        return name.substring(0, dot) + ".$n" + name.substring(dot)
    }

    private fun createNew(f: File): Boolean = try {
        f.createNewFile()
    } catch (e: IOException) {
        false
    }

    /** `$top/.Trash/$uid` when `$top/.Trash` is a real, sticky folder; else `$top/.Trash-$uid`. */
    private fun topTrash(top: Path): File? {
        val shared = top.resolve(".Trash")
        if (Files.isDirectory(shared, LinkOption.NOFOLLOW_LINKS) && sticky(shared)) {
            val mine = shared.resolve(uid).toFile()
            if (mine.isDirectory || mine.mkdir()) return mine
        }
        val own = top.resolve(".Trash-$uid").toFile()
        return own.takeIf { (it.isDirectory && !Files.isSymbolicLink(it.toPath())) || it.mkdir() }
    }

    private fun sticky(p: Path): Boolean = try {
        (Files.getAttribute(p, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Int) and 0x200 != 0
    } catch (e: Exception) {
        // unix:mode isn't offered on every file system: such a .Trash isn't trusted.
        false
    }

    @Synchronized
    override fun restore(t: Trash.Ticket): Boolean {
        val trashed = File(t.trashed)
        val original = File(t.original)
        if (original.exists() || !trashed.renameTo(original)) return false
        File(trashed.parentFile.parentFile, "info/${trashed.name}.trashinfo").delete()
        FileChanges.changed(t.original)
        return true
    }

    override fun purge(t: Trash.Ticket) = Unit

    /** Each trash folder with the folder its relative `Path` values start from (null: absolute). */
    private fun trashDirs(): List<Pair<File, Path?>> {
        val tops = drives().map { Path.of(it) }.filter { it != homeTop }
        return (listOf(home to null) + tops.flatMap { top -> listOf(top.resolve(".Trash/$uid").toFile() to top, top.resolve(".Trash-$uid").toFile() to top) })
            .filter { (dir, _) -> File(dir, "info").isDirectory }
            .distinctBy { (dir, _) -> dir.canonicalPath }
    }

    override fun list(): List<TrashedFile> = trashDirs().flatMap { (dir, top) ->
        File(dir, "info").listFiles { f -> f.name.endsWith(".trashinfo") }.orEmpty().mapNotNull { info ->
            val name = info.name.removeSuffix(".trashinfo")
            val file = File(dir, "files/$name")
            if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
            val fields = try {
                parseInfo(info.readText())
            } catch (e: IOException) {
                Log.w(TAG, "Can't read $info", e)
                return@mapNotNull null
            }
            val path = fields["Path"]?.let(::decode) ?: return@mapNotNull null
            val original = if (path.startsWith("/") || top == null) path else top.resolve(path).toString()
            val deleted = fields["DeletionDate"]?.let { d ->
                try {
                    LocalDateTime.parse(d).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                } catch (e: DateTimeParseException) {
                    0L
                }
            } ?: 0L
            TrashedFile(File(original).name, original, deleted, file.path, if (file.isFile) file.length() else 0L, file.isDirectory)
        }
    }.sortedByDescending { it.deletedAt }

    @Synchronized
    override fun restore(f: TrashedFile): String? {
        val original = File(f.original)
        if (Files.exists(original.toPath(), LinkOption.NOFOLLOW_LINKS)) return "${original.parent} already has a ${original.name}"
        val parent = original.parentFile
        if (!parent.isDirectory && !parent.mkdirs()) return "Can't make the folder ${parent.path}"
        val trashed = File(f.trashed)
        if (!trashed.renameTo(original)) return "Can't move ${original.name} back to ${parent.path}"
        infoOf(trashed).delete()
        FileChanges.changed(f.original)
        return null
    }

    @Synchronized
    override fun delete(f: TrashedFile): Boolean {
        val trashed = File(f.trashed)
        if (!FileOps.deleteTree(trashed)) {
            Log.w(TAG, "Can't delete ${f.trashed}")
            return false
        }
        infoOf(trashed).delete()
        return true
    }

    private fun infoOf(trashed: File) = File(trashed.parentFile.parentFile, "info/${trashed.name}.trashinfo")

    companion object {
        /** The `[Trash Info]` group's keys and values. */
        fun parseInfo(text: String): Map<String, String> {
            val lines = text.lineSequence().map { it.trim() }.dropWhile { it != "[Trash Info]" }.drop(1).takeWhile { !it.startsWith("[") }
            return lines.mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it).trim() to l.substring(it + 1).trim() } }.toMap()
        }

        private const val HEX = "0123456789abcdefABCDEF"

        /** Undoes [encode]; a malformed escape is kept as written. */
        fun decode(s: String): String {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val hex = if (s[i] == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).takeIf { h -> h.all { it in HEX } }?.toInt(16) else null
                if (hex != null) {
                    out.write(hex)
                    i += 3
                } else {
                    val n = Character.charCount(s.codePointAt(i))
                    out.write(s.substring(i, i + n).toByteArray(Charsets.UTF_8))
                    i += n
                }
            }
            return out.toString(Charsets.UTF_8)
        }

        /** The specification's escaping of `Path`: as in URIs, `/` kept. */
        fun encode(path: String): String = buildString {
            for (b in path.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "-_.~/") append(c.toChar())
                else append('%').append("%02X".format(c))
            }
        }

        private fun uid(): String? = try {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("Uid:") }?.split(Regex("\\s+"))?.getOrNull(1)
        } catch (e: IOException) {
            null
        }

        /** The highest folder above [p] on the same file store. */
        fun mountPointOf(p: Path): Path {
            var cur = generateSequence(p) { it.parent }.first { Files.exists(it) }
            val store = Files.getFileStore(cur)
            while (true) {
                val parent = cur.parent ?: return cur
                if (Files.getFileStore(parent) != store) return cur
                cur = parent
            }
        }
    }
}
