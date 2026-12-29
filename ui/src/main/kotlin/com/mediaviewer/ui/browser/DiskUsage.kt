package com.mediaviewer.ui.browser

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FolderSizes
import com.mediaviewer.domain.NaturalOrder
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the disk usage view shows of a folder's entries: biggest first, with the folders' counted sizes. */
class DiskUsage(val order: List<FileEntry>, private val sizes: Map<String, FolderSizes.Size>) {
    private val largest = order.maxOfOrNull { bytes(it) } ?: 0L

    fun bytes(e: FileEntry): Long = if (e.isFolder) sizes[e.path]?.bytes ?: 0L else e.size

    /** A folder still being counted. */
    fun counting(e: FileEntry): Boolean = e.isFolder && sizes[e.path]?.done != true

    /** The bar's length: against the biggest entry, so the first one fills the name's cell. */
    fun share(e: FileEntry): Float = if (largest <= 0) 0f else bytes(e).toFloat() / largest

    /** The Size column: a folder counted so far ends in "…". */
    fun label(e: FileEntry): String = when {
        !e.isFolder -> TextFormat.size(e.size)
        sizes[e.path] == null -> "…"
        counting(e) -> TextFormat.size(bytes(e)) + "…"
        else -> TextFormat.size(bytes(e))
    }

    companion object {
        fun of(entries: List<FileEntry>): DiskUsage {
            val sizes = entries.filter { it.isFolder }.mapNotNull { e -> FolderSizes.shared.size(e.path)?.let { e.path to it } }.toMap()
            val bytes = { e: FileEntry -> if (e.isFolder) sizes[e.path]?.bytes ?: 0L else e.size }
            return DiskUsage(entries.sortedWith(compareByDescending(bytes).thenBy(NaturalOrder) { it.name }), sizes)
        }
    }
}

/** [entries] as the disk usage view orders them, sorted again as the counts grow; null while [on] is false. */
@Composable
fun diskUsage(entries: List<FileEntry>, on: Boolean): DiskUsage? {
    val version by FolderSizes.shared.version.collectAsState()
    val usage by produceState<DiskUsage?>(null, entries, version, on) {
        value = if (on) withContext(Dispatchers.Default) { DiskUsage.of(entries) } else null
    }
    return if (on) usage ?: DiskUsage(entries, emptyMap()) else null
}

/**
 * The bar behind a name in the disk usage view: [share] of the cell's width. While [counting], stripes
 * run along it (along the whole cell while nothing is counted yet), since how much is left isn't known.
 */
@Composable
fun UsageBar(share: Float, counting: Boolean, modifier: Modifier = Modifier) {
    val bar = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val stripe = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    val phase by if (counting) {
        rememberInfiniteTransition(label = "counting").animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "stripes")
    } else {
        produceState(0f) {}
    }
    Box(
        modifier.fillMaxSize().clipToBounds().drawBehind {
            val w = size.width * share.coerceIn(0f, 1f)
            if (w > 0) drawRect(bar, size = Size(w, size.height))
            if (!counting) return@drawBehind
            val step = 16.dp.toPx()
            val reach = if (w > 0) w else size.width
            var x = -step + phase * step
            while (x < reach) {
                drawRect(stripe, topLeft = Offset(x, 0f), size = Size(step / 2, size.height))
                x += step
            }
        },
    )
}
