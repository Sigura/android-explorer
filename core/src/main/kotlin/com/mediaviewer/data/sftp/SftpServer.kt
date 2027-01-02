package com.mediaviewer.data.sftp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Files on the other side of an [SftpServer]: paths are absolute. Errors are [SftpException]s with the status to
 * answer; any other [IOException] answers a plain failure. Calls block.
 */
interface RemoteFiles {
    /** [mode] as `stat`'s `st_mode` (type and permission bits), [mtime] in seconds. */
    data class Attrs(val size: Long, val mode: Int, val mtime: Long, val uid: Int = 0, val gid: Int = 0) {
        val isDirectory: Boolean get() = (mode and 0xF000) == 0x4000
    }

    /** [attrs] as [lstat] gives them: a symbolic link is listed as the link. */
    data class Entry(val name: String, val attrs: Attrs)

    /** Follows a symbolic link. */
    fun stat(path: String): Attrs

    /** A symbolic link itself, not what it points to. */
    fun lstat(path: String): Attrs

    /** Where the symbolic link at [path] points, as it was written. */
    fun readlink(path: String): String

    fun list(dir: String): List<Entry>

    /** Up to [length] bytes at [offset]; fewer at the end of the file, none past it. */
    fun read(path: String, offset: Long, length: Int): ByteArray

    /** Replaces the file at [path], made if it isn't there, with [data]'s bytes. */
    fun write(path: String, data: File)

    fun remove(path: String)
    fun mkdir(path: String)
    fun rmdir(path: String)

    /** Without [overwrite], fails when [to] exists (SFTP's rename); with it, replaces a file there (posix-rename). */
    fun rename(from: String, to: String, overwrite: Boolean)
    fun truncate(path: String, size: Long)
    fun chmod(path: String, mode: Int)
}

class SftpException(val status: Int, message: String) : IOException(message)

/**
 * The part of SFTP version 3 (draft-ietf-secsh-filexfer-02) that sshfs uses, answered from [files]: sshfs runs with
 * `-o passive` and speaks it over its standard input and output, so a Docker container is mounted without an SFTP
 * server of its own (spec §5.2 item 9).
 *
 * Lookups (stat, lstat, readlink, realpath, opening and reading a folder or a file for reading, closing those) run on
 * [threads] threads at once, so one slow listing doesn't hold up the rest, nor the watchdog's look at the mount. Any
 * other request (a write, a change, closing a written file, which sends it) first waits for the requests before it,
 * and the ones after it wait for it: a change is seen by everything sent after it, as when answered in order.
 *
 * Reads fetch at least [readBlock] bytes and keep the last block per open file, as sshfs reads in small pieces.
 * A file opened for writing is kept in a temporary file in [tmpDir] and sent whole when it is closed.
 */
class SftpServer(private val files: RemoteFiles, private val tmpDir: File, private val readBlock: Int = 512 * 1024, private val threads: Int = 4) {
    private sealed class Handle {
        class Dir(val entries: List<RemoteFiles.Entry>, var next: Int = 0) : Handle()
        class Read(val path: String) : Handle() {
            var at = -1L
            var block = ByteArray(0)
        }
        class Write(val path: String, val temp: File, var dirty: Boolean) : Handle() {
            val raf = RandomAccessFile(temp, "rw")
        }
    }

    private val handles = ConcurrentHashMap<String, Handle>()
    private val nextHandle = AtomicInteger()
    private val idle = Object()
    private var running = 0

    /** Answers requests from [input] on [output] until [input] ends. */
    fun serve(input: InputStream, output: OutputStream) {
        val inp = DataInputStream(BufferedInputStream(input))
        val out = BufferedOutputStream(output)
        val pool = Executors.newFixedThreadPool(threads, com.mediaviewer.data.blockingThreads("sftp"))
        val failed = AtomicReference<Throwable>()
        try {
            while (true) {
                val length = try {
                    inp.readInt()
                } catch (e: EOFException) {
                    break
                }
                if (length <= 0 || length > MAX_PACKET) throw IOException("bad SFTP packet length $length")
                val packet = ByteArray(length)
                inp.readFully(packet)
                failed.get()?.let { throw it }
                if (!isLookup(packet)) {
                    awaitIdle()
                    send(out, answer(packet))
                    continue
                }
                synchronized(idle) { running++ }
                pool.execute {
                    try {
                        send(out, answer(packet))
                    } catch (e: Throwable) {
                        failed.compareAndSet(null, e)
                    } finally {
                        synchronized(idle) {
                            running--
                            idle.notifyAll()
                        }
                    }
                }
            }
        } finally {
            pool.shutdown()
            awaitIdle()
            closeAll()
        }
        failed.get()?.let { throw it }
    }

