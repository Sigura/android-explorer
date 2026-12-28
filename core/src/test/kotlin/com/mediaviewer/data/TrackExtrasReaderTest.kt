package com.mediaviewer.data

import com.mediaviewer.data.history.BookFolder
import com.mediaviewer.data.tags.ArraySource
import com.mediaviewer.data.tags.ByteSource
import com.mediaviewer.data.tags.TrackExtrasReader
import com.mediaviewer.data.tags.TrackPictures
import com.mediaviewer.data.tags.TrackTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import java.io.File

class TrackExtrasReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** "Decodes" an image to its file name; the title tag comes from [titles]. */
    private class NamePictures(val titles: Map<String, String> = emptyMap()) : TrackPictures<String> {
        override fun tags(file: File, px: Int, frame: Boolean) = TrackTags<String>(titles[file.name], null)
        override fun decode(file: File, px: Int): String? = file.name
        override fun decode(bytes: ByteArray, px: Int): String? = "embedded ${bytes.size} bytes"
    }

    @Test
    fun lyricsFromTheCompanionFileAndTheImageNamedLikeTheTrack() = runBlocking {
        val dir = tmp.newFolder("book")
        val track = File(dir, "01 Intro.mp3").apply { writeBytes(ByteArray(64)) }
        File(dir, "01 Intro.lrc").writeText("[00:01.00]Hello\n[00:02.50]World\n")
        File(dir, "01 Intro.jpg").writeBytes(ByteArray(4))
        File(dir, "cover.jpg").writeBytes(ByteArray(4))
        val e = TrackExtrasReader(NamePictures(mapOf("01 Intro.mp3" to "The intro"))).load(track.path, 10_000, Charsets.UTF_8)
        assertEquals("01 Intro.jpg", e.cover)
        assertEquals("The intro", e.tagTitle)
        val lyrics = e.lyrics!!
        assertTrue(lyrics.synced)
        assertEquals(listOf("Hello", "World"), lyrics.lines.map { it.text })
    }

    @Test
    fun folderCoverWhenTheTrackHasNoneAndNoTitleLikeTheFileName() = runBlocking {
        val dir = tmp.newFolder("album")
        val track = File(dir, "song.mp3").apply { writeBytes(ByteArray(64)) }
        File(dir, "folder.jpg").writeBytes(ByteArray(4))
        val reader = TrackExtrasReader(NamePictures(mapOf("song.mp3" to "song")))
        val e = reader.load(track.path, 10_000, Charsets.UTF_8)
        assertEquals("folder.jpg", e.cover)
        assertNull(e.tagTitle)
        assertNull(e.lyrics)
        assertEquals("folder.jpg", reader.cover(track.path, 96))
    }

    @After fun noDevice() {
        BookFolder.device = null
    }

    /** ID3v2.3 with a title and, when [picture], a front cover. */
    private fun mp3(title: String, picture: ByteArray?): ByteArray {
        fun frame(id: String, body: ByteArray): ByteArray {
            val n = body.size
            return id.toByteArray() + byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte(), 0, 0) + body
        }
        var frames = frame("TIT2", byteArrayOf(0) + title.toByteArray())
        if (picture != null) frames += frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + picture)
        val n = frames.size
        val size = byteArrayOf((n shr 21 and 0x7F).toByte(), (n shr 14 and 0x7F).toByte(), (n shr 7 and 0x7F).toByte(), (n and 0x7F).toByte())
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0) + size + frames + ByteArray(256)
    }

    /** A device folder: its listing, the files copied into [mirror] when asked for, the track read in place. */
    private fun device(folder: String, files: Map<String, ByteArray>, mirror: File, copied: MutableList<String>) = object : BookFolder.Device {
        override fun list(folder: String) = files.map { (name, b) -> FileEntry("$folder/$name", name, MediaType.OTHER, b.size.toLong(), 0) }
        override fun copyOf(entry: FileEntry): File {
            copied += entry.name
            return File(mirror, entry.name).apply { writeBytes(files.getValue(entry.name)) }
        }
        override fun source(path: String): ByteSource = ArraySource(files.getValue(path.substringAfterLast('/')))
    }

    @Test
    fun deviceTrackTagsThroughPartialReadsAndLyricsThroughTheMirror() = runBlocking {
        val folder = "mtp://1/65537/Books/Dune"
        val copied = ArrayList<String>()
        BookFolder.device = device(
            folder,
            mapOf("01.mp3" to mp3("Part one", ByteArray(40)), "01.lrc" to "[00:01.00]Hello\n".toByteArray(), "cover.jpg" to ByteArray(4)),
            tmp.newFolder("mirror"), copied,
        )
        val reader = TrackExtrasReader(NamePictures())
        val e = reader.load("$folder/01.mp3", 10_000, Charsets.UTF_8)
        assertEquals("Part one", e.tagTitle)
        assertEquals("embedded 40 bytes", e.cover)
        assertEquals(listOf("Hello"), e.lyrics!!.lines.map { it.text })
        // Only the small neighbour that was needed was copied, never the track.
        assertEquals(listOf("01.lrc"), copied)
        assertEquals("embedded 40 bytes", reader.cover("$folder/01.mp3", 96))
    }

    @Test
    fun deviceTrackWithoutPictureTakesTheFolderCover() = runBlocking {
        val folder = "mtp://1/65537/Books/Dune"
        val copied = ArrayList<String>()
        BookFolder.device = device(folder, mapOf("02.mp3" to mp3("Part two", null), "folder.jpg" to ByteArray(4)), tmp.newFolder("mirror"), copied)
        val e = TrackExtrasReader(NamePictures()).load("$folder/02.mp3", 10_000, Charsets.UTF_8)
        assertEquals("folder.jpg", e.cover)
        assertNull(e.lyrics)
        assertEquals(listOf("folder.jpg"), copied)
    }
}
