package com.mediaviewer.ui.pdf

import com.mediaviewer.app
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.data.pdf.PdfError
import com.mediaviewer.data.pdf.PagePoint
import com.mediaviewer.domain.Box
import com.mediaviewer.data.pdf.PdfGuard
import com.mediaviewer.data.pdf.PdfLink
import com.mediaviewer.domain.Box as PageBox
import com.mediaviewer.domain.NightPhotos
import com.mediaviewer.domain.PageSize
import com.mediaviewer.domain.PdfAnchor
import com.mediaviewer.domain.PdfLayout
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.Screen
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.common.middleEllipsis
import com.mediaviewer.ui.common.topInset
import com.mediaviewer.ui.common.uriFor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A rendered page or tile and the scale (px per point) it was rendered at. */
private class Rendered(val bitmap: Bitmap, val scale: Float) {
    val image: ImageBitmap = bitmap.asImageBitmap()
}

private data class TileKey(val page: Int, val scale: Float, val col: Int, val row: Int)

/** Scroll and zoom of the open file over a [PdfLayout] (README §3.11). */
@Stable
private class PdfView {
    var layout by mutableStateOf<PdfLayout?>(null)
        private set
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var zoom by mutableFloatStateOf(1f)

    /** A new layout (file opened, window resized): the place in the file stays. */
    fun place(l: PdfLayout, a: PdfAnchor) {
        layout = l
        zoom = PdfLayout.clampZoom(a.zoom)
        val (nx, ny) = l.scrollFor(a)
        x = nx
        y = ny
    }

    fun anchor(): PdfAnchor? = layout?.anchor(x, y, zoom)

    fun scrollBy(dx: Float, dy: Float) {
        val l = layout ?: return
        x = l.clampX(x + dx, zoom)
        y = l.clampY(y + dy, zoom)
    }

    fun zoomTo(z: Float, fx: Float = (layout?.viewW ?: 0f) / 2, fy: Float = (layout?.viewH ?: 0f) / 2) {
        val l = layout ?: return
        val (nz, nx, ny) = l.zoomAround(x, y, zoom, z, fx, fy)
        zoom = nz
        x = nx
        y = ny
    }

    fun page(): Int = layout?.currentPage(y, zoom) ?: 0

    fun goTo(page: Int) {
        val l = layout ?: return
        y = l.scrollToPage(page, zoom)
    }

    /** Scrolls so that [r] (points) on [page] is in view, a third from the top. */
    fun show(page: Int, r: Box) {
        val l = layout ?: return
        val pr = l.pageRect(page, zoom)
        val s = l.scale(zoom)
        y = l.clampY(pr.top + r.top * s - l.viewH / 3, zoom)
        val cx = pr.left + (r.left + r.right) * 0.5f * s
        if (cx < x || cx > x + l.viewW) x = l.clampX(cx - l.viewW / 2, zoom)
    }

    /** The page under viewport point ([px], [py]) and the point on it in page points; null in a gap or beside the pages. */
    fun hit(px: Float, py: Float): Pair<Int, PagePoint>? {
        val l = layout ?: return null
        if (l.count == 0) return null
        val cy = y + py
        val p = l.pageAt(cy, zoom)
        val r = l.pageRect(p, zoom)
        val cx = x + px
        if (!r.contains(cx, cy)) return null
        val s = l.scale(zoom)
        return p to PagePoint(((cx - r.left) / s).roundToInt(), ((cy - r.top) / s).roundToInt())
    }
}

/**
 * The PDF viewer (README §2 "PDF viewer", §3.11): every page one under another on a grey
 * background, fit to the width; pinch, double tap, `Ctrl` + wheel and `+` / `-` zoom; drag,
 * fling and the wheel scroll. Find, selection and links where the platform has them.
 */
