package com.mediaviewer.desktop

import com.mediaviewer.data.docker.ContainerFiles
import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * [ShellSession] and [ContainerFiles] against this computer's own `sh` (GNU coreutils here; BusyBox in an Alpine
 * container is the **verify** case), in a temporary folder standing for the container's `/`.
 */
class ShellSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root get() = tmp.root.path
    private val started = ArrayList<Process>()

    private fun start(cmd: List<String>): Process = ProcessBuilder(cmd).start().also { started.add(it) }

    private val session by lazy {
        ShellSession(open = { start(listOf("sh")) }, once = { script -> start(listOf("sh", "-c", script)) }, timeoutMs = 5_000)
    }
    private val files by lazy { ContainerFiles(session) }

    @After
    fun stop() {
        session.close()
        started.forEach { it.destroyForcibly() }
    }

    @Test
    fun outputExitCodeAndBinaryData() {
        val r = session.run("printf 'a\\nb'; exit 3")
        assertEquals(3, r.exit)
        assertEquals("a\nb", String(r.out))
        // Bytes that aren't text, a newline at the end included.
        val bin = session.run("printf '\\000\\377\\n'")
        assertArrayEquals(byteArrayOf(0, -1, '\n'.code.toByte()), bin.out)
        // exit ended only the subshell: the same sh answers again.
        assertEquals(1, started.size)
        assertEquals("ok", String(session.run("echo ok").out).trim())
    }

    @Test
    fun aScriptDoesntReadTheSessionsInput() {
        assertEquals(0, session.run("cat").out.size)
        assertEquals("still", String(session.run("echo still").out).trim())
    }

    @Test
    fun aHungCallKillsTheSessionAndTheNextStartsAnother() {
        val quick = ShellSession(open = { start(listOf("sh")) }, once = { null }, timeoutMs = 300)
        try {
            quick.run("sleep 5")
            fail("no timeout")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("doesn't answer"))
        }
        assertEquals("back", String(quick.run("echo back").out).trim())
        assertEquals(2, started.size)
        quick.close()
    }

    @Test
    fun aSlowCallHoldsOneSessionOfThePoolAndTheOthersAnswer() {
        val pool = ShellSessions(2) { ShellSession(open = { start(listOf("sh")) }, once = { null }, timeoutMs = 5_000) }
        try {
            // Light use runs one shell.
            assertEquals("a", String(pool.run("echo a").out).trim())
            assertEquals("b", String(pool.run("echo b").out).trim())
            assertEquals(1, started.size)
            val slow = thread { pool.run("sleep 2") }
            Thread.sleep(300)
            val t0 = System.nanoTime()
            assertEquals("quick", String(pool.run("echo quick").out).trim())
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_500)
            assertEquals(2, started.size)
            slow.join()
        } finally {
            pool.close()
        }
    }

    @Test
    fun readUntilTheMarker() {
        val r = ShellSession.readUntil(ByteArrayInputStream("data\nmore\nabc123 7\n".toByteArray()), "abc123")
        assertEquals(7, r.exit)
        assertEquals("data\nmore", String(r.out))
        try {
            ShellSession.readUntil(ByteArrayInputStream("no marker".toByteArray()), "abc123")
            fail("no error at the end")
        } catch (e: IOException) {
            // The shell ended.
        }
    }

    @Test
    fun filesThroughTheShell() {
        File(tmp.root, "my dir").mkdirs()
        File(tmp.root, "my dir/a b.txt").writeText("hello world")
        File(tmp.root, "my dir/.hidden").writeText("")
        File(tmp.root, "my dir/-dash").writeText("")
        File(tmp.root, "empty").mkdirs()

        assertEquals(listOf("-dash", ".hidden", "a b.txt"), files.list("$root/my dir").map { it.name }.sorted())
        assertEquals(emptyList<RemoteFiles.Entry>(), files.list("$root/empty"))
        assertEquals(11L, files.stat("$root/my dir/a b.txt").size)
        assertTrue(files.stat("$root/my dir").isDirectory)
        assertArrayEquals("world".toByteArray(), files.read("$root/my dir/a b.txt", 6, 100))
        assertArrayEquals(ByteArray(0), files.read("$root/my dir/a b.txt", 100, 10))
        expect(SftpServer.NO_SUCH_FILE) { files.stat("$root/nope") }
        expect(SftpServer.NO_SUCH_FILE) { files.list("$root/nope") }

        val src = tmp.newFile("upload").apply { writeText("it's new") }
        files.write("$root/my dir/it's.txt", src)
        assertEquals("it's new", File(tmp.root, "my dir/it's.txt").readText())
        files.rename("$root/my dir/it's.txt", "$root/my dir/moved", overwrite = false)
        expect(SftpServer.FAILURE) { files.rename("$root/my dir/moved", "$root/my dir/a b.txt", overwrite = false) }
        files.rename("$root/my dir/moved", "$root/my dir/a b.txt", overwrite = true)
        assertEquals("it's new", File(tmp.root, "my dir/a b.txt").readText())
        files.truncate("$root/my dir/a b.txt", 2)
        assertEquals("it", File(tmp.root, "my dir/a b.txt").readText())
        files.mkdir("$root/new")
        expect(SftpServer.FAILURE) { files.mkdir("$root/new") }
        files.rmdir("$root/new")
        files.remove("$root/my dir/-dash")
        assertFalse(File(tmp.root, "my dir/-dash").exists())
        expect(SftpServer.NO_SUCH_FILE) { files.remove("$root/my dir/-dash") }
        expect(SftpServer.FAILURE) { files.remove("$root/my dir") }
    }

    @Test
    fun aBigFileReadsWhole() {
        val data = ByteArray(300_000) { (it * 31).toByte() }
        File(tmp.root, "big").writeBytes(data)
        val got = java.io.ByteArrayOutputStream()
        var at = 0L
        while (true) {
            val b = files.read("$root/big", at, 65_536)
            if (b.isEmpty()) break
            got.write(b)
            at += b.size
        }
        assertArrayEquals(data, got.toByteArray())
    }

    private fun expect(status: Int, block: () -> Unit) {
        try {
            block()
            fail("no error")
        } catch (e: SftpException) {
            assertEquals(status, e.status)
        }
    }
}
