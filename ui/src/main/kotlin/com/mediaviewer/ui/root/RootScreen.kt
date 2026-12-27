package com.mediaviewer.ui.root

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.mediaviewer.domain.HomeOrder
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.history.FolderHistory
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.mtp.MtpPaths
import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.thumbs.Still
import com.mediaviewer.data.thumbs.Thumb
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.RecentSources
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.DroppedFiles
import com.mediaviewer.ui.browser.Collage
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.browser.LocalThumbnails
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.common.formatSize
import com.mediaviewer.ui.common.middleEllipsis
import com.mediaviewer.ui.common.volumeIcon
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import kotlinx.coroutines.delay

/** README §4 "Root": connected devices, recent folders, favourites and storage volumes. No back tile. */
@Composable
fun RootScreen(vm: AppViewModel) {
    val volumes by vm.volumes.collectAsState()
    val recent by vm.settingsStore.recent.collectAsState()
    val settings by vm.settings.collectAsState()
    val devices by vm.devices.collectAsState()
    val homeOrders by vm.settingsStore.homeOrders.collectAsState()
    // The section being put in order (spec §5.2): FAVOURITES or STORAGE, or none.
    var arranging by remember { mutableStateOf<String?>(null) }
    fun move(section: String, order: List<String>, from: Int, to: Int) {
        if (to !in order.indices || from == to) return
        vm.settingsStore.setHomeOrder(section, order.toMutableList().apply { add(to, removeAt(from)) })
    }
    val now by vm.bookPlayer.state.collectAsState()
    // Read again when a book starts, stops or changes file, so the row follows what was heard.
    val books by produceState(emptyList<FolderHistory>(), now?.folder, now?.index, now?.playing) { value = vm.continueListening() }
    // Recent files (todo §12.1): read each time the home screen shows, when the settings for it change and a moment after MediaStore does.
    val recentFiles by produceState<RecentFilesSource.Result?>(null, settings.recentFiles, settings.recentDays, settings.recentPerGroup, settings.recentRules, settings.showHidden) {
        value = vm.loadRecentFiles() ?: return@produceState
        vm.recentFiles.changes().collect {
            delay(RecentFilesSource.SETTLE_MS)
            value = vm.loadRecentFiles()
        }
    }
    LaunchedEffect(Unit) {
        vm.refreshVolumes()
        vm.mtp.refresh()
    }
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    // Recent folders and favourites on a camera or phone (todo §11.4): dimmed while it is unplugged.
    val ready = devices.filter { it.state == MtpDeviceAccess.State.READY }.mapNotNullTo(HashSet()) { it.key }
    fun absent(path: String) = MtpPaths.deviceOf(path)?.let { it !in ready } == true
    fun where(path: String, parent: String): String =
        if (MtpPaths.isMtp(path)) (vm.mtp.nameOf(path) ?: "Device") + (if (absent(path)) " · not connected" else "") else parent

    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 16.dp + LocalMiniPlayerHeight.current),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Media Viewer", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.showOverlay(Overlay.SEARCH) }) { Icon(Icons.Rounded.Search, contentDescription = "Search files") }
                IconButton(onClick = { vm.showOverlay(Overlay.SETTINGS) }) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
            }
        }
        // Cameras and phones over USB (todo §9.2): shown only while one is connected, first, since
        // plugging one in is usually why the home screen is open.
        if (devices.isNotEmpty()) {
            item { SectionTitle("Devices") }
            for (d in devices) {
                if (d.state == MtpDeviceAccess.State.READY && d.storages.isNotEmpty()) {
                    items(d.storages, key = { "d:" + it.path }) { v ->
                        val title = if (d.storages.size == 1) d.name else "${d.name} · ${v.label}"
                        RootRow(Icons.Rounded.PhotoCamera, title, v.label, onClick = { vm.openFolder(v.path) }) { SpaceBar(v) }
                    }
                } else {
                    item(key = "d:${d.id}") {
                        val hint = when (d.state) {
                            MtpDeviceAccess.State.NO_ACCESS -> "Tap to allow access"
                            MtpDeviceAccess.State.OPENING -> "Connecting…"
                            else -> d.message ?: "Can't be opened — tap to try again"
                        }
                        RootRow(Icons.Rounded.PhotoCamera, d.name, hint, onClick = { vm.mtp.requestAccess(d.id) })
                    }
                }
            }
        }
        if (books.isNotEmpty()) {
            item { SectionTitle("Continue listening") }
            item { ContinueListeningRow(vm, books, now) }
        }
        val groups = recentFiles?.groups.orEmpty()
        if (groups.isNotEmpty()) {
            item { SectionTitle("Recent files") }
            item {
                val nowMs = System.currentTimeMillis()
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(groups.keys.sortedBy { it.ordinal }, key = { "r:" + it.name }) { g ->
                        val items = groups.getValue(g)
                        val path = RecentPaths.of(g)
                        // A new result draws the collage again.
                        key(recentFiles) {
                            BigFolderTile(
                                path = path,
                                name = vm.recentFiles.titleOf(path),
                                subtitle = "${items.size} files · ${RecentSources.age(nowMs, items.first().entry.mtime)}",
                                onClick = { vm.openFolder(path) },
                                onLongClick = null,
                                onDrop = null,
                            )
                        }
                    }
                }
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionTitle("Recent") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(recent.take(settings.recentCount), key = { it.path }) { r ->
                        BigFolderTile(
                            path = r.path,
                            name = r.path.substringAfterLast('/').ifEmpty { r.path },
                            subtitle = where(r.path, r.path.substringBeforeLast('/')),
                            onClick = { vm.openRemembered(r.path, focus = r.lastViewed) },
                            onLongClick = { vm.removeRecent(r.path) },
                            onDrop = dropInto(vm, r.path),
                            dimmed = absent(r.path),
                        )
                    }
                }
            }
        }
        if (settings.favourites.isNotEmpty()) {
            val order = HomeOrder.apply(homeOrders[FAVOURITES], settings.favourites.sorted())
            item { SectionTitle("Favourites", arranging, FAVOURITES, order.size) { arranging = it } }
            itemsIndexed(order, key = { _, p -> "f:$p" }) { i, p ->
                if (arranging == FAVOURITES) {
                    ArrangeRow(Icons.Rounded.Star, p.substringAfterLast('/'), i, order.size) { to -> move(FAVOURITES, order, i, to) }
                } else {
                    RootRow(
                        Icons.Rounded.Star, p.substringAfterLast('/'), where(p, p),
                        onClick = { vm.openRemembered(p) }, onLongClick = { vm.toggleFavourite(p) }, onDrop = dropInto(vm, p), dimmed = absent(p),
                    )
                }
            }
        }
        val byPath = volumes.associateBy { it.path }
        val storage = HomeOrder.apply(homeOrders[STORAGE], volumes.map { it.path }).mapNotNull(byPath::get)
        item { SectionTitle("Storage", arranging, STORAGE, storage.size) { arranging = it } }
        itemsIndexed(storage, key = { _, v -> "v:" + v.path }) { i, v ->
            if (arranging == STORAGE) {
                ArrangeRow(volumeIcon(v), v.label, i, storage.size) { to -> move(STORAGE, storage.map { it.path }, i, to) }
            } else {
                if (!v.mounted) {
                    RootRow(volumeIcon(v), v.label, "Not mounted · ${formatSize(v.totalBytes)}", onClick = { vm.mountAndOpen(v) })
                } else {
                    RootRow(
                        volumeIcon(v), v.label, v.path, onClick = { vm.openFolder(v.path) }, onDrop = dropInto(vm, v.path),
                        action = if (vm.canUnmount(v)) ({
                            TipIconButton(if (v.ejectable) "Eject ${v.label}" else "Unmount ${v.label}", onClick = { vm.unmount(v) }) {
                                Icon(Icons.Rounded.Eject, contentDescription = null)
                            }
                        }) else null,
                    ) { SpaceBar(v) }
                }
            }
        }
        if (vm.services.trashPlace != null && arranging == null) {
            item(key = "trash") {
                RootRow(Icons.Rounded.Delete, "Trash", "Deleted here, in Files or in Dolphin", onClick = { vm.showOverlay(Overlay.TRASH) })
            }
        }
    }
}