    private fun send(out: OutputStream, answer: ByteArray) = synchronized(out) {
        out.write(answer)
        out.flush()
    }

    private fun awaitIdle() = synchronized(idle) { while (running > 0) idle.wait() }

    /** A request that changes nothing, so it may overtake the ones still running ([serve]). */
    private fun isLookup(packet: ByteArray): Boolean {
        val r = Reader(packet)
        return when (r.u8()) {
            STAT, LSTAT, READLINK, REALPATH, OPENDIR -> true
            READDIR, READ, FSTAT -> handles[r.skipId().handleId()] !is Handle.Write
            CLOSE -> handles[r.skipId().handleId()].let { it != null && it !is Handle.Write }
            OPEN -> (r.skipId().also { it.string() }.u32() and FXF_WRITE) == 0
            else -> false
        }
    }

    /** Drops every open handle; files opened for writing and not closed are not sent. */
    fun closeAll() {
        for (h in handles.values) if (h is Handle.Write) {
            h.raf.close()
            h.temp.delete()
        }
        handles.clear()
    }

    /** The answer to one packet (without its length), with its length in front. */
    fun answer(packet: ByteArray): ByteArray {
        val r = Reader(packet)
        val type = r.u8()
        if (type == INIT) {
            return reply(VERSION) {
                u32(3)
                string(POSIX_RENAME)
                string("1")
            }
        }
        val id = r.u32()
        return try {
            when (type) {
                OPEN -> open(id, r.string(), r.u32().also { r.attrs() })
                CLOSE -> close(id, r.handleId())
                READ -> read(id, r.handleId(), r.u64(), r.u32())
                WRITE -> write(id, r.handleId(), r.u64(), r.bytes())
                STAT -> attrs(id, files.stat(r.string()))
                LSTAT -> attrs(id, files.lstat(r.string()))
                READLINK -> readlink(id, r.string())
                FSTAT -> fstat(id, r.handleId())
                SETSTAT -> setstat(id, r.string(), r.attrs())
                FSETSTAT -> fsetstat(id, r.handleId(), r.attrs())
                OPENDIR -> opendir(id, r.string())
                READDIR -> readdir(id, r.handleId())
                REMOVE -> ok(id) { files.remove(r.string()) }
                MKDIR -> ok(id) { files.mkdir(r.string()) }
                RMDIR -> ok(id) { files.rmdir(r.string()) }
                REALPATH -> realpath(id, r.string())
                RENAME -> ok(id) { files.rename(r.string(), r.string(), overwrite = false) }
                EXTENDED -> when (r.string()) {
                    POSIX_RENAME -> ok(id) { files.rename(r.string(), r.string(), overwrite = true) }
                    else -> status(id, OP_UNSUPPORTED, "unsupported extension")
                }
                else -> status(id, OP_UNSUPPORTED, "unsupported request $type")
            }
        } catch (e: SftpException) {
            status(id, e.status, e.message.orEmpty())
        } catch (e: IOException) {
            status(id, FAILURE, e.message ?: "failed")
        }
    }

    private fun open(id: Int, path: String, flags: Int): ByteArray {
        if ((flags and FXF_WRITE) == 0) {
            if (files.stat(path).isDirectory) throw SftpException(FAILURE, "$path is a folder")
            return handle(id, Handle.Read(path))
        }
        val exists = try {
            if (files.stat(path).isDirectory) throw SftpException(FAILURE, "$path is a folder")
            true
        } catch (e: SftpException) {
            if (e.status != NO_SUCH_FILE) throw e
            false
        }
        if (exists && (flags and FXF_EXCL) != 0) throw SftpException(FAILURE, "$path exists")
        if (!exists && (flags and FXF_CREAT) == 0) throw SftpException(NO_SUCH_FILE, "$path doesn't exist")
        val temp = File.createTempFile("sftp", ".part", tmpDir)
        val truncate = !exists || (flags and FXF_TRUNC) != 0
        val h = Handle.Write(path, temp, dirty = truncate)
        try {
            if (!truncate) copyIn(path, h.raf)
        } catch (e: IOException) {
            h.raf.close()
            temp.delete()
            throw e
        }
        return handle(id, h)
    }

    /** The file as it is now, for a write that changes part of it. */
    private fun copyIn(path: String, raf: RandomAccessFile) {
        var at = 0L
        while (true) {
            val b = files.read(path, at, COPY_BLOCK)
            raf.write(b)
            at += b.size
            if (b.size < COPY_BLOCK) return
        }
    }

    private fun close(id: Int, handle: String): ByteArray {
        val h = handles.remove(handle) ?: throw SftpException(FAILURE, "no such handle")
        if (h is Handle.Write) {
            try {
                h.raf.close()
                if (h.dirty) files.write(h.path, h.temp)
            } finally {
                h.temp.delete()
            }
        }
        return status(id, OK, "")
    }

