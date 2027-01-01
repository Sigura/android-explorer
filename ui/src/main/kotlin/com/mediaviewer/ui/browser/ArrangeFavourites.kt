package com.mediaviewer.ui.browser

import com.mediaviewer.ui.common.dialogKeys
import com.mediaviewer.ui.common.initialFocus
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import com.mediaviewer.ui.LocalUiPlatform
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.common.topInset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * *Arrange favourites* (README §2, "Folder view"): the folder's favourites alone, put in order by
 * dragging. The ⠿ handle picks a tile up at once, so a drag there never scrolls; a long press
 * anywhere on a tile picks it up too, and a drag that starts without one scrolls as usual. The others
 * make room as it passes, the grid scrolls while it is held near an edge, and nothing is kept until
 * Done (Back and ✕ cancel, asking first once something moved). The handles are kept out of the
 * system's Back swipe, which would otherwise start at the screen edges. TalkBack reads each tile's
 * place ("3 of 8") and offers *Move earlier / later / first / last*, announcing the new place.
 * [bottomPadding]: the mini player's height, so it never covers the last row.
 */
@Composable
fun ArrangeFavourites(favourites: List<FileEntry>, columns: Int, bottomPadding: Dp, onDone: (List<String>) -> Unit, onCancel: () -> Unit) {
    val items = remember { favourites.toMutableStateList() }
    val platform = LocalUiPlatform.current
    var confirmDiscard by remember { mutableStateOf(false) }
    fun cancel() {
        if (items.map { it.path } == favourites.map { it.path }) onCancel() else confirmDiscard = true
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            modifier = Modifier.dialogKeys { confirmDiscard = false },
            title = { Text("Discard the new order?") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onCancel() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }, modifier = Modifier.initialFocus()) { Text("Keep arranging") } },
        )
    }
    val grid = rememberLazyGridState()
    val gate = rememberScrollGate { grid.isScrollInProgress }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val drag = remember { with(density) { GridDrag(grid, scope, edgePx = 72.dp.toPx(), maxSpeedPx = 18.dp.toPx(), slopPx = 8.dp.toPx()) } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
    drag.onMove = { from, to ->
        items.add(to, items.removeAt(from))
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val done by rememberUpdatedState { onDone(items.map { it.path }) }
    platform.BackHandler(enabled = true, onBack = ::cancel)
    LaunchedEffect(drag.key != null) {
        if (drag.key == null) return@LaunchedEffect
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        // Near the top or bottom edge the grid keeps scrolling, also while the finger rests there;
        // the speed is per 60 Hz frame, scaled by the real frame time, so 120 Hz screens scroll as fast.
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val frames = ((now - last) / 16_666_667f).coerceIn(0f, 3f)
            last = now
            val speed = drag.edgeSpeed() * frames
            if (speed != 0f) {
                grid.scrollBy(speed)
                drag.findSlot()
            }
        }
    }
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // Keys stay here: the folder's own (Delete, S, …) must not act on the hidden grid.
            .onKeyEvent { ev ->
                when {
                    ev.key == Key.Back -> false
                    ev.type != KeyEventType.KeyUp -> true
                    ev.key == Key.Escape -> cancel().let { true }
                    ev.key == Key.Enter || ev.key == Key.NumPadEnter -> done().let { true }
                    else -> true
                }
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(top = topInset()).height(TOP_BAR_HEIGHT).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TipIconButton("Cancel (Esc)", onClick = ::cancel) { Icon(Icons.Rounded.Close, contentDescription = "Cancel") }
                Column(Modifier.weight(1f)) {
                    Text("Arrange favourites", style = MaterialTheme.typography.titleSmall)
                    Text("Drag ⠿, or hold a tile and drag", style = MaterialTheme.typography.bodySmall)
                }
                TipIconButton("Done (Enter)", onClick = done) { Icon(Icons.Rounded.Check, contentDescription = "Done") }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = grid,
            contentPadding = PaddingValues(start = 2.dp, end = 2.dp, top = 2.dp, bottom = navBottom + 8.dp + bottomPadding),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            itemsIndexed(items, key = { _, e -> e.path }) { i, e ->
                val held = drag.key == e.path
                val settling = drag.settlingKey == e.path
                fun moveTo(to: Int): Boolean {
                    val t = to.coerceIn(0, items.lastIndex)
                    if (t != i) items.add(t, items.removeAt(i))
                    @Suppress("DEPRECATION")
                    platform.announce("${e.name}: ${t + 1} of ${items.size}")
                    return true
                }
                Box(
                    Modifier
                        .aspectRatio(4f / 3f)
                        .then(
                            when {
                                held -> Modifier.zIndex(1f).graphicsLayer {
                                    val o = drag.translation()
                                    translationX = o.x
                                    translationY = o.y
                                    scaleX = 1.08f
                                    scaleY = 1.08f
                                    shadowElevation = 12.dp.toPx()
                                    shape = RoundedCornerShape(6.dp)
                                    clip = true
                                }
                                settling -> Modifier.zIndex(1f).graphicsLayer {
                                    translationX = drag.settle.value.x
                                    translationY = drag.settle.value.y
                                }
                                else -> Modifier.animateItem()
                            },
                        )
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .semantics {
                            stateDescription = "${i + 1} of ${items.size}"
                            customActions = listOf(
                                CustomAccessibilityAction("Move earlier") { moveTo(i - 1) },
                                CustomAccessibilityAction("Move later") { moveTo(i + 1) },
                                CustomAccessibilityAction("Move first") { moveTo(0) },
                                CustomAccessibilityAction("Move last") { moveTo(items.lastIndex) },
                            )
                        }
                        .pointerInput(e.path) { pickUp(drag, e.path, immediate = false) },
                ) {
                    StillTileContent(e, gate)
                    // The handle: 48 dp to touch, a 32 dp mark.
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(48.dp)
                            .let { with(platform) { it.noBackSwipe() } }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .pointerInput(e.path) { pickUp(drag, e.path, immediate = true) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.DragIndicator,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size(32.dp)
                                .background(Color.Black.copy(alpha = if (held) 0.7f else 0.45f), CircleShape)
                                .padding(4.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Picks the tile [key] up, at once ([immediate], the handle) or after a long press without moving
 * (the rest of the tile, so that a drag there still scrolls the grid), and moves it with the pointer.
 * The pointer events are consumed from the pick-up on, so the grid doesn't scroll under the finger.
 */
private suspend fun PointerInputScope.pickUp(state: GridDrag, key: String, immediate: Boolean) = awaitEachGesture {
    val down = awaitFirstDown()
    if (!immediate) {
        val slop = viewConfiguration.touchSlop
        // Lifted, moved (a scroll) or a second finger before the long press: not picked up.
        val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val ev = awaitPointerEvent()
                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed || ch.isConsumed || ev.changes.count { it.pressed } > 1) break
                if ((ch.position - down.position).getDistance() > slop) break
            }
            true
        }
        if (cancelled != null) return@awaitEachGesture
    }
    down.consume()
    // Where the pointer holds the tile: the handle sits in its top-right corner.
    val handle = size
    val grab: (IntSize) -> Offset = if (immediate) {
        { tile -> Offset(tile.width - handle.width + down.position.x, down.position.y) }
    } else {
        { down.position }
    }
    if (!state.start(key, grab)) return@awaitEachGesture
    try {
        drag(down.id) { ch ->
            state.by(ch.positionChange())
            ch.consume()
        }
    } finally {
        state.end()
    }
}

/** The tile being dragged in [ArrangeFavourites] and where it is, in the grid's item coordinates. */
@Stable
private class GridDrag(
    private val grid: LazyGridState,
    private val scope: CoroutineScope,
    private val edgePx: Float,
    private val maxSpeedPx: Float,
    private val slopPx: Float,
) {
    var key by mutableStateOf<String?>(null)
        private set
    /** Where the held tile's top-left is (it follows the pointer), in the same space as [LazyGridItemInfo.offset]. */
    private var at by mutableStateOf(Offset.Zero)
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** The tile just dropped, gliding into its place. */
    var settlingKey by mutableStateOf<String?>(null)
        private set
    val settle = Animatable(Offset.Zero, Offset.VectorConverter)

    /** The pointer's place in the held tile. */
    private var grab = Offset.Zero
    /** How far the pointer has gone since the pick-up: the edges scroll only once it has moved. */
    private var travel = 0f

    private fun held(): LazyGridItemInfo? = key?.let { k -> grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k } }

    fun start(k: String, grabIn: (IntSize) -> Offset): Boolean {
        if (key != null) return false
        val item = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k } ?: return false
        at = item.offset.toOffset()
        grab = grabIn(item.size)
        travel = 0f
        key = k
        return true
    }

    /** How far the held tile is drawn from its slot. */
    fun translation(): Offset = held()?.let { at - it.offset.toOffset() } ?: Offset.Zero

    fun by(delta: Offset) {
        at += delta
        travel += delta.getDistance()
        findSlot()
    }

    /** The held tile's centre over another tile: it takes that tile's place, and the others make room. */
    fun findSlot() {
        val item = held() ?: return
        val centre = at + Offset(item.size.width / 2f, item.size.height / 2f)
        val visible = grid.layoutInfo.visibleItemsInfo
        val target = visible.firstOrNull {
            it.key != key && centre.x >= it.offset.x && centre.x < it.offset.x + it.size.width &&
                centre.y >= it.offset.y && centre.y < it.offset.y + it.size.height
        } ?: afterLast(visible, centre)?.takeIf { it.key != key } ?: return
        // The grid keeps its first visible tile in place; when that one moves, keep the scroll position instead.
        if (item.index == grid.firstVisibleItemIndex || target.index == grid.firstVisibleItemIndex) {
            grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        }
        onMove(item.index, target.index)
    }

    /** The last tile, when [centre] is over the empty cells after it: dropped there, the held tile goes last. */
    private fun afterLast(visible: List<LazyGridItemInfo>, centre: Offset): LazyGridItemInfo? {
        val last = visible.lastOrNull() ?: return null
        if (last.index != grid.layoutInfo.totalItemsCount - 1) return null
        val inLastRow = centre.y >= last.offset.y && centre.y < last.offset.y + last.size.height
        return last.takeIf { (inLastRow && centre.x >= last.offset.x + last.size.width) || centre.y >= last.offset.y + last.size.height }
    }

    /** Scroll per frame while the pointer is near the top or bottom edge, faster the closer it is. */
    fun edgeSpeed(): Float {
        if (held() == null || travel < slopPx) return 0f
        val info = grid.layoutInfo
        // From item coordinates to the viewport's.
        val y = at.y + grab.y - info.viewportStartOffset
        val height = info.viewportSize.height
        val speed = when {
            y < edgePx -> -maxSpeedPx * ((edgePx - y) / edgePx).coerceAtMost(1f)
            y > height - edgePx -> maxSpeedPx * ((y - (height - edgePx)) / edgePx).coerceAtMost(1f)
            else -> 0f
        }
        return if (abs(speed) < 0.5f) 0f else speed
    }

    fun end() {
        val k = key ?: return
        val from = translation()
        key = null
        settlingKey = k
        scope.launch {
            settle.snapTo(from)
            settle.animateTo(Offset.Zero)
            if (settlingKey == k) settlingKey = null
        }
    }
}