@OptIn(FlowPreview::class)
@Composable
fun PdfScreen(vm: AppViewModel, screen: Screen.Pdf) {
    val state = remember {
        (vm.pdfState as? PdfState)?.takeIf { it.screen.entry.path == screen.entry.path } ?: PdfState(vm, screen).also { vm.pdfState = it }
    }
    val context = LocalContext.current
    val apps = LocalOtherApps.current
    val scope = rememberCoroutineScope()
    val view = remember { PdfView() }
    val rootFocus = remember { FocusRequester() }
    val viewFocus = remember { FocusRequester() }
    val findFocus = remember { FocusRequester() }
    val settings by vm.settings.collectAsState()
    val night = settings.pdfNight

    // The renderer is open only while the screen is visible: closed on ON_STOP, opened again on ON_START.
    // Closed right in the observer: no frame runs while stopped, so a stop and start can both pass
    // before the next recomposition sees them.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var started by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var starts by remember { mutableIntStateOf(0) }
    val current = remember { arrayOfNulls<PdfSession>(1) }
    DisposableEffect(lifecycle) {
        // A new observer is replayed ON_START: only a start after a stop needs a new session.
        var stopped = false
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> {
                    started = true
                    if (stopped) starts++
                    stopped = false
                }
                Lifecycle.Event.ON_STOP -> {
                    view.anchor()?.let(state::save)
                    started = false
                    stopped = true
                    current[0]?.close()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val session = remember(started, starts, state.attempt) { if (started) PdfSession(vm.app.pdfRendering, state.file, state.password) else null }
    SideEffect { current[0] = session }
    var sizes by remember(session) { mutableStateOf<List<PageSize>?>(null) }
    DisposableEffect(session) { onDispose { session?.close() } }
    LaunchedEffect(session) {
        val s = session ?: return@LaunchedEffect
        state.loadAnchor()
        try {
            val pdf = s.open()
            state.pageCount = pdf.pageCount
            state.extended = pdf.extended
            sizes = pdf.sizes
        } catch (e: PdfError) {
            state.error = e.kind
        }
    }

    fun close() {
        view.anchor()?.let(state::save)
        vm.closePdf()
    }
    fun print() = apps.print(state.entry) { null }
    fun openWith() {
        scope.launch { if (!apps.open(state.entry, chooser = true)) vm.errors.notify("No app can open ${state.entry.name}", state.entry.path, log = false) }
    }
    fun edit() = sendForEditing(context, state.entry.path)
    fun copySelection() {
        val text = state.selection?.text ?: return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(state.entry.name, text))
    }
    fun shareSelection() {
        val text = state.selection?.text ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try {
            context.startActivity(Intent.createChooser(send, null))
        } catch (e: android.content.ActivityNotFoundException) {
            vm.errors.notify("No app can share text", log = false)
        }
    }
    fun copyPage() {
        val s = session ?: return
        scope.launch {
            val text = try {
                s.call { it.text(view.page()) }
            } catch (e: PdfError) {
                ""
            }
            if (text.isNotBlank()) context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(state.entry.name, text))
            else vm.errors.notify("No text on this page", log = false)
        }
    }
    fun openFind() {
        if (!state.extended) return
        state.findOpen = true
        scope.launch {
            delay(50)
            try {
                findFocus.requestFocus()
            } catch (e: IllegalStateException) {
            }
        }
    }
    fun findStep(forward: Boolean) {
        val n = state.matches.size
        if (n == 0) return
        state.current = ((if (state.current < 0) 0 else state.current + if (forward) 1 else -1) + n) % n
        val m = state.matches[state.current]
        m.rects.firstOrNull()?.let { view.show(m.page, it) }
    }

    fun closeFind() {
        state.closeFind()
        try {
            viewFocus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }

    BackHandler {
        when {
            state.findOpen -> closeFind()
            state.selection != null -> state.selection = null
            state.pagesOpen -> state.pagesOpen = false
            else -> close()
        }
    }

    // Find (Android 15, or 12–14 with the PDF module update): every page in turn, once typing pauses.
    LaunchedEffect(session, sizes) {
        val s = session ?: return@LaunchedEffect
        val count = sizes?.size ?: return@LaunchedEffect
        snapshotFlow { if (state.findOpen) state.query else "" }.debounce(250).collectLatest { q ->
            state.matches.clear()
            state.current = -1
            if (q.isBlank()) return@collectLatest
            state.searching = true
            try {
                val from = view.page()
                for (p in 0 until count) {
                    val found = s.call { it.search(p, q) }
                    for (r in found) state.matches += PdfMatch(p, r)
                    // The first match from the current page on; earlier ones only once the end wraps.
                    if (state.current < 0 && found.isNotEmpty() && p >= from) {
                        state.current = state.matches.indexOfFirst { it.page >= from }
                        val m = state.matches[state.current]
                        m.rects.firstOrNull()?.let { view.show(m.page, it) }
                    }
                }
                if (state.current < 0 && state.matches.isNotEmpty()) findStep(true)
            } catch (e: PdfError) {
                state.error = e.kind
            } finally {
                state.searching = false
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            rootFocus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    ev.isCtrlPressed && ev.key == Key.F -> openFind().let { state.extended }
                    ev.isCtrlPressed && ev.key == Key.P -> print().let { true }
                    ev.isCtrlPressed && ev.key == Key.G -> (state.pageCount > 0).also { if (it) state.goTo = true }
                    ev.isCtrlPressed && ev.key == Key.C && state.selection != null -> copySelection().let { true }
                    ev.key == Key.F3 && state.findOpen -> findStep(!ev.isShiftPressed).let { true }
                    ev.key == Key.Escape -> {
                        when {
                            state.findOpen -> closeFind()
                            state.selection != null -> state.selection = null
                            state.pagesOpen -> state.pagesOpen = false
                            else -> close()
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        val compact = maxWidth < 600.dp
        val bars = !state.barsHidden || state.findOpen || state.pagesOpen || state.selection != null || state.error != null
        // Reading: the status and navigation bars go too, and come back for a moment with a swipe from the edge.
        val androidView = LocalView.current
        DisposableEffect(bars) {
            val window = (androidView.context as? Activity)?.window
            val ctl = window?.let { WindowCompat.getInsetsController(it, androidView) }
            if (ctl != null && !bars) {
                ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctl.hide(WindowInsetsCompat.Type.systemBars())
            }
            onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()) }
        }
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(bars, enter = expandVertically(), exit = shrinkVertically()) {
                TopBar(
                    state, view, compact,
                    onBack = ::close, onFind = { if (state.findOpen) closeFind() else openFind() },
                    onShare = { apps.share(listOf(state.entry)) }, onOpenWith = ::openWith, onEdit = ::edit, onPrint = ::print,
                    onCopy = ::copySelection, onCopyPage = ::copyPage,
                    night = night, onNight = { vm.settingsStore.update { it.copy(pdfNight = !it.pdfNight) } },
                )
            }
            if (state.findOpen) FindBar(state, findFocus, onStep = ::findStep, onClose = ::closeFind)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.navigationBars)) {
                    val err = state.error
                    val sz = sizes
                    when {
                        err != null -> Message(err, state, vm.app.pdfRendering.extendedSupported, onOpenWith = ::openWith)
                        session != null && sz != null -> Pages(
                            state, session, sz, view, viewFocus, context, night,
                            onCopy = { copySelection(); state.selection = null },
                            onShare = { shareSelection(); state.selection = null },
                        )
                        // Opening: a long file reads every page's size first.
                        else -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                    // Reading with the bar hidden: where you are, out of the way.
                    if (!bars && sz != null) {
                        Text(
                            "${view.page() + 1} / ${state.pageCount}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(12.dp)
                                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    if (err == null && sz != null && sz.size > 2) ScrollHandle(view, sz.size)
                }
                if (state.pagesOpen && session != null && sizes != null && state.error == null) {
                    PageGrid(
                        session, sizes!!, view.page(), night,
                        modifier = if (compact) Modifier.fillMaxSize() else Modifier.width(232.dp).fillMaxHeight(),
                        onPick = { p ->
                            view.goTo(p)
                            if (compact) state.pagesOpen = false
                        },
                    )
                }
            }
        }
        if (state.goTo) GoToDialog(state.pageCount, view.page(), onGo = { view.goTo(it); state.goTo = false }, onDismiss = { state.goTo = false })
    }
}

/** `ACTION_EDIT` of the file as `application/pdf`, through the chooser, for a PDF editor to open (README §3.11). */
private fun sendForEditing(context: Context, path: String) {
    val uri = uriFor(context, path) ?: return
    val edit = Intent(Intent.ACTION_EDIT)
        .setDataAndType(uri, "application/pdf")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(edit, "Edit with"))
    } catch (e: android.content.ActivityNotFoundException) {
        // Nothing takes PDFs.
    }
}

