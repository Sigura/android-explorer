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
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.GitMark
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
/** A folder this wide shows the details view's Name (at its narrowest), Size, Modified and Type. */
val DETAILS_FULL_WIDTH = THUMB_W + 24.dp + NAME_MIN_W + SIZE_W + DATE_W + TYPE_W

/** Longer names are shortened in the middle, keeping the extension (todo §14.4). */
private const val NAME_MAX = 125

/**
 * The columns after Name that fit in [width], dropped from the least needed so the name keeps [NAME_MIN_W].
 * Names also come before Type and then Modified: those hide while the name column is narrower than
 * [nameNeed], the longest name (at most [NAME_MAX] characters) needs (todo §14.4).
 */
class DetailsColumns(width: Dp, nameNeed: Dp = 0.dp, private val hidden: Set<String> = emptySet()) {
    // Columns turned off in Settings take no room, so the ones after them fit sooner.
    private fun w(c: DetailsColumn, dp: Dp) = if (c.key in hidden) 0.dp else dp
    private val sizeW = w(DetailsColumn.SIZE, SIZE_W)
    private val dateW = w(DetailsColumn.DATE, DATE_W)
    private val typeW = w(DetailsColumn.TYPE, TYPE_W)
    private val dimensionsW = w(DetailsColumn.DIMENSIONS, DIMENSIONS_W)
    private val room = width - THUMB_W - 24.dp - NAME_MIN_W
    val size = DetailsColumn.SIZE.key !in hidden && room >= sizeW
    val dimensions = DetailsColumn.DIMENSIONS.key !in hidden && room >= sizeW + dateW + typeW + dimensionsW
    val duration = DetailsColumn.DURATION.key !in hidden && room >= sizeW + dateW + typeW + dimensionsW + DURATION_W
    // The row's padding (12 dp), the name's (24 dp) and the grid's (4 dp).
    private val nameRoom = width - THUMB_W - 40.dp -
        (if (size) SIZE_W else 0.dp) - (if (dimensions) DIMENSIONS_W else 0.dp) - (if (duration) DURATION_W else 0.dp)
    val type = DetailsColumn.TYPE.key !in hidden && room >= sizeW + dateW + TYPE_W && nameRoom - dateW - TYPE_W >= nameNeed
    val date = DetailsColumn.DATE.key !in hidden && room >= sizeW + DATE_W && (type || nameRoom - DATE_W >= nameNeed)
}

/** The details view's optional columns, as Settings lists them; [key] is what the setting stores. */
enum class DetailsColumn(val key: String, val title: String) {
    SIZE("size", "Size"),
    DIMENSIONS("dimensions", "Dimensions"),
    DURATION("duration", "Duration"),
    DATE("modified", "Modified"),
    TYPE("type", "Type"),
    ;

    companion object {
        /**
         * Columns that would stay empty in [entries] (owner, 2026-12-28): Dimensions without pictures or
         * videos, Duration without videos or audio. They take no room, like ones turned off in Settings.
         */
        fun emptyIn(entries: List<FileEntry>): Set<String> = buildSet {
            if (entries.none { it.type == MediaType.IMAGE || it.type == MediaType.ANIMATED || it.type == MediaType.VIDEO }) add(DIMENSIONS.key)
            if (entries.none { it.type == MediaType.VIDEO || it.type == MediaType.OTHER && it.other == OtherKind.AUDIO }) add(DURATION.key)
        }
    }
}

/** How wide the details view's longest name is, shortened to [NAME_MAX] characters. */
@Composable
fun detailsNameWidth(entries: List<FileEntry>): Dp {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium
    val density = LocalDensity.current
    return remember(entries, style, density) {
        // The widest names are among the longest; measuring a few keeps big folders cheap.
        val longest = entries.asSequence().map { middleEllipsis(it.name, NAME_MAX) }.sortedByDescending { it.length }.take(20)
        val px = longest.maxOfOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } ?: 0
        with(density) { px.toDp() }
    }
}

/** Room at the name cell's end for a git letter. */
private val GIT_W = 32.dp

