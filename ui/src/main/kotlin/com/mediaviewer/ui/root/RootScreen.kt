package com.mediaviewer.ui.root

import com.mediaviewer.ui.common.ConfirmDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.ui.browser.OperationsBar
import com.mediaviewer.domain.HomeOrder
import com.mediaviewer.data.UiMessage
import com.mediaviewer.domain.TextFormat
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.IntSize
import com.mediaviewer.data.fs.RecentFilesSource
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.aws.AwsRules
import com.mediaviewer.data.aws.AwsSignIn
import com.mediaviewer.data.aws.AwsSsh
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerMounts
import com.mediaviewer.data.docker.DockerRules
import com.mediaviewer.data.ssh.HostRow
import com.mediaviewer.data.ssh.HostRows
import com.mediaviewer.data.ssh.RemoteHost
import com.mediaviewer.ui.theme.hostColor
import kotlinx.coroutines.flow.MutableStateFlow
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
import com.mediaviewer.ui.common.middleEllipsis
import com.mediaviewer.ui.common.volumeIcon
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * README §4 "Root": connected devices, recent folders, favourites and storage volumes. No back tile.
 * The sections come in the order put by hand and leave out the hidden ones (spec §5.2). [inPanel]:
 * the narrow panel beside a folder, where recent folders are a column instead of a row of tiles.
 */
