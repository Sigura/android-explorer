package com.mediaviewer.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.FolderSizes
import com.mediaviewer.data.thumbs.Thumb
import com.mediaviewer.domain.CropMode
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.ui.LocalUiPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import com.mediaviewer.ui.VideoControls
import com.mediaviewer.ui.common.TipIconButton

/**
 * Dolphin's information panel (F11): a large preview of the focused or only selected item, then
 * what it is. With nothing chosen, the folder's own count and size. A video plays in the preview,
 * muted and looped; videos and audio files get a Play button ([onPlay]: the slideshow or the player).
 */
@Composable
fun InfoPanel(entry: FileEntry?, folderPath: String, entries: List<FileEntry>, gate: ScrollGate, width: Dp, onPlay: (FileEntry) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (entry == null) {
            Text(File(folderPath).name.ifEmpty { folderPath }, style = MaterialTheme.typography.titleMedium)
            val files = entries.filter { !it.isFolder }
            Rows(
                listOf(
                    "Folders" to entries.count { it.isFolder }.toString(),
                    "Files" to files.size.toString(),
                    "Size of files" to TextFormat.size(files.sumOf { it.size }),
                    "Path" to folderPath,
                ),
            )
            Text("Focus or select an item to see it here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Preview(entry, gate, width - 32.dp)
        if (entry.type == MediaType.VIDEO || entry.other == OtherKind.AUDIO) {
            FilledTonalButton(onClick = { onPlay(entry) }) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                Text("Play")
            }
        }
        SelectionContainer { Text(entry.name, style = MaterialTheme.typography.titleMedium) }
        val thumbs = LocalThumbnails.current
        val cached = thumbs.cached(entry.path)
        val dims = when (cached) {
            is Thumb.Image -> cached.still.srcWidth to cached.still.srcHeight
            is Thumb.Strip -> cached.srcWidth to cached.srcHeight
            is Thumb.Cover -> null
            else -> null
        }?.takeIf { it.first > 0 && it.second > 0 }
        val length = (cached as? Thumb.Strip)?.durationMs?.takeIf { it > 0 }
        // A folder's item count, read off the main thread.
        val inside by produceState<Int?>(null, entry.path) {
            if (entry.isFolder) value = withContext(Dispatchers.IO) { File(entry.path).list()?.size }
        }
        // Counted by the disk usage view, this run or an earlier one.
        FolderSizes.shared.version.collectAsState().value
        val counted = if (entry.isFolder) FolderSizes.shared.size(entry.path) else null
        Rows(
            listOfNotNull(
                "Type" to typeOf(entry),
                if (entry.isFolder) inside?.let { "Items" to it.toString() } else "Size" to "${TextFormat.size(entry.size)} (${"%,d".format(entry.size)} bytes)",
                counted?.let { c -> "Size" to "${TextFormat.size(c.bytes)} in ${"%,d".format(c.files)} ${if (c.files == 1L) "file" else "files"}${if (c.done) "" else ", counting…"}" },
                dims?.let { "Dimensions" to "${it.first} × ${it.second}" },
                length?.let { "Length" to TextFormat.duration(it) },
                entry.mtime.takeIf { it > 0 }?.let { "Modified" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) },
                "Folder" to (File(entry.path).parent ?: ""),
            ),
        )
    }
}

