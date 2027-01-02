package com.mediaviewer.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.mediaviewer.data.settings.SettingsStorage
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
import com.mediaviewer.data.thumbs.Heavy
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.platform.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.lazy.LazyListState
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset

/**
 * Dolphin's information panel (F11): a large preview of the focused or only selected item, then
 * what it is. With nothing chosen, the folder's own count and size. A video plays in the preview,
 * muted and looped; videos and audio files get a Play button ([onPlay]: the slideshow or the player).
 */
@Composable
fun InfoPanel(
    entry: FileEntry?,
    folderPath: String,
    entries: List<FileEntry>,
    gate: ScrollGate,
    width: Dp,
    onPlay: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    /** The text or PDF preview's height, 0 = 4:3 upright, and where a drag of its bottom edge saves it. */
    previewDp: Int = 0,
    onPreviewDp: (Int) -> Unit = {},
    /** A path as the user reads it: `anton:~/photos` on an SSH host or in a container (`HostPaths`), not its mount folder. */
    displayPath: (String) -> String = { it },
) {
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
                    "Path" to displayPath(folderPath),
                ),
            )
            Text("Focus or select an item to see it here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        val inner = width - 32.dp
        when {
            TextPages.previews(entry) -> ResizablePreview(inner, previewDp, onPreviewDp) { h -> TextPreview(entry, inner, h) }
            pdfPreviews(entry) -> ResizablePreview(inner, previewDp, onPreviewDp) { h -> PdfPreview(entry, inner, h) }
            treePreviews(entry) -> ResizablePreview(inner, previewDp, onPreviewDp) { h -> ArchiveTree(entry, inner, h) }
            archivedPreviews(entry) -> ResizablePreview(inner, previewDp, onPreviewDp) { h -> ArchivedPreview(entry, inner, h) }
            else -> Preview(entry, gate, inner)
        }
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
                "Folder" to displayPath(File(entry.path).parent ?: ""),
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
            // The picture waits on [gate] (150 ms of rest); the video opens its player once the selection has rested too.
            var settled by remember(entry.path) { mutableStateOf(false) }
            LaunchedEffect(entry.path) {
                delay(PREVIEW_SETTLE_MS)
                settled = true
            }
            // Not while the window is hidden (it would go on decoding; VideoControls keep its position), nor from a
            // drive or SSH host too slow for live video, as in the tiles.
            val live = settled && LocalWindowShown.current() && LocalThumbnails.current.allows(Heavy.LIVE_VIDEO, entry.path)
            if (entry.type == MediaType.VIDEO && strip != null && live) {
                with(LocalUiPlatform.current) { LivePreview(entry, strip.srcWidth, strip.srcHeight, controls) }
                if (hovered) VideoBar(controls, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

private const val DEFAULT_RATIO = 4f / 3f
private const val MIN_RATIO = 3f / 4f

/** PDFs on this computer or phone; ones in archives and on devices keep their picture. */
private fun pdfPreviews(e: FileEntry): Boolean =
    e.type == MediaType.OTHER && e.other == OtherKind.PDF && !MtpPaths.isMtp(e.path) && !Archives.isInside(e.path)

/** A text or PDF file inside an archive, small enough to unpack for a look. */
private fun archivedPreviews(e: FileEntry): Boolean =
    e.type == MediaType.OTHER && (e.other.hasTextPreview || e.other == OtherKind.PDF) && e.size <= Archives.PREVIEW_MAX && Archives.isInside(e.path)

/** [ArchivedPreview]'s state: unpacking, the unpacked copy, or why it couldn't be. */
private sealed interface Unpacked {
    data object Busy : Unpacked
    data class Ready(val file: File) : Unpacked
    data class Failed(val why: String) : Unpacked
}

/**
 * A text or PDF file inside an archive in the information panel: unpacked into the cache, as for *Open with…*, once
 * the selection has rested, then shown as the same file outside an archive would be.
 */
@Composable
private fun ArchivedPreview(entry: FileEntry, width: Dp, height: Dp) {
    val state by produceState<Unpacked>(Unpacked.Busy, entry.path, entry.mtime) {
        delay(PREVIEW_SETTLE_MS)
        value = try {
            Unpacked.Ready(withContext(Dispatchers.IO) { Archives.extract(entry.path) })
        } catch (e: IOException) {
            Unpacked.Failed(e.message ?: "Can't be read")
        }
    }
    when (val s = state) {
        is Unpacked.Ready -> {
            val local = entry.copy(path = s.file.path)
            if (entry.other == OtherKind.PDF) PdfPreview(local, width, height) else TextPreview(local, width, height)
        }
        else -> Box(Modifier.width(width).height(height).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))) {
            Text(
                if (s is Unpacked.Failed) s.why else "Unpacking…",
                Modifier.align(Alignment.Center),
                color = if (s is Unpacked.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Archives on this computer or phone; ones inside archives and on devices keep their picture. */
private fun treePreviews(e: FileEntry): Boolean = Archives.isArchive(e) && !MtpPaths.isMtp(e.path) && !Archives.isInside(e.path)

/**
 * An archive's contents in the information panel (owner, 2027-01-02): its tree, each folder followed by what it
 * holds, with sizes and dates as in the details view. Read once the selection has rested.
 */
@Composable
private fun ArchiveTree(entry: FileEntry, width: Dp, height: Dp) {
    var failed by remember(entry.path) { mutableStateOf(false) }
    val rows by produceState<List<Archives.TreeRow>?>(null, entry.path, entry.mtime) {
        delay(PREVIEW_SETTLE_MS)
        value = withContext(Dispatchers.IO) { Archives.tree(entry.path, TREE_MAX) }.also { failed = it == null }.orEmpty()
    }
    val list = rememberLazyListState()
    val bars = rememberScrolling(list.isScrollInProgress)
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val dates = width >= 320.dp
    Box(Modifier.width(width).height(height).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))) {
        val shown = rows
        when {
            shown == null -> Text("Reading…", Modifier.align(Alignment.Center), color = dim)
            failed -> Text("Can't be read", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.error)
            shown.isEmpty() -> Text("Empty archive", Modifier.align(Alignment.Center), color = dim)
        }
        if (!shown.isNullOrEmpty()) Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text("Name", style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.weight(1f))
                Text("Size", style = MaterialTheme.typography.labelMedium, color = dim, textAlign = TextAlign.End, modifier = Modifier.width(TREE_SIZE_W))
                if (dates) Text("Modified", style = MaterialTheme.typography.labelMedium, color = dim, modifier = Modifier.width(TREE_DATE_W).padding(start = 8.dp))
            }
            HorizontalDivider()
            SelectionContainer {
                LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp), modifier = Modifier.fillMaxSize()) {
                    items(shown) { r ->
                        Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.width((r.depth * 12).dp))
                            Icon(
                                if (r.item.dir) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = dim,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                r.item.name.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(start = 6.dp),
                            )
                            Text(TextFormat.size(r.size), style = MaterialTheme.typography.bodySmall, color = dim, maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(TREE_SIZE_W))
                            if (dates) Text(
                                if (r.item.mtime > 0) TREE_DATE.format(Date(r.item.mtime)) else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = dim,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(TREE_DATE_W).padding(start = 8.dp),
                            )
                        }
                    }
                    if (shown.size >= TREE_MAX) item {
                        Text("Only the first ${"%,d".format(TREE_MAX)} entries", style = MaterialTheme.typography.bodySmall, color = dim, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
        if (!shown.isNullOrEmpty()) PreviewScrollBar(list, shown.size.toFloat(), bars, Modifier.align(Alignment.TopEnd).offset(x = 10.dp))
    }
}

private const val TREE_MAX = 20_000
private val TREE_SIZE_W = 72.dp
private val TREE_DATE_W = 128.dp
private val TREE_DATE: DateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)

/**
 * A text or PDF preview of [width], with a bottom edge that drags it taller or shorter (owner, 2027-01-01), as the
 * panel's side edge does its width; saved when the drag ends. 4:3 upright until first dragged.
 */
@Composable
private fun ResizablePreview(width: Dp, savedDp: Int, onSaved: (Int) -> Unit, content: @Composable (Dp) -> Unit) {
    val density = LocalDensity.current
    fun fit(h: Dp) = h.coerceIn(PREVIEW_MIN_DP.dp, SettingsStorage.HOME_PANEL_MAX_DP.dp)
    var dragged by remember { mutableStateOf<Dp?>(null) }
    val height = fit(dragged ?: if (savedDp > 0) savedDp.dp else width / MIN_RATIO)
    val drag = rememberDraggableState { px -> dragged = fit((dragged ?: height) + with(density) { px.toDp() }) }
    Column {
        content(height)
        Box(
            Modifier
                .width(width)
                .height(10.dp)
                .pointerHoverIcon(LocalUiPlatform.current.resizeUpDownCursor)
                .semantics { contentDescription = "Drag to resize the preview" }
                .draggable(drag, Orientation.Vertical, onDragStopped = {
                    dragged?.let { h -> onSaved(h.value.toInt()) }
                    dragged = null
                }),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(32.dp).height(3.dp).background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)))
        }
    }
}