@Composable
fun RootScreen(vm: AppViewModel, inPanel: Boolean = false) {
    val volumes by vm.volumes.collectAsState()
    val recent by vm.settingsStore.recent.collectAsState()
    val settings by vm.settings.collectAsState()
    val devices by vm.devices.collectAsState()
    val hosts by (vm.remoteHosts?.hosts ?: remember { MutableStateFlow(emptyList<RemoteHost>()) }).collectAsState()
    val hostHues by vm.hostHues.collectAsState()
    val dockerHosts by (vm.docker?.hosts ?: remember { MutableStateFlow(emptyList<DockerHost>()) }).collectAsState()
    val aws by (vm.aws?.accounts ?: remember { MutableStateFlow(AwsAccounts()) }).collectAsState()
    val awsHues by vm.awsHues.collectAsState()
    // Mounted and answering: SSH hosts by alias, containers by their DockerMounts name.
    val connected by (vm.remoteHosts?.connected ?: remember { MutableStateFlow(emptySet<String>()) }).collectAsState()
    val homeOrders by vm.settingsStore.homeOrders.collectAsState()
    // What is being put in order (spec §5.2): FAVOURITES, STORAGE or the sections themselves, or none.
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
    val sectionOrder = HomeOrder.apply(homeOrders[HomeOrder.SECTIONS_KEY], vm.homeSections)
    // Hosts as the SSH section lists them; unreachable ones are hidden unless asked for.
    val shownHosts = hosts.map { it to HostRows.of(it, settings.showUnavailableHosts) }.filter { it.second != HostRow.HIDDEN }
    // Docker hosts with running containers (spec §5.2 item 9); why the others aren't here is in Settings.
    val shownDocker = DockerRules.shown(dockerHosts, hosts.map { it.alias })
    // Profiles with valid credentials and running instances, and SSO profiles to sign in to (spec §5.2 item 10); the rest is in Settings.
    val awsShown = AwsRules.withInstances(aws)
    val awsSignIns = AwsRules.toSignIn(aws)
    // A section with nothing in it is left out everywhere: the list, Arrange sections, Move up / down and Show …
    fun hasContent(id: String): Boolean = when (id) {
        HomeOrder.DEVICES -> devices.isNotEmpty()
        HomeOrder.LISTENING -> books.isNotEmpty()
        HomeOrder.RECENT_FILES -> recentFiles?.groups.orEmpty().isNotEmpty()
        HomeOrder.RECENT -> recent.isNotEmpty()
        HomeOrder.FAVOURITES -> settings.favourites.isNotEmpty()
        HomeOrder.STORAGE -> volumes.any { !it.remoteHost }
        HomeOrder.SSH -> shownHosts.isNotEmpty()
        HomeOrder.DOCKER -> shownDocker.isNotEmpty()
        HomeOrder.INSTANCES -> awsShown.isNotEmpty() || awsSignIns.isNotEmpty()
        else -> true
    }
    val withContent = sectionOrder.filter(::hasContent)
    val shownSections = withContent.filter { it !in settings.homeHidden }
    // Moves count only the sections on screen; empty and hidden ones keep their place.
    val skipped = settings.homeHidden + (sectionOrder - withContent.toSet())
    fun moveSection(id: String, to: Int) {
        if (to !in shownSections.indices) return
        vm.settingsStore.setHomeOrder(HomeOrder.SECTIONS_KEY, HomeOrder.moveShown(sectionOrder, skipped, id, to))
    }
    fun hideSection(id: String) {
        vm.settingsStore.update { it.copy(homeHidden = it.homeHidden + id) }
        val unhide = { vm.settingsStore.update { it.copy(homeHidden = it.homeHidden - id) } }
        vm.errors.message(UiMessage("${homeSectionName(id)} hidden · Settings › Home screen shows it again", actionLabel = "Undo", durationMs = 6000, onAction = unhide))
    }
    @Composable
    fun Title(id: String, arrangeItems: Int = 0) {
        val at = shownSections.indexOf(id)
        SectionTitle(
            homeSectionName(id), at, shownSections.size,
            arrangingItems = arranging == id, canArrangeItems = arrangeItems > 1,
            onArrangeItems = { arranging = if (it) id else null },
            onMove = { to -> moveSection(id, to) },
            onArrangeSections = { arranging = HomeOrder.SECTIONS_KEY },
            onHide = { hideSection(id) },
            hidden = withContent.filter { it in settings.homeHidden }.map { homeSectionName(it) to { vm.settingsStore.update { s -> s.copy(homeHidden = s.homeHidden - it) } } },
        )
    }
    LaunchedEffect(Unit) {
        vm.refreshVolumes()
        vm.mtp.refresh()
        vm.refreshHosts()
        vm.refreshDocker()
        vm.refreshAws(false)
    }
    // docker events keep the containers current while the home screen shows, here or as the panel beside a folder.
    DisposableEffect(Unit) {
        val watch = vm.docker?.watch()
        onDispose { watch?.close() }
    }
    val pad = WindowInsets.safeDrawing.asPaddingValues()
    // Recent folders and favourites on a camera or phone (todo §11.4): dimmed while it is unplugged.
    val ready = devices.filter { it.state == MtpDeviceAccess.State.READY }.mapNotNullTo(HashSet()) { it.key }
    // And on an SSH host or in a container (spec §5.2 items 8, 9): dimmed while it isn't mounted or doesn't answer.
    fun absent(path: String) = MtpPaths.deviceOf(path)?.let { it !in ready } == true || vm.hostOf(path)?.let { it !in connected } == true
    val platform = LocalUiPlatform.current
    fun recentMenu(path: String, focus: String?) = listOf(
        "Open" to { vm.openRemembered(path, focus = focus) },
        "Copy path" to { platform.copyPath(path) },
        (if (path in settings.favourites) "Remove from favourites" else "Add to favourites") to { vm.toggleFavourite(path) },
        "Remove from recent" to { vm.removeRecent(path) },
    )
    fun where(path: String, parent: String): String {
        vm.hostOf(path)?.let { alias ->
            val inHome = parent.removePrefix(vm.remoteHosts!!.folderOf(alias)).trimStart('/')
            return "${DockerMounts.label(alias)}:$inHome" + if (absent(path)) " · not connected" else ""
        }
        return if (MtpPaths.isMtp(path)) (vm.mtp.nameOf(path) ?: "Device") + (if (absent(path)) " · not connected" else "") else parent
    }

    val operations by FileOperations.ops.collectAsState()
    // The bar under the list, not over it: its open list pushes the last rows up instead of covering them.
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var listH by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    // The title and its buttons stay on top; only the sections under them scroll.
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Media Viewer", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = { vm.showOverlay(Overlay.SEARCH) }) { Icon(Icons.Rounded.Search, contentDescription = "Search files") }
        IconButton(onClick = { vm.showOverlay(Overlay.SETTINGS) }) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
    }
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().onSizeChanged {
            val shrunk = listH - it.height
            listH = it.height
            if (shrunk > 0 && operations.isNotEmpty()) scope.launch { list.scrollBy(shrunk.toFloat()) }
        },
        state = list,
        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp + if (operations.isEmpty() || inPanel) pad.calculateBottomPadding() + LocalMiniPlayerHeight.current else 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (arranging == HomeOrder.SECTIONS_KEY) {
            item {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SectionTitle("Sections") }
                    TextButton(onClick = { arranging = null }) { Text("Done") }
                }
            }
            itemsIndexed(shownSections, key = { _, id -> "s:$id" }) { i, id ->
                ArrangeRow(homeSectionIcon(id), homeSectionName(id), i, shownSections.size) { to -> moveSection(id, to) }
            }
            return@LazyColumn
        }
        for (section in shownSections) when (section) {
            // Cameras and phones over USB (todo §9.2): shown only while one is connected, first by
            // default, since plugging one in is usually why the home screen is open.
            HomeOrder.DEVICES -> if (devices.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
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
            HomeOrder.LISTENING -> if (books.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
                item(key = "listening") { ContinueListeningRow(vm, books, now) }
            }
            HomeOrder.RECENT_FILES -> {
                val groups = recentFiles?.groups.orEmpty()
                if (groups.isNotEmpty()) {
                    item(key = "t:$section") { Title(section) }
                    item(key = "recent_files") {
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
            }
            HomeOrder.RECENT -> if (recent.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
                val shown = recent.take(settings.recentCount)
                if (inPanel) {
                    items(shown, key = { "p:" + it.path }) { r ->
                        val name = r.path.substringAfterLast('/').ifEmpty { r.path }
                        RootRow(
                            Icons.Rounded.Folder, name, where(r.path, r.path.substringBeforeLast('/')),
                            onClick = { vm.openRemembered(r.path, focus = r.lastViewed) }, onLongClick = { vm.removeRecent(r.path) },
                            onDrop = dropInto(vm, r.path), dimmed = absent(r.path),
                            leading = { FolderPreview(r.path, name, Icons.Rounded.Folder) },
                            menu = recentMenu(r.path, r.lastViewed),
                        )
                    }
                } else {
                    item(key = "recent") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(shown, key = { it.path }) { r ->
                                BigFolderTile(
                                    path = r.path,
                                    name = r.path.substringAfterLast('/').ifEmpty { r.path },
                                    subtitle = where(r.path, r.path.substringBeforeLast('/')),
                                    onClick = { vm.openRemembered(r.path, focus = r.lastViewed) },
                                    onLongClick = { vm.removeRecent(r.path) },
                                    onDrop = dropInto(vm, r.path),
                                    dimmed = absent(r.path),
                                    menu = recentMenu(r.path, r.lastViewed),
                                )
                            }
                        }
                    }
                }
            }
            HomeOrder.FAVOURITES -> if (settings.favourites.isNotEmpty()) {
                val order = HomeOrder.apply(homeOrders[FAVOURITES], settings.favourites.sorted())
                item(key = "t:$section") { Title(section, order.size) }
                itemsIndexed(order, key = { _, p -> "f:$p" }) { i, p ->
                    if (arranging == FAVOURITES) {
                        ArrangeRow(Icons.Rounded.Star, p.substringAfterLast('/'), i, order.size) { to -> move(FAVOURITES, order, i, to) }
                    } else {
                        RootRow(
                            Icons.Rounded.Star, p.substringAfterLast('/'), where(p, p),
                            onClick = { vm.openRemembered(p) }, onLongClick = { vm.toggleFavourite(p) }, onDrop = dropInto(vm, p), dimmed = absent(p),
                            leading = if (inPanel) ({ FolderPreview(p, p.substringAfterLast('/'), Icons.Rounded.Star) }) else null,
                            menu = listOf(
                                "Open" to { vm.openRemembered(p) },
                                "Copy path" to { platform.copyPath(p) },
                                "Remove from favourites" to { vm.toggleFavourite(p) },
                            ),
                        )
                    }
                }
            }
            HomeOrder.STORAGE -> {
                // Mounted SSH hosts are volumes too, for the location bar and Up; their own section lists them.
                val drives = volumes.filter { !it.remoteHost }
                val byPath = drives.associateBy { it.path }
                val storage = HomeOrder.apply(homeOrders[STORAGE], drives.map { it.path }).mapNotNull(byPath::get)
                item(key = "t:$section") { Title(section, storage.size) }
                itemsIndexed(storage, key = { _, v -> "v:" + v.path }) { i, v ->
                    if (arranging == STORAGE) {
                        ArrangeRow(volumeIcon(v), v.label, i, storage.size) { to -> move(STORAGE, storage.map { it.path }, i, to) }
                    } else {
                        if (!v.mounted) {
                            RootRow(volumeIcon(v), v.label, "Not mounted · ${TextFormat.size(v.totalBytes)}", onClick = { vm.mountAndOpen(v) })
                        } else {
                            RootRow(
                                volumeIcon(v), v.label, v.path, onClick = { vm.openFolder(v.path) }, onDrop = dropInto(vm, v.path),
                                menu = listOfNotNull(
                                    "Open" to { vm.openFolder(v.path) },
                                    "Copy path" to { platform.copyPath(v.path) },
                                    if (vm.canUnmount(v)) (if (v.ejectable) "Eject" else "Unmount") to { vm.unmount(v) } else null,
                                ),
                                action = if (vm.canUnmount(v)) ({
                                    TipIconButton(if (v.ejectable) "Eject ${v.label}" else "Unmount ${v.label}", onClick = { vm.unmount(v) }) {
                                        Icon(Icons.Rounded.Eject, contentDescription = null)
                                    }
                                }) else null,
                            ) { SpaceBar(v) }
                        }
                    }
                }
            }
            // The Host entries of the SSH client configuration (spec §5.2 item 8); a tap mounts the host and opens its home folder.
            // Unreachable hosts are hidden, or dimmed and not tappable with *Show unavailable hosts*.
            HomeOrder.SSH -> if (shownHosts.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
                items(shownHosts, key = { "h:" + it.first.alias }) { (h, row) ->
                    val state = when {
                        row == HostRow.DIMMED -> "${h.address} · not reachable"
                        !h.mounted -> h.address
                        !h.responding -> "${h.address} · not responding"
                        else -> "${h.address} · connected"
                    }
                    val tint = hostColor(hostHues[h.alias])
                    // Also for a host that doesn't answer: a terminal is where to find out why.
                    val copyCommand = {
                        val cmd = vm.remoteHosts!!.sshCommand(h.alias)
                        platform.copyPath(cmd)
                        vm.errors.message(UiMessage("Copied: $cmd"))
                    }
                    val copyButton: @Composable () -> Unit = {
                        TipIconButton("Copy SSH command", onClick = copyCommand) { Icon(Icons.Rounded.Terminal, contentDescription = null) }
                    }
                    if (row == HostRow.DIMMED) {
                        RootRow(
                            Icons.Rounded.Dns, h.alias, state, onClick = {}, dimmed = true,
                            leading = { Icon(Icons.Rounded.Dns, contentDescription = null, tint = tint) },
                            menu = listOf("Copy SSH command" to copyCommand),
                            action = copyButton,
                        )
                        return@items
                    }
                    RootRow(
                        Icons.Rounded.Dns, h.alias, state, onClick = { vm.openHost(h.alias) },
                        leading = { Icon(Icons.Rounded.Dns, contentDescription = null, tint = tint) },
                        onDrop = if (h.mounted && h.responding) dropInto(vm, vm.remoteHosts!!.folderOf(h.alias)) else null,
                        menu = listOfNotNull(
                            "Open" to { vm.openHost(h.alias) },
                            "Copy SSH command" to copyCommand,
                            if (h.mounted) "Disconnect" to { vm.disconnectHost(h.alias) } else null,
                        ),
                        action = {
                            Row {
                                copyButton()
                                if (h.mounted) {
                                    TipIconButton("Disconnect ${h.alias}", onClick = { vm.disconnectHost(h.alias) }) {
                                        Icon(Icons.Rounded.Eject, contentDescription = null)
                                    }
                                }
                            }
                        },
                    )
                }
            }
            // One group per Docker host, this computer first, one row per container with a shell, stat and dd; a tap mounts it and opens its /.
            HomeOrder.DOCKER -> if (shownDocker.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
                for (d in shownDocker) {
                    val hostKey = d.alias ?: ""
                    item(key = "dh:$hostKey") {
                        Text(
                            d.alias ?: "This computer",
                            style = MaterialTheme.typography.labelLarge,
                            color = d.alias?.let { hostColor(hostHues[it]) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 24.dp, top = 4.dp),
                        )
                    }
                    items(d.containers, key = { "dc:$hostKey:" + it.id }) { c ->
                        // This computer stays neutral; an SSH host's containers take its colour.
                        val tint = d.alias?.let { hostColor(hostHues[it]) }
                        val mount = DockerMounts.name(d.alias, c.name)
                        val mounted = mount in connected
                        RootRow(
                            Icons.Rounded.Inventory2, c.name, if (mounted) "${c.image} · connected" else c.image,
                            onClick = { vm.openContainer(d.alias, c.name) },
                            onDrop = if (mounted) dropInto(vm, vm.remoteHosts!!.folderOf(mount)) else null,
                            leading = if (tint != null) ({ Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(36.dp), tint = tint) }) else null,
                            menu = listOfNotNull(
                                "Open" to { vm.openContainer(d.alias, c.name) },
                                if (mounted) "Disconnect" to { vm.disconnectHost(mount) } else null,
                            ),
                            action = if (mounted) ({
                                TipIconButton("Disconnect ${c.name}", onClick = { vm.disconnectHost(mount) }) {
                                    Icon(Icons.Rounded.Eject, contentDescription = null)
                                }
                            }) else null,
                        )
                    }
                }
            }
            // Sign-in rows for expired SSO sessions, then one group per profile (when there are several), one row per running instance.
            HomeOrder.INSTANCES -> if (awsShown.isNotEmpty() || awsSignIns.isNotEmpty()) {
                item(key = "t:$section") { Title(section) }
                items(awsSignIns, key = { "as:$it" }) { profile -> AwsSignInRow(vm, profile, aws.signIns[profile]) }
                for (p in awsShown) {
                    val tint = p.account?.let { hostColor(awsHues[it]) }
                    if (awsShown.size > 1) item(key = "ap:${p.name}") {
                        Text(
                            p.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 24.dp, top = 4.dp),
                        )
                    }
                    items(p.instances, key = { "ai:${p.name}:${it.id}" }) { i ->
                        val entry = vm.sshEntryFor(i)
                        val cmd = AwsSsh.command(i)
                        val copyCommand: (() -> Unit)? = cmd?.let { c ->
                            {
                                platform.copyPath(c)
                                vm.errors.message(UiMessage("Copied: $c"))
                            }
                        }
                        val refresh = { vm.refreshAws(true) }
                        RootRow(
                            Icons.Rounded.Cloud, i.label,
                            if (entry != null) "${i.id} · SSH: $entry" else listOfNotNull(i.id, i.publicIp ?: i.privateIp).joinToString(" · "),
                            onClick = { if (entry != null) vm.openInstance(i) else copyCommand?.invoke() },
                            leading = { Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(36.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
                            menu = if (entry != null) listOf("Open" to { vm.openInstance(i) }, "Refresh" to refresh)
                            else listOfNotNull(copyCommand?.let { "Copy SSH command" to it }, "Refresh" to refresh),
                            action = if (entry == null && copyCommand != null) ({
                                TipIconButton("Copy SSH command", onClick = copyCommand) { Icon(Icons.Rounded.Terminal, contentDescription = null) }
                            }) else null,
                        )
                    }
                }
            }
        }
        if (vm.services.trashPlace != null && arranging == null) {
            item(key = "trash") {
                RootRow(Icons.Rounded.Delete, "Trash", "Deleted here, in Files or in Dolphin", onClick = vm::openTrash)
            }
        }
    }
    // Beside the folder view, the folder's own status line shows them.
    if (!inPanel) {
        OperationsBar(
            operations,
            Modifier
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerHeight.current)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
    }
    }
}

