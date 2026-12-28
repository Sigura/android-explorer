package com.mediaviewer.data

import com.mediaviewer.data.fs.Archive
import com.mediaviewer.data.fs.ArchiveFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class ArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val longName = "очень длинное имя файла ".repeat(4) + ".txt"

    /** A folder with a nested file whose path is over 100 bytes, an empty folder and a loose file beside it. */
    private fun tree(): Pair<File, List<String>> {
        val dir = tmp.newFolder("src")
        val album = File(dir, "Album").apply { mkdir() }
        File(album, "a.txt").writeText("first")
        File(album, "empty").mkdir()
        File(album, longName).writeText("long")
        File(dir, "big.bin").writeBytes(ByteArray(3_000_001) { (it % 251).toByte() })
        return dir to listOf(album.path, File(dir, "big.bin").path)
    }

    private fun contents(root: File): Map<String, String> =
        root.walkTopDown().filter { it != root }.associate { f ->
            val name = f.relativeTo(root).invariantSeparatorsPath + (if (f.isDirectory) "/" else "")
            name to (if (f.isDirectory) "" else f.readBytes().contentHashCode().toString())
        }

    @Test
    fun `a zip holds the folders and files under their names`() = runBlocking {
        val (dir, sources) = tree()
        val target = File(dir, "Album.zip")
        assertEquals(3, Archive.create(sources, target, ArchiveFormat.ZIP))
        val out = tmp.newFolder("zip")
        ZipInputStream(target.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(out, e.name)
                if (e.isDirectory) f.mkdirs() else f.apply { parentFile.mkdirs() }.writeBytes(z.readBytes())
            }
        }
        val src = contents(dir).filterKeys { !it.endsWith(".zip") }
        assertEquals(src, contents(out))
        assertTrue(longName in File(out, "Album").list()!!)
    }

    @Test
    fun `GNU tar reads the tar gz back, the long name too`() = runBlocking {
        val (dir, sources) = tree()
        val target = File(dir, "Album.tar.gz")
        Archive.create(sources, target, ArchiveFormat.TAR_GZ)
        val out = tmp.newFolder("tar")
        val p = ProcessBuilder("tar", "-xzf", target.path, "-C", out.path).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        assertEquals(log, 0, p.waitFor())
        assertEquals(contents(dir).filterKeys { !it.endsWith(".tar.gz") }, contents(out))
    }

    @Test
    fun `Stop leaves neither the archive nor its part file`() {
        val (dir, sources) = tree()
        val target = File(dir, "Album.zip")
        try {
            runBlocking { Archive.create(sources, target, ArchiveFormat.ZIP) { i, _, _ -> if (i == 1) coroutineContext.cancel() } }
        } catch (e: CancellationException) {
        }
        assertEquals(listOf("Album", "big.bin"), dir.list()!!.sorted())
    }

    @Test
    fun `the name offered is the one item's, else the folder's`() {
        val (dir, sources) = tree()
        assertEquals("Album", Archive.suggestedName(sources.take(1)))
        assertEquals("big", Archive.suggestedName(sources.drop(1)))
        assertEquals("src", Archive.suggestedName(sources))
        assertEquals(dir.name, Archive.suggestedName(sources))
    }
}