    private fun read(id: Int, handle: String, offset: Long, length: Int): ByteArray {
        val data = when (val h = handles[handle]) {
            is Handle.Write -> {
                val n = (h.raf.length() - offset).coerceIn(0L, length.toLong()).toInt()
                ByteArray(n).also {
                    h.raf.seek(offset)
                    h.raf.readFully(it)
                }
            }
            is Handle.Read -> synchronized(h) {
                if (h.at < 0 || offset < h.at || offset + length > h.at + h.block.size) {
                    h.block = files.read(h.path, offset, maxOf(length, readBlock))
                    h.at = offset
                }
                val from = (offset - h.at).toInt().coerceAtMost(h.block.size)
                h.block.copyOfRange(from, minOf(from + length, h.block.size))
            }
            else -> throw SftpException(FAILURE, "no such handle")
        }
        if (data.isEmpty()) return status(id, EOF, "")
        return reply(DATA, id) { bytes(data) }
    }

    private fun write(id: Int, handle: String, offset: Long, data: ByteArray): ByteArray {
        val h = handles[handle] as? Handle.Write ?: throw SftpException(FAILURE, "not open for writing")
        h.raf.seek(offset)
        h.raf.write(data)
        h.dirty = true
        return status(id, OK, "")
    }

    private fun fstat(id: Int, handle: String): ByteArray = when (val h = handles[handle]) {
        is Handle.Write -> attrs(id, RemoteFiles.Attrs(h.raf.length(), 0x8000 or 0x1A4, System.currentTimeMillis() / 1000))
        is Handle.Read -> attrs(id, files.stat(h.path))
        else -> throw SftpException(FAILURE, "no such handle")
    }

    private fun setstat(id: Int, path: String, a: Attrs): ByteArray {
        a.size?.let { files.truncate(path, it) }
        a.mode?.let { files.chmod(path, it and 0xFFF) }
        // Times aren't set: BusyBox's touch can't take them in seconds everywhere.
        return status(id, OK, "")
    }

    private fun fsetstat(id: Int, handle: String, a: Attrs): ByteArray {
        when (val h = handles[handle]) {
            is Handle.Write -> a.size?.let {
                h.raf.setLength(it)
                h.dirty = true
            }
            is Handle.Read -> return setstat(id, h.path, a)
            else -> throw SftpException(FAILURE, "no such handle")
        }
        return status(id, OK, "")
    }

    private fun opendir(id: Int, path: String): ByteArray = handle(id, Handle.Dir(files.list(path)))

    private fun readdir(id: Int, handle: String): ByteArray {
        val h = handles[handle] as? Handle.Dir ?: throw SftpException(FAILURE, "no such handle")
        val batch = synchronized(h) {
            if (h.next >= h.entries.size) return status(id, EOF, "")
            h.entries.subList(h.next, minOf(h.next + DIR_BATCH, h.entries.size)).also { h.next += it.size }
        }
        return reply(NAME, id) {
            u32(batch.size)
            for (e in batch) {
                string(e.name)
                string(longName(e))
                attrs(e.attrs)
            }
        }
    }

    private fun realpath(id: Int, path: String): ByteArray {
        val p = normalize(path)
        return reply(NAME, id) {
            u32(1)
            string(p)
            string(p)
            u32(0)
        }
    }

    private fun readlink(id: Int, path: String): ByteArray {
        val target = files.readlink(path)
        return reply(NAME, id) {
            u32(1)
            string(target)
            string(target)
            u32(0)
        }
    }

    private fun handle(id: Int, h: Handle): ByteArray {
        val name = nextHandle.getAndIncrement().toString()
        handles[name] = h
        return reply(HANDLE, id) { string(name) }
    }

    private inline fun ok(id: Int, block: () -> Unit): ByteArray {
        block()
        return status(id, OK, "")
    }

    private fun attrs(id: Int, a: RemoteFiles.Attrs): ByteArray = reply(ATTRS, id) { attrs(a) }

    private fun status(id: Int, code: Int, message: String): ByteArray = reply(STATUS, id) {
        u32(code)
        string(message)
        string("")
    }

    private fun reply(type: Int, id: Int? = null, body: Writer.() -> Unit): ByteArray {
        val w = Writer()
        w.u8(type)
        id?.let { w.u32(it) }
        w.body()
        val payload = w.bytes.toByteArray()
        return ByteArrayOutputStream(payload.size + 4).apply {
            DataOutputStream(this).writeInt(payload.size)
            write(payload)
        }.toByteArray()
    }