private const val PREVIEW_MIN_DP = 120

/** A text or PDF preview opens its file once the selection has rested this long: arrowing past files on sshfs reads none of them. */
internal const val PREVIEW_SETTLE_MS = 150L

/**
 * A text file read a page of lines at a time (owner, 2027-01-01): the first page when it is shown, the next
 * ones as the preview scrolls near the end of what is read, so a large log never loads whole; at most [MAX_LINES].
 */
private class TextPages(private val file: File, private val fallback: Charset) {
    val lines = mutableStateListOf<String>()
    /** Per line: inside a Markdown code fence, or the fence itself. */
    val fenced = mutableStateListOf<Boolean>()
    /** Per line: its row of a Markdown table, or null. */
    val tableRows = mutableStateListOf<MdRow?>()
    var done by mutableStateOf(false)
        private set
    var binary by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    /** Bytes read so far and the file's size, for the scroll bar while the end isn't read yet. */
    var readBytes by mutableLongStateOf(0L)
        private set
    var totalBytes by mutableLongStateOf(1L)
        private set
    private var reader: BufferedReader? = null
    private var counter: CountingStream? = null
    private var inFence = false
    private var table: MdTable? = null

    /** Reads the next page; call from one coroutine at a time. */
    suspend fun more() {
        if (done) return
        val page = withContext(Dispatchers.IO) {
            try {
                val r = reader ?: open() ?: return@withContext null
                val out = ArrayList<String>(PAGE_LINES)
                while (out.size < PAGE_LINES) out.add(r.readLine()?.take(MAX_LINE_CHARS) ?: break)
                out
            } catch (e: IOException) {
                Log.w(TAG, "Can't read ${file.path} for its preview", e)
                failed = true
                null
            }
        }
        if (page == null) {
            close()
            done = true
            return
        }
        for (l in page) {
            val fence = l.trimStart().startsWith("```")
            val code = inFence || fence
            fenced.add(code)
            if (fence) inFence = !inFence
            if (code) table = null
            tableRows.add(if (code) null else tableRow(l))
        }
        lines.addAll(page)
        readBytes = counter?.count ?: 0L
        if (page.size < PAGE_LINES) {
            close()
            done = true
        } else if (lines.size >= MAX_LINES) {
            // The preview is for a look; a scroll bar dragged to the end of a huge log must not read it all into memory.
            lines.add("… the preview ends here: open the file for the rest")
            fenced.add(false)
            tableRows.add(null)
            close()
            done = true
        }
    }