/** The colours of git marks: those of the usual code editors' (VS Code's), for the dark or the light theme. */
@Composable
private fun gitColor(m: GitMark): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (m) {
        GitMark.CHANGED -> if (dark) Color(0xFFE2C08D) else Color(0xFF895503)
        GitMark.UNTRACKED -> if (dark) Color(0xFF73C991) else Color(0xFF007100)
        GitMark.IGNORED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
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
        // The rows' cells end 8 dp before the edge: the grid's edge (2 dp) and the row's padding (6 dp).
        Row(Modifier.padding(start = THUMB_W + 12.dp, end = 8.dp)) {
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
fun DetailsRow(
    entry: FileEntry, browser: BrowserState, gate: ScrollGate, columns: DetailsColumns, now: LongState, requestFocus: Boolean,
    modifier: Modifier = Modifier,
    /** The disk usage view: a bar behind the name, and folders' sizes. */
    usage: DiskUsage? = null,
    /** Its mark in the folder's git repository, if it has one. */
    git: GitMark? = null,
    /** A folder row takes files dropped on it, as a folder tile does. */
    onDropInto: ((files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit)? = null,
) {
    val input = remember(entry.path) { TileInput() }
    // Read from the folder's clock ([agoClock]): the row draws again only when its own words change.
    val modified by remember(entry.mtime) {
        derivedStateOf { if (entry.mtime > 0) TextFormat.ago(entry.mtime, now.longValue) ?: DATE.format(Date(entry.mtime)) else "" }
    }
    // Loaded once here, for the thumbnail and for the dimensions and duration it carries.
    val st = if (entry.isFolder || entry.type == MediaType.PARTIAL) null else rememberThumb(entry, gate)
    val thumb = (st as? TileState.Ready)?.thumb
    TileFrame(entry, browser, input, scrubbable = false, requestFocus = requestFocus, modifier = modifier.folderDrop(entry.path, onDropInto), focusScale = 1f) {
        // Ignored by git: faded, as what git won't keep.
        Row(Modifier.fillMaxSize().alpha(if (git == GitMark.IGNORED) 0.45f else 1f).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // Folders and archives: their icon as large as the thumbnail, with no box behind it (owner, 2027-01-01).
            when {
                entry.isFolder -> Box(Modifier.size(THUMB_W, 36.dp)) { FolderIconPreview(entry, gate) }
                entry.other == OtherKind.ARCHIVE && thumb !is Thumb.Cover -> Icon(
                    Icons.Rounded.FolderZip,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(THUMB_W, 36.dp),
                )
                else -> Box(Modifier.size(THUMB_W, 36.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surface)) {
                    StillTileContent(entry, gate, name = false, thumb = st)
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
                if (usage != null) UsageBar(usage.share(entry), usage.counting(entry))
                val gitColor = git?.let { gitColor(it) }
                Text(
                    middleEllipsis(entry.name, NAME_MAX),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = gitColor.takeIf { git != GitMark.IGNORED } ?: Color.Unspecified,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = if (git != null) GIT_W else 12.dp),
                )
                // At the name cell's end, so the letters make one column down the folder.
                if (git != null && gitColor != null) {
                    Text(
                        git.letter,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = gitColor,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
                    )
                }
            }
            if (columns.size) Cell(usage?.label(entry) ?: if (entry.isFolder) "" else TextFormat.size(entry.size), SIZE_W)
            if (columns.dimensions) Cell(dimensions(thumb), DIMENSIONS_W)
            if (columns.duration) Cell(duration(entry, thumb), DURATION_W)
            if (columns.date) Cell(modified, DATE_W)
            if (columns.type) Cell(typeLabel(entry), TYPE_W)
        }
    }
}

/**
 * The time the details view's `5 min ago` are counted to (owner, 2026-12-28). One loop for the whole
 * folder: it sleeps until the next moment any of [entries]' words change, then moves the clock on.
 */
@Composable
fun agoClock(entries: List<FileEntry>, on: Boolean): LongState {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(entries, on) {
        if (!on) return@LaunchedEffect
        val mtimes = entries.mapNotNull { e -> e.mtime.takeIf { it > 0 } }
        while (true) {
            val t = System.currentTimeMillis()
            now.longValue = t
            // A little past the change, so the new words are there when the rows read them.
            delay((TextFormat.nextAgoChange(mtimes, t) ?: break) + 5)
        }
    }
    return now
}

/** The Back item ("..") as a row. */
@Composable
fun DetailsBackRow(
    browser: BrowserState,
    requestFocus: Boolean,
    modifier: Modifier = Modifier,
    onDropInto: ((files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit)? = null,
) {
    TileFrame(null, browser, remember { TileInput() }, scrubbable = false, requestFocus = requestFocus, modifier = modifier.folderDrop(BACK_KEY, onDropInto), focusScale = 1f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(THUMB_W), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "Up") }
            Text("..", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
            Text(
                remember { browser.upLabel() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
