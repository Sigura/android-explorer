package com.mediaviewer.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.thumbs.Thumb
import com.mediaviewer.domain.SortBy
import com.mediaviewer.domain.SortSpec
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.ui.common.middleEllipsis
import java.text.DateFormat
import java.util.Date

/** Row height of the details view (Ctrl + 2, as Dolphin's). */
val DETAILS_ROW_HEIGHT = 44.dp
val DETAILS_HEADER_HEIGHT = 32.dp

private val SIZE_W = 96.dp
private val DIMENSIONS_W = 112.dp
private val DURATION_W = 88.dp
private val DATE_W = 168.dp
private val TYPE_W = 120.dp
private val THUMB_W = 48.dp
private val NAME_MIN_W = 200.dp

/** The columns after Name that fit in [width], dropped from the least needed so the name keeps [NAME_MIN_W]. */
class DetailsColumns(width: Dp) {
    private val room = width - THUMB_W - 24.dp - NAME_MIN_W
    val size = room >= SIZE_W
    val date = room >= SIZE_W + DATE_W
    val type = room >= SIZE_W + DATE_W + TYPE_W
    val dimensions = room >= SIZE_W + DATE_W + TYPE_W + DIMENSIONS_W
    val duration = room >= SIZE_W + DATE_W + TYPE_W + DIMENSIONS_W + DURATION_W
}

/** Column headings; a click sorts by that column, a second click turns the order round. */
@Composable
fun DetailsHeader(sort: SortSpec, columns: DetailsColumns, onSort: (SortBy, descending: Boolean) -> Unit, modifier: Modifier = Modifier) {
    @Composable
    fun Heading(label: String, by: SortBy?, width: Dp?, firstDescending: Boolean) {
        val active = by != null && sort.by == by
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = (if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
                .fillMaxHeight()
                .then(if (by != null) Modifier.clickable { onSort(by, if (active) !sort.descending else firstDescending) } else Modifier)
                .padding(horizontal = 8.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (active) {
                Icon(
                    if (sort.descending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                    contentDescription = if (sort.descending) "descending" else "ascending",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp).size(14.dp),
                )
            }
        }
    }
    Surface(tonalElevation = 2.dp, modifier = modifier.fillMaxWidth().height(DETAILS_HEADER_HEIGHT)) {
        Row(Modifier.padding(start = THUMB_W + 12.dp)) {
            Box(Modifier.weight(1f)) { Heading("Name", SortBy.NAME, null, firstDescending = false) }
            if (columns.size) Heading("Size", SortBy.SIZE, SIZE_W, firstDescending = true)
            if (columns.dimensions) Heading("Dimensions", null, DIMENSIONS_W, firstDescending = false)
            if (columns.duration) Heading("Duration", null, DURATION_W, firstDescending = false)
            if (columns.date) Heading("Modified", SortBy.DATE, DATE_W, firstDescending = true)
            if (columns.type) Heading("Type", SortBy.TYPE, TYPE_W, firstDescending = false)
        }
    }
}

/** One item of the details view: the tile's thumbnail small, then the columns. Input is the tile's ([TileFrame]). */
@Composable
fun DetailsRow(entry: FileEntry, browser: BrowserState, gate: ScrollGate, columns: DetailsColumns, requestFocus: Boolean, modifier: Modifier = Modifier) {
    val input = remember(entry.path) { TileInput() }
    // Loaded once here, for the thumbnail and for the dimensions and duration it carries.
    val st = if (entry.isFolder || entry.type == MediaType.PARTIAL) null else rememberThumb(entry, gate)
    val thumb = (st as? TileState.Ready)?.thumb
    TileFrame(entry, browser, input, scrubbable = false, requestFocus = requestFocus, modifier = modifier, focusScale = 1f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(THUMB_W, 36.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surface)) {
                StillTileContent(entry, gate, name = false, thumb = st)
            }
            Text(
                middleEllipsis(entry.name, 80),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            )
            if (columns.size) Cell(if (entry.isFolder) "" else TextFormat.size(entry.size), SIZE_W)
            if (columns.dimensions) Cell(dimensions(thumb), DIMENSIONS_W)
            if (columns.duration) Cell(duration(entry, thumb), DURATION_W)
            if (columns.date) Cell(if (entry.mtime > 0) DATE.format(Date(entry.mtime)) else "", DATE_W)
            if (columns.type) Cell(typeLabel(entry), TYPE_W)
        }
    }
}

/** The Back item ("..") as a row. */
@Composable
fun DetailsBackRow(browser: BrowserState, requestFocus: Boolean, modifier: Modifier = Modifier) {
    TileFrame(null, browser, remember { TileInput() }, scrubbable = false, requestFocus = requestFocus, modifier = modifier, focusScale = 1f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(THUMB_W), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "Up") }
            Text("..", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
}

@Composable
private fun Cell(text: String, width: Dp) {
    Text(
        text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.width(width).padding(horizontal = 8.dp),
    )
}

private val DATE: DateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

private fun dimensions(t: Thumb<*>?): String {
    val (w, h) = when (t) {
        is Thumb.Image -> t.still.srcWidth to t.still.srcHeight
        is Thumb.Strip -> t.srcWidth to t.srcHeight
        else -> return ""
    }
    return if (w > 0 && h > 0) "$w × $h" else ""
}

// An audio file's cover carries its duration as the badge; other covers' badges are pages or names.
private fun duration(e: FileEntry, t: Thumb<*>?): String = when (t) {
    is Thumb.Strip -> if (t.gif) "" else t.durationMs?.let(TextFormat::duration).orEmpty()
    is Thumb.Cover -> if (e.other == OtherKind.AUDIO) t.badge.orEmpty() else ""
    else -> ""
}

private fun typeLabel(e: FileEntry): String = when (e.type) {
    MediaType.FOLDER -> "Folder"
    MediaType.PARTIAL -> "Incomplete"
    else -> FileTypes.extension(e.name)?.uppercase() ?: "File"
}
