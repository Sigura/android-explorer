package com.mediaviewer.desktop

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.settings.SettingsStore
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.playback.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.math.sin

class GstBookPlayerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A mono 8 kHz, 16-bit WAV of a 440 Hz tone. */
    private fun wav(file: File, seconds: Int) {
        val rate = 8_000
        val samples = rate * seconds
        DataOutputStream(file.outputStream().buffered()).use { out ->
            fun le32(v: Int) = out.writeInt(Integer.reverseBytes(v))
            fun le16(v: Int) = out.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
            out.writeBytes("RIFF"); le32(36 + samples * 2); out.writeBytes("WAVEfmt ")
            le32(16); le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
            out.writeBytes("data"); le32(samples * 2)
            for (i in 0 until samples) le16((sin(2 * Math.PI * 440 * i / rate) * 8_000).toInt())
        }
    }

    private fun book(vararg seconds: Int): File = tmp.newFolder("Book").also { dir ->
        seconds.forEachIndexed { i, s -> wav(File(dir, "%02d.wav".format(i + 1)), s) }
    }

    private val settings by lazy {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "settings.preferences_pb") }, scope)
    }
    private val thumbnails by lazy {
        DesktopThumbnails(SqliteMetaStore(File(tmp.root, "meta.db")), ErrorReporter(tmp.newFolder("state"), CoroutineScope(Dispatchers.IO)))
    }

    /** Real-time output into nothing, so positions move as they would through speakers. */
    private fun player(history: HistoryStorage) =
        GstBookPlayer(history, settings, thumbnails, { Charset.defaultCharset() }, audioSink = "fakesink sync=true")

    private suspend fun GstBookPlayer.waitUntil(ms: Long = 15_000, what: (NowPlaying?) -> Boolean): NowPlaying? = withTimeout(ms) {
        var s = state.value
        while (!what(s)) {
            delay(50)
            refresh()
            s = state.value
        }
        s
    }

    private fun gst(block: suspend () -> Unit) {
        assertTrue("GStreamer must be installed for this test", GstRuntime.available)
        runBlocking { block() }
    }

    @Test
    fun aBookSurvivesQuitAndRestartAtTheRightPosition() = gst {
        val dir = book(4, 4)
        val db = File(tmp.root, "history.db")
        val first = player(SqliteHistoryStore(db))
        assertEquals(File(dir, "01.wav").path, first.play(dir.path))
        first.waitUntil { it != null && it.playing && it.positionMs >= 1_500 }
        // Quit while playing: close saves the position.
        first.close()
        val saved = SqliteHistoryStore(db).files(dir.path)[File(dir, "01.wav").path]
        assertNotNull(saved)
        assertTrue("saved at ${saved!!.positionMs} ms", saved.positionMs in 1_500..3_000)

        val second = player(SqliteHistoryStore(db))
        assertEquals(File(dir, "01.wav").path, second.play(dir.path))
        val now = second.waitUntil { it != null && it.playing && !it.buffering }!!
        assertEquals(0, now.index)
        // A pause under a minute rewinds nothing.
        assertTrue("resumed at ${now.positionMs} ms, saved at ${saved.positionMs} ms", abs(now.positionMs - saved.positionMs) < 600)
        second.close()
    }

    @Test
    fun filesPlayedToTheEndAreMarkedAndSoIsTheBook() = gst {
        val dir = book(1, 1)
        val history = SqliteHistoryStore(File(tmp.root, "history.db"))
        val p = player(history)
        p.play(dir.path)
        p.waitUntil { it != null && it.index == 1 && it.playing }
        assertTrue(history.files(dir.path)[File(dir, "01.wav").path]!!.finished)
        withTimeout(10_000) { while (history.folder(dir.path)?.finished != true) delay(50) }
        assertTrue(history.files(dir.path)[File(dir, "02.wav").path]!!.finished)
        assertTrue(p.isFinished(dir.path))
        assertFalse(p.state.value!!.playing)
        p.close()
    }

    /** A recent folder (todo §12) plays the files it lists, from two folders, not the tapped file's whole folder. */
    @Test
    fun aRecentFolderPlaysTheFilesItLists() = gst {
        val music = book(1, 1, 1)
        val notes = tmp.newFolder("Notes").also { wav(File(it, "memo.wav"), 1) }
        val listed = listOf(File(notes, "memo.wav"), File(music, "02.wav"), File(music, "photo.jpg").apply { writeBytes(ByteArray(8)) })
            .map { FolderScanner.entryFor(it, showHidden = false)!! }
        val history = SqliteHistoryStore(File(tmp.root, "history.db"))
        val p = player(history)
        assertTrue(p.playFrom(listed[0].path, listed))
        assertEquals(2, p.waitUntil { it != null && it.playing }!!.count)
        p.waitUntil { it != null && it.index == 1 && it.path == listed[1].path }
        withTimeout(10_000) { while (history.files(music.path)[listed[1].path]?.finished != true) delay(50) }
        delay(500)
        assertFalse(history.folder(music.path)?.finished == true)
        assertFalse(history.folder(notes.path)?.finished == true)
        p.close()
    }

    @Test
    fun theLengthsOfAllFilesAreRead() = gst {
        val dir = book(2, 3)
        val p = player(SqliteHistoryStore(File(tmp.root, "history.db")))
        p.play(dir.path)
        val times = withTimeout(10_000) {
            while (p.times.value?.durationsMs?.all { it != null } != true) delay(50)
            p.times.value!!
        }
        assertEquals(2_000.0, times.durationsMs[0]!!.toDouble(), 100.0)
        assertEquals(3_000.0, times.durationsMs[1]!!.toDouble(), 100.0)
        p.close()
    }

    @Test
    fun fileInfoReadsTheStream() = gst {
        val f = File(tmp.root, "tone.wav").also { wav(it, 2) }
        val info = GstAudio.streamInfo(f).toMap()
        assertEquals("0:02", info["Duration"])
        assertEquals("8000 Hz", info["Sample rate"])
        assertEquals("mono", info["Channels"])
    }

    @Test
    fun theEmbeddedPictureIsTheCover() {
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(40, 20, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        fun frame(id: String, body: ByteArray) = id.toByteArray() + be32(body.size) + byteArrayOf(0, 0) + body
        val frames = frame("TIT2", byteArrayOf(3) + "Chapter one".toByteArray()) +
            frame("APIC", byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + png)
        val size = frames.size + 16
        val syncsafe = byteArrayOf((size ushr 21 and 0x7F).toByte(), (size ushr 14 and 0x7F).toByte(), (size ushr 7 and 0x7F).toByte(), (size and 0x7F).toByte())
        val f = File(tmp.root, "one.mp3").apply { writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncsafe + frames + ByteArray(16)) }
        val tags = DesktopTrackPictures.tags(f, 10, frame = false)
        assertEquals("Chapter one", tags.title)
        assertEquals(10, tags.cover!!.width)
        assertEquals(5, tags.cover!!.height)
    }

    /** `dbus-send` against our MPRIS object on a private bus: the reference client, not dbus-java's. */
    private fun dbus(address: String, vararg args: String): String {
        val p = ProcessBuilder(listOf("dbus-send", "--bus=$address", "--print-reply", "--dest=org.mpris.MediaPlayer2.mediaviewer", "/org/mpris/MediaPlayer2") + args)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(out, 0, p.waitFor())
        return out
    }

    private fun property(address: String, name: String) =
        dbus(address, "org.freedesktop.DBus.Properties.Get", "string:org.mpris.MediaPlayer2.Player", "string:$name")

    @Test
    fun mprisShowsAndControlsTheBook() = gst {
        val daemon = ProcessBuilder("dbus-daemon", "--session", "--nofork", "--print-address=1").start()
        try {
            val address = daemon.inputStream.bufferedReader().readLine().trim()
            val dir = book(4, 4)
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", File(dir, "cover.png"))
            val p = player(SqliteHistoryStore(File(tmp.root, "history.db")))
            val mpris = Mpris.start(p, tmp.newFolder("mpris"), address) {}
            assertNotNull(mpris)
            assertTrue(property(address, "PlaybackStatus").contains("\"Stopped\""))
            p.play(dir.path)
            p.waitUntil { it != null && it.playing }
            assertTrue(property(address, "PlaybackStatus").contains("\"Playing\""))
            val meta = property(address, "Metadata")
            assertTrue(meta, meta.contains("\"xesam:title\"") && meta.contains("\"Book\"") && meta.contains("/com/mediaviewer/Track/0"))
            assertTrue(meta, meta.contains("file:///"))
            // The folder's cover, written out for the panel once the player has read it.
            withTimeout(10_000) { while (!property(address, "Metadata").contains("\"mpris:artUrl\"")) delay(100) }
            dbus(address, "org.mpris.MediaPlayer2.Player.PlayPause")
            p.waitUntil { it != null && !it.playing }
            assertTrue(property(address, "PlaybackStatus").contains("\"Paused\""))
            dbus(address, "org.mpris.MediaPlayer2.Player.Next")
            p.waitUntil { it != null && it.index == 1 }
            dbus(address, "org.freedesktop.DBus.Properties.Set", "string:org.mpris.MediaPlayer2.Player", "string:Rate", "variant:double:1.5")
            p.waitUntil { it != null && it.speed == 1.5f }
            mpris!!.close()
            p.close()
        } finally {
            daemon.destroy()
        }
    }

    @Test
    fun withoutABusThereIsNoMpris() {
        val p = player(SqliteHistoryStore(File(tmp.root, "history.db")))
        assertEquals(null, Mpris.start(p, tmp.newFolder("mpris"), "unix:path=${tmp.root}/no-bus") {})
        p.close()
    }
}