    /**
     * [l] as a row of the table the lines before it began, or of a new one. A `|---|:---:|` line right after the
     * first row makes that row the header and sets the columns' alignment.
     */
    private fun tableRow(l: String): MdRow? {
        val t = l.trim()
        if (!t.startsWith("|")) {
            table = null
            return null
        }
        val cells = mdCells(t)
        val current = table
        if (current != null && current.rows == 1 && MD_TABLE_SEPARATOR.matches(t)) {
            current.aligns.clear()
            current.aligns.addAll(cells.map { c ->
                when {
                    c.startsWith(":") && c.endsWith(":") -> TextAlign.Center
                    c.endsWith(":") -> TextAlign.End
                    else -> TextAlign.Start
                }
            })
            tableRows[tableRows.lastIndex] = tableRows.last()?.copy(header = true)
            current.rows++
            return MdRow(current, cells, header = false, separator = true)
        }
        val tb = current ?: MdTable().also { table = it }
        tb.add(cells)
        return MdRow(tb, cells, header = false, separator = false)
    }

    /** The charset from the first bytes, as the editor decides it; null for a binary file. */
    private fun open(): BufferedReader? {
        totalBytes = file.length().coerceAtLeast(1L)
        val head = ByteArray(HEAD_BYTES)
        val n = FileInputStream(file).use { s ->
            var total = 0
            while (total < head.size) {
                val r = s.read(head, total, head.size - total)
                if (r < 0) break
                total += r
            }
            total
        }
        val decoded = TextDecode.decodeFull(head, n, fallback, TextDecode.cyrillicDetector) ?: run {
            binary = true
            return null
        }
        val bomBytes = when {
            !decoded.bom -> 0L
            decoded.charset == Charsets.UTF_8 -> 3L
            else -> 2L
        }
        val stream = CountingStream(FileInputStream(file)).also { it.skip(bomBytes) }
        counter = stream
        return BufferedReader(InputStreamReader(stream, decoded.charset)).also { reader = it }
    }