/** Timeline, −10 s, pause / play, +10 s and the sound, over the bottom of the panel's video (todo §14.7). */
@Composable
private fun VideoBar(c: VideoControls, modifier: Modifier = Modifier) {
    // While the handle is dragged the bar shows where it is; the player seeks when it is let go.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val tint = Color.White
    Column(modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp)) {
        Slider(
            value = dragging ?: if (c.durationMs > 0) c.positionMs.toFloat() / c.durationMs else 0f,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { c.seek((it * c.durationMs).toLong()) }
                dragging = null
            },
            enabled = c.durationMs > 0,
            modifier = Modifier.fillMaxWidth().height(24.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(TextFormat.duration(c.positionMs), style = MaterialTheme.typography.labelSmall, color = tint)
            Spacer(Modifier.weight(1f))
            TipIconButton("Back 10 s", onClick = { c.skip(-10_000) }) { Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 s", tint = tint) }
            val playLabel = if (c.playing) "Pause" else "Play"
            TipIconButton(playLabel, onClick = { c.playing = !c.playing }) {
                Icon(if (c.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = playLabel, tint = tint)
            }
            TipIconButton("Forward 10 s", onClick = { c.skip(10_000) }) { Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 s", tint = tint) }
            val soundLabel = if (c.muted) "Unmute" else "Mute"
            TipIconButton(soundLabel, onClick = { c.muted = !c.muted }) {
                Icon(if (c.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = soundLabel, tint = tint)
            }
            Spacer(Modifier.weight(1f))
            Text(TextFormat.duration(c.durationMs), style = MaterialTheme.typography.labelSmall, color = tint)
        }
    }
}

@Composable
private fun Preview(entry: FileEntry, gate: ScrollGate, width: Dp) {
    val density = LocalDensity.current
    val base = LocalTileConfig.current
    // The whole picture, decoded for the panel's width and the tallest box, with names off.
    val cfg = remember(base, density, width) {
        with(density) { base.copy(sizePx = IntSize(width.roundToPx(), (width / MIN_RATIO).roundToPx()), cropMode = CropMode.FIT, showNames = false, firstFrameOnly = false) }
    }
    CompositionLocalProvider(LocalTileConfig provides cfg) {
        val controls = remember(entry.path) { VideoControls() }
        // The controls show while the mouse is over the video; a tap shows or hides them on touch screens.
        var hovered by remember(entry.path) { mutableStateOf(false) }
        val st = if (entry.isFolder || entry.type == MediaType.PARTIAL) null else rememberThumb(entry, gate)
        // The picture's own shape at the full width; tall ones stop at 3:4 and are fitted inside.
        val ratio = when (val t = (st as? TileState.Ready)?.thumb) {
            is Thumb.Image -> t.still.srcWidth.toFloat() / t.still.srcHeight
            is Thumb.Strip -> t.srcWidth.toFloat() / t.srcHeight
            else -> null
        }?.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(MIN_RATIO) ?: DEFAULT_RATIO
        Box(
            Modifier
                .width(width)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(entry.path) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val mouse = ev.changes.firstOrNull()?.type == PointerType.Mouse
                            when (ev.type) {
                                PointerEventType.Enter -> if (mouse) hovered = true
                                PointerEventType.Exit -> if (mouse) hovered = false
                                // Taps on the bar's own buttons keep it.
                                PointerEventType.Release -> if (!mouse && (!hovered || ev.changes[0].position.y < size.height - 72.dp.toPx())) hovered = !hovered
                            }
                        }
                    }
                },
        ) {
            StillTileContent(entry, gate, name = false, thumb = st)
            val strip = (st as? TileState.Ready)?.thumb as? Thumb.Strip
            if (entry.type == MediaType.VIDEO && strip != null) {
                with(LocalUiPlatform.current) { LivePreview(entry, strip.srcWidth, strip.srcHeight, controls) }
                if (hovered) VideoBar(controls, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

private const val DEFAULT_RATIO = 4f / 3f
private const val MIN_RATIO = 3f / 4f

@Composable
private fun Rows(rows: List<Pair<String, String>>) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, v) in rows) {
                Row(Modifier.fillMaxWidth()) {
                    Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
                    Text(v, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun typeOf(e: FileEntry): String = when (e.type) {
    MediaType.FOLDER -> "Folder"
    MediaType.PARTIAL -> "Incomplete download"
    else -> FileTypes.mimeType(e.name, e.type).takeIf { it != "*/*" }
        ?: FileTypes.extension(e.name)?.let { "${it.uppercase()} file" }
        ?: "File"
}