/**
 * *Sign in to <profile>* for an SSO profile whose session expired (spec §5.2 item 10): a tap runs `aws sso login`, which opens
 * the AWS sign-in page in the browser; while it runs the row shows the page and the code, to open by hand, and Cancel.
 */
@Composable
private fun AwsSignInRow(vm: AppViewModel, profile: String, s: AwsSignIn?) {
    val platform = LocalUiPlatform.current
    val uri = LocalUriHandler.current
    val subtitle = when {
        s == null -> "SSO session expired: opens the AWS sign-in page in the browser"
        s.error != null -> "Sign-in failed: ${s.error}"
        s.url == null -> "Starting the sign-in…"
        else -> "Confirm in the browser: ${s.url}" + (s.code?.let { " · code $it" } ?: "")
    }
    val running = s != null && s.error == null
    RootRow(
        Icons.Rounded.Lock, "Sign in to $profile", subtitle,
        onClick = { if (running) s?.url?.let { uri.openUri(it) } else vm.signInAws(profile) },
        menu = listOfNotNull(
            if (running) null else "Sign in" to { vm.signInAws(profile) },
            s?.url?.let { u -> "Copy link" to { platform.copyPath(u) } },
            s?.code?.let { c -> "Copy code" to { platform.copyPath(c) } },
            if (running) "Cancel" to { vm.cancelAwsSignIn(profile) } else null,
        ),
        action = if (running) ({
            Row {
                s?.url?.let { u ->
                    TipIconButton("Copy link", onClick = { platform.copyPath(u) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = null) }
                }
                TipIconButton("Cancel", onClick = { vm.cancelAwsSignIn(profile) }) { Icon(Icons.Rounded.Close, contentDescription = null) }
            }
        }) else null,
    )
}