    fun close() {
        try {
            reader?.close()
        } catch (e: IOException) {
            Log.w(TAG, "Can't close ${file.path}", e)
        }
        reader = null
    }

    companion object {
        const val PAGE_LINES = 200
        const val MAX_LINES = 50_000
        private const val HEAD_BYTES = 64 * 1024
        private const val MAX_LINE_CHARS = 4000

        /** Text and code files on this computer or phone; files in archives and on devices keep their picture. */
        fun previews(e: FileEntry): Boolean =
            e.type == MediaType.OTHER && e.other.hasTextPreview && !MtpPaths.isMtp(e.path) && !Archives.isInside(e.path)

        fun isMarkdown(e: FileEntry): Boolean = FileTypes.extension(e.name)?.lowercase() in setOf("md", "markdown", "mdown", "mkd")
    }
}

/**
 * A Markdown table as far as the preview has read it (owner, 2027-01-02). Each line is its own row in the list, so the
 * columns' shares live here: every row lays its cells out by them, and a wider cell read later widens the column in all.
 */
private class MdTable {
    /** Per column: its longest cell, capped so one long column wraps instead of squeezing the rest. */
    val weights = mutableStateListOf<Float>()
    val aligns = mutableStateListOf<TextAlign>()
    var rows = 0

    fun add(cells: List<String>) {
        rows++
        for ((i, c) in cells.withIndex()) {
            val w = c.length.coerceIn(3, 30).toFloat()
            if (i >= weights.size) weights.add(w) else if (w > weights[i]) weights[i] = w
        }
    }
}

private data class MdRow(val table: MdTable, val cells: List<String>, val header: Boolean, val separator: Boolean)

/** The cells of a `| a | b |` line: split at pipes that aren't escaped (`\|`), trimmed. */
private fun mdCells(t: String): List<String> {
    val cells = ArrayList<String>()
    val cell = StringBuilder()
    var i = 0
    while (i < t.length) {
        val c = t[i]
        when {
            c == '\\' && t.getOrNull(i + 1) == '|' -> {
                cell.append('|')
                i++
            }
            c == '|' -> {
                cells.add(cell.toString().trim())
                cell.clear()
            }
            else -> cell.append(c)
        }
        i++
    }
    cells.add(cell.toString().trim())
    // The outer pipes leave an empty cell at either end.
    if (cells.first().isEmpty()) cells.removeAt(0)
    if (cells.isNotEmpty() && cells.last().isEmpty() && t.endsWith("|")) cells.removeAt(cells.lastIndex)
    return cells
}

private class CountingStream(inner: InputStream) : FilterInputStream(inner) {
    var count = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }

    override fun skip(n: Long): Long = super.skip(n).also { count += it }
}

/**
 * The information panel's text preview (owner, 2027-01-01): the file's lines, read a page at a time as it
 * scrolls, `Ctrl` + wheel or a pinch zooms. While it scrolls, line numbers and a scroll bar show in the
 * panel's padding on either side, so the text itself never moves. Markdown shows formatted.
 */