/**
 * A handle on the right edge for long files: it shows while the pages move, and dragging it goes
 * through the file with the page number beside it.
 */
@Composable
private fun BoxScope.ScrollHandle(view: PdfView, count: Int) {
    val l = view.layout ?: return
    var dragging by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    LaunchedEffect(l) {
        var first = true
        snapshotFlow { view.y }.collectLatest {
            if (first) {
                first = false
                return@collectLatest
            }
            moving = true
            delay(HANDLE_SHOWN_MS)
            moving = false
        }
    }
    val density = LocalDensity.current
    val thumbH = 48.dp
    BoxWithConstraints(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(44.dp)) {
        val track = constraints.maxHeight - with(density) { thumbH.toPx() }
        val offset = l.handleOffset(view.y, view.zoom, track)
        AnimatedVisibility(moving || dragging, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .offset { IntOffset(0, offset.roundToInt()) }
                    .size(44.dp, thumbH)
                    // On the right edge, where gesture navigation's Back starts: a drag here moves the handle.
                    .systemGestureExclusion()
                    .pointerInput(l, track) {
                        var at = 0f
                        detectVerticalDragGestures(
                            onDragStart = {
                                dragging = true
                                at = l.handleOffset(view.y, view.zoom, track)
                            },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        ) { change, dy ->
                            change.consume()
                            at = (at + dy).coerceIn(0f, track)
                            view.y = l.scrollForHandle(at, view.zoom, track)
                        }
                    },
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .size(if (dragging) 10.dp else 6.dp, thumbH)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)),
                )
            }
        }
        if (dragging) {
            // The bubble goes to the handle's left, outside this narrow column.
            Text(
                "${view.page() + 1} / $count",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                softWrap = false,
                modifier = Modifier
                    .offset { IntOffset(-with(density) { 96.dp.roundToPx() }, offset.roundToInt() + with(density) { 10.dp.roundToPx() }) }
                    .wrapContentWidth(unbounded = true)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun TopBar(
    state: PdfState,
    view: PdfView,
    compact: Boolean,
    onBack: () -> Unit,
    onFind: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    onEdit: () -> Unit,
    onPrint: () -> Unit,
    onCopy: () -> Unit,
    onCopyPage: () -> Unit,
    night: Boolean,
    onNight: () -> Unit,
) {
    val ready = state.pageCount > 0 && state.error == null
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(top = topInset()).height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TipIconButton("Back (Esc)", onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = ready, onClickLabel = "Go to page") { state.goTo = true }
                    .padding(horizontal = 4.dp),
            ) {
                Text(middleEllipsis(state.entry.name, 48), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (ready) {
                    Text(
                        "Page ${view.page() + 1} / ${state.pageCount} · ${(view.zoom * 100).roundToInt()} %",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (state.selection != null) {
                TipIconButton("Copy (Ctrl+C)", onClick = onCopy) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy") }
            }
            if (ready && state.extended) {
                TipIconButton("Find (Ctrl+F)", onClick = onFind) { Icon(Icons.Rounded.Search, contentDescription = "Find") }
            }
            if (ready) {
                TipIconButton("Pages", onClick = { state.pagesOpen = !state.pagesOpen }) { Icon(Icons.Rounded.GridView, contentDescription = "Pages") }
            }
            if (!compact) {
                if (ready) {
                    TipIconButton("Zoom out (−)", onClick = { view.zoomTo(view.zoom / PdfLayout.ZOOM_STEP) }) { Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out") }
                    TipIconButton("Zoom in (+)", onClick = { view.zoomTo(view.zoom * PdfLayout.ZOOM_STEP) }) { Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in") }
                }
                TipIconButton("Share", onClick = onShare) { Icon(Icons.Rounded.Share, contentDescription = "Share") }
                TipIconButton("Open with…", onClick = onOpenWith) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open with…") }
                TipIconButton("Edit in another app", onClick = onEdit) { Icon(Icons.Rounded.Edit, contentDescription = "Edit") }
                TipIconButton("Print (Ctrl+P)", onClick = onPrint) { Icon(Icons.Rounded.Print, contentDescription = "Print") }
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                TipIconButton("More", onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun Item(label: String, enabled: Boolean = true, action: () -> Unit) =
                        DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu = false; action() })
                    // A phone pinches: no zoom steps here, so Share and Print sit higher.
                    Item("Fit width (Ctrl+0)", ready) { view.zoomTo(1f) }
                    Item("Go to page… (Ctrl+G)", ready) { state.goTo = true }
                    if (state.extended) Item("Copy page text", ready, onCopyPage)
                    else if (ready) Item("Find and copy need Android 15 or a newer PDF module", enabled = false) {}
                    DropdownMenuItem(
                        text = { Text("Night reading") },
                        trailingIcon = { if (night) Icon(Icons.Rounded.Check, contentDescription = "On") },
                        onClick = { menu = false; onNight() },
                    )
                    if (compact) {
                        Item("Share", action = onShare)
                        Item("Open with…", action = onOpenWith)
                        Item("Edit in another app", action = onEdit)
                        Item("Print", action = onPrint)
                    }
                }
            }
        }
    }
}

@Composable
private fun FindBar(state: PdfState, focus: FocusRequester, onStep: (Boolean) -> Unit, onClose: () -> Unit) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { state.query = it },
                singleLine = true,
                placeholder = { Text("Find in document") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onStep(true) }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) onStep(!ev.isShiftPressed).let { true } else false
                    },
            )
            val n = state.matches.size
            Text(
                when {
                    state.query.isBlank() -> ""
                    n == 0 && state.searching -> "…"
                    n == 0 -> "0"
                    else -> "${state.current + 1} / $n" + if (state.searching) "…" else ""
                },
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            TipIconButton("Previous (Shift+Enter)", onClick = { onStep(false) }, enabled = n > 0) { Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous") }
            TipIconButton("Next (Enter)", onClick = { onStep(true) }, enabled = n > 0) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next") }
            TipIconButton("Close (Esc)", onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "Close find") }
        }
    }
}

