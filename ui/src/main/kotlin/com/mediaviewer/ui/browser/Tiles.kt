package com.mediaviewer.ui.browser

import com.mediaviewer.data.thumbs.Heavy
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.TileSpacing
import com.mediaviewer.ui.common.canPrint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HourglassDisabled
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import com.mediaviewer.ui.LocalUiPlatform
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.thumbs.Still
import com.mediaviewer.data.thumbs.Thumb
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.CropMode
import com.mediaviewer.domain.ListenStatus
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.SmartCrop
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import kotlinx.coroutines.delay
import kotlin.math.min

/** Tile settings that every tile reads. */
data class TileConfig(
    val sizePx: IntSize,
    val cropMode: CropMode,
    val cropThresholdPct: Int,
    val isTv: Boolean,
    /** Always show names on media tiles (otherwise only on focus, hover and in selection mode). */
    val showNames: Boolean = false,
    /** Mouse clicks follow desktop rules (README §2, "Desktops"). */
    val desktopClicks: Boolean = false,
    /** The folder is still being listed: GIF and video tiles show their first frame only, without scrubbing or previews. */
    val firstFrameOnly: Boolean = false,
    /** Favourite files (README §2, "Folder view"): a star on their tiles. */
    val favourites: Set<String> = emptySet(),
)

private const val RESIZE_SETTLE_MS = 300L

val LocalThumbnails = staticCompositionLocalOf<ThumbnailSource<ImageBitmap, *>> { error("no Thumbnails") }
val LocalTileConfig = staticCompositionLocalOf { TileConfig(IntSize(320, 240), CropMode.SMART, 10, false) }

sealed interface TileState {
    data object Placeholder : TileState
    data object Loading : TileState
    data class Ready(val thumb: Thumb<ImageBitmap>) : TileState
    data class Failed(val timedOut: Boolean) : TileState
}

/**
 * Per-tile thumbnail state (README §2, rule 3): `Placeholder → Loading → Ready | Failed`. Work
 * starts only when the grid is idle and is cancelled when the tile leaves the screen.
 */
@Composable
fun rememberThumb(entry: FileEntry, gate: ScrollGate, full: Boolean = false, firstOnly: Boolean = false): TileState {
    val thumbs = LocalThumbnails.current
    val size = LocalTileConfig.current.sizePx
    var state by remember(entry.path) {
        mutableStateOf(
            thumbs.cached(entry.path)?.let { TileState.Ready(it) }
                ?: thumbs.failure(entry.path)?.let { TileState.Failed(it) }
                ?: TileState.Placeholder,
        )
    }
    LaunchedEffect(entry.path, entry.mtime, size, full, firstOnly) {
        val hit = thumbs.usable(entry, size.width, full, firstOnly)
        if (hit != null) {
            state = TileState.Ready(hit)
            return@LaunchedEffect
        }
        // A smaller thumbnail stays on screen; while a window is being resized the size changes
        // every frame, so the sharper decode starts only once it has settled (README §3.9).
        if (state is TileState.Ready) delay(RESIZE_SETTLE_MS)
        // A broken file keeps its icon; a timed-out one is tried again whenever thumbnail work is idle.
        while (true) {
            thumbs.failure(entry.path)?.let { timedOut ->
                if (state !is TileState.Ready) state = TileState.Failed(timedOut)
                if (!timedOut) return@LaunchedEffect
                thumbs.awaitRetry(entry.path)
            }
            gate.awaitIdle()
            if (state !is TileState.Ready) state = TileState.Loading
            try {
                thumbs.load(entry, size.width, size.height, full, firstOnly).collect { state = TileState.Ready(it) }
                return@LaunchedEffect
            } catch (e: ThumbnailSource.DecodeFailed) {
                if (state !is TileState.Ready) state = TileState.Failed(e.timedOut)
                if (!e.timedOut) return@LaunchedEffect
            }
        }
    }
    return state
}

/**
 * Common tile shell: focus visuals (scale + outline), gestures, keys and the selection mark.
 */
