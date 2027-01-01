package com.mediaviewer.ui.browser

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOperations.Kind
import com.mediaviewer.data.fs.FileOperations.Op
import com.mediaviewer.data.fs.FileOperations.State
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.ui.common.TipIconButton
import kotlin.math.roundToInt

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
            when {
                op.bytesTotal != null && op.samples.isNotEmpty() && f != null -> SpeedChart(op, f, Modifier.fillMaxWidth().height(36.dp))
                f != null -> LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                detailOf(op),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Small buttons side by side: the row's text keeps the room (owner: the 48 dp buttons had too much padding).
        PauseAndStop(op, 32.dp, 20.dp)
    }
}

@Composable
private fun PauseAndStop(op: Op, size: Dp, iconSize: Dp, name: String? = null, gap: Dp = 0.dp, hot: Op? = op.takeIf { it.throttle != null }) {
    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
        hot?.let { HeatButton(it, size, iconSize) }
        val paused = op.state == State.PAUSED
        val label = (if (paused) "Continue" else "Pause") + (name?.let { " $it" } ?: "")
        val stop = "Stop" + (name?.let { " $it" } ?: "")
        TipIconButton(label, onClick = { if (paused) FileOperations.resume(op.id) else FileOperations.pause(op.id) }, modifier = Modifier.size(size)) {
            Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = label, modifier = Modifier.size(iconSize))
        }
        TipIconButton(stop, onClick = { FileOperations.stop(op.id) }, modifier = Modifier.size(size)) {
            Icon(Icons.Rounded.Close, contentDescription = stop, modifier = Modifier.size(iconSize))
        }
    }
}

/**
 * An operation's hot drive, the first of its ⏸ and ✕ and the size of them (owner, 2026-12-29): the
 * temperature over a faint ⚠ while it is slowed down, the temperature alone at full speed; the words only
 * in the tooltip. Without a temperature (Android) the ⚠ shows alone. Hover or long press shows the
 * details; a click lets it write at full speed, another slows it down again.
 */