/** Encrypted, damaged, empty or crashed files: what happened, and other apps (README §3.11). */
@Composable
private fun Message(kind: PdfError.Kind, state: PdfState, extendedSupported: Boolean, onOpenWith: () -> Unit) {
    val password = kind == PdfError.Kind.PASSWORD || kind == PdfError.Kind.WRONG_PASSWORD
    var typed by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(if (password) Icons.Rounded.Lock else Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(kind.text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        val detail = when {
            password && !extendedSupported -> "This version of Android can't open protected PDFs. Another app may."
            kind == PdfError.Kind.CRASHED -> "It is not opened again, so the app can't close again. Another app may show it."
            kind == PdfError.Kind.TIMEOUT -> "Rendering a page took over ${com.mediaviewer.data.thumbs.ThumbnailSource.DECODE_MS / 1000} s."
            kind == PdfError.Kind.TOO_LARGE -> "There wasn't enough memory for it. Closing other apps may help."
            else -> null
        }
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (password && extendedSupported) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                singleLine = true,
                label = { Text("Password") },
                visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { shown = !shown }) {
                        Icon(if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (shown) "Hide password" else "Show password")
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (typed.isNotEmpty()) state.retry(typed) }),
                modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
            )
            Button(onClick = { state.retry(typed) }, enabled = typed.isNotEmpty()) { Text("Open") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenWith) { Text("Open with…") }
            if (kind == PdfError.Kind.CRASHED || kind == PdfError.Kind.TIMEOUT || kind == PdfError.Kind.TOO_LARGE) {
                OutlinedButton(onClick = {
                    PdfGuard.forget(state.file)
                    state.retry()
                }) { Text("Try again") }
            }
        }
    }
}

/**
 * The pages: whole-page bitmaps for the visible pages and one screen each way, tiles of the
 * visible region when zoomed in ([PdfLayout.plan]), inside a memory budget. A bitmap stays on
 * screen until its sharper replacement is ready; work for a scroll position is dropped as soon
 * as it changes.
 */