@Composable
private fun TextPreview(entry: FileEntry, width: Dp, height: Dp) {
    val charset = LocalThumbnails.current.legacyCharset
    val pages = remember(entry.path, entry.mtime) { TextPages(File(entry.path), charset) }
    DisposableEffect(pages) { onDispose { pages.close() } }
    val markdown = remember(entry.path) { TextPages.isMarkdown(entry) }
    val list = rememberLazyListState()
    var sizeSp by remember { mutableFloatStateOf(TEXT_SP) }
    LaunchedEffect(pages) {
        delay(PREVIEW_SETTLE_MS)
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            while (!pages.done && pages.lines.size < last + TextPages.PAGE_LINES) pages.more()
        }
    }
    val bars = rememberScrolling(list.isScrollInProgress)
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.35f).sp)
    val numberColour = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .width(width)
            .height(height)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .textZoom { factor -> sizeSp = (sizeSp * factor).coerceIn(MIN_SP, MAX_SP) },
    ) {
        when {
            pages.binary -> Text("Not a text file", Modifier.align(Alignment.Center), color = numberColour)
            pages.failed && pages.lines.isEmpty() -> Text("Can't be read", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.error)
        }
        SelectionContainer {
        LazyColumn(state = list, contentPadding = PaddingValues(8.dp), modifier = Modifier.fillMaxSize()) {
            itemsIndexed(pages.lines) { i, line ->
                Box(Modifier.fillMaxWidth()) {
                    if (markdown) MarkdownLine(line, pages.fenced.getOrElse(i) { false }, pages.tableRows.getOrElse(i) { null }, sizeSp, mono) else Text(line.ifEmpty { " " }, style = mono)
                    // Left of the box, in the panel's padding: the box's 8 dp and the gutter.
                    if (bars && !markdown) DisableSelection {
                        val digits = (i + 1).toString()
                        Text(
                            digits,
                            style = mono.copy(fontSize = minOf(sizeSp, NUMBER_MAX_SP, GUTTER_DP * 1.6f / digits.length).sp, color = numberColour),
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.align(Alignment.TopStart).offset(x = -(8.dp + GUTTER_DP.dp + 1.dp)).width(GUTTER_DP.dp),
                        )
                    }
                }
            }
        }
        }
        val loaded = pages.lines.size.coerceAtLeast(1)
        val share = if (pages.done) 1f else (pages.readBytes.toFloat() / pages.totalBytes).coerceIn(0.01f, 1f)
        // The bar itself sits right of the box, in the panel's padding; its grip reaches over the list's own padding.
        PreviewScrollBar(list, (loaded / share).coerceAtMost(TextPages.MAX_LINES + 1f), bars, Modifier.align(Alignment.TopEnd).offset(x = 10.dp))
    }
}

/** True while [active] (a list scrolls, a thumb is dragged) and for [lingerMs] after: when scroll bars show. */
@Composable
internal fun rememberScrolling(active: Boolean, lingerMs: Long = BARS_LINGER_MS): Boolean {
    var bars by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active) {
            bars = true
        } else {
            delay(lingerMs)
            bars = false
        }
    }
    return bars
}

/**
 * A preview's scroll bar (owner, 2027-01-01): shown while [list] scrolls or the pointer is over it; a press
 * moves the view there and a drag follows the pointer. [total] is the item count, estimated while the list
 * still loads: a jump past the loaded items goes to the last one and on again as more arrive. The bar is
 * drawn at the right end of [grip], the width that takes presses.
 */
