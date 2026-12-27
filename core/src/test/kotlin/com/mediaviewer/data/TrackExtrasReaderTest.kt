package com.mediaviewer.data

import com.mediaviewer.data.tags.TrackExtrasReader
import com.mediaviewer.data.tags.TrackPictures
import com.mediaviewer.data.tags.TrackTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrackExtrasReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** "Decodes" an image to its file name; the title tag comes from [titles]. */
    private class NamePictures(val titles: Map<String, String> = emptyMap()) : TrackPictures<String> {
        override fun tags(file: File, px: Int, frame: Boolean) = TrackTags<String>(titles[file.name], null)
        override fun decode(file: File, px: Int): String? = file.name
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
}