@Composable
@OptIn(FlowPreview::class)
private fun Pages(
    state: PdfState,
    session: PdfSession,
    sizes: List<PageSize>,
    view: PdfView,
    focus: FocusRequester,
    context: Context,
    night: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
) {
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.toPx() }
    val budget = remember { min(Runtime.getRuntime().maxMemory() / 5, 160L shl 20) }
    val pages = remember(session) { mutableStateMapOf<Int, Rendered>() }
    val tiles = remember(session) { mutableStateMapOf<TileKey, Rendered>() }
    val links = remember(session) { mutableStateMapOf<Int, List<PdfLink>>() }
    val photos = remember(session) { mutableStateMapOf<Int, List<PageBox>>() }
    // Night reading leaves photos as they are: found once per page in its whole-page bitmap.
    LaunchedEffect(session, night) {
        if (!night) return@LaunchedEffect
        snapshotFlow { pages.keys.toList() }.collect { keys ->
            for (p in keys) {
                if (p in photos) continue
                // Sampled here on the main thread, where the bitmap can't be recycled meanwhile.
                val bmp = pages[p]?.bitmap?.takeUnless { it.isRecycled } ?: continue
                val (px, sw, sh) = samplePixels(bmp)
                photos[p] = withContext(Dispatchers.Default) { NightPhotos.find(px, sw, sh) }
            }
        }
    }
    val scope = rememberCoroutineScope()
    var fling by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(session) {
        onDispose {
            pages.values.forEach { BitmapRecycler.later(it.bitmap) }
            tiles.values.forEach { BitmapRecycler.later(it.bitmap) }
            pages.clear()
            tiles.clear()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(PAPER_BACKGROUND)) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val layout = remember(sizes, w, h) { PdfLayout(sizes, w, h, gap) }
        LaunchedEffect(layout, state.anchor) {
            val a = view.anchor() ?: state.anchor ?: return@LaunchedEffect
            if (view.layout !== layout) view.place(layout, a)
        }
        LaunchedEffect(layout) {
            snapshotFlow { view.anchor() }.debounce(800).collect { a -> if (a != null && view.layout === layout) state.save(a) }
        }
        LaunchedEffect(Unit) {
            try {
                focus.requestFocus()
            } catch (e: IllegalStateException) {
            }
        }

        // Rendering: a short pause after each change, then visible pages, tiles, and the pages around.
        LaunchedEffect(session, layout) {
            snapshotFlow { Triple(view.x, view.y, view.zoom) }.collectLatest { (x, y, z) ->
                if (view.layout !== layout) return@collectLatest
                delay(RENDER_DELAY_MS)
                val plan = layout.plan(x, y, z, budget)
                val keep = plan.pages.mapTo(HashSet()) { it.page }
                for (p in pages.keys.toList()) if (p !in keep) pages.remove(p)?.let { BitmapRecycler.later(it.bitmap) }
                val visible = layout.visiblePages(y, z)
                try {
                    suspend fun page(j: com.mediaviewer.domain.PageJob) {
                        val have = pages[j.page]
                        if (have != null && abs(have.scale / j.scale - 1f) < 0.03f) return
                        val size = sizes[j.page]
                        val bw = max(1, (size.width * j.scale).roundToInt())
                        val bh = max(1, (size.height * j.scale).roundToInt())
                        val bmp = session.call { pdf -> Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { pdf.render(j.page, it, j.scale) } }
                        pages.put(j.page, Rendered(bmp, j.scale))?.let { BitmapRecycler.later(it.bitmap) }
                    }
                    for (j in plan.pages) if (j.page in visible) page(j)
                    val wanted = plan.tiles.mapTo(HashSet()) { TileKey(it.page, it.scale, it.col, it.row) }
                    for (t in plan.tiles) {
                        val k = TileKey(t.page, t.scale, t.col, t.row)
                        if (k in tiles) continue
                        val tw = max(1, t.rect.width.roundToInt())
                        val th = max(1, t.rect.height.roundToInt())
                        val bmp = session.call { pdf -> Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888).also { pdf.render(t.page, it, t.scale, t.rect.left, t.rect.top) } }
                        tiles[k] = Rendered(bmp, t.scale)
                    }
                    // Tiles of another zoom stay until the new ones cover the page.
                    for (k in tiles.keys.toList()) if (k !in wanted) tiles.remove(k)?.let { BitmapRecycler.later(it.bitmap) }
                    for (j in plan.pages) if (j.page !in visible) page(j)
                    if (state.extended) for (p in visible) if (p !in links) links[p] = session.call { it.links(p) }
                } catch (e: PdfError) {
                    state.error = e.kind
                }
            }
        }

        // Selection (where the platform has it): long press on a word, drag to extend within the page.
        var selectFrom by remember { mutableStateOf<Pair<Int, PagePoint>?>(null) }
        fun pagePoint(page: Int, at: Offset): PagePoint? {
            val l = view.layout ?: return null
            val r = l.pageRect(page, view.zoom)
            val s = l.scale(view.zoom)
            return PagePoint(
                ((view.x + at.x - r.left) / s).coerceIn(0f, sizes[page].width.toFloat()).roundToInt(),
                ((view.y + at.y - r.top) / s).coerceIn(0f, sizes[page].height.toFloat()).roundToInt(),
            )
        }
        fun select(page: Int, from: PagePoint, to: PagePoint, keep: Boolean) {
            scope.launch {
                try {
                    val sel = session.call { it.select(page, from, to) }
                    // A handle dragged over blank space keeps the last selection, so the handle stays under the finger.
                    if (sel != null || !keep) state.selection = sel
                } catch (e: PdfError) {
                    state.error = e.kind
                }
            }
        }
        fun select(to: Offset) {
            val from = selectFrom ?: return
            select(from.first, from.second, pagePoint(from.first, to) ?: return, keep = false)
        }
        fun animateZoom(to: Float, fx: Float, fy: Float) {
            fling?.cancel()
            fling = scope.launch { animate(view.zoom, to, animationSpec = tween(ZOOM_ANIM_MS)) { z, _ -> view.zoomTo(z, fx, fy) } }
        }
        // A link tapped shows for a moment; after a jump inside the file, a way back for a while.
        var flash by remember { mutableStateOf<Pair<Int, List<Box>>?>(null) }
        LaunchedEffect(flash) {
            if (flash != null) {
                delay(LINK_FLASH_MS)
                flash = null
            }
        }
        var back by remember { mutableStateOf<Pair<PdfAnchor, Int>?>(null) }
        LaunchedEffect(back) {
            if (back != null) {
                delay(BACK_SHOWN_MS)
                back = null
            }
        }
        // Waits out a double tap, which zooms instead.
        var barsJob by remember { mutableStateOf<Job?>(null) }
        val doubleTapMs = LocalViewConfiguration.current.doubleTapTimeoutMillis
        val haptics = LocalHapticFeedback.current
        fun toggleBars() {
            barsJob = scope.launch {
                delay(doubleTapMs)
                state.barsHidden = !state.barsHidden
            }
        }
        fun tap(at: Offset, touch: Boolean) {
            fun empty() {
                if (state.selection != null) state.selection = null else if (touch) toggleBars()
            }
            val (p, pt) = view.hit(at.x, at.y) ?: return empty()
            val link = links[p]?.firstOrNull { l -> l.bounds.any { it.contains(pt.x.toFloat(), pt.y.toFloat()) } }
            if (link != null) flash = p to link.bounds
            when (link) {
                // The address comes from the file: only web and mail links leave the app (a file:// one would throw).
                is PdfLink.Web -> {
                    val uri = Uri.parse(link.uri)
                    if (uri.scheme?.lowercase() in LINK_SCHEMES) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                        } catch (e: android.content.ActivityNotFoundException) {
                            state.selection = null
                        } catch (e: SecurityException) {
                            state.selection = null
                        }
                    }
                }
                is PdfLink.Page -> {
                    view.anchor()?.let { back = it to view.page() }
                    view.show(link.page.coerceIn(0, sizes.size - 1), Box(0f, link.y, 1f, link.y + 1f))
                }
                null -> empty()
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .focusRequester(focus)
                .onKeyEvent { ev -> keys(ev, view, state) { animateZoom(PdfLayout.doubleTapZoom(view.zoom), layout.viewW / 2, layout.viewH / 2) } }
                .focusable()
                .pointerInput(layout) {
                    val slop = viewConfiguration.touchSlop
                    var lastUp = 0L
                    var lastPos = Offset.Zero
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        barsJob?.cancel()
                        // A right-click is not a tap: no link, no double-tap zoom.
                        val secondary = currentEvent.buttons.isSecondaryPressed
                        var cancelled = false
                        fling?.cancel()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        val second = down.uptimeMillis - lastUp < viewConfiguration.doubleTapTimeoutMillis && (down.position - lastPos).getDistance() < slop * 4
                        var mode = Gesture.NONE
                        var moved = 0f
                        var upAt = down.uptimeMillis
                        val pressAt = down.uptimeMillis
                        while (true) {
                            val wait = if (mode == Gesture.NONE && !second && state.extended) viewConfiguration.longPressTimeoutMillis - (upAt - pressAt) else Long.MAX_VALUE
                            val ev = if (wait == Long.MAX_VALUE) awaitPointerEvent() else withTimeoutOrNull(max(1L, wait)) { awaitPointerEvent() }
                            if (ev == null) {
                                mode = Gesture.SELECT
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectFrom = view.hit(down.position.x, down.position.y)
                                select(down.position)
                                continue
                            }
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                upAt = ev.changes.first().uptimeMillis
                                // Consumed elsewhere: the system took the touch (palm, a system gesture).
                                cancelled = ev.changes.any { it.isConsumed }
                                break
                            }
                            upAt = pressed.first().uptimeMillis
                            if (pressed.size >= 2 && mode != Gesture.SELECT) {
                                mode = Gesture.ZOOM
                                val c = ev.calculateCentroid(useCurrent = true)
                                val zf = ev.calculateZoom()
                                val pan = ev.calculatePan()
                                if (zf != 1f) view.zoomTo(view.zoom * zf, c.x, c.y)
                                view.scrollBy(-pan.x, -pan.y)
                                ev.changes.forEach { it.consume() }
                                continue
                            }
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: pressed.first()
                            tracker.addPosition(ch.uptimeMillis, ch.position)
                            val d = ch.positionChange()
                            if (mode == Gesture.NONE) {
                                moved += d.getDistance()
                                if (moved > slop) mode = Gesture.PAN
                            }
                            when (mode) {
                                Gesture.PAN -> {
                                    view.scrollBy(-d.x, -d.y)
                                    ch.consume()
                                }
                                Gesture.SELECT -> {
                                    select(ch.position)
                                    ch.consume()
                                }
                                else -> Unit
                            }
                        }
                        when (mode) {
                            Gesture.NONE -> if (secondary || cancelled) {
                                lastUp = 0L
                            } else if (second) {
                                lastUp = 0L
                                animateZoom(PdfLayout.doubleTapZoom(view.zoom), down.position.x, down.position.y)
                            } else {
                                lastUp = upAt
                                lastPos = down.position
                                tap(down.position, down.type == PointerType.Touch)
                            }
                            Gesture.PAN -> {
                                val v = tracker.calculateVelocity()
                                val speed = Offset(v.x, v.y).getDistance()
                                if (speed > 50f) {
                                    val dir = Offset(v.x / speed, v.y / speed)
                                    fling = scope.launch {
                                        var last = 0f
                                        AnimationState(0f, speed).animateDecay(exponentialDecay()) {
                                            val step = value - last
                                            last = value
                                            view.scrollBy(-dir.x * step, -dir.y * step)
                                        }
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                .pointerInput(layout) {
                    // Mouse wheel: scroll; with Ctrl, zoom at the pointer; with Shift, sideways.
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent()
                            if (ev.type != PointerEventType.Scroll) continue
                            val ch = ev.changes.firstOrNull() ?: continue
                            val d = ch.scrollDelta
                            when {
                                ev.keyboardModifiers.isCtrlPressed -> view.zoomTo(view.zoom * 1.1f.pow(-d.y), ch.position.x, ch.position.y)
                                ev.keyboardModifiers.isShiftPressed -> view.scrollBy(d.y * WHEEL_PX * density.density, 0f)
                                else -> view.scrollBy(d.x * WHEEL_PX * density.density, d.y * WHEEL_PX * density.density)
                            }
                            ch.consume()
                        }
                    }
                },
        ) {
            if (view.layout !== layout) return@Canvas
            drawPages(layout, view, pages, tiles, state, night, photos, flash)
        }

        var handleDrag by remember { mutableStateOf<HandleDrag?>(null) }
        val handles = rememberSelectionHandles()
        val touch = with(density) { HANDLE_TOUCH.toPx() }
        val handleH = handles?.let { val ih = it.first.height.toFloat(); ih + max(0f, (touch - ih) / 2) } ?: 0f
        if (handles != null) state.selection?.takeIf { it.bounds.isNotEmpty() }?.let { sel ->
            for (start in listOf(true, false)) {
                val img = if (start) handles.first else handles.second
                SelectionHandle(img, start, touch, Modifier.offset {
                    // The tip sits under the first character's bottom left, or the last one's bottom right.
                    val b = if (start) sel.bounds.first() else sel.bounds.last()
                    val r = layout.pageRect(sel.page, view.zoom)
                    val sc = layout.scale(view.zoom)
                    val tipX = r.left + (if (start) b.left else b.right) * sc - view.x
                    val tipY = r.top + b.bottom * sc - view.y
                    val (hx, hy) = handleHotspot(img, start, touch)
                    IntOffset((tipX - hx).roundToInt(), (tipY - hy).roundToInt())
                }, onStart = {
                    // The other end stays; the dragged one follows the tip, half a line above it, inside the text.
                    val fixed = if (start) sel.bounds.last() else sel.bounds.first()
                    val moving = if (start) sel.bounds.first() else sel.bounds.last()
                    val r = layout.pageRect(sel.page, view.zoom)
                    val sc = layout.scale(view.zoom)
                    handleDrag = HandleDrag(
                        start,
                        sel.page,
                        PagePoint((if (start) fixed.right - 0.5f else fixed.left + 0.5f).roundToInt(), ((fixed.top + fixed.bottom) * 0.5f).roundToInt()),
                        Offset(r.left + (if (start) moving.left else moving.right) * sc - view.x, r.top + moving.bottom * sc - view.y),
                        moving.height * sc / 2,
                    )
                }) { d ->
                    val g = handleDrag ?: return@SelectionHandle
                    g.tip += d
                    val pt = pagePoint(g.page, Offset(g.tip.x, g.tip.y - g.lift)) ?: return@SelectionHandle
                    if (g.start) select(g.page, pt, g.fixed, keep = true) else select(g.page, g.fixed, pt, keep = true)
                }
            }
        }
        state.selection?.takeIf { it.bounds.isNotEmpty() }?.let { sel ->
            val barH = with(density) { 48.dp.toPx() }
            Surface(
                shape = RoundedCornerShape(24.dp),
                shadowElevation = 6.dp,
                tonalElevation = 3.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset {
                        // Above the selection, or below it when there is no room above.
                        val r = layout.pageRect(sel.page, view.zoom)
                        val sc = layout.scale(view.zoom)
                        val top = r.top + sel.bounds.minOf { it.top } * sc - view.y
                        val bottom = r.top + sel.bounds.maxOf { it.bottom } * sc - view.y
                        val y = if (top - barH - gap >= 0) top - barH - gap else min(bottom + handleH + gap, h - barH)
                        IntOffset(0, y.coerceAtLeast(0f).roundToInt())
                    },
            ) {
                Row(Modifier.height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCopy) { Text("Copy") }
                    TextButton(onClick = onShare) { Text("Share") }
                }
            }
        }

        back?.let { (a, page) ->
            Surface(
                onClick = {
                    view.place(layout, a)
                    back = null
                },
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp),
            ) {
                Row(Modifier.height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, Modifier.size(18.dp))
                    Text("Back to page ${page + 1}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

private enum class Gesture { NONE, PAN, ZOOM, SELECT }

private class HandleDrag(val start: Boolean, val page: Int, val fixed: PagePoint, var tip: Offset, val lift: Float)

/** The theme's own TextView selection handles (`textSelectHandleLeft` / `Right`), so they look as elsewhere on the phone. */
@Composable
private fun rememberSelectionHandles(): Pair<ImageBitmap, ImageBitmap>? {
    val context = LocalContext.current
    return remember(context) {
        fun load(attr: Int): ImageBitmap? {
            val a = context.obtainStyledAttributes(intArrayOf(attr))
            val d = try {
                a.getDrawable(0)
            } finally {
                a.recycle()
            } ?: return null
            val w = max(1, d.intrinsicWidth)
            val h = max(1, d.intrinsicHeight)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, w, h)
            d.draw(android.graphics.Canvas(bmp))
            return bmp.asImageBitmap()
        }
        val l = load(android.R.attr.textSelectHandleLeft)
        val r = load(android.R.attr.textSelectHandleRight)
        if (l != null && r != null) l to r else null
    }
}

/** Where the tip is inside the handle's touch box: as TextView places them, ¾ across the start image, ¼ across the end one, at its top. */
private fun handleHotspot(img: ImageBitmap, start: Boolean, touch: Float): Pair<Float, Float> {
    val w = img.width.toFloat()
    val h = img.height.toFloat()
    val padX = max(0f, (touch - w) / 2)
    val padY = max(0f, (touch - h) / 2)
    return padX + w * (if (start) 0.75f else 0.25f) to padY
}

/** One end's handle in a touch box of at least [touch] px, its image centred in it. */
@Composable
private fun SelectionHandle(img: ImageBitmap, start: Boolean, touch: Float, modifier: Modifier, onStart: () -> Unit, onDrag: (Offset) -> Unit) {
    val begin by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onDrag)
    val w = img.width
    val h = img.height
    val boxW = max(touch, w.toFloat())
    val boxH = max(touch, h.toFloat())
    Canvas(
        modifier
            .size(with(LocalDensity.current) { DpSize(boxW.toDp(), boxH.toDp()) })
            .pointerInput(start) {
                detectDragGestures(onDragStart = { begin() }) { ch, d ->
                    ch.consume()
                    move(d)
                }
            },
    ) {
        drawImage(img, Offset(((size.width - w) / 2).roundToInt().toFloat(), ((size.height - h) / 2).roundToInt().toFloat()))
    }
}