@Composable
internal fun PreviewScrollBar(list: LazyListState, total: Float, show: Boolean, modifier: Modifier = Modifier, grip: Dp = BAR_GRIP_DP.dp) {
    var hovered by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var target by remember(list) { mutableStateOf<Int?>(null) }
    LaunchedEffect(list) {
        snapshotFlow { target to list.layoutInfo.totalItemsCount }.collectLatest { (t, n) ->
            if (t == null || n == 0) return@collectLatest
            list.scrollToItem(t.coerceAtMost(n - 1))
            if (t < n) target = null
        }
    }
    val count by rememberUpdatedState(total.coerceAtLeast(1f))
    // Read where drawn and pressed, not here: reading the list's position in composition would recompose every scroll frame.
    fun thumb() = (list.layoutInfo.visibleItemsInfo.size / count).coerceIn(0.05f, 1f)
    val colour = MaterialTheme.colorScheme.primary
    Canvas(
        modifier
            .width(grip)
            .fillMaxHeight()
            .pointerInput(list) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        when (ev.type) {
                            PointerEventType.Enter -> hovered = true
                            PointerEventType.Exit -> hovered = false
                            // The left button or a finger; a right click or the wheel button leaves the view where it is.
                            PointerEventType.Press -> dragging = ev.changes.firstOrNull()?.type != PointerType.Mouse || ev.buttons.isPrimaryPressed
                            PointerEventType.Release -> if (!ev.buttons.isPrimaryPressed) dragging = false
                        }
                        val c = ev.changes.firstOrNull() ?: continue
                        if (dragging && c.pressed && size.height > 0) {
                            val t = thumb()
                            val y = (c.position.y / size.height).coerceIn(0f, 1f)
                            // The pointer holds the thumb by its middle.
                            target = ((y - t / 2).coerceIn(0f, 1f - t) * count).toInt()
                            c.consume()
                        }
                    }
                }
            },
    ) {
        if (show || hovered || dragging) {
            val t = thumb()
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
            val partial = if (first == null || first.size == 0) 0f else list.firstVisibleItemScrollOffset.toFloat() / first.size
            val at = ((list.firstVisibleItemIndex + partial) / count).coerceIn(0f, 1f - t)
            val w = BAR_DP.dp.toPx()
            val left = size.width - w
            val r = CornerRadius(w / 2)
            drawRoundRect(colour.copy(alpha = if (hovered || dragging) 0.35f else 0.2f), topLeft = Offset(left, 0f), size = Size(w, size.height), cornerRadius = r)
            drawRoundRect(colour, topLeft = Offset(left, at * size.height), size = Size(w, t * size.height), cornerRadius = r)
        }
    }
}

/** `Ctrl` + wheel and a two-finger pinch over the text; plain scrolls and single fingers go on to the list. */
private fun Modifier.textZoom(onZoom: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            when {
                ev.type == PointerEventType.Scroll && ev.keyboardModifiers.isCtrlPressed -> {
                    val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (dy != 0f) onZoom(if (dy < 0) 1.1f else 1f / 1.1f)
                    ev.changes.forEach { it.consume() }
                }
                ev.changes.count { it.pressed } >= 2 -> {
                    val z = ev.calculateZoom()
                    if (z != 1f) onZoom(z)
                    ev.changes.forEach { it.consume() }
                }
            }
        }
    }
}

/**
 * One line of a Markdown file as it reads (owner, 2027-01-01): headings, lists, quotes, rules, code blocks
 * ([fenced]) and the inline marks. Lines are shown as they are in the file, not joined into paragraphs.
 */
@Composable
private fun MarkdownLine(line: String, fenced: Boolean, row: MdRow?, sizeSp: Float, mono: TextStyle) {
    val colours = MaterialTheme.colorScheme
    val body = MaterialTheme.typography.bodyMedium.copy(fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.4f).sp)
    val codeBg = colours.surfaceContainerHighest
    val t = line.trim()
    when {
        fenced -> if (t.startsWith("```")) Spacer(Modifier.height(4.dp)) else Text(line.ifEmpty { " " }, style = mono, modifier = Modifier.fillMaxWidth().background(codeBg))
        row != null -> MarkdownTableRow(row, body, codeBg, colours.primary)
        t.isEmpty() -> Spacer(Modifier.height((sizeSp * 0.6f).dp))
        MD_RULE.matches(t) -> HorizontalDivider(Modifier.padding(vertical = 6.dp))
        MD_HEADING.matches(t) -> {
            val level = t.takeWhile { it == '#' }.length
            val scale = when (level) {
                1 -> 1.6f
                2 -> 1.4f
                3 -> 1.2f
                else -> 1.05f
            }
            Text(
                inlineMarkdown(t.drop(level).trim().trimEnd('#').trim(), codeBg, colours.primary),
                style = body.copy(fontSize = (sizeSp * scale).sp, lineHeight = (sizeSp * scale * 1.3f).sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
            )
        }
        t.startsWith(">") -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(colours.outline))
            Text(inlineMarkdown(t.trimStart('>', ' '), codeBg, colours.primary), style = body.copy(color = colours.onSurfaceVariant), modifier = Modifier.padding(start = 8.dp))
        }
        MD_BULLET.matches(line) -> {
            val indent = line.takeWhile { it == ' ' || it == '\t' }.length
            val text = line.trimStart().drop(2)
            // A task list's box: [ ] and [x].
            val mark = when {
                text.startsWith("[ ] ") -> "☐"
                text.startsWith("[x] ", ignoreCase = true) -> "☑"
                else -> "•"
            }
            Row(Modifier.padding(start = (indent * 4).dp)) {
                Text(mark, style = body, modifier = Modifier.width((sizeSp * 1.4f).dp))
                Text(inlineMarkdown(if (mark == "•") text else text.drop(4), codeBg, colours.primary), style = body)
            }
        }
        MD_NUMBERED.matches(line) -> {
            val indent = line.takeWhile { it == ' ' || it == '\t' }.length
            val number = line.trimStart().takeWhile { it.isDigit() }
            Row(Modifier.padding(start = (indent * 4).dp)) {
                Text("$number.", style = body, modifier = Modifier.width((sizeSp * (number.length + 1.2f)).dp))
                Text(inlineMarkdown(line.trimStart().drop(number.length + 1).trim(), codeBg, colours.primary), style = body)
            }
        }
        t.startsWith("|") -> Text(line, style = mono)
        else -> Text(inlineMarkdown(line.trim(), codeBg, colours.primary), style = body)
    }
}

