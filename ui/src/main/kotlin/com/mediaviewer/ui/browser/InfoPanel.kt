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
        Rows(
            listOfNotNull(
                "Type" to typeOf(entry),
                if (entry.isFolder) inside?.let { "Items" to it.toString() } else "Size" to "${TextFormat.size(entry.size)} (${"%,d".format(entry.size)} bytes)",
                dims?.let { "Dimensions" to "${it.first} × ${it.second}" },
                length?.let { "Length" to TextFormat.duration(it) },
                entry.mtime.takeIf { it > 0 }?.let { "Modified" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) },
                "Folder" to (File(entry.path).parent ?: ""),
            ),
        )
    }
}

@Composable
private fun Preview(entry: FileEntry, gate: ScrollGate, width: Dp) {
    val density = LocalDensity.current
    val base = LocalTileConfig.current
    // The whole picture, decoded for the panel's width, with names off.
    val cfg = remember(base, density, width) {
        with(density) { base.copy(sizePx = IntSize(width.roundToPx(), (width * 0.75f).roundToPx()), cropMode = CropMode.FIT, showNames = false, firstFrameOnly = false) }
    }
    CompositionLocalProvider(LocalTileConfig provides cfg) {
        Box(Modifier.width(width).aspectRatio(4f / 3f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            val st = if (entry.isFolder || entry.type == MediaType.PARTIAL) null else rememberThumb(entry, gate)
            StillTileContent(entry, gate, name = false, thumb = st)
            val strip = (st as? TileState.Ready)?.thumb as? Thumb.Strip
            if (entry.type == MediaType.VIDEO && strip != null) with(LocalUiPlatform.current) { LivePreview(entry, strip.srcWidth, strip.srcHeight) }
        }
    }
}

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
