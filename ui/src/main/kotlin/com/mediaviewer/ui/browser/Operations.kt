package com.mediaviewer.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOperations.Kind
import com.mediaviewer.data.fs.FileOperations.Op
import com.mediaviewer.data.fs.FileOperations.State
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.ui.common.TipIconButton

/** The operations under the information panel (todo §14.18), each with its progress, ⏸ / ▶ and ✕. */
@Composable
fun OperationsList(ops: List<Op>, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            if (ops.size == 1) "1 operation" else "${ops.size} operations",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        )
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 8.dp)) {
            items(ops, key = { it.id }) { OperationRow(it) }
        }
    }
}

@Composable
private fun OperationRow(op: Op) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(iconOf(op.kind), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(op.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val f = op.fraction
            if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                detailOf(op),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Small buttons side by side: the row's text keeps the room (owner: the 48 dp buttons had too much padding).
        Row {
            val paused = op.state == State.PAUSED
            val label = if (paused) "Continue" else "Pause"
            TipIconButton(label, onClick = { if (paused) FileOperations.resume(op.id) else FileOperations.pause(op.id) }, modifier = Modifier.size(32.dp)) {
                Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = label, modifier = Modifier.size(20.dp))
            }
            TipIconButton("Stop", onClick = { FileOperations.stop(op.id) }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Stop", modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * All operations as one bar, for the status line while the information panel is hidden (todo §14.18);
 * a click shows the panel.
 */
@Composable
fun OperationsSummary(ops: List<Op>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val f = combinedFraction(ops)
        if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.width(120.dp)) else LinearProgressIndicator(Modifier.width(120.dp))
        Text(summaryOf(ops), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

private fun iconOf(kind: Kind): ImageVector = when (kind) {
    Kind.COPY -> Icons.Rounded.ContentCopy
    Kind.MOVE -> Icons.Rounded.DriveFileMove
    Kind.DELETE -> Icons.Rounded.Delete
    Kind.ARCHIVE -> Icons.Rounded.FolderZip
    Kind.UNPACK -> Icons.Rounded.Unarchive
}

/** `IMG_0042.jpg · 42 / 120 · 312 MB of 1.2 GB · 48 MB/s · 18 s left`, or `Paused · …`. */
internal fun detailOf(op: Op): String = listOfNotNull(
    "Paused".takeIf { op.state == State.PAUSED },
    op.item,
    "${(op.index + 1).coerceAtMost(op.count)} / ${op.count}".takeIf { op.count > 1 },
    op.bytesTotal?.let { "${TextFormat.size(op.bytesDone)} of ${TextFormat.size(it)}" },
    op.speed?.takeIf { op.state == State.RUNNING }?.let { "${TextFormat.size(it)}/s" },
    op.leftMs?.takeIf { op.state == State.RUNNING }?.let(TextFormat::left),
).joinToString(" · ")

private fun combinedFraction(ops: List<Op>): Float? {
    val known = ops.mapNotNull { it.fraction }
    return if (known.isEmpty()) null else known.sum() / ops.size
}

/** `2 operations · 45% · 1 min left`: the time of the longest. */
internal fun summaryOf(ops: List<Op>): String = listOfNotNull(
    if (ops.size == 1) ops[0].title else "${ops.size} operations",
    combinedFraction(ops)?.let { "${(it * 100).toInt()}%" },
    ops.filter { it.state == State.RUNNING }.mapNotNull { it.leftMs }.maxOrNull()?.let(TextFormat::left),
    "paused".takeIf { ops.all { it.state == State.PAUSED } },
).joinToString(" · ")
