package com.mediaviewer.ui.slideshow

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.mediaviewer.domain.SeekStack
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.platform.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The player controls of a long video in the slideshow (README §5.2), shown over it the way
 * YouTube shows its own: when the video opens and on each tap, seek or key, hidden again after
 * [HIDE_MS] while it plays, kept while it is paused or the timeline is held. A ← / → jump shows
 * its stacked count (`+30 s`) on the side it went to.
 */
@Stable
class VideoControls {
    private val stack = SeekStack()
    var pokes by mutableIntStateOf(0)
        private set
    var visible by mutableStateOf(false)
    /** The bar's bounds in the slideshow, so taps on it don't reach the slide's tap zones. */
    var bounds: Rect? = null
    /** The last ← / → jump in ms, negative back, and a counter that tells a repeat apart. */
    var jumpMs by mutableLongStateOf(0L)
        private set
    var jumps by mutableIntStateOf(0)
        private set

    fun poke() {
        pokes++
    }

    fun seekBy(forward: Boolean, c: SlideshowController, player: SlideVideo) {
        val s = stack.press(forward, player.positionMs, player.durationMs, SystemClock.uptimeMillis())
        player.seekTo(s.targetMs)
        c.onSeek(s.targetMs)
        jumpMs = s.jumpMs
        jumps++
        poke()
    }

    fun seekTo(ms: Long, c: SlideshowController, player: SlideVideo) {
        stack.reset()
        player.seekTo(ms)
        c.onSeek(ms)
        poke()
    }

    fun isIn(p: androidx.compose.ui.geometry.Offset): Boolean = visible && bounds?.contains(p) == true
}

@Composable
fun BoxScope.LongVideoControls(state: VideoControls, c: SlideshowController, players: SlidePlayers) {
    /** Where the timeline is held, 0–1; null while it isn't. */
    var held by remember { mutableStateOf<Float?>(null) }
    var positionMs by remember { mutableLongStateOf(players.current.positionMs) }
    var durationMs by remember { mutableLongStateOf(players.current.durationMs) }
    LaunchedEffect(c.generation) {
        while (true) {
            positionMs = players.current.positionMs
            durationMs = players.current.durationMs
            delay(250)
        }
    }
    LaunchedEffect(c.generation, state.pokes, c.paused, held != null) {
        state.visible = true
        if (!c.paused && held == null) {
            delay(HIDE_MS)
            state.visible = false
        }
    }

    var jumpShown by remember { mutableStateOf(false) }
    LaunchedEffect(state.jumps) {
        if (state.jumps == 0) return@LaunchedEffect
        jumpShown = true
        delay(JUMP_SHOWN_MS)
        jumpShown = false
    }
    if (jumpShown) {
        val s = abs(state.jumpMs) / 1000
        Text(
            if (state.jumpMs < 0) "−$s s" else "+$s s",
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .align(if (state.jumpMs < 0) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 48.dp)
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }

    AnimatedVisibility(
        state.visible && !c.menuOpen,
        enter = fadeIn(),
        exit = fadeOut(),
        // Bounds in the slideshow box: the bar's own would be within this wrapper.
        modifier = Modifier.align(Alignment.BottomCenter).onGloballyPositioned { state.bounds = it.boundsInParent() },
    ) {
        val noFocus = Modifier.focusProperties { canFocus = false }
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp),
        ) {
            val shownMs = held?.let { (it * durationMs).toLong() } ?: positionMs
            // Not focusable: ← / → stay with the slideshow, which seeks in steps of 10 s.
            Slider(
                value = if (durationMs > 0) (shownMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onValueChange = {
                    held = it
                    state.poke()
                },
                onValueChangeFinished = {
                    held?.let { f -> state.seekTo((f * durationMs).toLong(), c, players.current) }
                    held = null
                },
                enabled = durationMs > 0,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                ),
                modifier = noFocus.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { c.paused = !c.paused }, modifier = noFocus) {
                    Icon(
                        if (c.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = if (c.paused) "Play" else "Pause",
                        tint = Color.White,
                    )
                }
                Text(
                    "${TextFormat.duration(shownMs)} / ${TextFormat.duration(durationMs)}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = c::openMenu, modifier = noFocus) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Menu", tint = Color.White)
                }
            }
        }
    }
}

/** Shown this long after the last touch or key while the video plays, as on YouTube. */
private const val HIDE_MS = 3_000L
private const val JUMP_SHOWN_MS = 800L
