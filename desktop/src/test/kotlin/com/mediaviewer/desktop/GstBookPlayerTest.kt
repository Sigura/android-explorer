package com.mediaviewer.desktop

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
}