/** A home screen section's title, here and in Settings. */
fun homeSectionName(id: String): String = when (id) {
    HomeOrder.DEVICES -> "Devices"
    HomeOrder.LISTENING -> "Continue listening"
    HomeOrder.RECENT_FILES -> "Recent files"
    HomeOrder.RECENT -> "Recent"
    HomeOrder.FAVOURITES -> "Favourites"
    HomeOrder.STORAGE -> "Storage"
    HomeOrder.SSH -> "SSH"
    HomeOrder.DOCKER -> "Docker"
    HomeOrder.INSTANCES -> "Instances"
    else -> id
}

private fun homeSectionIcon(id: String): ImageVector = when (id) {
    HomeOrder.DEVICES -> Icons.Rounded.PhotoCamera
    HomeOrder.LISTENING -> Icons.Rounded.Headphones
    HomeOrder.RECENT_FILES -> Icons.Rounded.Schedule
    HomeOrder.RECENT -> Icons.Rounded.History
    HomeOrder.FAVOURITES -> Icons.Rounded.Star
    HomeOrder.SSH -> Icons.Rounded.Dns
    HomeOrder.DOCKER -> Icons.Rounded.Inventory2
    HomeOrder.INSTANCES -> Icons.Rounded.Cloud
    else -> Icons.Rounded.Storage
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
        "${TextFormat.size(v.freeBytes)} free of ${TextFormat.size(v.totalBytes)}",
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

/**
 * A section's title with its menu (spec §5.2): move the section up or down, put all of them in
 * order, or hide it. Sections whose rows can be put in order also have *Arrange* / *Done*.
 * Below a line, *Show …* for each hidden section, so one can come back without Settings.
 */
@Composable
private fun SectionTitle(
    text: String,
    index: Int,
    count: Int,
    arrangingItems: Boolean,
    canArrangeItems: Boolean,
    onArrangeItems: (Boolean) -> Unit,
    onMove: (Int) -> Unit,
    onArrangeSections: () -> Unit,
    onHide: () -> Unit,
    /** The hidden sections' names, in the section order, and what shows each again. */
    hidden: List<Pair<String, () -> Unit>> = emptyList(),
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionTitle(text) }
        if (arrangingItems) TextButton(onClick = { onArrangeItems(false) }) { Text("Done") }
        Box {
            TipIconButton("$text: options", onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = null) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (index > 0) DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; onMove(index - 1) })
                if (index < count - 1) DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; onMove(index + 1) })
                if (canArrangeItems && !arrangingItems) DropdownMenuItem(text = { Text("Arrange") }, onClick = { menu = false; onArrangeItems(true) })
                if (count > 1) DropdownMenuItem(text = { Text("Arrange sections") }, onClick = { menu = false; onArrangeSections() })
                DropdownMenuItem(text = { Text("Hide") }, onClick = { menu = false; onHide() })
                if (hidden.isNotEmpty()) HorizontalDivider()
                hidden.forEach { (name, show) ->
                    DropdownMenuItem(text = { Text("Show $name") }, onClick = { menu = false; show() })
                }
            }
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