/**
 * One row of a Markdown table: its cells side by side in the table's column shares, each wrapping its words, with
 * lines between them; the header in bold on a tint, the `|---|` line as the rule under it.
 */
@Composable
private fun MarkdownTableRow(row: MdRow, body: TextStyle, codeBg: Color, link: Color) {
    val colours = MaterialTheme.colorScheme
    if (row.separator) return HorizontalDivider(thickness = 2.dp, color = colours.outline)
    val table = row.table
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .then(if (row.header) Modifier.background(colours.surfaceContainerHigh) else Modifier),
        ) {
            for (i in table.weights.indices) {
                if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(colours.outlineVariant))
                Text(
                    inlineMarkdown(row.cells.getOrElse(i) { "" }, codeBg, link),
                    style = if (row.header) body.copy(fontWeight = FontWeight.Bold) else body,
                    textAlign = table.aligns.getOrElse(i) { TextAlign.Start },
                    modifier = Modifier.weight(table.weights[i]).padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }
        if (!row.header) HorizontalDivider(color = colours.outlineVariant)
    }
}

/** `code`, **bold**, *italic*, links and images of a Markdown line as styled text. */
private fun inlineMarkdown(s: String, codeBg: Color, link: Color): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in MD_INLINE.findAll(s)) {
        append(s.substring(at, m.range.first))
        val g = m.groups
        when {
            g[1] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(g[1]!!.value) }
            g[2] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[2]!!.value) }
            g[3] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[3]!!.value) }
            g[4] != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[4]!!.value) }
            g[5] != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5]!!.value) }
            g[6] != null -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(g[6]!!.value) }
            g[7] != null -> withStyle(SpanStyle(color = link)) { append("🖼 " + g[7]!!.value) }
            g[8] != null -> withStyle(SpanStyle(color = link, textDecoration = TextDecoration.Underline)) { append(g[8]!!.value) }
        }
        at = m.range.last + 1
    }
    append(s.substring(at))
}

private val MD_HEADING = Regex("#{1,6}(\\s.*)?")
private val MD_TABLE_SEPARATOR = Regex("\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?")
private val MD_RULE = Regex("([-*_])(\\s*\\1){2,}")
private val MD_BULLET = Regex("[ \\t]*[-*+]\\s.*")
private val MD_NUMBERED = Regex("[ \\t]*\\d{1,9}[.)]\\s.*")
private val MD_INLINE = Regex(
    "`([^`]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?!\\w)|(?<!\\w)_([^_\\s][^_]*?)_(?!\\w)|~~(.+?)~~|!\\[([^\\]]*)]\\([^)]*\\)|\\[([^\\]]+)]\\([^)]*\\)",
)

private const val TEXT_SP = 12f
private const val MIN_SP = 6f
private const val MAX_SP = 32f
private const val NUMBER_MAX_SP = 10f
/** The line numbers' column, inside the panel's 16 dp padding. */
private const val GUTTER_DP = 14f
private const val BARS_LINGER_MS = 1200L
private const val BAR_DP = 4f
// Over the text preview it reaches 2 dp into the box, short of the text inside its 8 dp padding.
private const val BAR_GRIP_DP = 12f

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