@Composable
private fun HeatButton(op: Op, size: Dp, iconSize: Dp) {
    val short = heatShortOf(op)
    val fontSize = (iconSize.value / 2).sp
    TipIconButton(heatDetailsOf(op), onClick = { FileOperations.fullSpeed(op.id, !op.fullSpeed) }, modifier = Modifier.size(size)) {
        Box(Modifier.semantics { contentDescription = heatOf(op) ?: "" }, contentAlignment = Alignment.Center) {
            if (!op.fullSpeed || short.isEmpty()) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = heatColor(op).copy(alpha = if (short.isEmpty()) 1f else 0.3f), modifier = Modifier.size(iconSize))
            }
            if (short.isNotEmpty()) Text(short, color = heatColor(op), fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun heatColor(op: Op) = if (op.fullSpeed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error

/**
 * Progress as the speed it went at (owner, 2026-12-28, after the Windows copy dialog): the part done is
 * filled, with the measured speed over it; the rest is only a line at the current speed, since the
 * speed to come isn't known. A dotted line across the whole chart marks the median speed so far, with its
 * value where the chart is tall enough for it (owner, 2027-01-01).
 */
@Composable
private fun SpeedChart(op: Op, fraction: Float, modifier: Modifier) {
    val done = MaterialTheme.colorScheme.primaryContainer
    val track = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.primary
    val medianColour = MaterialTheme.colorScheme.tertiary
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = medianColour)
    Canvas(modifier.clip(RoundedCornerShape(4.dp)).semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
        val w = size.width
        val h = size.height
        val x = fraction * w
        drawRect(track)
        drawRect(done, size = Size(x, h))
        val top = (op.samples.maxOf { it.speed } * 1.15f).coerceAtLeast(1f)
        fun y(speed: Long) = h - speed / top * h
        val area = Path().apply {
            moveTo(0f, h)
            lineTo(0f, y(op.samples.first().speed))
            for (s in op.samples) lineTo(s.fraction * w, y(s.speed))
            lineTo(x, y(op.samples.last().speed))
            lineTo(x, h)
            close()
        }
        drawPath(area, line.copy(alpha = 0.35f))
        val edge = Path().apply {
            moveTo(0f, y(op.samples.first().speed))
            for (s in op.samples) lineTo(s.fraction * w, y(s.speed))
            lineTo(x, y(op.samples.last().speed))
        }
        drawPath(edge, line, style = Stroke(width = 1.5.dp.toPx()))
        val now = y(op.samples.last().speed)
        drawLine(line, Offset(x, now), Offset(w, now), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
        val median = medianSpeed(op)
        val my = y(median)
        drawLine(
            medianColour, Offset(0f, my), Offset(w, my), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 3.dp.toPx())),
        )
        if (h >= 28.dp.toPx()) {
            val label = measurer.measure("median ${TextFormat.size(median)}/s", labelStyle)
            val lx = (w - label.size.width - 4.dp.toPx()).coerceAtLeast(0f)
            // Above the line, or below it when the line is near the top.
            val ly = (my - label.size.height).takeIf { it >= 0f } ?: (my + 1.dp.toPx()).coerceAtMost(h - label.size.height)
            drawText(label, topLeft = Offset(lx, ly))
        }
    }
}

internal fun medianSpeed(op: Op): Long {
    val sorted = op.samples.map { it.speed }.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}

/**
 * All operations as one bar, for the status line while the information panel is hidden (todo §14.18);
 * a click shows the panel.
 */
@Composable
fun OperationsSummary(ops: List<Op>, onClick: () -> Unit, modifier: Modifier = Modifier, done: Boolean = false) {
    Row(
        modifier.clickable(onClickLabel = "Show operations", onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (done) Icon(Icons.Rounded.Check, contentDescription = "Done", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        if (ops.isEmpty()) {
            Text("Done", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            return@Row
        }
        val f = combinedFraction(ops)
        // The chart, small, of the operation that ends last: its time left is the bar's (owner, 2026-12-29).
        val charted = ops.filter { it.bytesTotal != null && it.samples.isNotEmpty() && it.fraction != null }
            .maxByOrNull { if (it.state == State.RUNNING) it.leftMs ?: 0L else -1L }
        when {
            charted != null -> SpeedChart(charted, charted.fraction!!, Modifier.width(120.dp).height(16.dp))
            f != null -> LinearProgressIndicator(progress = { f }, modifier = Modifier.width(120.dp))
            else -> LinearProgressIndicator(Modifier.width(120.dp))
        }
        Text(
            summaryOf(ops),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        // A small queue (owner, 2026-12-29): the buttons act on the first running operation, else the first.
        val first = ops.firstOrNull { it.state == State.RUNNING && !it.queued } ?: ops.firstOrNull { it.state == State.RUNNING } ?: ops.first()
        // The gap keeps ✕'s 48 dp touch area off ⏸'s middle: without it a tap on ⏸ stopped the copy.
        PauseAndStop(first, 24.dp, 16.dp, name = first.title.takeIf { ops.size > 1 }, gap = 8.dp, hot = ops.firstOrNull { it.throttle != null })
    }
}

/**
 * The operations as one strip, for screens without the information panel: a tap opens their list above
 * it, a tap anywhere else closes it again.
 */
@Composable
fun OperationsBar(ops: List<Op>, modifier: Modifier = Modifier, height: Dp = 32.dp) {
    val done = rememberJustSucceeded()
    if (ops.isEmpty() && !done) return
    var open by remember { mutableStateOf(false) }
    val bounds = remember { arrayOf(Rect.Zero) }
    if (open) {
        val presses = LocalPresses.current
        LaunchedEffect(presses) { presses.collect { if (!bounds[0].contains(it)) open = false } }
    }
    Column(modifier.onGloballyPositioned { bounds[0] = it.boundsInWindow() }) {
        if (open && ops.isNotEmpty()) OperationsList(ops, Modifier.fillMaxWidth().heightIn(max = 320.dp))
        OperationsSummary(ops, onClick = { open = !open }, modifier = Modifier.fillMaxWidth().height(height), done = done)
    }
}

/** True for a moment after an operation ends well: the bars show a ✓ (owner, 2026-12-29). */
@Composable
fun rememberJustSucceeded(): Boolean {
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        FileOperations.succeeded.collectLatest {
            done = true
            delay(DONE_MS)
            done = false
        }
    }
    return done
}

private const val DONE_MS = 2000L

/** Presses anywhere in the window, in window coordinates, seen before the screens handle them. */
val LocalPresses = staticCompositionLocalOf<SharedFlow<Offset>> { MutableSharedFlow() }

/** Reports the presses on [content] to [LocalPresses] without taking them, so the press still does what it does. */
@Composable
fun ReportPresses(content: @Composable () -> Unit) {
    val presses = remember { MutableSharedFlow<Offset>(extraBufferCapacity = 4) }
    val at = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { at[0] = it }
            .pointerInput(presses) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    at[0]?.takeIf { it.isAttached }?.let { presses.tryEmit(it.localToWindow(down.position)) }
                }
            },
    ) {
        CompositionLocalProvider(LocalPresses provides presses, content = content)
    }
}

private fun iconOf(kind: Kind): ImageVector = when (kind) {
    Kind.COPY -> Icons.Rounded.ContentCopy
    Kind.MOVE -> Icons.Rounded.DriveFileMove
    Kind.DELETE -> Icons.Rounded.Delete
    Kind.ARCHIVE -> Icons.Rounded.FolderZip
    Kind.UNPACK -> Icons.Rounded.Unarchive
}

/** `IMG_0042.jpg · 42 / 120 · 312 MB of 1.2 GB · 48 MB/s · 18 s left`, or `Paused · …`, or `Queued · …`. */
internal fun detailOf(op: Op): String = listOfNotNull(
    "Paused".takeIf { op.state == State.PAUSED },
    "Queued".takeIf { op.queued && op.state == State.RUNNING },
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

/** `Slowed down: disk at 58 °C`, `Slowed down: device is hot (moderate)`; `Full speed: …` once the user chose it; null when not hot. */
internal fun heatOf(op: Op): String? {
    val h = op.throttle?.heat ?: return null
    val hot = if (h.celsius) "disk at ${h.value.roundToInt()} °C" else "device is hot (${h.status})"
    return (if (op.fullSpeed) "Full speed: " else "Slowed down: ") + hot
}

/** `58°`, small enough for a button; empty on Android, which has a status and no temperature. */
internal fun heatShortOf(op: Op): String {
    val h = op.throttle?.heat ?: return ""
    return if (h.celsius) "${h.value.roundToInt()}°" else ""
}

/** `Slowed down: disk at 58 °C` / `sda: 58 °C, limit 60 °C` / `21 MB/s instead of about 100 MB/s` / `Click for full speed`, one to a line. */
internal fun heatDetailsOf(op: Op): String {
    val t = op.throttle ?: return ""
    val h = t.heat
    val normal = "${TextFormat.size(t.normal)}/s"
    return listOfNotNull(
        heatOf(op),
        if (h.celsius) "${h.sensor}: ${h.value.roundToInt()} °C, limit ${h.limit.roundToInt()} °C" else "${h.sensor}: thermal status ${h.status}",
        if (op.fullSpeed) "Full speed, about $normal before slowing down" else "${TextFormat.size(t.cap)}/s instead of about $normal",
        if (op.fullSpeed) "Click to slow it down again" else "Click for full speed",
    ).joinToString("\n")
}

/** `2 operations · 45% · 1 min left`: the time of the longest. */
internal fun summaryOf(ops: List<Op>): String = listOfNotNull(
    if (ops.size == 1) ops[0].title else "${ops.size} operations",
    combinedFraction(ops)?.let { "${(it * 100).toInt()}%" },
    ops.filter { it.state == State.RUNNING }.mapNotNull { it.leftMs }.maxOrNull()?.let(TextFormat::left),
    "paused".takeIf { ops.all { it.state == State.PAUSED } },
).joinToString(" · ")