private const val FAVOURITES = HomeOrder.FAVOURITES
private const val STORAGE = HomeOrder.STORAGE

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
    /** Drawn in place of [icon], same height. */
    leading: (@Composable () -> Unit)? = null,
    /** The right-click menu: labels and actions. */
    menu: List<Pair<String, () -> Unit>> = emptyList(),
    extra: @Composable () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box(Modifier.rightClick(menu.isNotEmpty()) { menuAt = it }) {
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
            if (leading != null) leading() else Icon(icon, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.secondary)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                extra()
            }
            action?.invoke()
        }
        RowMenu(menu, menuAt) { menuAt = null }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BigFolderTile(
    path: String, name: String, subtitle: String, onClick: () -> Unit, onLongClick: (() -> Unit)?, onDrop: DropTarget?,
    dimmed: Boolean = false, menu: List<Pair<String, () -> Unit>> = emptyList(),
) {
    var focused by remember { mutableStateOf(false) }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    val stills = folderStills(path, name, 152.dp, 96.dp)
    Box(Modifier.rightClick(menu.isNotEmpty()) { menuAt = it }) {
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
        RowMenu(menu, menuAt) { menuAt = null }
    }
}

/** A mouse right-click, at its position in the element. */
private fun Modifier.rightClick(enabled: Boolean, onClick: (Offset) -> Unit): Modifier = if (!enabled) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.type != PointerEventType.Press || !ev.buttons.isSecondaryPressed) continue
            val ch = ev.changes.firstOrNull { it.type == PointerType.Mouse && it.pressed } ?: continue
            ch.consume()
            onClick(ch.position)
        }
    }
}

