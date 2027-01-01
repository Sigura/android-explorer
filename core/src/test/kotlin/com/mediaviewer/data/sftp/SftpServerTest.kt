package com.mediaviewer.data.sftp

import com.mediaviewer.data.sftp.SftpServer.Companion.ATTRS
import com.mediaviewer.data.sftp.SftpServer.Companion.DATA
import com.mediaviewer.data.sftp.SftpServer.Companion.HANDLE
import com.mediaviewer.data.sftp.SftpServer.Companion.NAME
import com.mediaviewer.data.sftp.SftpServer.Companion.STATUS
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class SftpServerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Files in memory: folders by path, files by path with their bytes; every read is logged. */
    private class MemoryFiles : RemoteFiles {
        val dirs = mutableSetOf("/")
        val files = LinkedHashMap<String, ByteArray>()
        val reads = ArrayList<Pair<Long, Int>>()

        private fun missing(p: String): Nothing = throw SftpException(SftpServer.NO_SUCH_FILE, "$p doesn't exist")

        override fun stat(path: String): RemoteFiles.Attrs = when {
            path in dirs -> RemoteFiles.Attrs(4096, 0x41ED, 100)
            path in files -> RemoteFiles.Attrs(files.getValue(path).size.toLong(), 0x81A4, 200, 1000, 1000)
            else -> missing(path)
        }

        override fun list(dir: String): List<RemoteFiles.Entry> {
            if (dir !in dirs) missing(dir)
            val prefix = dir.trimEnd('/') + "/"
            return (dirs + files.keys).filter { it != dir && it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.sorted()
                .map { RemoteFiles.Entry(it.removePrefix(prefix), stat(it)) }
        }

        override fun read(path: String, offset: Long, length: Int): ByteArray {
            reads.add(offset to length)
            val b = files[path] ?: missing(path)
            if (offset >= b.size) return ByteArray(0)
            return b.copyOfRange(offset.toInt(), minOf(b.size, (offset + length).toInt()))
        }

        override fun write(path: String, data: File) {
            files[path] = data.readBytes()
        }

        override fun remove(path: String) {
            files.remove(path) ?: missing(path)
        }

        override fun mkdir(path: String) {
            if (!dirs.add(path)) throw SftpException(SftpServer.FAILURE, "exists")
        }

        override fun rmdir(path: String) {
            if (!dirs.remove(path)) missing(path)
        }

        override fun rename(from: String, to: String, overwrite: Boolean) {
            if (!overwrite && to in files) throw SftpException(SftpServer.FAILURE, "exists")
            files[to] = files.remove(from) ?: missing(from)
        }

        override fun truncate(path: String, size: Long) {
            files[path] = (files[path] ?: missing(path)).copyOf(size.toInt())
        }

        override fun chmod(path: String, mode: Int) = Unit
    }

    private val files = MemoryFiles()
    private val server by lazy { SftpServer(files, tmp.root, readBlock = 8) }
    private var nextId = 1

    private fun packet(type: Int, withId: Boolean = true, body: DataOutputStream.() -> Unit): ByteArray {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply {
            writeByte(type)
            if (withId) writeInt(nextId++)
            body()
        }
        return b.toByteArray()
    }

    private fun DataOutputStream.str(s: String) = bytes(s.toByteArray())
    private fun DataOutputStream.bytes(b: ByteArray) {
        writeInt(b.size)
        write(b)
    }
    private fun DataOutputStream.noAttrs() = writeInt(0)

    /** The reply's type and a reader at its body (after the id). */
    private fun send(p: ByteArray): Pair<Int, DataInputStream> {
        val r = DataInputStream(ByteArrayInputStream(server.answer(p)))
        assertEquals(r.available() - 4, r.readInt())
        val type = r.readUnsignedByte()
        if (type != SftpServer.VERSION) r.readInt()
        return type to r
    }

    private fun DataInputStream.str(): String = String(ByteArray(readInt()).also { readFully(it) })

    private fun status(p: ByteArray): Int {
        val (type, r) = send(p)
        assertEquals(STATUS, type)
        return r.readInt()
    }

    private fun handleOf(p: ByteArray): String {
        val (type, r) = send(p)
        assertEquals(HANDLE, type)
        return r.str()
    }

    private fun open(path: String, flags: Int) = handleOf(packet(SftpServer.OPEN) { str(path); writeInt(flags); noAttrs() })
    private fun close(h: String) = status(packet(SftpServer.CLOSE) { str(h) })

    private fun read(h: String, offset: Long, length: Int): ByteArray? {
        val (type, r) = send(packet(SftpServer.READ) { str(h); writeLong(offset); writeInt(length) })
        if (type == STATUS) {
            assertEquals(SftpServer.EOF, r.readInt())
            return null
        }
        assertEquals(DATA, type)
        return ByteArray(r.readInt()).also { r.readFully(it) }
    }

    @Test
    fun versionWithPosixRename() {
        val (type, r) = send(packet(SftpServer.INIT, withId = false) { writeInt(3) })
        assertEquals(SftpServer.VERSION, type)
        assertEquals(3, r.readInt())
        assertEquals(SftpServer.POSIX_RENAME, r.str())
        assertEquals("1", r.str())
    }

    @Test
    fun statAndMissingFiles() {
        files.files["/a.txt"] = "hello".toByteArray()
        val (type, r) = send(packet(SftpServer.STAT) { str("/a.txt") })
        assertEquals(ATTRS, type)
        assertEquals(0xF, r.readInt())
        assertEquals(5L, r.readLong())
        assertEquals(1000, r.readInt())
        assertEquals(1000, r.readInt())
        assertEquals(0x81A4, r.readInt())
        r.readInt()
        assertEquals(200, r.readInt())
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.LSTAT) { str("/nope") }))
    }

    @Test
    fun listingInBatchesThenEof() {
        files.dirs.add("/d")
        repeat(150) { files.files["/d/f%03d".format(it)] = ByteArray(it) }
        val h = handleOf(packet(SftpServer.OPENDIR) { str("/d") })
        val names = ArrayList<String>()
        while (true) {
            val (type, r) = send(packet(SftpServer.READDIR) { str(h) })
            if (type == STATUS) {
                assertEquals(SftpServer.EOF, r.readInt())
                break
            }
            assertEquals(NAME, type)
            repeat(r.readInt()) {
                names.add(r.str())
                r.str()
                assertEquals(0xF, r.readInt())
                r.readLong()
                repeat(5) { r.readInt() }
            }
        }
        assertEquals(150, names.size)
        assertEquals("f000", names.first())
        assertEquals(SftpServer.OK, close(h))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.OPENDIR) { str("/none") }))
    }

    @Test
    fun readsComeFromOneBlockUntilTheyLeaveIt() {
        files.files["/f"] = "0123456789abcdef".toByteArray()
        val h = open("/f", SftpServer.FXF_READ)
        assertArrayEquals("012".toByteArray(), read(h, 0, 3))
        assertArrayEquals("345".toByteArray(), read(h, 3, 3))
        // The block was 8 bytes: one fetch so far.
        assertEquals(listOf(0L to 8), files.reads)
        assertArrayEquals("9abcdef".toByteArray(), read(h, 9, 10))
        assertEquals(null, read(h, 16, 4))
        assertEquals(SftpServer.OK, close(h))
    }

    @Test
    fun aNewFileIsSentWholeAtClose() {
        files.dirs.add("/d")
        val h = open("/d/new.txt", SftpServer.FXF_WRITE or SftpServer.FXF_CREAT or SftpServer.FXF_TRUNC)
        assertEquals(SftpServer.OK, status(packet(SftpServer.WRITE) { str(h); writeLong(0); bytes("hello ".toByteArray()) }))
        assertEquals(SftpServer.OK, status(packet(SftpServer.WRITE) { str(h); writeLong(6); bytes("world".toByteArray()) }))
        assertFalse("/d/new.txt" in files.files)
        assertEquals(SftpServer.OK, close(h))
        assertEquals("hello world", String(files.files.getValue("/d/new.txt")))
        // The temporary file is gone.
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test
    fun anEmptyNewFileIsMadeToo() {
        val h = open("/empty", SftpServer.FXF_WRITE or SftpServer.FXF_CREAT or SftpServer.FXF_TRUNC)
        assertEquals(SftpServer.OK, close(h))
        assertEquals(0, files.files.getValue("/empty").size)
    }

    @Test
    fun aWriteIntoAnExistingFileKeepsTheRest() {
        files.files["/f"] = "0123456789".toByteArray()
        val h = open("/f", SftpServer.FXF_READ or SftpServer.FXF_WRITE)
        assertEquals(SftpServer.OK, status(packet(SftpServer.WRITE) { str(h); writeLong(2); bytes("AB".toByteArray()) }))
        assertArrayEquals("01AB4".toByteArray(), read(h, 0, 5))
        assertEquals(SftpServer.OK, close(h))
        assertEquals("01AB456789", String(files.files.getValue("/f")))
    }

    @Test
    fun openFlagsAreHonoured() {
        files.files["/f"] = ByteArray(1)
        assertEquals(SftpServer.FAILURE, status(packet(SftpServer.OPEN) { str("/f"); writeInt(SftpServer.FXF_WRITE or SftpServer.FXF_CREAT or SftpServer.FXF_EXCL); noAttrs() }))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.OPEN) { str("/g"); writeInt(SftpServer.FXF_WRITE); noAttrs() }))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.OPEN) { str("/g"); writeInt(SftpServer.FXF_READ); noAttrs() }))
        assertEquals(SftpServer.FAILURE, status(packet(SftpServer.OPEN) { str("/"); writeInt(SftpServer.FXF_READ); noAttrs() }))
    }

    @Test
    fun folderAndFileChanges() {
        files.files["/a"] = "x".toByteArray()
        files.files["/b"] = "y".toByteArray()
        assertEquals(SftpServer.OK, status(packet(SftpServer.MKDIR) { str("/d"); noAttrs() }))
        assertTrue("/d" in files.dirs)
        assertEquals(SftpServer.OK, status(packet(SftpServer.RMDIR) { str("/d") }))
        // Plain rename doesn't replace; posix-rename does.
        assertEquals(SftpServer.FAILURE, status(packet(SftpServer.RENAME) { str("/a"); str("/b") }))
        assertEquals(SftpServer.OK, status(packet(SftpServer.EXTENDED) { str(SftpServer.POSIX_RENAME); str("/a"); str("/b") }))
        assertEquals("x", String(files.files.getValue("/b")))
        assertEquals(SftpServer.OK, status(packet(SftpServer.SETSTAT) { str("/b"); writeInt(SftpServer.ATTR_SIZE); writeLong(0) }))
        assertEquals(0, files.files.getValue("/b").size)
        assertEquals(SftpServer.OK, status(packet(SftpServer.REMOVE) { str("/b") }))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.REMOVE) { str("/b") }))
        assertEquals(SftpServer.OP_UNSUPPORTED, status(packet(SftpServer.READLINK) { str("/a") }))
        assertEquals(SftpServer.OP_UNSUPPORTED, status(packet(SftpServer.EXTENDED) { str("statvfs@openssh.com"); str("/") }))
    }

    @Test
    fun realpath() {
        assertEquals("/", SftpServer.normalize("."))
        assertEquals("/a/c", SftpServer.normalize("/a/b/../c/./"))
        assertEquals("/", SftpServer.normalize("/.."))
        val (type, r) = send(packet(SftpServer.REALPATH) { str("a//b") })
        assertEquals(NAME, type)
        assertEquals(1, r.readInt())
        assertEquals("/a/b", r.str())
    }

    @Test
    fun serveAnswersInOrderUntilTheInputEnds() {
        files.files["/f"] = "hi".toByteArray()
        val input = ByteArrayOutputStream()
        for (p in listOf(packet(SftpServer.INIT, withId = false) { writeInt(3) }, packet(SftpServer.STAT) { str("/f") })) {
            DataOutputStream(input).apply {
                writeInt(p.size)
                write(p)
            }
        }
        val out = ByteArrayOutputStream()
        server.serve(ByteArrayInputStream(input.toByteArray()), out)
        val r = DataInputStream(ByteArrayInputStream(out.toByteArray()))
        r.skipBytes(r.readInt())
        r.readInt()
        assertEquals(ATTRS, r.readUnsignedByte())
    }

    @Test
    fun longNames() {
        assertEquals("drwxr-xr-x 1 0 0 4096 100 d", SftpServer.longName(RemoteFiles.Entry("d", RemoteFiles.Attrs(4096, 0x41ED, 100))))
        assertEquals("-rw-r--r-- 1 1000 1000 5 200 a b", SftpServer.longName(RemoteFiles.Entry("a b", RemoteFiles.Attrs(5, 0x81A4, 200, 1000, 1000))))
    }
}
