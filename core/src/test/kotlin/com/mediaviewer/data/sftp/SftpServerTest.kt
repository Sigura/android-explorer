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
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SftpServerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Files in memory: folders by path, files by path with their bytes, symbolic links by path with their target; every read is logged. */
    private class MemoryFiles : RemoteFiles {
        val dirs = mutableSetOf("/")
        val files = LinkedHashMap<String, ByteArray>()
        val links = LinkedHashMap<String, String>()
        val reads = ArrayList<Pair<Long, Int>>()
        /** While set, a listing waits for it: a folder of a slow bucket. */
        @Volatile var listGate: CountDownLatch? = null

        private fun missing(p: String): Nothing = throw SftpException(SftpServer.NO_SUCH_FILE, "$p doesn't exist")

        override fun stat(path: String): RemoteFiles.Attrs = when {
            path in links -> links.getValue(path).let { t -> stat(SftpServer.normalize(if (t.startsWith("/")) t else path.substringBeforeLast('/') + "/" + t)) }
            path in dirs -> RemoteFiles.Attrs(4096, 0x41ED, 100)
            path in files -> RemoteFiles.Attrs(files.getValue(path).size.toLong(), 0x81A4, 200, 1000, 1000)
            else -> missing(path)
        }

        override fun lstat(path: String): RemoteFiles.Attrs =
            links[path]?.let { RemoteFiles.Attrs(it.length.toLong(), 0xA1FF, 300) } ?: stat(path)

        override fun readlink(path: String): String = links[path] ?: run {
            stat(path)
            throw SftpException(SftpServer.FAILURE, "$path isn't a link")
        }

        override fun list(dir: String): List<RemoteFiles.Entry> {
            listGate?.await(10, TimeUnit.SECONDS)
            if (dir !in dirs) missing(dir)
            val prefix = dir.trimEnd('/') + "/"
            return (dirs + files.keys + links.keys).filter { it != dir && it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.sorted()
                .map { RemoteFiles.Entry(it.removePrefix(prefix), lstat(it)) }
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
            links.remove(path) ?: files.remove(path) ?: missing(path)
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
        assertEquals(SftpServer.OP_UNSUPPORTED, status(packet(SftpServer.EXTENDED) { str("statvfs@openssh.com"); str("/") }))
    }

    /** The mode of an ATTRS reply. */
    private fun modeOf(p: ByteArray): Int {
        val (type, r) = send(p)
        assertEquals(ATTRS, type)
        assertEquals(0xF, r.readInt())
        r.readLong()
        r.readInt()
        r.readInt()
        return r.readInt()
    }

    private fun linksToFolderFileAndNothing() {
        files.dirs.add("/d")
        files.dirs.add("/etc")
        files.files["/f"] = "x".toByteArray()
        files.links["/d/to-folder"] = "/etc"
        files.links["/d/to-file"] = "../f"
        files.links["/d/dangling"] = "/missing"
        // As /proc/self/root in a container: a link back to /, which a walk must not go into.
        files.links["/d/root"] = "/"
    }

    @Test
    fun lstatShowsTheLinkAndStatWhatItPointsTo() {
        linksToFolderFileAndNothing()
        assertEquals(0xA1FF, modeOf(packet(SftpServer.LSTAT) { str("/d/to-folder") }))
        assertEquals(0x41ED, modeOf(packet(SftpServer.STAT) { str("/d/to-folder") }))
        assertEquals(0xA1FF, modeOf(packet(SftpServer.LSTAT) { str("/d/root") }))
        assertEquals(0xA1FF, modeOf(packet(SftpServer.LSTAT) { str("/d/to-file") }))
        assertEquals(0x81A4, modeOf(packet(SftpServer.STAT) { str("/d/to-file") }))
        assertEquals(0xA1FF, modeOf(packet(SftpServer.LSTAT) { str("/d/dangling") }))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.STAT) { str("/d/dangling") }))
    }

    @Test
    fun aListingShowsLinksAsLinks() {
        linksToFolderFileAndNothing()
        val h = handleOf(packet(SftpServer.OPENDIR) { str("/d") })
        val (type, r) = send(packet(SftpServer.READDIR) { str(h) })
        assertEquals(NAME, type)
        val modes = LinkedHashMap<String, Int>()
        repeat(r.readInt()) {
            val name = r.str()
            r.str()
            r.readInt()
            r.readLong()
            r.readInt()
            r.readInt()
            modes[name] = r.readInt()
            r.readInt()
            r.readInt()
        }
        assertEquals(mapOf("dangling" to 0xA1FF, "root" to 0xA1FF, "to-file" to 0xA1FF, "to-folder" to 0xA1FF), modes)
    }

    @Test
    fun readlinkAndRemovingALink() {
        linksToFolderFileAndNothing()
        for ((link, target) in listOf("/d/to-folder" to "/etc", "/d/to-file" to "../f", "/d/dangling" to "/missing")) {
            val (type, r) = send(packet(SftpServer.READLINK) { str(link) })
            assertEquals(NAME, type)
            assertEquals(1, r.readInt())
            assertEquals(target, r.str())
        }
        assertEquals(SftpServer.FAILURE, status(packet(SftpServer.READLINK) { str("/f") }))
        assertEquals(SftpServer.NO_SUCH_FILE, status(packet(SftpServer.READLINK) { str("/nope") }))
        assertEquals(SftpServer.OK, status(packet(SftpServer.REMOVE) { str("/d/dangling") }))
        assertEquals(SftpServer.OK, status(packet(SftpServer.REMOVE) { str("/d/to-folder") }))
        assertTrue("/etc" in files.dirs)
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

    /** [serve] on a thread of its own: [send] writes packets, [replies] are the ids answered so far, in order. */
    private inner class Session {
        private val toServer = PipedOutputStream()
        private val input = PipedInputStream(toServer, 1 shl 16)
        private val out = object : java.io.OutputStream() {
            val bytes = ByteArrayOutputStream()
            override fun write(b: Int) = synchronized(bytes) { bytes.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = synchronized(bytes) { bytes.write(b, off, len) }
        }
        private val runner = thread { server.serve(input, out) }

        fun send(p: ByteArray) = DataOutputStream(toServer).run {
            writeInt(p.size)
            write(p)
            flush()
        }

        fun replies(): List<Int> {
            val r = DataInputStream(ByteArrayInputStream(synchronized(out.bytes) { out.bytes.toByteArray() }))
            val ids = ArrayList<Int>()
            while (r.available() > 0) {
                val length = r.readInt()
                r.readUnsignedByte()
                ids.add(r.readInt())
                r.skipBytes(length - 5)
            }
            return ids
        }

        fun awaitReplies(n: Int): List<Int> {
            val until = System.currentTimeMillis() + 5_000
            while (replies().size < n && System.currentTimeMillis() < until) Thread.sleep(10)
            return replies()
        }

        fun end() {
            toServer.close()
            runner.join(5_000)
            assertFalse(runner.isAlive)
        }
    }

    @Test
    fun aLookupIsAnsweredWhileASlowListingRuns() {
        files.files["/f"] = "hi".toByteArray()
        val gate = CountDownLatch(1)
        files.listGate = gate
        val s = Session()
        val opendir = packet(SftpServer.OPENDIR) { str("/") }
        val stat = packet(SftpServer.STAT) { str("/f") }
        s.send(opendir)
        s.send(stat)
        assertEquals(listOf(2), s.awaitReplies(1))
        gate.countDown()
        assertEquals(listOf(2, 1), s.awaitReplies(2))
        s.end()
    }

    @Test
    fun aChangeWaitsForTheRequestsBeforeItAndTheOnesAfterItWaitForIt() {
        val gate = CountDownLatch(1)
        files.listGate = gate
        val s = Session()
        s.send(packet(SftpServer.OPENDIR) { str("/") })
        s.send(packet(SftpServer.MKDIR) { str("/new"); noAttrs() })
        s.send(packet(SftpServer.STAT) { str("/new") })
        Thread.sleep(200)
        assertEquals(emptyList<Int>(), s.replies())
        assertFalse("/new" in files.dirs)
        gate.countDown()
        assertEquals(listOf(1, 2, 3), s.awaitReplies(3))
        s.end()
    }

    @Test
    fun longNames() {
        assertEquals("drwxr-xr-x 1 0 0 4096 100 d", SftpServer.longName(RemoteFiles.Entry("d", RemoteFiles.Attrs(4096, 0x41ED, 100))))
        assertEquals("-rw-r--r-- 1 1000 1000 5 200 a b", SftpServer.longName(RemoteFiles.Entry("a b", RemoteFiles.Attrs(5, 0x81A4, 200, 1000, 1000))))
    }
}