@Composable
fun TileFrame(
    entry: FileEntry?,
    browser: BrowserState,
    input: TileInput,
    scrubbable: Boolean,
    requestFocus: Boolean,
    modifier: Modifier = Modifier,
    /** A horizontal swipe scrubs; off for folders, which cycle their previews on their own. */
    swipeScrub: Boolean = scrubbable,
    /** How much a focused tile grows; rows of the details view don't. */
    focusScale: Float = TileSpacing.FOCUS_SCALE,
    content: @Composable BoxScope.() -> Unit,
) {
    val selected = entry != null && entry.path in browser.selection
    val selectionMode = browser.selectionMode
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val isTv = LocalTileConfig.current.isTv
    val desktop = LocalTileConfig.current.desktopClicks
    val platform = LocalUiPlatform.current
    val density = LocalDensity.current
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var okLongHandled by remember { mutableStateOf(false) }
    var pendingMove by remember { mutableIntStateOf(0) }
    val currentEntry by rememberUpdatedState(entry)

    fun tap() {
        val e = currentEntry
        when {
            e == null -> browser.goUp()
            browser.placing -> browser.placeBefore(e)
            browser.selectionMode -> browser.toggle(e)
            else -> browser.open(e)
        }
    }

    fun select() {
        currentEntry?.let { browser.select(it) }
    }

    fun focusSelf() {
        try {
            focusRequester.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }

    LaunchedEffect(browser.menuRequest) {
        val e = currentEntry ?: return@LaunchedEffect
        if (browser.menuRequest != e.path) return@LaunchedEffect
        browser.menuRequest = null
        coords?.size?.let { menuAt = Offset(it.width / 2f, it.height / 2f) }
    }

    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            try {
                focusRequester.requestFocus()
            } catch (e: IllegalStateException) {
                // Not laid out yet.
            }
            browser.focusConsumed()
        }
    }

    val shape = RoundedCornerShape(6.dp)
    val marked = input.focused || (entry != null && browser.current?.path == entry.path)
    Box(
        modifier
            .onGloballyPositioned { coords = it }
            .graphicsLayer {
                val s = if (marked) focusScale else 1f
                scaleX = s
                scaleY = s
            }
            .then(if (marked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .then(if (entry != null && browser.reorderTarget == entry.path) Modifier.border(3.dp, MaterialTheme.colorScheme.tertiary, shape) else Modifier)
            .clip(shape)
            // Cut with Ctrl + X and not pasted yet: faded, as in Dolphin.
            .then(if (entry != null && entry.path in browser.cutPaths) Modifier.alpha(0.5f) else Modifier)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerHoverIcon(PointerIcon.Hand)
            .tileHover(input)
            .tileGestures(
                scrubbable = swipeScrub,
                input = input,
                coords = { coords },
                isSelectionMode = { browser.selectionMode },
                onTap = ::tap,
                onSelect = ::select,
                onDragSelect = browser::dragSelectTo,
                onDragSelectEnd = browser::dragSelectEnd,
                desktop = { desktop },
                onDesktopClick = { ctrl, shift ->
                    focusSelf()
                    val e = currentEntry
                    // "..", like any folder, only takes the focus; a double-click goes up ([tap]).
                    if (e != null) browser.desktopClick(e, ctrl, shift) else false
                },
                onContextMenu = { p ->
                    focusSelf()
                    if (currentEntry != null) menuAt = p
                },
                onDragOut = { currentEntry?.let { platform.startFileDrag(browser.targets(it)) } },
                onMiddleClick = { currentEntry?.takeIf { it.isFolder }?.let { platform.newWindow(it.path) } },
                // With a selection too: it waits in this folder ([AppViewModel.leaveSelection]) while the user goes elsewhere.
                onDoubleClick = {
                    browser.undoClickClear()
                    currentEntry?.let { browser.open(it, anyway = true) } ?: browser.goUp()
                },
                onLongPress = {
                    currentEntry?.let { e ->
                        // Recent source folders can't be selected: a long press opens their menu, as a right-click does.
                        if (RecentPaths.isRecent(e.path)) coords?.size?.let { menuAt = Offset(it.width / 2f, it.height / 2f) }
                        else browser.pressSelect(e, desktop)
                    }
                },
            )
            .onFocusChanged {
                input.focused = it.isFocused
                if (it.isFocused) {
                    browser.focused = currentEntry
                    browser.current = currentEntry
                } else {
                    input.keyStep = null
                    if (browser.focused?.path == currentEntry?.path) browser.focused = null
                }
            }
            .onKeyEvent { ev ->
                val down = ev.type == KeyEventType.KeyDown
                val repeat = platform.repeatCount(ev)
                when (ev.key) {
                    Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                        if (down) {
                            if (repeat == 1 && entry != null) {
                                okLongHandled = true
                                select()
                            }
                        } else if (ev.type == KeyEventType.KeyUp) {
                            val e = currentEntry
                            // Shift + Enter: play in the slideshow, even a long video (README §3.11).
                            if (!okLongHandled) {
                                if (ev.isShiftPressed && e != null && !browser.selectionMode) browser.openInApp(e) else tap()
                            }
                            okLongHandled = false
                        }
                        true
                    }
                    Key.Spacebar -> {
                        if (ev.type == KeyEventType.KeyUp && entry != null) select()
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        val dir = if (ev.key == Key.DirectionLeft) -1 else 1
                        when {
                            !scrubbable -> false
                            // With a keyboard Shift + ←/→ selects, as on any other tile (owner, 2027-01-01).
                            ev.isShiftPressed && isTv -> {
                                if (down) input.keyStep = (input.keyStep ?: 0) + dir
                                true
                            }
                            // TV: long-press ←/→ scrubs, a short press moves focus on release.
                            isTv && down && repeat == 0 -> {
                                pendingMove = dir
                                true
                            }
                            isTv && down -> {
                                pendingMove = 0
                                input.keyStep = (input.keyStep ?: 0) + dir
                                true
                            }
                            isTv && ev.type == KeyEventType.KeyUp -> {
                                val move = pendingMove
                                pendingMove = 0
                                input.keyStep = null
                                if (move != 0 && !browser.leaveGrid(if (move < 0) Key.DirectionLeft else Key.DirectionRight)) {
                                    focusManager.moveFocus(if (move < 0) FocusDirection.Left else FocusDirection.Right)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    Key.ShiftLeft, Key.ShiftRight -> {
                        if (ev.type == KeyEventType.KeyUp) input.keyStep = null
                        false
                    }
                    else -> false
                }
            }
            .focusRequester(focusRequester)
            .focusable(),
    ) {
        content()
        val menuEntry = entry
        if (menuAt != null && menuEntry != null) {
            val at = menuAt ?: Offset.Zero
            val h = coords?.size?.height ?: 0
            TileMenu(
                menuEntry, browser,
                offset = with(density) { DpOffset(at.x.toDp(), (at.y - h).toDp()) },
                onOpen = ::tap,
                onDismiss = { menuAt = null },
            )
        }
        if (!selectionMode && entry != null && entry.path in LocalTileConfig.current.favourites) FavouriteBadge()
        // *Place before…*: the favourites a tap would place the selection in front of are marked; the rest dim.
        if (browser.placing && entry != null && !selected) {
            if (browser.isFavourite(entry)) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .width(5.dp)
                        .background(MaterialTheme.colorScheme.tertiary),
                )
            } else {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)))
            }
        }
        if (selectionMode && entry != null) {
            if (selected) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
            Icon(
                if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = if (selected) "Selected" else "Not selected",
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .background(Color.Black.copy(alpha = 0.35f), CircleShape),
            )
        }
    }
}

