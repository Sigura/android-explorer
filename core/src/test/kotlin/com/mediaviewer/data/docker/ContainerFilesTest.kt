package com.mediaviewer.data.docker

import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.data.sftp.SftpException
import com.mediaviewer.data.sftp.SftpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ContainerFilesTest {
    /** Answers each script with the next of [answers]; keeps the scripts. */
    private class FakeShell(vararg answers: Pair<Int, String>) : ContainerShell {
        val scripts = ArrayList<String>()
        private val queue = ArrayDeque(answers.map { ContainerShell.Result(it.first, it.second.toByteArray()) })

        override fun run(script: String): ContainerShell.Result {
            scripts.add(script)
            return queue.removeFirst()
        }

        override fun upload(script: String, input: File): ContainerShell.Result = run(script)
    }

    @Test
    fun listingFromStat() {
        // `stat -L -c '%f %s %Y %u %g %n'` prints the same in GNU coreutils 9.4 (checked) and BusyBox.
        val out = "81a4 0 1798823897 1000 1000 .hidden\n81a4 0 1798823897 1000 1000 -dash\n81a4 11 1798823897 1000 1000 a b.txt\n41ed 4096 1798823897 0 0 sub\n"
        val sh = FakeShell(0 to out)
        val entries = ContainerFiles(sh).list("/my dir")
        assertEquals(listOf(".hidden", "-dash", "a b.txt", "sub"), entries.map { it.name })
        assertEquals(RemoteFiles.Attrs(11, 0x81A4, 1798823897, 1000, 1000), entries[2].attrs)
        assertTrue(entries[3].attrs.isDirectory)
        val script = sh.scripts.single()
        assertTrue(script, script.startsWith("[ -d '/my dir' ] || exit 2; cd -- '/my dir' 2>/dev/null || exit 3; "))
        assertTrue(script, "stat -L -c '%f %s %Y %u %g %n' -- .[!.]* ..?* * 2>/dev/null" in script)
    }

    @Test
    fun listingSkipsWhatIsntALine() {
        assertEquals(emptyList<RemoteFiles.Entry>(), ContainerFiles.parseList(""))
        assertEquals(listOf("ok"), ContainerFiles.parseList("garbage\n81a4 1 2 3 4 ok\nx y z 1 2 three\n41ed 1 2 3 4 .\n").map { it.name })
        assertNull(ContainerFiles.parseStat("81a4 nope 2 3 4"))
    }

    @Test
    fun statAndFailures() {
        val files = ContainerFiles(FakeShell(0 to "81a4 5 100 0 0\n", 2 to "", 3 to "", 1 to ""))
        assertEquals(RemoteFiles.Attrs(5, 0x81A4, 100), files.stat("/a"))
        for (want in listOf(SftpServer.NO_SUCH_FILE, SftpServer.PERMISSION_DENIED, SftpServer.FAILURE)) {
            try {
                files.stat("/a")
                fail("no error")
            } catch (e: SftpException) {
                assertEquals(want, e.status)
            }
        }
    }

    @Test
    fun readsWholeBlocksAndCutsThem() {
        val block = ContainerFiles.BLOCK
        // Offset 4100 = block 1, 4 bytes in; 10 bytes fit in that block.
        val sh = FakeShell(0 to "abcd0123456789rest", 0 to "ab")
        val files = ContainerFiles(sh)
        assertArrayEquals("0123456789".toByteArray(), files.read("/f", block + 4L, 10))
        assertTrue(sh.scripts[0], "dd if=/f bs=$block skip=1 count=1 2>/dev/null" in sh.scripts[0])
        // Past the end: dd gave less than the offset into its block.
        assertArrayEquals(ByteArray(0), files.read("/f", 4L, 10))
    }

    @Test
    fun readAcrossBlocksAsksForEnough() {
        val sh = FakeShell(0 to "")
        ContainerFiles(sh).read("/f", 4000, 200)
        assertTrue(sh.scripts[0], "skip=0 count=2" in sh.scripts[0])
    }

    @Test
    fun changesAreQuoted() {
        val sh = FakeShell(0 to "", 0 to "", 0 to "", 0 to "", 0 to "", 0 to "", 0 to "", 0 to "")
        val f = ContainerFiles(sh)
        f.write("/d/it's.txt", File("unused"))
        f.remove("/d/a b")
        f.mkdir("/d/n")
        f.rmdir("/d/n")
        f.rename("/a", "/b", overwrite = false)
        f.rename("/a", "/b", overwrite = true)
        f.truncate("/a", 0)
        f.chmod("/a", 0x81ED)
        assertTrue(sh.scripts[0], "cat > '/d/it'\\''s.txt'" in sh.scripts[0])
        assertTrue(sh.scripts[1], "rm -f -- '/d/a b'" in sh.scripts[1])
        assertTrue(sh.scripts[2], "mkdir -- /d/n" in sh.scripts[2])
        assertTrue(sh.scripts[3], "rmdir -- /d/n" in sh.scripts[3])
        // A plain rename never replaces; posix-rename replaces a file but not a folder.
        assertTrue(sh.scripts[4], "{ [ -e /b ] || [ -L /b ]; } && exit 4" in sh.scripts[4])
        assertTrue(sh.scripts[5], "[ -d /b ] && exit 4" in sh.scripts[5])
        assertTrue(sh.scripts[5], "mv -f -- /a /b" in sh.scripts[5])
        assertTrue(sh.scripts[6], "truncate -s 0 -- /a" in sh.scripts[6])
        assertTrue(sh.scripts[7], "chmod 755 -- /a" in sh.scripts[7])
    }
}
