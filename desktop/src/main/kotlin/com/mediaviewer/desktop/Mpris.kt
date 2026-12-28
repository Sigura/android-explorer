package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.domain.PlayerSpeed
import com.mediaviewer.playback.BookPlayback
import com.mediaviewer.playback.NowPlaying
import com.mediaviewer.platform.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusException
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkImage
import java.io.File
import java.io.IOException
import kotlin.math.abs

@DBusInterfaceName("org.mpris.MediaPlayer2")
interface MprisRoot : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()

    /** Relative, in µs. */
    fun Seek(offset: Long)

    /** Absolute, in µs, if [track] is still the one playing. */
    fun SetPosition(track: DBusPath, position: Long)
    fun OpenUri(uri: String)

    /** A jump in position that isn't playback (µs). */
    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

/**
 * MPRIS (spec §4.2) for the book player: media keys, GNOME's and KDE's media controls and
 * `playerctl` see the book playing, with its title, folder, length, cover and speed, and play,
 * pause, skip, seek and change the speed through it. Without a session bus nothing happens.
 * [raise] brings a window to the front.
 */
class Mpris private constructor(
    private val conn: DBusConnection,
    private val player: BookPlayback<ImageBitmap>,
    private val raise: () -> Unit,
    private val coverDir: File,
) : MprisRoot, MprisPlayer, Properties, AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sent: Map<String, Variant<*>> = emptyMap()
    @Volatile private var cover: File? = null
    @Volatile private var coverFor: String? = null
    private var last: NowPlaying? = null
    private var lastAt = 0L

    override fun getObjectPath() = PATH

    override fun Raise() = raise()

    override fun Quit() = Unit

    override fun Next() = player.next()
    override fun Previous() = player.previous()
    override fun Pause() {
        if (player.state.value?.playing == true) player.togglePlay()
    }
    override fun PlayPause() = player.togglePlay()
    override fun Stop() = Pause()
    override fun Play() {
        if (player.state.value?.playing == false) player.togglePlay()
    }

    override fun Seek(offset: Long) {
        val np = player.state.value ?: return
        val target = (player.positionMs() ?: np.positionMs) + offset / 1000
        // As the spec asks: past the end is the next track; before the start, the start.
        if (np.durationMs > 0 && target >= np.durationMs) player.next() else player.seekTo(target.coerceAtLeast(0))
    }

    override fun SetPosition(track: DBusPath, position: Long) {
        val np = player.state.value ?: return
        if (track.path != trackId(np).path || position < 0 || np.durationMs > 0 && position / 1000 > np.durationMs) return
        player.seekTo(position / 1000)
    }

    override fun OpenUri(uri: String) = Unit

    override fun <A : Any?> Get(iface: String, prop: String): A =
        (props(iface)[prop] ?: throw DBusExecutionException("No property $prop in $iface")) as A

    override fun <A : Any?> Set(iface: String, prop: String, value: A) {
        if (iface != PLAYER || prop != "Rate") return
        val rate = ((if (value is Variant<*>) value.value else value) as? Number)?.toFloat() ?: return
        // Rate 0 means pause (the spec); other values are kept within the player's speeds.
        if (rate <= 0f) Pause() else player.setSpeed(PlayerSpeed.snap(rate))
    }

    override fun GetAll(iface: String): Map<String, Variant<*>> = props(iface)

    private fun props(iface: String): Map<String, Variant<*>> = when (iface) {
        ROOT -> mapOf(
            "CanQuit" to Variant(false),
            "CanRaise" to Variant(true),
            "HasTrackList" to Variant(false),
            "Identity" to Variant("Media Viewer"),
            "DesktopEntry" to Variant("media-viewer"),
            "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
            "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
        )
        PLAYER -> playerProps(player.state.value) + ("Position" to Variant(((player.positionMs() ?: player.state.value?.positionMs) ?: 0L) * 1000))
        else -> throw DBusExecutionException("No interface $iface")
    }

    /** All but Position, which clients ask for and which [Seeked] corrects. */
    private fun playerProps(np: NowPlaying?): Map<String, Variant<*>> {
        val on = np != null
        return mapOf(
            "PlaybackStatus" to Variant(
                when {
                    np == null -> "Stopped"
                    np.playing -> "Playing"
                    else -> "Paused"
                },
            ),
            "Rate" to Variant((np?.speed ?: 1f).toDouble()),
            "MinimumRate" to Variant(PlayerSpeed.MIN.toDouble()),
            "MaximumRate" to Variant(PlayerSpeed.MAX.toDouble()),
            "Volume" to Variant(1.0),
            "Metadata" to Variant(metadata(np), "a{sv}"),
            "CanGoNext" to Variant(on),
            "CanGoPrevious" to Variant(on),
            "CanPlay" to Variant(on),
            "CanPause" to Variant(on),
            "CanSeek" to Variant(on),
            "CanControl" to Variant(true),
        )
    }

    private fun trackId(np: NowPlaying) = DBusPath("/com/mediaviewer/Track/${np.index}")

    private fun metadata(np: NowPlaying?): Map<String, Variant<*>> {
        if (np == null) return mapOf("mpris:trackid" to Variant(DBusPath("/org/mpris/MediaPlayer2/TrackList/NoTrack")))
        val folder = File(np.folder).name
        return buildMap {
            put("mpris:trackid", Variant(trackId(np)))
            if (np.durationMs > 0) put("mpris:length", Variant(np.durationMs * 1000))
            put("xesam:title", Variant(player.extras.value?.takeIf { it.path == np.path }?.tagTitle ?: np.title))
            put("xesam:album", Variant(folder))
            put("xesam:url", Variant(File(np.path).toPath().toUri().toString()))
            put("xesam:trackNumber", Variant(np.index + 1))
            cover?.takeIf { coverFor == np.path }?.let { put("mpris:artUrl", Variant(it.toPath().toUri().toString())) }
        }
    }

    private fun start() {
        scope.launch {
            player.state.combine(player.extras) { np, ex -> np to ex }.collect { (np, ex) ->
                if (np != null && ex != null && ex.path == np.path && coverFor != np.path) writeCover(np.path, ex.cover)
                seeked(np)
                val now = playerProps(np)
                val changed = now.filter { (k, v) -> sent[k] != v }
                sent = now
                if (changed.isNotEmpty()) send(Properties.PropertiesChanged(PATH, PLAYER, changed, emptyList()))
            }
        }
    }

    /** A position that playback alone doesn't explain: a seek, a skip or a rewind on resume. */
    private fun seeked(np: NowPlaying?) {
        val prev = last
        val now = System.currentTimeMillis()
        last = np
        val at = lastAt
        lastAt = now
        if (np == null || prev == null || prev.path != np.path) return
        val expected = prev.positionMs + if (prev.playing) ((now - at) * prev.speed).toLong() else 0
        if (abs(np.positionMs - expected) > SEEK_SLACK_MS) send(MprisPlayer.Seeked(PATH, np.positionMs * 1000))
    }

    /** The cover as a PNG file for `mpris:artUrl`; a new name per file, so clients reload it. */
    private fun writeCover(path: String, image: ImageBitmap?) {
        cover?.delete()
        cover = null
        coverFor = path
        if (image == null) return
        try {
            val png = SkImage.makeFromBitmap(image.asSkiaBitmap()).use { it.encodeToData(EncodedImageFormat.PNG)?.bytes } ?: return
            coverDir.mkdirs()
            cover = File(coverDir, "cover-%08x.png".format(path.hashCode())).apply { writeBytes(png) }
        } catch (e: IOException) {
            Log.w(TAG, "MPRIS cover: ${e.message}")
        }
    }

    private fun send(signal: DBusSignal) = try {
        conn.sendMessage(signal)
    } catch (e: DBusException) {
        Log.w(TAG, "MPRIS: ${e.message}")
    } catch (e: DBusExecutionException) {
        Log.w(TAG, "MPRIS: ${e.message}")
    }

    override fun close() {
        scope.cancel()
        cover?.delete()
        conn.disconnect()
    }

    companion object {
        private const val PATH = "/org/mpris/MediaPlayer2"
        private const val ROOT = "org.mpris.MediaPlayer2"
        private const val PLAYER = "org.mpris.MediaPlayer2.Player"
        private const val NAME = "org.mpris.MediaPlayer2.mediaviewer"
        private const val SEEK_SLACK_MS = 1_500L

        /** On the session bus, or the bus at [address]; null when there is none. */
        fun start(player: BookPlayback<ImageBitmap>, coverDir: File, address: String? = null, raise: () -> Unit): Mpris? {
            val conn = try {
                (if (address != null) DBusConnectionBuilder.forAddress(address) else DBusConnectionBuilder.forSessionBus()).withShared(false).build()
            } catch (e: DBusException) {
                Log.w(TAG, "MPRIS: no session bus (${e.message})")
                return null
            } catch (e: DBusExecutionException) {
                // No address in the environment, or a stale one: dbus-java throws this unchecked.
                Log.w(TAG, "MPRIS: no session bus (${e.message})")
                return null
            }
            return try {
                val m = Mpris(conn, player, raise, coverDir)
                conn.exportObject(PATH, m)
                // A second copy of the app takes a name of its own, as the spec suggests.
                try {
                    conn.requestBusName(NAME)
                } catch (e: DBusException) {
                    conn.requestBusName("$NAME.instance${ProcessHandle.current().pid()}")
                }
                m.start()
                m
            } catch (e: DBusException) {
                Log.w(TAG, "MPRIS: ${e.message}")
                conn.disconnect()
                null
            }
        }
    }
}