/** The right-click menu of a home row or tile, opened where the click was (todo §14, side panel). */
@Composable
private fun RowMenu(items: List<Pair<String, () -> Unit>>, at: Offset?, onDismiss: () -> Unit) {
    if (at == null || items.isEmpty()) return
    Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }) {
        DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
            for ((label, action) in items) DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        }
    }
}

/** The same cheap-first stills as folder tiles (README §4.1, §7.2), empty while loading and for unreadable folders. */
@Composable
private fun folderStills(path: String, name: String, width: Dp, height: Dp): List<Still<ImageBitmap>> {
    val thumbs = LocalThumbnails.current
    val sizePx = with(LocalDensity.current) { IntSize(width.roundToPx(), height.roundToPx()) }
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
    return stills
}

/**
 * A folder's preview small enough for a row of the side panel: [icon] until stills load, then one
 * picture, or four in a 2×2 grid. The tiles' tilted collage doesn't read at this size.
 */
@Composable
private fun FolderPreview(path: String, name: String, icon: ImageVector) {
    val stills = folderStills(path, name, PREVIEW_W, PREVIEW_H)
    Box(
        Modifier.size(PREVIEW_W, PREVIEW_H).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        when {
            stills.isEmpty() -> Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = MaterialTheme.colorScheme.secondary)
            stills.size < 4 -> Image(stills[0].image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                for (row in 0..1) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    for (col in 0..1) {
                        Image(stills[row * 2 + col].image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

private val PREVIEW_W = 56.dp
private val PREVIEW_H = 40.dp

/** An unknown host key before the first connection to an SSH host (spec §5.2 item 8): its fingerprint, asked once. */
@Composable
fun HostKeyDialog(vm: AppViewModel) {
    val q = vm.hostKey.collectAsState().value ?: return
    // Cancel has the focus: a stray Enter mustn't trust a key nobody compared.
    ConfirmDialog(
        title = "Connect to ${q.alias}?",
        text = "This computer hasn't connected to ${q.address} before. Its ${q.type} host key fingerprint is\n\n${q.fingerprint}\n\n" +
            "Compare it with the one the host's owner gives you. Connecting adds the key to known_hosts, so this isn't asked again.",
        confirm = "Connect",
        onConfirm = { vm.answerHostKey(true) },
        onDismiss = { vm.answerHostKey(false) },
        focusConfirm = false,
    )
}
