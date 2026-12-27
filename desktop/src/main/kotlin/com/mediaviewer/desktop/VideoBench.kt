package com.mediaviewer.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * The video measurement of docs/LINUX_DESKTOP_SPEC.md §4.2: 12 tiles playing 720p clips, then one
 * 1080p video in a maximised window, each for [SECONDS] s after a warm-up. Prints CPU time (in % of
 * one core, the whole process), frames GStreamer delivered, frames its sink dropped as late, and
 * how often Compose redrew the frames (window repaints, which can exceed the video's rate). Pass: no dropped frames full-window, under 150 % of a core for the tiles.
 *
 * Arguments: `--tiles a.mp4 b.mp4 …` (cycled up to the tile count), `--full c.mp4`, and `--count N`
 * for another number of tiles (the Android app plays at most 4 at once).
 */
fun main(args: Array<String>) {
    val tiles = args.dropWhile { it != "--tiles" }.drop(1).takeWhile { !it.startsWith("--") }.map(::File)
    val full = args.dropWhile { it != "--full" }.drop(1).firstOrNull()?.let(::File)
    val count = args.dropWhile { it != "--count" }.drop(1).firstOrNull()?.toIntOrNull() ?: TILE_COUNT
    if (tiles.isEmpty() || full == null || (tiles + full).any { !it.isFile }) {
        System.err.println("Usage: VideoBench --tiles CLIP… --full CLIP (existing files)")
        exitProcess(2)
    }
    if (!GstRuntime.available) {
        System.err.println("GStreamer 1.16 or newer isn't installed (libgstreamer1.0-0, gstreamer1.0-plugins-base/good, gstreamer1.0-libav)")
        exitProcess(3)
    }
    val results = mutableListOf<String>()
    application {
        var phase by remember { mutableStateOf(0) }
        val state = rememberWindowState(placement = WindowPlacement.Maximized)
        Window(onCloseRequest = ::exitApplication, title = "Video measurement", state = state) {
            when (phase) {
                0 -> Phase("$count tiles", List(count) { tiles[it % tiles.size] }, TILE_W, TILE_H, audio = false) { r ->
                    results += r
                    phase = 1
                }
                1 -> Phase("Full window", listOf(full), 1920, 1080, audio = true) { r ->
                    results += r
                    phase = 2
                }
                else -> LaunchedEffect(Unit) {
                    println(results.joinToString("\n"))
                    exitApplication()
                }
            }
        }
    }
}

private const val TILE_COUNT = 12
private const val TILE_W = 320
private const val TILE_H = 180
private const val WARM_UP_MS = 3_000L
private const val SECONDS = 30

@Composable
private fun Phase(name: String, clips: List<File>, w: Int, h: Int, audio: Boolean, done: (String) -> Unit) {
    val players = remember { clips.map { GstVideo(w, h, audio) } }
    val drawn = remember { clips.map { AtomicLong() } }
    var status by remember { mutableStateOf("$name: starting") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            players.forEachIndexed { i, p ->
                p.open(clips[i])
                p.play()
            }
        }
        // Clips shorter than the measurement loop.
        val loops = players.map { p -> launch { p.ended.collect { if (it) withContext(Dispatchers.IO) { p.seekTo(0); p.play() } } } }
        delay(WARM_UP_MS)
        status = "$name: measuring for $SECONDS s"
        val cpu0 = cpuTimeMs()
        val wall0 = System.nanoTime()
        val delivered0 = players.sumOf { it.framesDelivered.get() }
        val dropped0 = players.sumOf { it.framesDropped() }
        val drawn0 = drawn.sumOf { it.get() }
        delay(SECONDS * 1000L)
        val wallMs = (System.nanoTime() - wall0) / 1_000_000.0
        val cpu = (cpuTimeMs() - cpu0) * 100.0 / wallMs
        val delivered = players.sumOf { it.framesDelivered.get() } - delivered0
        val dropped = players.sumOf { it.framesDropped() } - dropped0
        val drew = drawn.sumOf { it.get() } - drawn0
        val errors = players.mapNotNull { it.error.value }.distinct()
        loops.forEach { it.cancel() }
        withContext(Dispatchers.IO) { players.forEach { it.close() } }
        val secs = wallMs / 1000
        done(
            "%s: CPU %.0f %% of one core; delivered %.1f fps, dropped %d, redrawn %.1f fps (%d players)%s".format(
                name, cpu, delivered / secs, dropped, drew / secs, players.size,
                if (errors.isEmpty()) "" else "; errors: " + errors.joinToString(" | "),
            ),
        )
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Text(status, Modifier.padding(8.dp), color = Color.White)
        val columns = if (players.size == 1) 1 else 4
        players.chunked(columns).forEachIndexed { row, ps ->
            Row(Modifier.weight(1f)) {
                ps.forEachIndexed { col, p ->
                    VideoFrame(p, drawn[row * columns + col], Modifier.weight(1f).fillMaxSize().padding(2.dp))
                }
            }
        }
    }
}

@Composable
private fun VideoFrame(p: GstVideo, drawn: AtomicLong, modifier: Modifier) {
    val frame by p.frame.collectAsState()
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val f = frame ?: return@Canvas
            val scale = minOf(size.width / f.width, size.height / f.height)
            val dw = (f.width * scale).toInt()
            val dh = (f.height * scale).toInt()
            drawImage(
                f, dstOffset = IntOffset(((size.width - dw) / 2).toInt(), ((size.height - dh) / 2).toInt()),
                dstSize = IntSize(dw, dh),
            )
            drawn.incrementAndGet()
        }
    }
}

/** CPU time of the whole process (every thread, GStreamer's included), from `/proc/self/stat`. */
private fun cpuTimeMs(): Long {
    val fields = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
    // utime and stime are fields 14 and 15 of the line, 12 and 13 after the command name; in clock ticks (100 Hz).
    return (fields[11].toLong() + fields[12].toLong()) * 10
}