/** Right-click menu with desktop clicks (README §2, "Desktops"); actions apply to the selection if the tile is in it. */
@Composable
private fun TileMenu(entry: FileEntry, browser: BrowserState, offset: DpOffset, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val platform = LocalUiPlatform.current
    val targets = browser.targets(entry)
    val files = targets.count { !it.isFolder }
    val many = targets.size > 1
    DropdownMenu(expanded = true, onDismissRequest = onDismiss, offset = offset) {
        @Composable
        fun Item(label: String, enabled: Boolean = true, action: () -> Unit) =
            DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { onDismiss(); action() })
        if (!many) Item("Open") { if (browser.selectionMode) browser.open(entry) else onOpen() }
        if (!many && entry.isFolder && platform.opensWindows && !RecentPaths.isRecent(entry.path)) Item("Open in new window") { platform.newWindow(entry.path) }
        // A source folder of the recent files (todo §12.1) is not a real folder: only the one it stands for, if any.
        if (RecentPaths.isRecent(entry.path)) {
            Item("Select its files") { browser.selectFilesOf(entry) }
            browser.realFolderOf(entry)?.let { real ->
                Item("Open folder") { browser.openRealFolder(real) }
                Item(if (browser.isFavouriteFolder(real)) "Remove from favourites" else "Add to favourites") { browser.toggleFavouriteFolder(real) }
            }
            return@DropdownMenu
        }
        if (browser.inTrash) {
            Item(if (many) "Put back ${targets.size} items" else "Put back") { browser.restoreFromTrash(targets) }
            Item(if (many) "Delete ${targets.size} items for good" else "Delete for good") { browser.confirmPurge = targets }
        }
        if (!many && browser.inRecent && !entry.isFolder) Item("Open folder") { browser.openFolderOf(entry) }
        if (!many && !browser.selectionMode && browser.offersEdit(entry)) Item("Edit") { browser.edit(entry) }
        // One file or several: the same chooser, and several go to the app picked together (todo §14.9).
        val openable = browser.openable(targets)
        if (openable.isNotEmpty()) Item("Open with…") { browser.openWithFiles(openable) }
        if (!many && !browser.selectionMode && canPrint(entry)) Item("Print… (Ctrl+P)") { browser.print(entry) }
        Item(if (entry.path in browser.selection) "Deselect" else "Select") { browser.select(entry) }
        val favs = browser.favouriteCandidates(targets)
        if (favs.isNotEmpty()) {
            val all = LocalTileConfig.current.favourites.containsAll(favs)
            Item(if (all) "Remove from favourites" else "Add to favourites") { browser.toggleFavourites(targets) }
        }
        // Device folders (todo §9): no share or clipboard, the files aren't on this phone.
        if (!browser.remote) {
            if (platform.canShare) Item(if (many) "Share ${targets.size} items" else "Share", enabled = files > 0) { browser.share(targets) }
            Item("Copy (Ctrl+C)", enabled = files > 0 || platform.copiesFoldersAndArchived) { platform.copyFiles(targets) }
        } else if (browser.inArchive) {
            Item("Copy (Ctrl+C)", enabled = files > 0 || platform.copiesFoldersAndArchived) { browser.copyArchived(targets, platform) }
        }
        if (browser.canDelete && !browser.inRecent) Item("Cut (Ctrl+X)") { browser.cut(targets, platform) }
        if (!many && entry.isFolder && browser.canPaste) Item("Paste into folder") { browser.pasteInto(entry) }
        if (!many && browser.canRename) Item("Rename… (F2)") { browser.renaming = entry }
        if (!browser.remote || browser.inArchive) Item(if (many) "Copy ${targets.size} paths" else "Copy path") { browser.copyPaths(targets, platform) }
        if (browser.canCompress) Item("Compress…") { browser.compressing = targets }
        // Out of an archive they are unpacked; they move only out of one that can be written (todo §14.12).
        if (browser.canDelete) Item("Move to…") { browser.transfer(targets, move = true) }
        Item("Copy to…") { browser.transfer(targets, move = false) }
        if (!browser.inArchive && browser.canTrash(targets, platform)) Item("Move to trash") { browser.trash(targets, platform) }
        if (browser.canDelete) Item(if (many) "Delete ${targets.size} items (Del)" else "Delete (Del)") { browser.delete(targets) }
    }
}