    /** Attributes of a request: each null when not set. */
    private class Attrs(val size: Long?, val mode: Int?)

    private class Reader(val b: ByteArray) {
        private val d = DataInputStream(b.inputStream())

        fun u8(): Int = d.readUnsignedByte()
        fun u32(): Int = d.readInt()
        fun u64(): Long = d.readLong()
        fun bytes(): ByteArray = ByteArray(u32()).also { d.readFully(it) }
        fun string(): String = String(bytes(), Charsets.UTF_8)
        fun handleId(): String = string()

        /** Past a request's id, for a look at what follows. */
        fun skipId(): Reader = also { u32() }

        fun attrs(): Attrs {
            val flags = u32()
            val size = if ((flags and ATTR_SIZE) != 0) u64() else null
            if ((flags and ATTR_UIDGID) != 0) {
                u32()
                u32()
            }
            val mode = if ((flags and ATTR_PERMISSIONS) != 0) u32() else null
            if ((flags and ATTR_ACMODTIME) != 0) {
                u32()
                u32()
            }
            if ((flags and ATTR_EXTENDED) != 0) repeat(u32()) {
                bytes()
                bytes()
            }
            return Attrs(size, mode)
        }
    }

    private class Writer {
        val bytes = ByteArrayOutputStream()
        private val d = DataOutputStream(bytes)

        fun u8(v: Int) = d.writeByte(v)
        fun u32(v: Int) = d.writeInt(v)
        fun u64(v: Long) = d.writeLong(v)
        fun bytes(v: ByteArray) {
            u32(v.size)
            d.write(v)
        }
        fun string(v: String) = bytes(v.toByteArray(Charsets.UTF_8))

        fun attrs(a: RemoteFiles.Attrs) {
            u32(ATTR_SIZE or ATTR_UIDGID or ATTR_PERMISSIONS or ATTR_ACMODTIME)
            u64(a.size)
            u32(a.uid)
            u32(a.gid)
            u32(a.mode)
            u32(a.mtime.toInt())
            u32(a.mtime.toInt())
        }
    }

    companion object {
        const val INIT = 1
        const val VERSION = 2
        const val OPEN = 3
        const val CLOSE = 4
        const val READ = 5
        const val WRITE = 6
        const val LSTAT = 7
        const val FSTAT = 8
        const val SETSTAT = 9
        const val FSETSTAT = 10
        const val OPENDIR = 11
        const val READDIR = 12
        const val REMOVE = 13
        const val MKDIR = 14
        const val RMDIR = 15
        const val REALPATH = 16
        const val STAT = 17
        const val RENAME = 18
        const val READLINK = 19
        const val SYMLINK = 20
        const val EXTENDED = 200
        const val STATUS = 101
        const val HANDLE = 102
        const val DATA = 103
        const val NAME = 104
        const val ATTRS = 105

        const val OK = 0
        const val EOF = 1
        const val NO_SUCH_FILE = 2
        const val PERMISSION_DENIED = 3
        const val FAILURE = 4
        const val OP_UNSUPPORTED = 8

        const val FXF_READ = 1
        const val FXF_WRITE = 2
        const val FXF_APPEND = 4
        const val FXF_CREAT = 8
        const val FXF_TRUNC = 0x10
        const val FXF_EXCL = 0x20

        const val ATTR_SIZE = 1
        const val ATTR_UIDGID = 2
        const val ATTR_PERMISSIONS = 4
        const val ATTR_ACMODTIME = 8
        const val ATTR_EXTENDED = Int.MIN_VALUE

        const val POSIX_RENAME = "posix-rename@openssh.com"

        /** sshfs sends at most 64 KB of data in one request; a little more for the header. */
        private const val MAX_PACKET = 256 * 1024
        private const val DIR_BATCH = 100
        private const val COPY_BLOCK = 4 * 1024 * 1024

        /** [path] absolute, without `.`, `..` or doubled slashes; relative paths start at `/`. */
        fun normalize(path: String): String {
            val parts = ArrayDeque<String>()
            for (p in path.split('/')) when (p) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(p)
            }
            return "/" + parts.joinToString("/")
        }

        /** An `ls -l` line for READDIR; sshfs reads the attributes, not this. */
        fun longName(e: RemoteFiles.Entry): String {
            val m = e.attrs.mode
            val type = when (m and 0xF000) {
                0x4000 -> 'd'
                0xA000 -> 'l'
                else -> '-'
            }
            val perms = "rwxrwxrwx".mapIndexed { i, c -> if ((m and (0x100 shr i)) != 0) c else '-' }.joinToString("")
            return "$type$perms 1 ${e.attrs.uid} ${e.attrs.gid} ${e.attrs.size} ${e.attrs.mtime} ${e.name}"
        }
    }
}