/**
 * Home screen folders take drops too (todo §11.3): files from other apps, or this app's own
 * tiles from another window, go into that folder as in the folder view. Device folders take none.
 */
private fun dropInto(vm: AppViewModel, path: String): DropTarget? =
    if (MtpPaths.isMtp(path)) null else { files, shift, release -> vm.importDropped(files, path, shift, release) }

/** Folders on a device that isn't plugged in. */
private const val DIMMED = 0.45f

private typealias DropTarget = (files: DroppedFiles, shift: Boolean, release: () -> Unit) -> Unit

/** A drop target with the folder tile's outline while a drag with files is over it. */
@Composable
private fun Modifier.dropTarget(onDrop: DropTarget?, shape: RoundedCornerShape): Modifier {
    if (onDrop == null) return this
    var hover by remember { mutableStateOf(false) }
    val platform = LocalUiPlatform.current
    val current by rememberUpdatedState(onDrop)
    val target = remember { platform.fileDrop(onHover = { hover = it }) { files, shift, release -> current(files, shift, release) } }
    return this
        .dragAndDropTarget(shouldStartDragAndDrop = { platform.acceptsDrop(it) }, target = target)
        .then(if (hover) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
}

@Composable
private fun SpaceBar(v: Volume) {
    if (v.totalBytes <= 0) return
    LinearProgressIndicator(
        progress = { 1f - v.freeBytes.toFloat() / v.totalBytes },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    Text(
        "${formatSize(v.freeBytes)} free of ${formatSize(v.totalBytes)}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

/** A section that can be put in order: *Arrange* switches its rows to [ArrangeRow]s, *Done* back. */
@Composable
private fun SectionTitle(text: String, arranging: String?, section: String, count: Int, onArrange: (String?) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionTitle(text) }
        when {
            arranging == section -> TextButton(onClick = { onArrange(null) }) { Text("Done") }
            count > 1 -> TextButton(onClick = { onArrange(section) }) { Text("Arrange") }
        }
    }
}

/**
 * A row being put in order: dragged by its handle (mouse or touch), or moved with its buttons
 * (D-pad, Tab) or `Alt` + ↑ / ↓ while it has focus. Each move is saved at once.
 */
@Composable
private fun ArrangeRow(icon: ImageVector, title: String, index: Int, count: Int, moveTo: (Int) -> Unit) {
    var height by remember { mutableStateOf(1) }
    var drag by remember { mutableStateOf(0f) }
    val current by rememberUpdatedState(index)
    val moveNow by rememberUpdatedState(moveTo)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .onSizeChanged { height = max(1, it.height) }
            .graphicsLayer { translationY = drag }
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .onKeyEvent { ev ->
                val dir = when {
                    ev.type != KeyEventType.KeyDown || !ev.isAltPressed -> 0
                    ev.key == Key.DirectionUp -> -1
                    ev.key == Key.DirectionDown -> 1
                    else -> 0
                }
                if (dir != 0) moveNow(current + dir)
                dir != 0
            }
            .semantics { stateDescription = "${index + 1} of $count" }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.DragIndicator,
            contentDescription = "Drag to move",
            modifier = Modifier
                .size(48.dp)
                .padding(12.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectDragGestures(onDragEnd = { drag = 0f }, onDragCancel = { drag = 0f }) { change, amount ->
                        change.consume()
                        drag += amount.y
                        // Past half a row the row swaps with its neighbour; the offset is kept relative to its new place.
                        val steps = (drag / height).roundToInt()
                        val to = (current + steps).coerceIn(0, count - 1)
                        if (to != current) {
                            drag -= (to - current) * height
                            moveNow(to)
                        }
                    }
                },
        )
        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.secondary)
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp).weight(1f))
        IconButton(onClick = { moveTo(index - 1) }, enabled = index > 0) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up") }
        IconButton(onClick = { moveTo(index + 1) }, enabled = index < count - 1) { Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down") }
    }
}

