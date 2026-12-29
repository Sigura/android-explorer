package com.mediaviewer.data.fs

import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

enum class ArchiveFormat(val extension: String, val label: String) {
    ZIP(".zip", "Zip"),
    TAR_GZ(".tar.gz", "Tar + gzip"),
}

/**
 * *Compress*: files and folders into a .zip or .tar.gz, names relative to the folder they are in.
 * Folders are walked without following links; links and other special files are left out.
 * Pure JVM (no Android APIs), so both apps use it.
 */
object Archive {
    /** The archive's name for [sources]: the one item's name, else the folder's; without the extension. */
    fun suggestedName(sources: List<String>): String {
        val one = sources.singleOrNull()?.let { File(it).name }
        val base = one?.let { n -> if (File(sources[0]).isDirectory) n else n.substringBeforeLast('.').ifEmpty { n } }
        return base ?: sources.firstOrNull()?.let { File(it).parentFile?.name }?.ifEmpty { null } ?: "Archive"
    }

    /**
     * Writes [sources] to [target] under a hidden `.part` name, renamed at the end, so Stop or a
     * failure leaves nothing that looks complete. Stop is checked between files and 1 MB chunks.
     * [onProgress] gets each file as it starts. Throws [IOException]; returns the number of files.
     */
    suspend fun create(sources: List<String>, target: File, format: ArchiveFormat, onProgress: (index: Int, total: Int, name: String) -> Unit = { _, _, _ -> }): Int {
        val items = sources.flatMap { walk(Path.of(it)) }
        val files = items.count { !it.dir }
        val partName = ".${target.name}.part".takeIf { it.toByteArray().size <= 255 } ?: ".${target.name.hashCode().toUInt()}.part"
        val part = File(target.parentFile, partName)
        try {
            BufferedOutputStream(SyncedFileOutput(part), 1 shl 16).use { out ->
                when (format) {
                    ArchiveFormat.ZIP -> writeZip(items, out, files, onProgress)
                    ArchiveFormat.TAR_GZ -> writeTarGz(items, out, files, onProgress)
                }
            }
            if (target.exists() || !part.renameTo(target)) throw IOException("can't create ${target.name}")
            FileChanges.changed(target.path)
            return files
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }

    private class Item(val path: Path, val name: String, val dir: Boolean, val size: Long, val modified: Long)

    private fun walk(root: Path): List<Item> {
        val base = root.parent ?: root
        val out = ArrayList<Item>()
        Files.walk(root).use { s ->
            s.forEach { p ->
                val dir = Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)
                if (!dir && !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return@forEach
                val name = base.relativize(p).joinToString("/") + if (dir) "/" else ""
                out += Item(p, name, dir, if (dir) 0 else Files.size(p), Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis())
            }
        }
        return out
    }

    private suspend fun writeZip(items: List<Item>, out: OutputStream, total: Int, onProgress: (Int, Int, String) -> Unit) {
        val zip = ZipOutputStream(out)
        var i = 0
        for (it in items) {
            coroutineContext.ensureActive()
            zip.putNextEntry(ZipEntry(it.name).apply { time = it.modified })
            if (!it.dir) {
                onProgress(i++, total, it.name)
                Files.newInputStream(it.path).use { input -> copy(input, zip) }
            }
            zip.closeEntry()
        }
        zip.finish()
    }

    private suspend fun writeTarGz(items: List<Item>, out: OutputStream, total: Int, onProgress: (Int, Int, String) -> Unit) {
        val gz = GZIPOutputStream(out, 1 shl 16)
        var i = 0
        for (it in items) {
            coroutineContext.ensureActive()
            Tar.header(gz, it.name, it.size, it.modified / 1000, it.dir)
            if (it.dir) continue
            onProgress(i++, total, it.name)
            val written = Files.newInputStream(it.path).use { input -> copy(input, gz, limit = it.size) }
            if (written != it.size) throw IOException("${it.name} changed while it was compressed")
            Tar.pad(gz, it.size)
        }
        gz.write(ByteArray(1024))
        gz.finish()
    }

    private suspend fun copy(input: InputStream, out: OutputStream, limit: Long = Long.MAX_VALUE): Long {
        val buf = ByteArray(1 shl 20)
        var done = 0L
        while (done < limit) {
            coroutineContext.ensureActive()
            val n = input.read(buf, 0, minOf(buf.size.toLong(), limit - done).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            done += n
        }
        return done
    }
}

/** POSIX ustar headers; a name over 100 bytes goes first as a GNU `././@LongLink` entry, which GNU tar, bsdtar and toybox read. */
internal object Tar {
    private const val BLOCK = 512

    fun header(out: OutputStream, name: String, size: Long, mtimeSec: Long, dir: Boolean) {
        val bytes = name.toByteArray()
        if (bytes.size > 100) {
            out.write(block("././@LongLink", bytes.size + 1L, 0, 'L', mode = "0000644"))
            out.write(bytes)
            out.write(0)
            pad(out, bytes.size + 1L)
        }
        out.write(block(name, size, mtimeSec, if (dir) '5' else '0', mode = if (dir) "0000755" else "0000644"))
    }

    fun pad(out: OutputStream, size: Long) {
        val rest = (BLOCK - size % BLOCK) % BLOCK
        if (rest > 0) out.write(ByteArray(rest.toInt()))
    }

    private fun block(name: String, size: Long, mtimeSec: Long, type: Char, mode: String): ByteArray {
        val h = ByteArray(BLOCK)
        fun put(at: Int, len: Int, b: ByteArray) = b.copyInto(h, at, 0, minOf(len, b.size))
        fun octal(at: Int, len: Int, v: Long) = put(at, len, (v.toString(8).padStart(len - 1, '0') + "\u0000").toByteArray())
        put(0, 100, name.toByteArray())
        put(100, 8, "$mode\u0000".toByteArray())
        octal(108, 8, 0)
        octal(116, 8, 0)
        if (size < 8L * 1024 * 1024 * 1024) {
            octal(124, 12, size)
        } else {
            // GNU base-256 for 8 GiB and over: the high bit set, then the size big-endian.
            h[124] = 0x80.toByte()
            for (k in 0 until 8) h[135 - k] = (size ushr (8 * k)).toByte()
        }
        octal(136, 12, mtimeSec)
        h[156] = type.code.toByte()
        put(257, 8, "ustar\u000000".toByteArray())
        // The checksum counts its own field as spaces.
        for (k in 148 until 156) h[k] = ' '.code.toByte()
        val sum = h.sumOf { it.toInt() and 0xff }
        put(148, 8, (sum.toString(8).padStart(6, '0') + "\u0000 ").toByteArray())
        return h
    }
}