@Composable
private fun ThumbImage(image: ImageBitmap, srcW: Int, srcH: Int, modifier: Modifier = Modifier) {
    val cfg = LocalTileConfig.current
    val crop = SmartCrop.shouldCrop(srcW, srcH, cfg.sizePx.width.toFloat(), cfg.sizePx.height.toFloat(), cfg.cropMode, cfg.cropThresholdPct)
    Image(
        bitmap = image,
        contentDescription = null,
        contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
        alignment = Alignment.Center,
        modifier = modifier.fillMaxSize(),
    )
}

@Composable
private fun BoxScope.CenterIcon(icon: ImageVector, desc: String?) {
    Icon(
        icon,
        contentDescription = desc,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.align(Alignment.Center).fillMaxSize(0.4f),
    )
}

@Composable
private fun BoxScope.FailedIcon(state: TileState.Failed) =
    CenterIcon(if (state.timedOut) Icons.Rounded.HourglassDisabled else Icons.Rounded.BrokenImage, "Can't be read")

/** The badge a tile's content asks for ([Badge]), drawn by [TileFooter] on the name's line. */
internal class TileFooterState(val shown: Boolean = true) {
    var badge by mutableStateOf<String?>(null)
}

private val LocalTileFooter = staticCompositionLocalOf<TileFooterState?> { null }

/**
 * The same footer on every tile (owner, 2027-01-01): a shadow across the tile's bottom, the name, and at the right on
 * the same line the badge (pages, item count, duration, size). The name stops before the badge. Files' names are
 * plain and left-aligned; folders', icons' and "..": bold and centred, with room for the badge on both sides.
 */
@Composable
private fun BoxScope.TileFooter(name: String?, badge: String?, centred: Boolean) {
    if (name == null && badge == null) return
    var badgeW by remember { mutableIntStateOf(0) }
    val room = if (badge == null) 0.dp else with(LocalDensity.current) { badgeW.toDp() } + 4.dp
    if (name != null) {
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(FOOTER_SHADOW)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))),
        )
    }
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 5.dp, vertical = 5.dp), contentAlignment = Alignment.CenterStart) {
        if (name != null) {
            TileName(
                name,
                style = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = if (centred) FontWeight.Bold else FontWeight.Normal),
                modifier = Modifier.fillMaxWidth().padding(start = if (centred) room else 1.dp, end = room),
                align = if (centred) Alignment.Center else Alignment.CenterStart,
            )
        }
        if (badge != null) BadgeChip(badge, Modifier.align(Alignment.CenterEnd).onSizeChanged { badgeW = it.width })
    }
}

private val FOOTER_SHADOW = 40.dp
/** The footer's line: what sits above it (a folder's ▶) keeps clear of it. */
private val FOOTER_LINE = 26.dp

/**
 * A tile's name line, never truncated: a name wider than the tile scrolls sideways in a
 * continuous loop (marquee), so the whole name can be read; one that fits stays still.
 */
@Composable
private fun TileName(name: String, style: TextStyle, modifier: Modifier = Modifier, align: Alignment = Alignment.Center) {
    Box(modifier.clipToBounds(), contentAlignment = align) {
        Text(
            name, style = style, maxLines = 1,
            // Still while the window is hidden or covered: 0 iterations stop the animation.
            modifier = Modifier.basicMarquee(iterations = if (LocalWindowShown.current()) Int.MAX_VALUE else 0, initialDelayMillis = 1000, repeatDelayMillis = 1500),
        )
    }
}