/** Keys of the page area (README §2 "PDF viewer"); an Up at the top lets the focus move to the top bar. */
private fun keys(ev: KeyEvent, view: PdfView, state: PdfState, toggleZoom: () -> Unit): Boolean {
    if (ev.type != KeyEventType.KeyDown) return false
    val l = view.layout ?: return false
    val line = l.viewH * 0.1f
    return when {
        ev.isCtrlPressed && (ev.key == Key.Zero || ev.key == Key.NumPad0) -> view.zoomTo(1f).let { true }
        ev.key == Key.Equals || ev.key == Key.Plus || ev.key == Key.NumPadAdd -> view.zoomTo(view.zoom * PdfLayout.ZOOM_STEP).let { true }
        ev.key == Key.Minus || ev.key == Key.NumPadSubtract -> view.zoomTo(view.zoom / PdfLayout.ZOOM_STEP).let { true }
        ev.key == Key.PageDown || (ev.key == Key.Spacebar && !ev.isShiftPressed) -> view.scrollBy(0f, l.viewH * 0.9f).let { true }
        ev.key == Key.PageUp || ev.key == Key.Spacebar -> view.scrollBy(0f, -l.viewH * 0.9f).let { true }
        ev.key == Key.MoveHome -> view.goTo(0).let { true }
        ev.key == Key.MoveEnd -> {
            view.y = l.maxScrollY(view.zoom)
            true
        }
        ev.key == Key.DirectionDown -> view.scrollBy(0f, line).let { true }
        ev.key == Key.DirectionUp -> if (view.y <= 0.5f) false else view.scrollBy(0f, -line).let { true }
        ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight -> {
            val right = ev.key == Key.DirectionRight
            if (l.maxScrollX(view.zoom) > 0) view.scrollBy(if (right) l.viewW * 0.1f else -l.viewW * 0.1f, 0f)
            else view.goTo((view.page() + if (right) 1 else -1).coerceIn(0, l.count - 1))
            true
        }
        // TV remotes have no + and -: the centre button zooms in and back like a double tap.
        ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter -> toggleZoom().let { true }
        ev.key == Key.G && state.pageCount > 0 -> {
            state.goTo = true
            true
        }
        else -> false
    }
}