private const val FAVOURITES = "favourites"
private const val STORAGE = "storage"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RootRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onDrop: DropTarget? = null,
    /** On a device that isn't connected (todo §11.4). */
    dimmed: Boolean = false,
    /** A button at the end of the row (⏏ on drives). */
    action: (@Composable () -> Unit)? = null,
    extra: @Composable () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) DIMMED else 1f)
            .padding(horizontal = 12.dp)
            .dropTarget(onDrop, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.secondary)
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            extra()
        }
        action?.invoke()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BigFolderTile(path: String, name: String, subtitle: String, onClick: () -> Unit, onLongClick: (() -> Unit)?, onDrop: DropTarget?, dimmed: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    // The same cheap-first collage as folder tiles (README §4.1, §7.2).
    val thumbs = LocalThumbnails.current
    val sizePx = with(LocalDensity.current) { IntSize(152.dp.roundToPx(), 96.dp.roundToPx()) }
    var stills by remember(path) { mutableStateOf<List<Still<ImageBitmap>>>(emptyList()) }
    LaunchedEffect(path) {
        try {
            thumbs.load(FileEntry(path, name, MediaType.FOLDER, 0, 0), sizePx.width, sizePx.height).collect { t ->
                if (t is Thumb.Folder) stills = t.groups[0] ?: thumbs.loadFolderGroup(t, 0, sizePx.width, sizePx.height)
            }
        } catch (e: ThumbnailSource.DecodeFailed) {
            // Unreadable folder: plain icon.
        }
    }
    Column(
        Modifier
            .width(168.dp)
            .alpha(if (dimmed) DIMMED else 1f)
            .dropTarget(onDrop, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .then(if (focused) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.fillMaxSize(), tint = MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f))
            Collage(stills)
        }
        Text(middleEllipsis(name, 24), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
