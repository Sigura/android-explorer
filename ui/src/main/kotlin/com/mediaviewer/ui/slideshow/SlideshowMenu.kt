package com.mediaviewer.ui.slideshow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.ui.browser.OperationsBar
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.AppViewModel
import java.text.DateFormat
import java.util.Date

/**
 * Slideshow menu (README §6). The timer pauses while it is open and it stays open until closed;
 * a video or GIF keeps playing and looping.
 */
@Composable
fun SlideshowMenu(c: SlideshowController, vm: AppViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsState()
    val apps = LocalOtherApps.current
    val first = remember { FocusRequester() }
    var showInfo by remember { mutableStateOf(false) }
    // A file on an SSH host (spec §5.2 item 8): deleted for good, so asked first.
    var askDelete by remember { mutableStateOf<String?>(null) }
    askDelete?.let { host ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete ${c.current?.name ?: "this file"}?") },
            text = { Text("Deleted for good on $host: there is no trash and no Undo.") },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = null
                    c.closeMenu()
                    c.deleteCurrent()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Cancel") } },
        )
    }
    val e = c.current
    val operations by FileOperations.ops.collectAsState()

    LaunchedEffect(Unit) {
        try {
            first.requestFocus()
        } catch (ex: IllegalStateException) {
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .onGloballyPositioned { c.menuBounds = it.boundsInParent() },
    ) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The full name, wrapped over as many lines as it needs; only absurd names are cut.
                val name = e?.name ?: ""
                Text(
                    if (name.length > MAX_NAME) name.take(MAX_NAME - 1) + "…" else name,
                    Modifier.weight(1f).padding(end = 8.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
                val (pos, total) = c.progress
                if (total > 0) {
                    Text("%,d / %,d".format(pos, total), style = MaterialTheme.typography.labelMedium)
                }
                if (c.canFavourite && e != null) {
                    val fav = e.path in settings.favouriteFiles
                    val label = if (fav) "Remove from favourites" else "Add to favourites"
                    IconButton(onClick = { c.toggleFavourite(); c.closeMenu() }) {
                        Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, contentDescription = label)
                    }
                }
            }

            // 1. Interval R, 1–40 s, applied at once and saved.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Interval", Modifier.width(72.dp))
                Slider(
                    value = settings.intervalSec.toFloat(),
                    onValueChange = { v -> vm.settingsStore.update { it.copy(intervalSec = v.toInt().coerceIn(1, 40)) } },
                    valueRange = 1f..40f,
                    steps = 38,
                    modifier = Modifier.weight(1f).focusRequester(first),
                )
                Text("${settings.intervalSec} s", Modifier.width(48.dp).padding(start = 8.dp))
            }

            // 2. Random order.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shuffle, contentDescription = null)
                Text("Random order", Modifier.weight(1f).padding(start = 12.dp))
                Switch(checked = settings.random, onCheckedChange = { c.setRandom(it) })
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                // 3. Delete without confirmation (undo snackbar), except on an SSH host.
                MenuButton(Icons.Rounded.Delete, "Delete") {
                    val host = vm.hostOf(c.current?.path)
                    if (host != null) {
                        askDelete = host
                    } else {
                        c.closeMenu()
                        c.deleteCurrent()
                    }
                }
                // 4. Back to folder view.
                MenuAction(c, Icons.AutoMirrored.Rounded.ArrowBack, "Back to folder") { c.close() }
                MenuAction(c, if (c.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (c.paused) "Play" else "Pause") {
                    c.paused = !c.paused
                }
                MenuButton(Icons.Rounded.Info, "File info") { showInfo = !showInfo }
                // The setting of Settings › Slideshow, also F or F11 (it stays for the next slideshow). Phones
                // full screen have no room for a seventh button and little use for it; windows (DeX, Linux) do.
                if (!LocalUiPlatform.current.canShare || LocalSlideshowPlatform.current.isWindowed()) MenuButton(
                    if (settings.fullScreenSlideshow) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    if (settings.fullScreenSlideshow) "Leave full screen" else "Full screen",
                ) { vm.settingsStore.update { it.copy(fullScreenSlideshow = !it.fullScreenSlideshow) } }
                // Device files aren't on this phone to share (as in the folder view).
                if (!c.onDevice && LocalUiPlatform.current.canShare) MenuAction(c, Icons.Rounded.Share, "Share") { e?.let { apps.share(listOf(it)) } }
                MenuButton(
                    if (settings.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    if (settings.muted) "Unmute" else "Mute",
                ) { vm.settingsStore.update { it.copy(muted = !it.muted) } }
            }

            if (showInfo && e != null) {
                val m = c.meta
                val lines = buildList {
                    add(e.path)
                    if (m != null && m.width > 0) add("${m.width} × ${m.height}")
                    if (e.size > 0) add(TextFormat.size(e.size))
                    if (e.mtime > 0) add(DateFormat.getDateTimeInstance().format(Date(e.mtime)))
                    if (m != null && m.durationMs > 0) add("Duration ${TextFormat.duration(m.durationMs)}")
                    if (m != null && m.frameCount > 1) add("${m.frameCount} frames")
                }
                Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            }
            OperationsBar(operations, Modifier.fillMaxWidth())
        }
    }
}

private const val MAX_NAME = 256

@Composable
private fun MenuButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick) { Icon(icon, contentDescription = label) }
}

/** A menu button whose action is complete once done, so the menu closes after it. */
@Composable
private fun MenuAction(c: SlideshowController, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    MenuButton(icon, label) {
        c.closeMenu()
        onClick()
    }
}
