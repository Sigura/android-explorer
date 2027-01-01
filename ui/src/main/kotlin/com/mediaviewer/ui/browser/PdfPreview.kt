package com.mediaviewer.ui.browser

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.pdf.PagePoint
import com.mediaviewer.data.pdf.PdfError
import com.mediaviewer.data.pdf.PdfSelection
import com.mediaviewer.domain.PageSize
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.ui.pdf.LocalPdfPlatform
import com.mediaviewer.ui.pdf.PdfSession
import com.mediaviewer.ui.pdf.Rendered
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import java.io.File
import kotlin.math.roundToInt

/**
 * The information panel's PDF preview (owner, 2027-01-01): every page at the panel's width, one under another, to
 * scroll through, opened by the viewer's own [PdfSession]. Where the file has text ([com.mediaviewer.data.pdf.PdfDocument.extended]),
 * a mouse drag, or a long press and drag, selects text on a page; `Ctrl` + C or *Copy* copies it.
 */
@Composable
internal fun PdfPreview(entry: FileEntry, width: Dp, height: Dp) {
    val platform = LocalPdfPlatform.current
    val session: PdfSession<*> = remember(entry.path, entry.mtime) { PdfSession(platform, File(entry.path), null) }
    DisposableEffect(session) { onDispose { session.close() } }
    var sizes by remember(session) { mutableStateOf<List<PageSize>?>(null) }
    var extended by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<PdfError.Kind?>(null) }
    LaunchedEffect(session) {
        delay(PREVIEW_SETTLE_MS)
        try {
            val pdf = session.open()
            extended = pdf.extended
            sizes = pdf.sizes
        } catch (e: PdfError) {
            error = e.kind
        }
    }
    var selection by remember(session) { mutableStateOf<PdfSelection?>(null) }
    // The last drag's page and ends; only the newest is asked for, as the renderer runs one call at a time.
    var selecting by remember(session) { mutableStateOf<Triple<Int, PagePoint, PagePoint>?>(null) }
    LaunchedEffect(session) {
        snapshotFlow { selecting }.filterNotNull().collectLatest { (page, from, to) ->
            try {
                selection = session.call { it.select(page, from, to) }
            } catch (e: PdfError) {
                error = e.kind
            }
        }
    }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val bars = rememberScrolling(list.isScrollInProgress)
    fun copy() = selection?.let { platform.copyText(entry.name, it.text) }
    Box(
        Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { ev ->
                val c = ev.type == KeyEventType.KeyDown && ev.isCtrlPressed && ev.key == Key.C && selection != null
                if (c) copy()
                c
            },
    ) {
        val pages = sizes
        when {
            error != null -> Text(error?.text.orEmpty(), Modifier.align(Alignment.Center).padding(16.dp), color = MaterialTheme.colorScheme.error)
            pages != null -> LazyColumn(
                state = list,
                contentPadding = PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(pages.indices.toList(), key = { it }) { page ->
                    PdfPage(
                        session, page, pages[page], width - 16.dp,
                        selected = selection?.takeIf { it.page == page },
                        onClick = {
                            focus.requestFocus()
                            selecting = null
                            selection = null
                        },
                        onSelect = if (extended) { from, to ->
                            focus.requestFocus()
                            selecting = Triple(page, from, to)
                        } else {
                            null
                        },
                    )
                }
            }
        }
        if (pages != null) {
            // Inside the box, which clips: in the list's 8 dp padding, the grip reaching a little over the page.
            PreviewScrollBar(list, pages.size.toFloat(), bars, Modifier.align(Alignment.TopEnd).offset(x = (-2).dp), grip = 10.dp)
        }
        if (selection != null) {
            AssistChip(onClick = { copy() }, label = { Text("Copy") }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }
}

/** One page at [width], rendered when it comes into view; [selected] drawn over it. Sizes of [PdfSelection] are in page points. */
@Composable
private fun PdfPage(
    session: PdfSession<*>,
    page: Int,
    size: PageSize,
    width: Dp,
    selected: PdfSelection?,
    onClick: () -> Unit,
    onSelect: ((PagePoint, PagePoint) -> Unit)?,
) {
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx() }.coerceAtLeast(1)
    // px per point; a very tall page is drawn at a lower scale, so no bitmap is over MAX_PAGE_PX.
    val scale = minOf(widthPx.toFloat() / size.width.coerceAtLeast(1), kotlin.math.sqrt(MAX_PAGE_PX / (size.width.toFloat() * size.height).coerceAtLeast(1f)))
    val heightDp = with(density) { (widthPx.toFloat() * size.height / size.width.coerceAtLeast(1)).toDp() }
    val rendered by produceState<Rendered?>(null, session, page, widthPx) {
        value = try {
            session.render(page, (size.width * scale).roundToInt().coerceAtLeast(1), (size.height * scale).roundToInt().coerceAtLeast(1), scale)
        } catch (e: PdfError) {
            null
        }
        // Cleared before it is freed: the next render's state starts from this one's value.
        awaitDispose {
            val r = value
            value = null
            r?.free()
        }
    }
    // Screen px per page point, for the pointer and the selection.
    val shown = widthPx.toFloat() / size.width.coerceAtLeast(1)
    fun point(at: Offset) = PagePoint(
        (at.x / shown).coerceIn(0f, size.width.toFloat()).roundToInt(),
        (at.y / shown).coerceIn(0f, size.height.toFloat()).roundToInt(),
    )
    val select = onSelect
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
    Box(
        Modifier
            .width(width)
            .height(heightDp)
            .background(Color.White)
            .then(
                if (select == null) {
                    Modifier
                } else {
                    Modifier
                        // A mouse selects by dragging, a word by a double click; a finger scrolls, and selects after a long press.
                        .pointerInput(page, shown) {
                            // The last click that didn't drag: when it ended and where.
                            var lastClick: Pair<Long, Offset>? = null
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (down.type != PointerType.Mouse) return@awaitEachGesture
                                val from = point(down.position)
                                var moved = false
                                var upAt = down.uptimeMillis
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!c.pressed) {
                                        upAt = c.uptimeMillis
                                        break
                                    }
                                    if (moved || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                        moved = true
                                        select(from, point(c.position))
                                        c.consume()
                                    }
                                }
                                val prev = lastClick
                                val double = !moved && prev != null && down.uptimeMillis - prev.first <= viewConfiguration.doubleTapTimeoutMillis &&
                                    (down.position - prev.second).getDistance() <= viewConfiguration.touchSlop
                                lastClick = if (moved || double) null else upAt to down.position
                                // The same point at both ends selects the word there (PdfDocument.select).
                                if (double) select(from, from) else if (!moved) onClick()
                            }
                        }
                        .pointerInput(page, shown) {
                            var from = PagePoint(0, 0)
                            detectDragGesturesAfterLongPress(
                                onDragStart = { at ->
                                    from = point(at)
                                    select(from, from)
                                },
                                onDrag = { c, _ -> select(from, point(c.position)) },
                            )
                        }
                },
            ),
    ) {
        rendered?.let { Image(it.image, contentDescription = "Page ${page + 1}", modifier = Modifier.fillMaxSize()) }
        if (selected != null) {
            Canvas(Modifier.fillMaxSize()) {
                for (b in selected.bounds) drawRect(highlight, topLeft = Offset(b.left * shown, b.top * shown), size = Size(b.width * shown, b.height * shown))
            }
        }
    }
}

/** Pixels of one rendered page at most: 4096 × 4096. */
private const val MAX_PAGE_PX = 16_777_216f