private fun DrawScope.drawPages(
    layout: PdfLayout,
    view: PdfView,
    pages: Map<Int, Rendered>,
    tiles: Map<TileKey, Rendered>,
    state: PdfState,
    night: Boolean,
    photos: Map<Int, List<PageBox>>,
    flash: Pair<Int, List<Box>>?,
) {
    val filter = if (night) NIGHT_FILTER else null
    val z = view.zoom
    val s = layout.scale(z)
    val byPage = tiles.entries.groupBy { it.key.page }
    for (p in layout.visiblePages(view.y, z)) {
        val r = layout.pageRect(p, z)
        val left = r.left - view.x
        val top = r.top - view.y
        drawRect(if (night) NIGHT_PAPER else Color.White, Offset(left, top), Size(r.width, r.height))
        fun content(f: ColorFilter?) {
            pages[p]?.let { img ->
                drawImage(
                    img.image,
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize((left + r.width).roundToInt() - left.roundToInt(), (top + r.height).roundToInt() - top.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                    colorFilter = f,
                )
            }
            // Lower-resolution tiles first, so the sharpest end up on top.
            byPage[p]?.sortedBy { it.key.scale }?.forEach { (k, t) ->
                val sf = s / k.scale
                val tl = PdfLayout.TILE * sf
                val x0 = (left + k.col * tl).roundToInt()
                val y0 = (top + k.row * tl).roundToInt()
                val x1 = (left + k.col * tl + t.bitmap.width * sf).roundToInt()
                val y1 = (top + k.row * tl + t.bitmap.height * sf).roundToInt()
                drawImage(t.image, dstOffset = IntOffset(x0, y0), dstSize = IntSize(max(1, x1 - x0), max(1, y1 - y0)), filterQuality = FilterQuality.Low, colorFilter = f)
            }
        }
        content(filter)
        if (night) photos[p]?.forEach { b ->
            clipRect(left + b.left * r.width, top + b.top * r.height, left + b.right * r.width, top + b.bottom * r.height) { content(null) }
        }
        drawRect(PAGE_EDGE, Offset(left, top), Size(r.width, r.height), style = Stroke(1f))
        fun mark(rects: List<Box>, colour: Color) {
            for (b in rects) drawRect(colour, Offset(left + b.left * s, top + b.top * s), Size(b.width * s, b.height * s))
        }
        state.matches.forEachIndexed { i, m -> if (m.page == p) mark(m.rects, if (i == state.current) CURRENT_MATCH else MATCH) }
        state.selection?.takeIf { it.page == p }?.let { mark(it.bounds, SELECTION) }
        flash?.takeIf { it.first == p }?.let { mark(it.second, LINK_FLASH) }
    }
}

/** Every [step]-th pixel of every [step]-th row, at most [NIGHT_SAMPLE_W] across: crisp text edges, unlike a scaled copy. */
private fun samplePixels(b: Bitmap): Triple<IntArray, Int, Int> {
    val step = max(1, (b.width + NIGHT_SAMPLE_W - 1) / NIGHT_SAMPLE_W)
    val sw = (b.width + step - 1) / step
    val sh = (b.height + step - 1) / step
    val row = IntArray(b.width)
    val out = IntArray(sw * sh)
    for (y in 0 until sh) {
        b.getPixels(row, 0, b.width, 0, y * step, b.width, 1)
        for (x in 0 until sw) out[y * sw + x] = row[x * step]
    }
    return Triple(out, sw, sh)
}

/** Thumbnails of every page to jump to one; drawn small on the renderer's thread as they scroll in. */
@Composable
private fun PageGrid(session: PdfSession, sizes: List<PageSize>, current: Int, night: Boolean, modifier: Modifier, onPick: (Int) -> Unit) {
    val thumbs = remember(session) { mutableStateMapOf<Int, Rendered>() }
    val order = remember(session) { ArrayDeque<Int>() }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = current)
    DisposableEffect(session) {
        onDispose {
            thumbs.values.forEach { BitmapRecycler.later(it.bitmap) }
            thumbs.clear()
        }
    }
    val thumbPx = with(LocalDensity.current) { 104.dp.roundToPx() }
    Surface(tonalElevation = 3.dp, modifier = modifier) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            state = grid,
            modifier = Modifier.fillMaxSize().padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(sizes.size, key = { it }) { p ->
                val size = sizes[p]
                LaunchedEffect(p) {
                    if (p in thumbs) return@LaunchedEffect
                    delay(80)
                    val scale = thumbPx.toFloat() / max(1, size.width)
                    val bw = thumbPx
                    val bh = max(1, (size.height * scale).roundToInt())
                    val bmp = try {
                        session.call { pdf -> Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { pdf.render(p, it, scale) } }
                    } catch (e: PdfError) {
                        return@LaunchedEffect
                    }
                    thumbs[p] = Rendered(bmp, scale)
                    order.addLast(p)
                    while (order.size > MAX_THUMBS) thumbs.remove(order.removeFirst())?.let { BitmapRecycler.later(it.bitmap) }
                }
                Column(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onPick(p) }
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val selected = p == current
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(max(1, size.width).toFloat() / max(1, size.height))
                            .background(if (night) NIGHT_PAPER else Color.White)
                            .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else PAGE_EDGE),
                    ) {
                        thumbs[p]?.let { Image(it.image, contentDescription = null, modifier = Modifier.fillMaxSize(), colorFilter = if (night) NIGHT_FILTER else null) }
                    }
                    Text("${p + 1}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun GoToDialog(count: Int, current: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("${current + 1}") }
    val n = text.trim().toIntOrNull()
    val ok = n != null && n in 1..count
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(6) },
                singleLine = true,
                label = { Text("Page (1–$count)") },
                isError = text.isNotEmpty() && !ok,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (ok) onGo(n!! - 1) }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onGo(n!! - 1) }, enabled = ok) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) {
        delay(50)
        try {
            focus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
}

private val PAPER_BACKGROUND = Color(0xFF525659)
private val PAGE_EDGE = Color(0x33000000)
private val MATCH = Color(0x55FFEB3B)
private val CURRENT_MATCH = Color(0x88FF9800)
private val SELECTION = Color(0x553D8BFF)
private val HANDLE_TOUCH = 44.dp
private const val RENDER_DELAY_MS = 90L
private const val WHEEL_PX = 48f
private const val MAX_THUMBS = 120
private val LINK_SCHEMES = setOf("http", "https", "mailto")

private const val HANDLE_SHOWN_MS = 1500L
private const val ZOOM_ANIM_MS = 220
private const val LINK_FLASH_MS = 350L
private const val BACK_SHOWN_MS = 8000L
private val LINK_FLASH = Color(0x553D8BFF)

// Night reading: colours inverted and softened, white paper to near black and black text to light grey.
private const val NIGHT_SCALE = -0.88f
private const val NIGHT_OFFSET = 240f
private val NIGHT_PAPER = Color(0xFF101010)
private const val NIGHT_SAMPLE_W = 600
private val NIGHT_FILTER = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            NIGHT_SCALE, 0f, 0f, 0f, NIGHT_OFFSET,
            0f, NIGHT_SCALE, 0f, 0f, NIGHT_OFFSET,
            0f, 0f, NIGHT_SCALE, 0f, NIGHT_OFFSET,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)
