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
import com.mediaviewer.data.fs.TextFile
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

    // ------------------------------------------------------------------ writing (todo §14.12)

    /** Every change on [archive]: add and replace, a new folder, rename and delete folders, Undo, the editor's save. */
    private fun checkWrites(archive: File) {
        val root = archive.path
        names(root) // lists it, as the folder view does
        val news = tmp.newFolder("news-${archive.name}")
        File(news, "note.txt").writeText("new")
        File(news, "Shots").apply { mkdir() }.also { File(it, "s.txt").writeText("shot") }
        File(news, "a.txt").writeText("replaced")
        Archives.discard(Archives.add("$root/Album", listOf(File(news, "note.txt"), File(news, "Shots"), File(news, "a.txt"))))
        assertEquals("new", String(Archives.read("$root/Album/note.txt")!!))
        assertEquals("shot", String(Archives.read("$root/Album/Shots/s.txt")!!))
        assertEquals("replaced", String(Archives.read("$root/Album/a.txt")!!))
        assertEquals(1, names("$root/Album").count { it.first == "a.txt" })
        // The 3 MB file is copied over, not lost.
        assertEquals(3_000_001L, Archives.stat("$root/big.bin")!!.size)

        Archives.discard(Archives.mkdir("$root/Empty one"))
        assertTrue("Empty one" to MediaType.FOLDER in names(root))

        Archives.discard(Archives.rename("$root/Album", "Photos"))
        assertEquals(setOf("Photos", "big.bin", "Empty one"), names(root).map { it.first }.toSet())
        assertEquals("shot", String(Archives.read("$root/Photos/Shots/s.txt")!!))
        assertEquals(longName to MediaType.OTHER in names("$root/Photos"), true)

        // Delete with Undo: the old archive comes back.
        val undo = Archives.delete(listOf("$root/Photos/Shots", "$root/big.bin"))
        assertEquals(setOf("Photos", "Empty one"), names(root).map { it.first }.toSet())
        assertTrue(Archives.restore(undo))
        assertEquals(setOf("Photos", "big.bin", "Empty one"), names(root).map { it.first }.toSet())
        assertTrue("Shots" to MediaType.FOLDER in names("$root/Photos"))
        // No .part or .undo left beside it.
        assertEquals(listOf(archive.name), archive.parentFile.list()!!.filter { it.contains(archive.name) })

        // The editor: open, change, save; a second save from the old copy sees the change.
        val doc = (TextFile.load(File("$root/Photos/note.txt"), Charsets.UTF_8, null) as TextFile.Load.Ok).doc
        assertTrue(!doc.readOnly)
        assertTrue(TextFile.save(doc, "edited") is TextFile.Save.Ok)
        assertEquals("edited", String(Archives.read("$root/Photos/note.txt")!!))
        Thread.sleep(1100) // tar and 7z keep times to the second
        assertTrue(TextFile.save(doc, "again") is TextFile.Save.Changed)
        assertNull(TextFile.create(File("$root/Photos/blank.txt")))
        assertEquals(0L, Archives.stat("$root/Photos/blank.txt")!!.size)
        assertEquals("note.txt already exists", TextFile.create(File("$root/Photos/note.txt")))
    }

    @Test
    fun `zip, tar gz and 7z take changes`() = runBlocking {
        Archives.cacheDir = tmp.newFolder("cache")
        val (dir, sources) = tree()
        val zip = File(tmp.newFolder("z"), "album.zip").also { Archive.create(sources, it, ArchiveFormat.ZIP) }
        checkWrites(zip)
        val tgz = File(tmp.newFolder("t"), "album.tar.gz").also { Archive.create(sources, it, ArchiveFormat.TAR_GZ) }
        checkWrites(tgz)
        assertEquals(Archives.Format.TAR_GZ, Archives.formatOf(tgz))
        // GNU tar still reads it.
        val p = ProcessBuilder("tar", "-tzf", tgz.path).redirectErrorStream(true).start()
        val listing = p.inputStream.bufferedReader().readText()
        assertEquals(listing, 0, p.waitFor())
        assertTrue(listing, "Photos/note.txt" in listing)
        val seven = File(tmp.newFolder("s"), "album.7z")
        SevenZOutputFile(seven).use { z ->
            for (f in dir.walkTopDown().filter { it != dir }) {
                z.putArchiveEntry(z.createArchiveEntry(f, f.relativeTo(dir).invariantSeparatorsPath))
                if (f.isFile) z.write(f.readBytes())
                z.closeArchiveEntry()
            }
        }
        checkWrites(seven)
    }

    @Test
    fun `zip, tar gz and 7z unpack folders and files elsewhere`() = runBlocking {
        Archives.cacheDir = tmp.newFolder("cache")
        val (dir, sources) = tree()
        val zip = File(tmp.newFolder("uz"), "album.zip").also { Archive.create(sources, it, ArchiveFormat.ZIP) }
        val tgz = File(tmp.newFolder("ut"), "album.tar.gz").also { Archive.create(sources, it, ArchiveFormat.TAR_GZ) }
        val seven = File(tmp.newFolder("us"), "album.7z")
        SevenZOutputFile(seven).use { z ->
            for (f in dir.walkTopDown().filter { it != dir }) {
                z.putArchiveEntry(z.createArchiveEntry(f, f.relativeTo(dir).invariantSeparatorsPath))
                if (f.isFile) z.write(f.readBytes())
                z.closeArchiveEntry()
            }
        }
        val src = contents(dir)
        for (archive in listOf(zip, tgz, seven)) {
            val out = tmp.newFolder("out-${archive.name}")
            File(out, "big.bin").writeText("already here")
            val moved = ArrayList<Pair<String, String>>()
            val r = Archives.unpack(listOf("${archive.path}/Album", "${archive.path}/big.bin"), out, { _, _, _ -> }) { s, t -> moved += s.substringAfterLast('/') to t.name }
            assertEquals(archive.name, 2, r.done)
            assertEquals(archive.name, emptyList<Pair<String, String>>(), r.failed)
            // The clash gets a number, nothing is overwritten.
            assertEquals(listOf("Album" to "Album", "big.bin" to "big (1).bin"), moved)
            assertEquals("already here", File(out, "big.bin").readText())
            val got = contents(out).filterKeys { it != "big.bin" }.mapKeys { (k, _) -> k.replace("big (1).bin", "big.bin") }
            assertEquals(archive.name, src, got)
        }
        // Under an operation, unpacking counts the bytes it writes: all of the entries' sizes.
        val op = com.mediaviewer.data.fs.FileOperations.start(com.mediaviewer.data.fs.FileOperations.Kind.UNPACK, "Unpacking", bytesTotal = Archives.sizeOf("${zip.path}/Album")) {}
        try {
            kotlinx.coroutines.withContext(com.mediaviewer.data.fs.FileOperations.Context(op)) { Archives.unpack(listOf("${zip.path}/Album"), tmp.newFolder("counted"), { _, _, _ -> }) }
            val o = com.mediaviewer.data.fs.FileOperations.ops.value.single { it.id == op.id }
            assertEquals("first".length + "long".length.toLong(), o.bytesDone)
            assertEquals(o.bytesTotal, o.bytesDone)
        } finally {
            op.finish()
        }
        val gone = Archives.unpack(listOf("${zip.path}/nothing.txt"), tmp.newFolder("none"), { _, _, _ -> })
        assertEquals(0, gone.done)
        assertEquals("gone from the archive", gone.failed.single().second)
    }
    @Test
    fun `entries move within an archive, and Stop while it is written changes nothing`() = runBlocking {
        Archives.cacheDir = tmp.newFolder("cache")
        val (dir, sources) = tree()
        val zip = File(tmp.newFolder("mz"), "album.zip").also { Archive.create(sources, it, ArchiveFormat.ZIP) }
        val tgz = File(tmp.newFolder("mt"), "album.tar.gz").also { Archive.create(sources, it, ArchiveFormat.TAR_GZ) }
        for (archive in listOf(zip, tgz)) {
            val root = archive.path
            names(root)
            Archives.discard(Archives.mkdir("$root/Box"))
            // A rewrite reports every file's bytes it writes, kept or new: what the archive holds plus what comes in.
            val extra = File(tmp.newFolder("extra-${archive.name}"), "extra.bin").apply { writeBytes(ByteArray(1234)) }
            val held = Archives.contentSize(root)
            var counted = 0L
            Archives.discard(Archives.add(root, listOf(extra), written = { counted += it }))
            assertEquals(archive.name, held + 1234, counted)
            counted = 0L
            Archives.discard(Archives.delete(listOf("$root/extra.bin"), written = { counted += it }))
            assertEquals(archive.name, held, counted)
            val before = archive.readBytes()
            var entries = 0
            try {
                Archives.move(listOf("$root/Album", "$root/big.bin"), "$root/Box") { if (++entries == 3) throw CancellationException("Stop") }
            } catch (e: CancellationException) {
            }
            assertTrue(archive.name, before.contentEquals(archive.readBytes()))
            assertEquals(listOf(archive.name), archive.parentFile.list()!!.toList())

            Archives.discard(Archives.move(listOf("$root/Album", "$root/big.bin"), "$root/Box"))
            assertEquals(archive.name, setOf("Box"), names(root).map { it.first }.toSet())
            assertEquals(setOf("Album", "big.bin"), names("$root/Box").map { it.first }.toSet())
            assertEquals("first", String(Archives.read("$root/Box/Album/a.txt")!!))
            assertEquals(3_000_001L, Archives.stat("$root/Box/big.bin")!!.size)
            // Never over an entry of the same name, never into itself.
            Archives.discard(Archives.mkdir("$root/Album"))
            val clash = runCatching { Archives.move(listOf("$root/Box/Album"), root) }.exceptionOrNull()
            assertEquals("Album already exists there", clash?.message)
            val inside = runCatching { Archives.move(listOf("$root/Box"), "$root/Box/Album") }.exceptionOrNull()
            assertEquals("Can't move Box into itself", inside?.message)
        }
    }
}