/** Top-right star on a favourite file. */
@Composable
private fun BoxScope.FavouriteBadge() {
    Icon(
        Icons.Rounded.Star,
        contentDescription = "Favourite",
        tint = Color.White,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(5.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(2.dp)
            .size(14.dp),
    )
}

/** The tile's info badge: on the footer's line where the tile has one, else bottom-right on its own. */
@Composable
private fun BoxScope.Badge(text: String) {
    val footer = LocalTileFooter.current
    if (footer == null) {
        BadgeChip(text, Modifier.align(Alignment.BottomEnd).padding(5.dp))
        return
    }
    DisposableEffect(footer, text) {
        footer.badge = text
        onDispose { if (footer.badge == text) footer.badge = null }
    }
}

@Composable
private fun BadgeChip(text: String, modifier: Modifier) {
    Text(
        text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = Color.White,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/**
 * A folder, "..", or a crumb that takes files dropped on it (todo §10.10) with [onDropInto], outlined while a drag is
 * over it; null leaves the modifier as it is. [key]: what it stands for, so a reused place doesn't keep another's drop.
 */
@Composable
fun Modifier.folderDrop(key: Any, onDropInto: ((files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit)?): Modifier {
    var dropHover by remember(key) { mutableStateOf(false) }
    val platform = LocalUiPlatform.current
    val dropInto by rememberUpdatedState(onDropInto)
    val drop = remember(key) { platform.fileDrop(onHover = { dropHover = it }) { files, shift, release -> dropInto?.invoke(files, shift, release) ?: release() } }
    if (onDropInto == null) return this
    return dragAndDropTarget(shouldStartDragAndDrop = { platform.acceptsDrop(it) }, target = drop)
        .then(if (dropHover) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)) else Modifier)
}

@Composable
fun BackTile(
    browser: BrowserState,
    requestFocus: Boolean,
    modifier: Modifier = Modifier,
    onDropInto: ((files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit)? = null,
) {
    val input = remember { TileInput() }
    val label = remember { browser.upLabel() }
    TileFrame(null, browser, input, scrubbable = false, requestFocus = requestFocus, modifier = modifier.folderDrop(BACK_KEY, onDropInto)) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Up", modifier = Modifier.size(48.dp))
            Text("..", style = MaterialTheme.typography.titleLarge)
        }
        TileFooter(label, null, centred = true)
    }
}

@Composable
fun EntryTile(
    entry: FileEntry,
    browser: BrowserState,
    gate: ScrollGate,
    requestFocus: Boolean,
    /** The mini player is playing this file. */
    playing: Boolean = false,
    /** A folder that is a book being listened to: where it stands (todo §10.1). */
    listen: ListenStatus? = null,
    /** A folder's ▶ (todo §3.2): play or continue it; `true` = open the player screen too. Null = no button. */
    onPlay: ((Boolean) -> Unit)? = null,
    /** A folder takes files dropped on it (todo §10.10): the URIs, `Shift` held, and `release` for the drag's read permission. */
    onDropInto: ((files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val dropModifier = modifier.folderDrop(entry.path, onDropInto)
    val input = remember(entry.path) { TileInput() }
    // A WebP may be animated (todo §10.2): it takes the strip path, which shows a still one as an image.
    val webp = ThumbnailSource.mayAnimate(entry)
    val scrubbable = entry.type == MediaType.FOLDER || entry.type == MediaType.ANIMATED || entry.type == MediaType.VIDEO || webp
    TileFrame(entry, browser, input, scrubbable, requestFocus, dropModifier, swipeScrub = entry.type != MediaType.FOLDER) {
        val footer = remember(entry.path) { TileFooterState() }
        CompositionLocalProvider(LocalTileFooter provides footer) {
            when (entry.type) {
                MediaType.FOLDER -> FolderContent(entry, input, gate, listen, onPlay.takeIf { !browser.selectionMode })
                MediaType.IMAGE -> if (webp) StripContent(entry, input, gate, selected = entry.path in browser.selection) else ImageContent(entry, input, gate)
                MediaType.ANIMATED, MediaType.VIDEO -> StripContent(entry, input, gate, selected = entry.path in browser.selection)
                MediaType.PARTIAL -> OtherContent(entry, Icons.Rounded.Downloading, "incomplete")
                MediaType.OTHER -> PreviewContent(entry, gate)
            }
        }
        val cfg = LocalTileConfig.current
        val preview = previews(entry)
        val showName = cfg.showNames || input.focused || browser.current?.path == entry.path || input.hovered || browser.selectionMode || input.noThumb
        // Folders and icon tiles always show their name; pictures and pages on focus, hover or with the setting.
        TileFooter(entry.name.takeIf { !preview || showName }, footer.badge, centred = !preview)
        if (playing) PlayingBadge()
    }
}

/** Top-left mark on the tile of the file the mini player is playing. */
@Composable
private fun BoxScope.PlayingBadge() {
    Icon(
        Icons.Rounded.GraphicEq,
        contentDescription = "Playing",
        tint = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(6.dp)
            .size(26.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape)
            .padding(4.dp),
    )
}

/** A file's still thumbnail and name, without the tile's gestures: the tiles of *Arrange favourites* and of search results. */
@Composable
internal fun BoxScope.StillTileContent(entry: FileEntry, gate: ScrollGate, name: Boolean = true, thumb: TileState? = null) {
    val input = remember(entry.path) { TileInput() }
    // Without the name (details rows, search rows, the information panel) the row says what the badge would:
    // the thumbnail is the picture alone, with no text that can't be read at 64 dp (owner, 2027-01-01).
    val footer = remember(entry.path, name) { TileFooterState(shown = name) }
    CompositionLocalProvider(LocalTileFooter provides footer) {
        when (entry.type) {
            MediaType.FOLDER -> CenterIcon(Icons.Rounded.Folder, null)
            MediaType.IMAGE, MediaType.ANIMATED, MediaType.VIDEO -> ImageContent(entry, input, gate, thumb ?: rememberThumb(entry, gate))
            MediaType.PARTIAL -> OtherContent(entry, Icons.Rounded.Downloading, "incomplete")
            MediaType.OTHER -> PreviewContent(entry, gate, thumb ?: rememberThumb(entry, gate))
        }
    }
    if (name) TileFooter(entry.name, footer.badge, centred = !previews(entry))
}

/** A tile that shows the file itself (a picture, a page, text); others show an icon, with their name centred. */
@Composable
private fun previews(entry: FileEntry): Boolean =
    entry.isMedia || LocalThumbnails.current.cached(entry.path).let { it is Thumb.Text || it is Thumb.Cover }

private fun iconFor(kind: OtherKind): ImageVector = when (kind) {
    OtherKind.TEXT -> Icons.AutoMirrored.Rounded.Notes
    OtherKind.CODE -> Icons.Rounded.Code
    OtherKind.DOCUMENT -> Icons.Rounded.Description
    OtherKind.PDF -> Icons.Rounded.PictureAsPdf
    OtherKind.BOOK -> Icons.AutoMirrored.Rounded.MenuBook
    OtherKind.VECTOR -> Icons.Rounded.Gesture
    OtherKind.AUDIO -> Icons.Rounded.AudioFile
    OtherKind.ARCHIVE -> Icons.Rounded.FolderZip
    OtherKind.APK -> Icons.Rounded.Android
    OtherKind.FONT -> Icons.Rounded.FontDownload
    OtherKind.UNKNOWN -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

@Composable
private fun BoxScope.ImageContent(entry: FileEntry, input: TileInput, gate: ScrollGate, st: TileState = rememberThumb(entry, gate)) {
    SideEffect { input.noThumb = st is TileState.Failed }
    when (st) {
        is TileState.Ready -> when (val t = st.thumb) {
            is Thumb.Image -> ThumbImage(t.still.image, t.still.srcWidth, t.still.srcHeight)
            is Thumb.Strip -> t.frames.firstOrNull()?.let { ThumbImage(it, t.srcWidth, t.srcHeight) }
            else -> Unit
        }
        is TileState.Failed -> FailedIcon(st)
        else -> CenterIcon(Icons.Rounded.Image, null)
    }
}

/**
 * Animated image and video tiles (README §4.3): one of 5 frames, scrubbed or auto-cycled; when
 * selected, the whole GIF or video plays in the tile.
 */
@Composable
private fun BoxScope.StripContent(entry: FileEntry, input: TileInput, gate: ScrollGate, selected: Boolean) {
    // Large GIFs: only the first frame until the user hovers or swipes (README §4.3, step 3).
    // Every GIF and video: only the first frame while the folder is still being listed.
    val firstOnly = LocalTileConfig.current.firstFrameOnly
    var wantFull by remember(entry.path) { mutableStateOf(false) }
    if (!firstOnly && (input.swipe != null || input.hovered || input.keyStep != null)) wantFull = true
    val st = rememberThumb(entry, gate, full = wantFull, firstOnly = firstOnly)
    val strip = (st as? TileState.Ready)?.thumb as? Thumb.Strip
    SideEffect { input.noThumb = st is TileState.Failed }
    if (st is TileState.Ready && st.thumb is Thumb.Image) {
        ThumbImage(st.thumb.still.image, st.thumb.still.srcWidth, st.thumb.still.srcHeight)
        return
    }
    if (strip == null || strip.frames.isEmpty()) {
        if (st is TileState.Failed) FailedIcon(st) else CenterIcon(Icons.Rounded.Image, null)
        return
    }
    val n = strip.frames.size
    // Auto preview while the pointer rests on the tile, or while it has D-pad focus.
    var resting by remember { mutableStateOf(false) }
    LaunchedEffect(input.lastMove, input.hovered) {
        resting = false
        if (input.hovered) {
            delay(600)
            resting = true
        }
    }
    val cycling = n > 1 && input.swipe == null && input.keyStep == null && ((input.hovered && resting) || (input.focused && !input.hovered))
    var cycleIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(cycling, n) {
        if (!cycling) return@LaunchedEffect
        val step = 400L + min(400L, (strip.durationMs ?: 0L) / 300)
        while (true) {
            delay(step)
            gate.awaitFree()
            cycleIdx = (cycleIdx + 1) % n
        }
    }
    val idx = (if (cycling) cycleIdx else input.index(n) ?: 0).coerceIn(0, n - 1)
    ThumbImage(strip.frames[idx], strip.srcWidth, strip.srcHeight)
    // Settings → Performance: a selected video plays in its tile unless the drive or SSH host is too slow for it.
    if (selected && !firstOnly && LocalWindowShown.current() && LocalThumbnails.current.allows(Heavy.LIVE_VIDEO, entry.path)) with(LocalUiPlatform.current) { LivePreview(entry, strip.srcWidth, strip.srcHeight) }
    if (!strip.complete && wantFull && strip.gif) {
        CircularProgressIndicator(Modifier.align(Alignment.TopStart).padding(6.dp).size(18.dp), strokeWidth = 2.dp, color = Color.White)
    }
    if (strip.gif) Badge(strip.badge) else strip.durationMs?.let { Badge(TextFormat.duration(it)) }
}

/**
 * Folder collage (README §4.1): up to 4 previews like photos on a table. The groups of 4 cycle on
 * their own while the grid is idle; hover and `Shift` + arrows still pick a group.
 */
@Composable
private fun BoxScope.FolderContent(entry: FileEntry, input: TileInput, gate: ScrollGate, listen: ListenStatus?, onPlay: ((Boolean) -> Unit)?) {
    val st = rememberThumb(entry, gate)
    val folder = (st as? TileState.Ready)?.thumb as? Thumb.Folder
    val firstOnly = LocalTileConfig.current.firstFrameOnly
    var autoGroup by remember(entry.path) { mutableIntStateOf(0) }
    val groupCount = folder?.groupCount ?: 0
    FolderCycle(entry, gate, groupCount, enabled = groupCount >= 2 && !input.scrubbing && !firstOnly) {
        autoGroup = (autoGroup + 1) % groupCount
    }
    // An empty or unreadable folder (e.g. Android/data) has no groups at all.
    val group = folder?.takeIf { it.groupCount > 0 }?.let { input.index(it.groupCount) ?: autoGroup.coerceIn(0, it.groupCount - 1) } ?: 0
    val stills = rememberFolderStills(entry, folder, group)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Rounded.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxSize(0.95f),
        )
        // An empty folder says so; any other's item count is its badge.
        if (stills.isEmpty() && folder != null && folder.itemCount == 0) {
            Text(
                "Empty",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        Collage(stills)
        // How many items are inside (owner, 2027-01-01): counted by the collage scan already.
        if (folder != null && folder.itemCount > 0) Badge(folder.itemCount.toString())
        if (listen != null) ListenOverlay(listen)
        // Books listened to, and folders with audio files directly inside (counted by the collage scan); above the footer.
        if (onPlay != null && (listen != null || (folder?.audioCount ?: 0) > 0)) {
            Box(Modifier.matchParentSize().padding(bottom = FOOTER_LINE)) {
                TilePlayButton(playing = listen?.playing == true, onClick = { onPlay(false) }, onLongClick = { onPlay(true) })
            }
        }
    }
}

private const val FOLDER_CYCLE_MS = 3000L

/** The pictures of [folder]'s [group], loaded when they aren't in memory yet; the last ones stay while the next load. */
@Composable
private fun rememberFolderStills(entry: FileEntry, folder: Thumb.Folder<ImageBitmap>?, group: Int): List<Still<ImageBitmap>> {
    val thumbs = LocalThumbnails.current
    val size = LocalTileConfig.current.sizePx
    var stills by remember(entry.path) { mutableStateOf<List<Still<ImageBitmap>>>(emptyList()) }
    LaunchedEffect(folder, group) {
        if (folder == null || folder.groupCount == 0) return@LaunchedEffect
        val g = group.coerceIn(0, folder.groupCount - 1)
        stills = folder.groups[g] ?: thumbs.loadFolderGroup(folder, g, size.width, size.height)
    }
    return stills
}

/**
 * Calls [step] every [FOLDER_CYCLE_MS] while [enabled], the window is shown and the list is idle, restarting when
 * [key] changes. Staggered per folder, so the visible ones don't all change at the same moment.
 */
@Composable
private fun FolderCycle(entry: FileEntry, gate: ScrollGate, key: Any?, enabled: Boolean, step: () -> Unit) {
    val current by rememberUpdatedState(step)
    val shown = LocalWindowShown.current()
    LaunchedEffect(key, enabled, shown) {
        if (!enabled || !shown) return@LaunchedEffect
        delay((entry.path.hashCode() and 0x7fff) % FOLDER_CYCLE_MS)
        while (true) {
            delay(FOLDER_CYCLE_MS)
            gate.awaitFree()
            current()
        }
    }
}

/**
 * A folder in the details view (owner, 2027-01-01): its icon as large as the row's thumbnail, with no box behind it, and
 * one picture from inside centred on it. The first collage group's pictures take turns, one at a time.
 */
@Composable
internal fun BoxScope.FolderIconPreview(entry: FileEntry, gate: ScrollGate) {
    val st = rememberThumb(entry, gate)
    val folder = (st as? TileState.Ready)?.thumb as? Thumb.Folder
    var index by remember(entry.path) { mutableIntStateOf(0) }
    // Only the first group, the one the collage scan loaded already: further groups would read more files for a 36 dp picture.
    val stills = rememberFolderStills(entry, folder, 0)
    FolderCycle(entry, gate, stills.size, enabled = stills.size > 1 && !LocalTileConfig.current.firstFrameOnly) {
        index = (index + 1) % stills.size
    }
    Icon(
        Icons.Rounded.Folder,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
        modifier = Modifier.matchParentSize(),
    )
    val still = stills.getOrNull(index.coerceAtMost(stills.size - 1)) ?: return
    Box(
        Modifier
            .align(Alignment.Center)
            .padding(top = 3.dp)
            .fillMaxHeight(0.6f)
            .aspectRatio(4f / 3f)
            .shadow(2.dp, RoundedCornerShape(2.dp))
            .background(Color.White, RoundedCornerShape(2.dp))
            .padding(1.dp)
            .clip(RoundedCornerShape(1.dp)),
    ) {
        Image(still.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

private val COLLAGE_ANGLES = floatArrayOf(-7f, 5f, 8f, -4f)
private val COLLAGE_ALIGN = arrayOf(Alignment.TopStart, Alignment.TopEnd, Alignment.BottomStart, Alignment.BottomEnd)

@Composable
internal fun BoxScope.Collage(stills: List<Still<ImageBitmap>>) {
    Box(Modifier.matchParentSize().padding(horizontal = 10.dp, vertical = 12.dp)) {
        stills.take(4).forEachIndexed { i, s ->
            val single = stills.size == 1
            Box(
                Modifier
                    .align(if (single) Alignment.Center else COLLAGE_ALIGN[i])
                    .fillMaxSize(if (single) 0.8f else 0.58f)
                    .rotate(COLLAGE_ANGLES[i])
                    .shadow(3.dp, RoundedCornerShape(3.dp))
                    .background(Color.White, RoundedCornerShape(3.dp))
                    .padding(2.dp)
                    .clip(RoundedCornerShape(2.dp)),
            ) {
                Image(s.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/**
 * Other files: text, code and extensionless text files (README §3.10) show their first lines on a
 * paper-like background, with the extension as a badge; documents, books, audio and apps show their
 * cover, page or icon with a badge (todo §1.0). The icon stays until a preview is ready, and when there is none.
 */
@Composable
private fun BoxScope.PreviewContent(entry: FileEntry, gate: ScrollGate, st: TileState = rememberThumb(entry, gate)) {
    val thumb = (st as? TileState.Ready)?.thumb
    if (thumb is Thumb.Cover) {
        CoverContent(thumb)
        return
    }
    val text = thumb as? Thumb.Text
    if (text == null) {
        OtherContent(entry, iconFor(entry.other), TextFormat.size(entry.size))
        return
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
    Image(
        bitmap = text.image,
        contentDescription = null,
        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.87f)),
        contentScale = ContentScale.None,
        alignment = Alignment.TopStart,
        modifier = Modifier.fillMaxSize(),
    )
    Badge(listOfNotNull(FileTypes.extension(entry.name)?.uppercase(), TextFormat.size(entry.size)).joinToString(" · "))
}

/** A cover, page or icon: whole on the tile's colour ([Thumb.Cover.fit]), or filling it from the top. */
@Composable
private fun BoxScope.CoverContent(c: Thumb.Cover<ImageBitmap>) {
    if (c.fit) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        Image(c.still.image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
    } else {
        Image(c.still.image, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
    }
    c.badge?.let { Badge(it) }
}

@Composable
private fun BoxScope.OtherContent(entry: FileEntry, icon: ImageVector, detail: String) {
    Icon(
        icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.align(Alignment.Center).padding(bottom = if (LocalTileFooter.current?.shown == true) FOOTER_LINE else 0.dp).fillMaxSize(0.6f),
    )
    Badge(detail)
}
