package com.mediaviewer.data

import com.mediaviewer.data.fs.Archive
import com.mediaviewer.data.fs.ArchiveFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import kotlinx.coroutines.flow.toList
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.Archives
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

    // ------------------------------------------------------------------ reading (todo §14.1)

    private fun names(path: String, hidden: Boolean = false) = runBlocking {
        val events = Archives.scan(path, hidden).toList()
        (events.single() as FolderScanner.Event.Batch).entries.map { it.name to it.type }.toSet()
    }

    private fun checkReads(archive: File) {
        val root = archive.path
        assertEquals(setOf("Album" to MediaType.FOLDER, "big.bin" to MediaType.OTHER), names(root))
        assertEquals(setOf("a.txt" to MediaType.OTHER, "empty" to MediaType.FOLDER, longName to MediaType.OTHER), names("$root/Album"))
        assertEquals("first", String(Archives.read("$root/Album/a.txt")!!))
        // Too big for a preview: not read.
        assertNull(Archives.read("$root/big.bin", max = 1000))
        val out = Archives.extract("$root/big.bin")
        assertEquals(3_000_001L, out.length())
        assertEquals(250, out.readBytes()[250].toInt() and 0xFF)
        assertEquals(root to "Album", Archives.split("$root/Album"))
        assertTrue(Archives.isInside("$root/Album/a.txt"))
    }

    @Test
    fun `zip, tar gz and 7z open as folders, by their content`() = runBlocking {
        Archives.cacheDir = tmp.newFolder("cache")
        val (dir, sources) = tree()
        val zip = File(tmp.root, "album.zip")
        Archive.create(sources, zip, ArchiveFormat.ZIP)
        checkReads(zip)
        val tgz = File(tmp.root, "album.tar.gz")
        Archive.create(sources, tgz, ArchiveFormat.TAR_GZ)
        assertEquals(Archives.Format.TAR_GZ, Archives.formatOf(tgz))
        checkReads(tgz)
        // The name doesn't matter, the first bytes do.
        val renamed = File(tmp.root, "album.dat").also { zip.copyTo(it) }
        assertEquals(Archives.Format.ZIP, Archives.formatOf(renamed))
        val seven = File(tmp.root, "album.7z")
        SevenZOutputFile(seven).use { z ->
            for (f in dir.walkTopDown().filter { it != dir }) {
                z.putArchiveEntry(z.createArchiveEntry(f, f.relativeTo(dir).invariantSeparatorsPath))
                if (f.isFile) z.write(f.readBytes())
                z.closeArchiveEntry()
            }
        }
        checkReads(seven)
        // A plain gzip of one file is no folder.
        val gz = File(tmp.root, "note.gz").also { f -> java.util.zip.GZIPOutputStream(f.outputStream()).use { it.write("hello".toByteArray()) } }
        assertNull(Archives.formatOf(gz))
    }

    @Test
    fun `folders only in paths are listed, and entries climbing out are not`() {
        val zip = File(tmp.root, "odd.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("deep/er/pic.png", "../evil.txt", "./top.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(n.toByteArray())
                z.closeEntry()
            }
        }
        assertEquals(setOf("deep" to MediaType.FOLDER, "top.txt" to MediaType.OTHER), names(zip.path))
        assertEquals(setOf("pic.png" to MediaType.IMAGE), names("${zip.path}/deep/er"))
        assertEquals(1 to 1, Archives.folderPreview("${zip.path}/deep/er")!!.let { (p, n) -> p.size to n })
    }

    @Test
    fun `a comic's cover is its first picture in natural order`() {
        val cbr = File(tmp.root, "comic.cbr")
        java.util.zip.ZipOutputStream(cbr.outputStream()).use { z ->
            for (n in listOf("p10.png", "__MACOSX/p1.png", "p2.png", "notes.txt")) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(n.toByteArray())
                z.closeEntry()
            }
        }
        assertEquals("p2.png", String(Archives.comicCover(cbr.path)!!))
    }
}
