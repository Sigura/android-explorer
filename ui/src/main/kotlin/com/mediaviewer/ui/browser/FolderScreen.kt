package com.mediaviewer.ui.browser

import com.mediaviewer.ui.common.ConfirmDialog
import com.mediaviewer.ui.theme.HostTint
import com.mediaviewer.data.thumbs.Heavy
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.TileSpacing
import com.mediaviewer.ui.common.LocalOtherApps
import com.mediaviewer.ui.common.canPrint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.history.FolderHistory
import com.mediaviewer.data.history.LECTURE_AUTO
import com.mediaviewer.data.history.LECTURE_NO
import com.mediaviewer.data.history.LECTURE_YES
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.Book
import com.mediaviewer.domain.BookKind
import com.mediaviewer.domain.FileSearch
import com.mediaviewer.domain.ListenStatus
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.SortBy
import com.mediaviewer.data.fs.FolderSizes
import com.mediaviewer.data.fs.GitMark
import com.mediaviewer.data.fs.GitMarks
import com.mediaviewer.domain.SortSpec
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.playback.NowPlaying
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.Overlay
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.common.StepSlider
import com.mediaviewer.ui.common.stepIn
import com.mediaviewer.ui.playback.LocalMiniPlayerHeight
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.common.topInset
import com.mediaviewer.ui.common.volumeIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.regex.PatternSyntaxException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.settings.PinnedFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.TrashPaths
import com.mediaviewer.data.ssh.HostPaths
import androidx.compose.material.icons.rounded.DeleteForever

const val BACK_KEY = ".."

/** Grid densities for pinch, `Ctrl` + wheel and `+`/`-` (README §4.5). */
val TILE_STEPS = intArrayOf(72, 90, 110, 130, 160, 200, 240, 300, 380, 480)

fun stepTile(current: Int, dir: Int): Int = stepIn(TILE_STEPS, current, dir)

/**
 * Automatic thumbnail size (README §2, "Folder view"): about 3 columns on a phone, 4–5 on small tablets and
 * one column per ~200 dp on wide windows (DeX, Chromebooks, large tablets), snapped to a step.
 */
fun autoTileDp(width: Dp, tv: Boolean): Int {
    val w = width.value
    val columns = when {
        tv -> 5f
        w < 480f -> 3f
        w < 720f -> 4f
        w < 1000f -> 5f
        else -> w / 200f
    }
    return TILE_STEPS.minBy { abs(it - w / columns) }
}

/** The folder view; a folder on an SSH host is tinted with the host's colour (spec §5.2 item 8), local ones stay neutral. */
@Composable
fun FolderScreen(vm: AppViewModel, listing: FolderListing) {
    val hues by vm.hostHues.collectAsState()
    HostTint(vm.hostOf(listing.path) != null, vm.hostHueOf(hues, listing.path)) { FolderView(vm, listing) }
}

@OptIn(FlowPreview::class, ExperimentalFoundationApi::class)
@Composable
private fun FolderView(vm: AppViewModel, listing: FolderListing) {
    val settings by vm.settings.collectAsState()
    val listed by listing.entries.collectAsState()
    // Dolphin's filter bar (Ctrl + I, or typing): plain text or a regular expression, matched off the UI thread.
    // A filter pinned here (owner, 2027-01-01) is back whenever the folder opens, for a day or until unpinned.
    val pin = remember(listing.path) { settings.pinnedFilter?.takeIf { it.appliesTo(listing.path, System.currentTimeMillis()) } }
    var filter by remember(listing.path) { mutableStateOf(vm.takeReloadFilter(listing.path)?.takeIf { it.isNotEmpty() } ?: pin?.text.orEmpty()) }
    var filterRegex by remember { mutableStateOf(false) }
    LaunchedEffect(listing.path) { if (pin != null) filterRegex = pin.regex }
    var filterBar by remember(listing.path) { mutableStateOf(pin != null) }
    val pinnedHere = settings.pinnedFilter?.appliesTo(listing.path, System.currentTimeMillis()) == true
    // A pinned filter follows its edits; the pin keeps its end.
    LaunchedEffect(filter, filterRegex) {
        val p = vm.settings.value.pinnedFilter ?: return@LaunchedEffect
        if (!p.appliesTo(listing.path, System.currentTimeMillis()) || filter.isEmpty() || (p.text == filter && p.regex == filterRegex)) return@LaunchedEffect
        vm.settingsStore.update { it.copy(pinnedFilter = p.copy(text = filter, regex = filterRegex)) }
    }
    var filterFocus by remember { mutableIntStateOf(0) }
    // Typing in the grid filters and leaves the focus there, so its keys (Ctrl + A, Del, Esc) keep working
    // (owner, 2027-01-01); only Ctrl + I, the filter button and a click put it in the field.
    var filterFieldAsked by remember { mutableStateOf(false) }
    var filterFieldFocused by remember { mutableStateOf(false) }
    val pattern = remember(filter, filterRegex) {
        try {
            Result.success(FileSearch.contentRegex(filter, filterRegex, matchCase = false, wholeWord = false))
        } catch (e: PatternSyntaxException) {
            Result.failure(e)
        }
    }
    val filterError = pattern.exceptionOrNull()?.let { (it as PatternSyntaxException).description }
    // A bad expression keeps the last result; the field says why.
    val filtered by produceState<List<FileEntry>?>(null, listed, pattern) {
        if (pattern.isFailure) return@produceState
        val re = pattern.getOrNull()
        value = if (re == null) null else withContext(Dispatchers.Default) { FileSearch.keepNames(listed, re) }
    }
    val filtering = filter.isNotEmpty()
    val found = if (filtering) filtered ?: listed else listed
    val status by listing.status.collectAsState()
    val focusTarget by vm.focusTarget.collectAsState()
    val volumes by vm.volumes.collectAsState()
    val devices by vm.devices.collectAsState()
    // In an archive (todo §14.1) files are unpacked before they open, as device files are fetched, and nothing can be made there.
    val inArchive = remember(listing.path) { Archives.isKnown(listing.path) }
    // The system trash (owner, 2027-01-01): read-only as a device folder is; items go back or go for good.
    val inTrash = TrashPaths.isTrash(listing.path)
    val remote = MtpPaths.isMtp(listing.path) || inArchive || inTrash
    // An AWS bucket (spec §5.2 item 10) S3 refused a change in: S3's reason; nothing is made, dropped, renamed, moved or deleted there.
    val awsAccounts by vm.awsUi.accounts.collectAsState()
    val bucketReadOnly = awsAccounts.readOnlyReason(vm.hostOf(listing.path))
    val readOnlyBucket = bucketReadOnly != null
    // Archives other than RAR take new, pasted, dropped, renamed and deleted entries (todo §14.12).
    val archiveWritable by produceState(false, listing.path) { if (inArchive) value = withContext(Dispatchers.IO) { Archives.isWritable(listing.path) } }
    // Where files can be made and dropped: any local folder, or an archive that can be written.
    val writable = (!remote || archiveWritable) && !readOnlyBucket
    // Recent files (todo §12.1): real files from many folders, so nothing is made or dropped here.
    val inRecent = RecentPaths.isRecent(listing.path)
    // Settings → Performance: Off everywhere, or Auto on a drive or SSH host that reads slowly (HeavyWork).
    val canCount = vm.thumbnails.allows(Heavy.DISK_USAGE, listing.path)
    val realFolder = remember(listing.path, found) { if (inRecent) vm.recentFiles.realFolder(listing.path) else null }
    // Books play from their own folder; a recent folder plays the files it lists (todo §12).
    // New files, paste and drops: a recent source folder's go into its real folder; a group has none.
    val makeIn = when {
        inTrash || readOnlyBucket -> null
        inArchive -> listing.path.takeIf { archiveWritable }
        inRecent -> realFolder
        else -> listing.path
    }
    val bookFolder = if (inTrash) null else if (!inRecent) listing.path else remember(realFolder, found) { realFolder?.takeIf { r -> found.all { File(it.path).parent == r } } }
    val folderSort by vm.folderSort.collectAsState()
    // Disk usage (owner, 2026-12-29): only where there are real folders to count.
    val disk = vm.diskUsage && !remote && !inRecent && canCount
    val sort = if (disk) folderSort.copy(by = SortBy.SIZE, descending = true) else folderSort
    LaunchedEffect(disk, listing.path) { if (disk) withContext(Dispatchers.IO) { FolderSizes.shared.show(listing.path) } }
    val usage = diskUsage(found, on = disk)
    // Biggest first while counting goes on; the arrows, ranges and the grid all follow this order.
    val entries = usage?.order ?: found
    // Git marks (owner, 2027-01-02): in this computer's folders only, not on devices, hosts, in archives or recent files.
    // Read again whenever the listing changes, so a file deleted by hand takes its mark with it; not when the filter
    // does, as the marks are of the whole folder.
    val gitMarks by produceState(emptyMap<String, GitMark>(), listing.path, listed) {
        val git = vm.services.git ?: return@produceState
        if (remote || inRecent || vm.hostOf(listing.path) != null) return@produceState
        // A folder being listed changes many times a second.
        delay(300)
        // Interruptible: a listing that changes again cancels the run, and the interrupt stops git.
        value = runInterruptible(Dispatchers.IO) { git.marks(listing.path) }
    }
    val nowPlaying by vm.bookPlayer.state.collectAsState()
    val playingPath = nowPlaying?.path?.takeIf { p -> if (inRecent) entries.any { it.path == p } else nowPlaying?.folder == bookFolder }
    // Books among the subfolders (todo §10.1): read again when playback pauses, changes file or book.
    val books by produceState(emptyMap<String, FolderHistory>(), listing.path, nowPlaying?.folder, nowPlaying?.index, nowPlaying?.playing) {
        if (value.isNotEmpty()) delay(500) // let the player's save on pause / file change land first
        value = vm.booksIn(listing.path)
    }
    val folderSorts by vm.settingsStore.folderSorts.collectAsState()
    val favouriteOrders by vm.settingsStore.favouriteOrders.collectAsState()
    val platform = LocalUiPlatform.current
    val density = LocalDensity.current
    val grid = rememberLazyGridState()
    val apps = LocalOtherApps.current
    val browser = remember { BrowserState(vm, apps, grid) }
    val miniHeight = LocalMiniPlayerHeight.current
    // Play button (todo §3.7): book playback for audio, mixed and lecture folders, else the slideshow.
    // Classified on IO once the listing is complete, and again when the folder changes.
    var bookKind by remember(listing.path) { mutableStateOf<BookKind?>(null) }
    // The lecture override (todo §3.6), read once per folder and changed from the menu.
    var lecture by remember(listing.path) { mutableStateOf<Int?>(null) }
    LaunchedEffect(listing.path, bookFolder) { if (!remote && bookFolder != null) lecture = vm.lectureMode(bookFolder) }
    LaunchedEffect(entries, status, settings.longVideoMin, lecture, bookFolder) {
        if (status != FolderListing.Status.DONE || (bookFolder == null && !inRecent)) return@LaunchedEffect
        delay(300) // live updates come in bursts
        bookKind = vm.bookKind(entries, lecture ?: LECTURE_AUTO)
    }
    // Offered for folders of videos without audio: the only ones a lecture choice changes.
    val lectureChoice = lecture?.takeIf { !remote && entries.none(Book::isAudio) && entries.any { it.type == MediaType.VIDEO } }?.let { mode ->
        LectureChoice(mode) { m ->
            lecture = m
            bookFolder?.let { vm.setLectureMode(it, m) }
        }
    }
    val canPlay = bookKind != null || entries.any { it.isMedia }
    val listen = { show: Boolean ->
        if (inRecent && bookKind != null) vm.playListed(entries, show) else vm.playFolder(bookFolder ?: listing.path, entries, bookKind, showPlayer = show)
    }
    browser.entries = entries
    // A top folder has no "..": Up would only go home, which the toolbar's Home button does (owner, 2026-12-29).
    val hasUp = remember(listing.path, volumes, settings.upPastRoots) { vm.parentOf(listing.path) != null }
    val lead = if (hasUp) 1 else 0
    browser.lead = lead
    // Arrows and Page keys count the back tile as 0 and the entries from 1; without it they start at 1.
    val firstIndex = 1 - lead
    // Through [browser]: the effects that call it outlive this composition.
    fun firstKey(): String? = if (browser.lead == 1) BACK_KEY else browser.entries.firstOrNull()?.path
    browser.archiveWritable = archiveWritable
    browser.canRename = writable && !inRecent
    browser.canPaste = writable && makeIn != null
    val cutNow by vm.cut.collectAsState()
    browser.cutPaths = remember(cutNow) { cutNow.mapTo(HashSet()) { it.path } }
    browser.shownFavourites = remember(entries, settings.favouriteFiles) { browser.favouritesOf(entries, settings.favouriteFiles) }
    val gate = rememberScrollGate { grid.isScrollInProgress }
    val isTv = platform.isTelevision
    val rootFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    var gridHasFocus by remember { mutableStateOf(false) }
    var barVisible by remember { mutableStateOf(true) }
    var sortMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // New text file or folder (todo §6.1).
    var newItem by remember { mutableStateOf<NewItem?>(null) }
    /** The folder's own menu: a right-click on empty space, or the menu key with nothing focused or selected (todo §14.2). */
    var folderMenuAt by remember { mutableStateOf<Offset?>(null) }
    var locating by remember { mutableStateOf(false) }
    browser.renaming?.let { e ->
        NewItemDialog(
            if (e.isFolder) NewItem.FOLDER else NewItem.FILE, entries,
            onCreate = { name, onError -> vm.rename(e, name, onDone = { browser.renaming = null }, onError = onError) },
            onDismiss = { browser.renaming = null },
            renaming = e,
        )
    }
    browser.compressing?.let { list ->
        CompressDialog(
            list, listed,
            onCreate = { name, format ->
                browser.compressing = null
                browser.clearSelection()
                vm.compress(list, name, format)
            },
            onDismiss = { browser.compressing = null },
        )
    }
    newItem?.let { kind ->
        NewItemDialog(
            kind, entries,
            onCreate = { name, onError -> makeIn?.let { if (kind == NewItem.FILE) vm.createFile(name, onError, it) else vm.createFolder(name, onError, it) } },
            onDismiss = { newItem = null },
        )
    }

    // Only files gone from the folder leave the selection (owner, 2027-01-02): not ones the filter hides, nor ones a
    // listing still loading hasn't reached yet, so files added or removed meanwhile don't disturb the rest of it.
    LaunchedEffect(listed, status) { if (status == FolderListing.Status.DONE) browser.prune(listed) }
    LaunchedEffect(status) { if (status == FolderListing.Status.DONE) browser.restoreSelection() }
    // Back leaves selection mode first, instead of going up and losing the selection.
    platform.BackHandler(enabled = browser.selectionMode) { browser.clearSelection() }
    fun clearFilter() {
        filter = ""
        filterBar = false
        filterFieldAsked = false
        if (pinnedHere) vm.settingsStore.update { it.copy(pinnedFilter = null) }
        try {
            rootFocus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
    platform.BackHandler(enabled = filtering || filterBar) { clearFilter() }
    DisposableEffect(listing.path) {
        onDispose {
            vm.leaveSelection(listing.path, browser.selection)
            vm.leaveFocus(listing.path, browser.current?.path)
            vm.folderListFocused = false
        }
    }
    // A folder that opens takes the keys (owner, 2027-01-02): in a new window nothing had the focus, so Ctrl + N
    // and the rest waited for a click. A focus target set for it ([AppViewModel.setFocusTarget]) moves on to its tile.
    LaunchedEffect(listing.path) {
        if (isTv) return@LaunchedEffect
        try {
            rootFocus.requestFocus()
        } catch (e: IllegalStateException) {
        }
    }
    LaunchedEffect(Unit) {
        vm.folderFocus.collect {
            // Back on the item it left (→ from the side panel), if it's still listed; else the first one in sight.
            val left = browser.current?.path?.takeIf { p -> browser.entries.any { it.path == p } }
            if (!gridHasFocus) (left ?: grid.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String ?: firstKey())?.let(vm::setFocusTarget)
        }
    }
    LaunchedEffect(Unit) {
        vm.folderTyping.collect { typed ->
            // A text field's keys also reach the window's handler: typing a location or a name never starts the filter.
            if (browser.placing || browser.arranging || locating || newItem != null || browser.renaming != null || browser.compressing != null) return@collect
            filter += typed
            filterBar = true
            filterFieldAsked = false
            (grid.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String ?: firstKey())?.let(vm::setFocusTarget)
        }
    }
    // A focused tile the filter hides hands the focus to the first match, or to the folder when nothing matches,
    // so the keys typed next still reach the folder.
    LaunchedEffect(entries) {
        if (!filtering || filterFieldFocused) return@LaunchedEffect
        val f = (browser.focused ?: browser.current)?.path ?: return@LaunchedEffect
        if (entries.any { it.path == f }) return@LaunchedEffect
        val first = entries.firstOrNull()
        if (first != null) {
            vm.setFocusTarget(first.path)
        } else {
            try {
                rootFocus.requestFocus()
            } catch (e: IllegalStateException) {
            }
        }
    }
    // … and *Place before…* before that.
    platform.BackHandler(enabled = browser.placing) { browser.placing = false }
    // A favourite placed from the menu: the grid follows it once the listing has its new order.
    LaunchedEffect(browser.reveal, entries) {
        val p = browser.reveal ?: return@LaunchedEffect
        val gi = entries.indexOfFirst { it.path == p } + lead
        if (gi >= lead && grid.layoutInfo.visibleItemsInfo.none { it.index == gi }) grid.animateScrollToItem(gi)
    }
    LaunchedEffect(browser.reveal) {
        if (browser.reveal == null) return@LaunchedEffect
        delay(1500)
        browser.reveal = null
    }
    browser.confirmDelete?.let { list ->
        val folders = list.count { it.isFolder }
        val files = list.size - folders
        val what = listOfNotNull(
            when (folders) { 0 -> null; 1 -> "1 folder"; else -> "$folders folders" },
            when (files) { 0 -> null; 1 -> "1 file"; else -> "$files files" },
        ).joinToString(" and ")
        val host = browser.host?.let(HostPaths::label)
        ConfirmDialog(
            title = if (list.size == 1) "Delete ${list[0].name}?" else "Delete $what?",
            text = "Deleted for good on $host: there is no trash and no Undo." + (if (folders > 0) " Everything in ${if (folders == 1) "the folder" else "the folders"} goes too." else ""),
            confirm = "Delete",
            onConfirm = { browser.delete(list, confirmed = true) },
            onDismiss = { browser.confirmDelete = null },
        )
    }
    browser.confirmPurge?.let { list ->
        ConfirmDialog(
            title = if (list.size == 1) "Delete ${list[0].name} for good?" else "Delete ${list.size} items for good?",
            text = "They leave the trash and can't be put back.",
            confirm = "Delete",
            onConfirm = { browser.deleteFromTrash(list) },
            onDismiss = { browser.confirmPurge = null },
        )
    }
    browser.pendingTransfer?.let { t ->
        FolderPicker(
            // From a device (todo §9.5): start in the last local folder.
            vm,
            when {
                // Out of an archive: start beside it.
                inArchive -> Archives.split(listing.path)?.first?.let { File(it).parent } ?: "/"
                remote -> vm.settingsStore.recent.value.firstOrNull { !MtpPaths.isMtp(it.path) }?.path ?: volumes.firstOrNull()?.path ?: "/"
                inRecent -> File(t.entries.first().path).parent ?: "/"
                else -> listing.path
            },
            t.move,
            from = listing.path,
            onPick = { dest ->
                browser.pendingTransfer = null
                browser.clearSelection()
                vm.transfer(t.entries, dest, t.move)
            },
            onDismiss = { browser.pendingTransfer = null },
        )
    }

    // README §4.7: scroll to the last viewed / previous child folder; the tile then takes focus.
    LaunchedEffect(focusTarget, entries.size) {
        val t = focusTarget ?: return@LaunchedEffect
        val idx = if (t == BACK_KEY) -1 else entries.indexOfFirst { it.path == t }
        if (idx < 0 && t != BACK_KEY) {
            if (status != FolderListing.Status.LOADING) vm.consumeFocusTarget()
            return@LaunchedEffect
        }
        val gi = (idx + lead).coerceAtLeast(0)
        if (grid.layoutInfo.visibleItemsInfo.none { it.index == gi }) grid.scrollToItem(gi)
    }

    // The mini player moved to another file (⏮ / ⏭, or the end of one): its tile takes the focus.
    var lastPlaying by remember(listing.path) { mutableStateOf(nowPlaying?.path) }
    LaunchedEffect(nowPlaying?.path) {
        val p = nowPlaying?.path
        val previous = lastPlaying
        lastPlaying = p
        if (p != null && previous != null && p != previous && !browser.selectionMode && entries.any { it.path == p }) vm.setFocusTarget(p)
    }

    // README §7.2: restore the saved scroll anchor as soon as it streams in.
    val recent = remember { vm.recentFor(listing.path) }
    var anchorDone by remember { mutableStateOf(focusTarget != null || recent?.anchorKey == null) }
    LaunchedEffect(entries.size, status) {
        if (anchorDone) return@LaunchedEffect
        if (grid.firstVisibleItemIndex > 0) {
            anchorDone = true
            return@LaunchedEffect
        }
        val key = recent?.anchorKey
        val idx = if (key == BACK_KEY) -1 else entries.indexOfFirst { it.path == key }
        if (idx >= 0 || key == BACK_KEY) {
            grid.scrollToItem((idx + lead).coerceAtLeast(0), recent?.anchorOffset ?: 0)
            anchorDone = true
        } else if (status != FolderListing.Status.LOADING) {
            anchorDone = true
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }
            .drop(1)
            .debounce(700)
            .collect { (_, off) ->
                if (!anchorDone) return@collect
                val key = grid.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String
                vm.saveAnchor(listing.path, key, off)
            }
    }
    LaunchedEffect(Unit) {
        if (focusTarget == null) {
            try {
                rootFocus.requestFocus()
            } catch (e: IllegalStateException) {
            }
        }
    }

    val hideOnScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -4f) barVisible = false else if (available.y > 4f) barVisible = true
                return Offset.Zero
            }
        }
    }

    // The size in use and the column count, also while the size is automatic.
    val layout = remember { intArrayOf(settings.tileDp, 1) }

    fun zoom(dir: Int) {
        // Pinch out / Ctrl+wheel up: bigger thumbnails. Any manual change ends the automatic size.
        vm.settingsStore.update { it.copy(tileDp = stepTile(layout[0], dir), tileAuto = false) }
    }

    /**
     * Page Up / Down, Home / End: move the focus by a screen, or to the ends (README §2, "Desktops"). With
     * [extend] (`Shift` held) the selection becomes the range to there, as with `Shift` + arrows.
     */
    fun focusBy(page: Int?, end: Int = 0, extend: Boolean = false) {
        if (firstIndex > entries.size) return
        val cols = layout[1]
        val visible = grid.layoutInfo.visibleItemsInfo.size
        val current = browser.focused?.let { f -> entries.indexOfFirst { it.path == f.path } + 1 } ?: (grid.firstVisibleItemIndex + firstIndex)
        val target = when {
            page != null -> current + page * cols * max(1, visible / cols - 1)
            end < 0 -> firstIndex
            else -> entries.size
        }.coerceIn(firstIndex, entries.size)
        if (extend) {
            entries.getOrNull(max(target, 1) - 1)?.let(browser::extendTo)
        } else {
            browser.resetRange()
        }
        vm.setFocusTarget(if (target == 0) BACK_KEY else entries[target - 1].path)
    }

    // Compose's focus search doesn't leave the grid by itself: from a scaled-up focused tile the top bar
    // overlaps it, and ← in the first column stays in the grid. So the edges hand the focus over here.
    // ← goes to the side panel from the whole first column (owner, 2027-01-02), and → in the panel comes back.
    browser.leaveGrid = { key ->
        val cols = layout[1]
        val at = (browser.focused?.let { f -> entries.indexOfFirst { it.path == f.path } + 1 } ?: 0) - firstIndex
        when {
            key == Key.DirectionLeft && vm.homePanelShown && at % cols == 0 -> vm.focusPanel().let { true }
            key == Key.DirectionUp && at in 0 until cols && (barVisible || browser.selectionMode) -> barFocus.requestFocus().let { true }
            else -> false
        }
    }

    // The information panel needs the room of a desktop window (Material's "expanded" width).
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 840.dp
    val operations by FileOperations.ops.collectAsState()
    val statusTop = topInset()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Row(Modifier.fillMaxSize()) {
    BoxWithConstraints(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.background)
            // Before the grid: its own Page Up / Down scroll a page and leave the focus behind (owner, 2027-01-01).
            .onPreviewKeyEvent { ev ->
                val page = when (ev.key) {
                    Key.PageDown -> 1
                    Key.PageUp -> -1
                    else -> 0
                }
                if (page == 0 || ev.type != KeyEventType.KeyDown || !gridHasFocus || ev.isCtrlPressed || ev.isAltPressed) return@onPreviewKeyEvent false
                focusBy(page, extend = ev.isShiftPressed)
                true
            }
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                // Keys typed right after F10 reach the folder before the dialog's window has the focus: they'd start the filter.
                if (newItem != null || browser.renaming != null || browser.compressing != null) return@onKeyEvent false
                val ctrl = ev.isCtrlPressed
                val shift = ev.isShiftPressed
                val alt = ev.isAltPressed
                val typed = typedText(ev)
                val canMake = makeIn != null
                // Keys as in Dolphin (README §2, "Desktops"); letters and digits without Ctrl or Alt filter the folder.
                when {
                    typed != null && (typed != " " || filtering) && !browser.placing && !browser.arranging -> {
                        filter += typed
                        filterBar = true
                        filterFieldAsked = false
                        true
                    }
                    ctrl && ev.key == Key.I && !browser.placing && !browser.arranging -> { filterBar = true; filterFieldAsked = true; filterFocus++; true }
                    ev.key == Key.Escape && (filtering || filterBar) && !browser.placing && !browser.selectionMode -> { clearFilter(); true }
                    ev.key == Key.Backspace && filtering -> { filter = filter.dropLast(1); true }
                    ctrl && (ev.key == Key.Plus || ev.key == Key.Equals || ev.key == Key.NumPadAdd) -> zoom(1).let { true }
                    ctrl && (ev.key == Key.Minus || ev.key == Key.NumPadSubtract) -> zoom(-1).let { true }
                    ctrl && (ev.key == Key.Zero || ev.key == Key.NumPad0) -> vm.settingsStore.update { it.copy(tileAuto = true) }.let { true }
                    alt && ev.key == Key.DirectionLeft -> vm.goBack().let { true }
                    ev.key == Key.Backspace || (alt && ev.key == Key.DirectionUp) -> vm.goUp().let { true }
                    alt && ev.key == Key.MoveHome -> volumes.firstOrNull()?.let { vm.openFolder(it.path) }.let { true }
                    ctrl && shift && ev.key == Key.Comma -> vm.showOverlay(Overlay.SETTINGS).let { true }
                    ctrl && ev.key == Key.F -> vm.showOverlay(Overlay.SEARCH).let { true }
                    // The keyboard's menu key (≣) and Shift + F10: the focused item's menu, else a selected one's, else the folder's.
                    (platform.isMenuKey(ev) || shift && !ctrl && !alt && ev.key == Key.F10) && !browser.placing && !browser.arranging -> {
                        val target = browser.focused?.path?.takeIf { gridHasFocus } ?: browser.selection.lastOrNull()
                        if (target != null) {
                            browser.menuRequest = target
                            if (target != browser.focused?.path) vm.setFocusTarget(target)
                        }
                        else folderMenuAt = Offset(with(density) { 24.dp.toPx() }, with(density) { (statusTop + TOP_BAR_HEIGHT + 24.dp).toPx() })
                        true
                    }
                    (ev.key == Key.F10 || ctrl && shift && ev.key == Key.N) && canMake -> { newItem = NewItem.FOLDER; true }
                    ctrl && alt && ev.key == Key.N && canMake && writable -> { newItem = NewItem.FILE; true }
                    ctrl && ev.key == Key.N -> {
                        if (!platform.newWindow(listing.path) && canMake && writable) newItem = NewItem.FILE
                        true
                    }
                    ev.key == Key.F2 && writable && !inRecent -> {
                        browser.keyTargets().singleOrNull()?.let { browser.renaming = it }
                        true
                    }
                    (ctrl && ev.key == Key.L || ev.key == Key.F6 || alt && ev.key == Key.D) && (!remote || inArchive) && !inRecent -> { locating = true; true }
                    ev.key == Key.F5 -> vm.reload(browser.current?.path, filter).let { true }
                    ev.key == Key.F9 -> vm.toggleHomePanel().let { true }
                    ctrl && (ev.key == Key.One || ev.key == Key.Two) -> vm.settingsStore.update { it.copy(detailsView = ev.key == Key.Two) }.let { true }
                    ctrl && ev.key == Key.Three && !remote && !inRecent && canCount -> vm.toggleDiskUsage().let { true }
                    ev.key == Key.F11 -> vm.settingsStore.update { it.copy(infoPanel = !it.infoPanel) }.let { true }
                    alt && (ev.key == Key.Enter || ev.key == Key.NumPadEnter) -> vm.settingsStore.update { it.copy(infoPanel = true) }.let { true }
                    ctrl && ev.key == Key.H -> vm.toggleHidden().let { true }
                    shift && ev.key == Key.F4 && makeIn != null && !remote -> {
                        if (!platform.openTerminal(makeIn)) vm.errors.notify("No terminal app found", log = false)
                        true
                    }
                    ctrl && shift && ev.key == Key.P && canPlay && !browser.selectionMode ->
                        listen(alt).let { true }
                    ev.key == Key.Escape && browser.placing -> { browser.placing = false; true }
                    ev.key == Key.Escape && browser.selectionMode -> browser.clearSelection().let { true }
                    ctrl && ev.key == Key.O && browser.openWithTargets().isNotEmpty() -> browser.openWithTargetFiles().let { true }
                    ctrl && ev.key == Key.P && browser.openWithTargets().singleOrNull()?.let(::canPrint) == true -> {
                        val e = browser.openWithTargets().single()
                        browser.clearSelection()
                        browser.print(e)
                        true
                    }
                    ctrl && ev.key == Key.A -> browser.selectAll().let { true }
                    ctrl && ev.key == Key.C && inArchive -> browser.copyArchived(browser.keyTargets(), platform).let { true }
                    ctrl && ev.key == Key.C && !remote -> {
                        vm.clearCut()
                        platform.copyFiles(browser.keyTargets())
                        true
                    }
                    ctrl && ev.key == Key.X && (!remote || archiveWritable) && !readOnlyBucket && !inRecent -> browser.cut(browser.keyTargets(), platform).let { true }
                    ctrl && ev.key == Key.V && writable && makeIn != null -> vm.pasteInto(makeIn).let { true }
                    ctrl && ev.key == Key.Z -> vm.requestUndo().let { true }
                    ev.key == Key.Delete && inTrash -> { browser.confirmPurge = browser.keyTargets().ifEmpty { null }; true }
                    // Shift + Delete too: Delete already removes for good, with Undo instead of a question.
                    ev.key == Key.Delete -> browser.delete(browser.keyTargets()).let { true }
                    // Shift + Tab in selection mode: as Shift + click on the focused item.
                    shift && !ctrl && !alt && gridHasFocus && browser.selectionMode && ev.key == Key.Tab -> {
                        browser.focused?.let(browser::selectRangeTo)
                        true
                    }
                    // Shift + arrows select a range, video tiles included; a TV remote steps through a video's frames instead (TileFrame).
                    shift && !ctrl && !alt && gridHasFocus && ev.key in setOf(Key.DirectionDown, Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight) -> {
                        val from = browser.focused?.let { f -> entries.indexOfFirst { it.path == f.path } } ?: -1
                        val step = when (ev.key) {
                            Key.DirectionDown -> layout[1]
                            Key.DirectionUp -> -layout[1]
                            Key.DirectionRight -> 1
                            else -> -1
                        }
                        if (from >= 0) {
                            val to = entries[(from + step).coerceIn(0, entries.size - 1)]
                            browser.extendTo(to)
                            vm.setFocusTarget(to.path)
                        }
                        true
                    }
                    !shift && !ctrl && !alt && gridHasFocus && browser.leaveGrid(ev.key) -> true
                    // Arrows move by index, the Back tile first: a row of the grid is `columns` items. The
                    // focus search Compose does by default lost its way among scaled tiles and off screen.
                    !shift && !ctrl && !alt && gridHasFocus && !isTv && ev.key in setOf(Key.DirectionDown, Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight) -> {
                        val cols = layout[1]
                        val current = browser.focused?.let { f -> entries.indexOfFirst { it.path == f.path } + 1 } ?: 0
                        val step = when (ev.key) {
                            Key.DirectionDown -> cols
                            Key.DirectionUp -> -cols
                            Key.DirectionRight -> 1
                            else -> -1
                        }
                        // ↓ from the row above a shorter last one goes to the last item, as in Dolphin.
                        val target = if (step == cols && current + step > entries.size && current / cols < entries.size / cols) entries.size else current + step
                        if (target in firstIndex..entries.size) vm.setFocusTarget(if (target == 0) BACK_KEY else entries[target - 1].path)
                        browser.resetRange()
                        true
                    }
                    ev.key == Key.PageDown -> focusBy(1, extend = shift).let { true }
                    ev.key == Key.PageUp -> focusBy(-1, extend = shift).let { true }
                    ev.key == Key.MoveHome -> focusBy(null, -1, extend = shift).let { true }
                    ev.key == Key.MoveEnd -> focusBy(null, 1, extend = shift).let { true }
                    !gridHasFocus && ev.key in setOf(Key.DirectionDown, Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight) -> {
                        (grid.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String ?: firstKey())?.let(vm::setFocusTarget)
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        val tileDp = if (settings.tileAuto) autoTileDp(maxWidth, isTv) else settings.tileDp
        // The disk usage view is a details view, on phones too: its sizes and bars need the rows.
        val details = disk || settings.detailsView && wide
        val columns = if (details) 1 else max(1, (maxWidth / tileDp.dp).toInt())
        val headerH = if (details) DETAILS_HEADER_HEIGHT else 0.dp
        // Counts and sizes under the folder, in desktop-sized windows (todo §14).
        val statusH = if (wide && !isTv) STATUS_HEIGHT else 0.dp
        val nameNeed = if (details) detailsNameWidth(entries) else 0.dp
        val emptyColumns = remember(entries) { DetailsColumn.emptyIn(entries) }
        // Size always shows in the disk usage view, even when turned off in Settings.
        val hiddenColumns = settings.detailsHidden + emptyColumns - (if (disk) setOf(DetailsColumn.SIZE.key) else emptySet())
        val detailsColumns = remember(maxWidth, nameNeed, hiddenColumns) { DetailsColumns(maxWidth, nameNeed, hiddenColumns) }
        val agoNow = agoClock(entries, on = details && detailsColumns.date)
        layout[0] = tileDp
        layout[1] = columns
        val cellW = maxWidth / columns
        // Room for the focused tile, which grows: a margin in each cell and wider sides (TileSpacing), in whole pixels.
        fun ceilDp(dp: Float) = with(density) { kotlin.math.ceil(dp.dp.toPx()).toDp() }
        val gridCell = (maxWidth - GRID_EDGE * 2 - GRID_GAP * (columns - 1)) / columns
        val tileMargin = if (details) 0.dp else ceilDp(TileSpacing.margin(gridCell.value, GRID_GAP.value))
        val gridEdge = if (details) GRID_EDGE else ceilDp(TileSpacing.edge(gridCell.value, tileMargin.value, GRID_EDGE.value))
        // Rows of the details view show a small thumbnail: decoded small, many to a screen.
        val thumbW = if (details) 64.dp else cellW
        val sizePx = with(density) { IntSize(thumbW.roundToPx(), (thumbW * 0.75f).roundToPx()) }
        // Text previews (README §3.10): 10 sp, growing with the system font size up to 13 sp; 12 sp on TV.
        val textPx = (if (isTv) 12f else 10f) * density.fontScale.coerceAtMost(1.3f) * density.density
        val textPadPx = with(density) { 6.dp.roundToPx() }
        SideEffect {
            vm.thumbnails.textPx = textPx
            vm.thumbnails.textPadPx = textPadPx
            platform.setThumbnailFont(settings.codeFontBundled)
        }
        val cfg = TileConfig(
            sizePx, settings.cropMode, settings.cropThresholdPct, isTv, settings.showNames, platform.desktopClicks(settings.mouseMode),
            firstFrameOnly = status == FolderListing.Status.LOADING,
            favourites = settings.favouriteFiles,
        )
        LaunchedEffect(columns, maxHeight, details) {
            val rows = (maxHeight / (if (details) DETAILS_ROW_HEIGHT else cellW * 0.75f)).toInt() + 3
            vm.thumbnails.ensureCapacity(rows * columns)
        }
        // Drop files from other apps into this folder (todo §10.5); MTP folders are read-only.
        var dropHover by remember { mutableStateOf(false) }
        val drop = remember(listing.path, makeIn) {
            platform.fileDrop(onHover = { dropHover = it }) { files, shift, release -> vm.importDropped(files, makeIn ?: listing.path, shift, release) }
        }
        CompositionLocalProvider(LocalTileConfig provides cfg) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                contentPadding = PaddingValues(start = gridEdge, end = gridEdge, top = statusTop + TOP_BAR_HEIGHT + headerH, bottom = navBottom + 8.dp + miniHeight + statusH),
                horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
                verticalArrangement = Arrangement.spacedBy(if (details) 1.dp else GRID_GAP),
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { browser.gridOrigin = it.positionInRoot() }
                    .onFocusChanged {
                        gridHasFocus = it.hasFocus
                        vm.folderListFocused = it.hasFocus
                    }
                    .nestedScroll(hideOnScroll)
                    .densityGestures(::zoom, onTwoFingerTap = browser::twoFingerTap)
                    .emptySpaceMenu { folderMenuAt = it }
                    // A click on empty space clears the selection and gives the folder the keys, as in Dolphin.
                    .rubberBand(cfg.desktopClicks, browser, MaterialTheme.colorScheme.primary) {
                        browser.clearSelection()
                        try {
                            rootFocus.requestFocus()
                        } catch (e: IllegalStateException) {
                        }
                    }
                    .dragAndDropTarget(shouldStartDragAndDrop = { writable && makeIn != null && platform.acceptsDrop(it) }, target = drop)
                    .then(if (dropHover) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)) else Modifier),
            ) {
                if (hasUp) item(key = BACK_KEY, contentType = "back") {
                    // Files dropped on ".." go into the folder above, as in Dolphin.
                    val upDrop = vm.parentOf(listing.path)?.takeIf { !remote || inArchive }?.let { up ->
                        { files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit -> vm.importDropped(files, up, shift, release) }
                    }
                    if (details) DetailsBackRow(browser, requestFocus = focusTarget == BACK_KEY, modifier = Modifier.height(DETAILS_ROW_HEIGHT), onDropInto = upDrop)
                    else BackTile(browser, requestFocus = focusTarget == BACK_KEY, modifier = Modifier.padding(tileMargin).aspectRatio(4f / 3f), onDropInto = upDrop)
                }
                items(entries, key = { it.path }, contentType = { if (details) "row" else it.type }) { e ->
                    // Files dragged onto a folder tile or row go into that folder (todo §10.10).
                    val intoFolder = (if (inRecent) browser.realFolderOf(e) else e.path)?.takeIf { e.type == MediaType.FOLDER && writable }?.let { dir ->
                        { files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit -> vm.importDropped(files, dir, shift, release) }
                    }
                    if (details) {
                        DetailsRow(e, browser, gate, detailsColumns, agoNow, requestFocus = e.path == focusTarget, modifier = Modifier.height(DETAILS_ROW_HEIGHT), usage = usage, git = gitMarks[e.name], onDropInto = intoFolder)
                        return@items
                    }
                    EntryTile(
                        e, browser, gate, requestFocus = e.path == focusTarget, playing = e.path == playingPath,
                        listen = if (e.type == MediaType.FOLDER) listenStatus(e.path, nowPlaying, books) else null,
                        onDropInto = intoFolder,
                        onPlay = if (e.type == MediaType.FOLDER && !remote && !inRecent) { show ->
                            // The book playing: ▶ pauses and plays it (a long press shows the player); any other starts or continues.
                            when {
                                nowPlaying?.folder != e.path -> vm.playBook(e.path, show)
                                show -> vm.showOverlay(Overlay.PLAYER)
                                else -> vm.bookPlayer.togglePlay()
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.padding(tileMargin).aspectRatio(4f / 3f),
                    )
                }
            }
        }

        if (statusH > 0.dp) {
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = navBottom + miniHeight)
                    .fillMaxWidth()
                    .height(STATUS_HEIGHT)
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    TextFormat.folderStatus(entries, browser.selection, listed.size, usage?.let { it::bytes }, usage?.let { it::counting } ?: { false }) +
                        // How much room the drive has left, beside what this folder takes.
                        (if (usage != null) Volumes.rootOf(listing.path, volumes)?.let { v -> " · ${TextFormat.size(v.freeBytes)} free of ${TextFormat.size(v.totalBytes)}" }.orEmpty() else "") +
                        // The tiles carry no git marks: the counts say what the details view (Ctrl+2) would mark.
                        GitMarks.summary(entries.mapNotNull { gitMarks[it.name] }).let { if (it.isEmpty()) "" else " · $it" } +
                        (bucketReadOnly?.let { " · Read-only: $it" } ?: ""),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                // Operations show in the information panel; without it, as one bar here (todo §14.18).
                val done = rememberJustSucceeded()
                if ((operations.isNotEmpty() || done) && !(settings.infoPanel && wide)) {
                    OperationsSummary(operations, onClick = { vm.settingsStore.update { it.copy(infoPanel = true) } }, done = done)
                }
            }
        }
        // No status line (phones, TV): a strip of its own, and a tap opens the list over the folder.
        if (statusH == 0.dp) {
            OperationsBar(
                operations,
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = navBottom + miniHeight)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                height = STATUS_HEIGHT + 8.dp,
            )
        }

        folderMenuAt?.let { at ->
            Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }) {
                FolderMenu(
                    onDismiss = { folderMenuAt = null },
                    canMake = makeIn != null,
                    remote = !writable,
                    canPaste = writable && makeIn != null,
                    favourite = (realFolder ?: listing.path).takeIf { !remote && (!inRecent || realFolder != null) }?.let { it to (it in settings.favourites) },
                    onNew = { newItem = it },
                    onPaste = { makeIn?.let(vm::pasteInto) },
                    onSelectAll = browser::selectAll,
                    onSort = { sortMenu = true },
                    onFavourite = { vm.toggleFavourite(it) },
                    onCopyPath = if ((!remote || inArchive) && !inRecent) ({ platform.copyPath(listing.path) }) else null,
                )
            }
        }

        if (details) {
            // The header rides with the top bar: up into its place while the bar is hidden, no gap above it (owner, 2027-01-01).
            val barH by animateDpAsState(if (barVisible || browser.selectionMode) TOP_BAR_HEIGHT else 0.dp, label = "header")
            DetailsHeader(
                sort, detailsColumns, onSort = vm::setFolderSort,
                Modifier.align(Alignment.TopCenter).padding(top = statusTop + barH),
            )
        }

        FastScroller(
            grid, entries, sort.by, gate, usage,
            Modifier.align(Alignment.CenterEnd).padding(top = statusTop + TOP_BAR_HEIGHT + headerH, bottom = navBottom + miniHeight + statusH),
        )

        // Qualified: inside the Row, the RowScope overload would be chosen.
        androidx.compose.animation.AnimatedVisibility(
            visible = barVisible || browser.selectionMode,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).focusRequester(barFocus).focusGroup(),
        ) {
            if (browser.selectionMode) {
                SelectionBar(browser, remote, inRecent, settings.favouriteFiles, manualOrder = !favouriteOrders[listing.path].isNullOrEmpty(), onResetOrder = vm::resetFavouriteOrder)
            } else {
                TopBar(
                    vm, listing.path,
                    if (remote) devices.firstNotNullOfOrNull { d -> d.storages.firstOrNull { it.path == MtpPaths.rootOf(listing.path) } }
                    else Volumes.rootOf(listing.path, volumes),
                    settings.favourites, tileDp, compact = maxWidth < 600.dp, remote = remote, recent = inRecent, realFolder = realFolder,
                    trash = inTrash,
                    bucket = readOnlyBucket,
                    onEmptyTrash = { browser.confirmPurge = listed.ifEmpty { null } },
                    writableArchive = archiveWritable,
                    play = if (canPlay) ({ listen(false) }) else null,
                    playAndShow = if (canPlay && bookKind != null) ({ listen(true) }) else null,
                    playLabel = if (bookKind != null) "Listen" else "Slideshow",
                    lecture = lectureChoice,
                    onNew = { newItem = it },
                    onFilter = {
                        filterBar = true
                        filterFieldAsked = true
                        filterFocus++
                    },
                    details = if (wide && !disk) details else null,
                    diskUsage = if (remote || inRecent || !canCount) null else disk,
                    panelButton = wide && !isTv,
                    sort = SortChoice(
                        sort, own = listing.path in folderSorts, open = sortMenu,
                        onOpen = { sortMenu = it },
                        onPick = vm::setFolderSort,
                        onReset = vm::resetFolderSort,
                        onArrange = if (browser.shownFavourites.size > 1) ({ browser.arranging = true }) else null,
                        onResetFavourites = if (favouriteOrders[listing.path].isNullOrEmpty()) null else vm::resetFavouriteOrder,
                    ),
                )
            }
        }

        if (locating) {
            fun close() {
                locating = false
                try {
                    rootFocus.requestFocus()
                } catch (e: IllegalStateException) {
                }
            }
            LocationBar(
                listing.path,
                onOpen = { path, focus ->
                    locating = false
                    vm.openFolder(path, focus = focus)
                },
                onClose = ::close,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = statusTop),
                toDisplay = vm::displayPath,
                toLocal = vm::localPath,
                notConnected = vm::notConnected,
            )
        }

        if (status == FolderListing.Status.STOPPED || status == FolderListing.Status.CAPPED) {
            Surface(
                shape = RoundedCornerShape(50),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusTop + TOP_BAR_HEIGHT + 8.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { vm.continueListing() },
            ) {
                Text(
                    if (status == FolderListing.Status.CAPPED) "%,d listed — tap to load more".format(listed.size) else "Listing stopped — tap to continue",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (entries.isEmpty() && status == FolderListing.Status.DONE) {
            Text(
                when {
                    !filtering -> "Empty folder"
                    filterRegex -> "No names match \u201c$filter\u201d"
                    else -> "No names contain \u201c$filter\u201d"
                },
                Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (filtering || filterBar) {
            FilterBar(
                filter, filterRegex, filterError, entries.size, listed.size, if (filterFieldAsked) filterFocus else -1,
                onText = { filter = it },
                onRegex = { filterRegex = it },
                pinned = pinnedHere,
                onPin = {
                    vm.settingsStore.update {
                        it.copy(
                            pinnedFilter = if (pinnedHere) null
                            else PinnedFilter(listing.path, filter, filterRegex, System.currentTimeMillis() + PinnedFilter.DURATION_MS),
                        )
                    }
                }.takeIf { filtering || pinnedHere },
                onToGrid = {
                    try {
                        rootFocus.requestFocus()
                    } catch (e: IllegalStateException) {
                    }
                },
                onClear = ::clearFilter,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 12.dp, end = 12.dp, bottom = navBottom + miniHeight + 12.dp)
                    .onFocusChanged { filterFieldFocused = it.hasFocus },
            )
        }
        if (entries.isEmpty() && status == FolderListing.Status.FAILED) {
            Text(
                "This folder can't be read",
                Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (browser.arranging) {
            val favs = remember { entries.filter { browser.isFavourite(it) } }
            fun close() {
                browser.arranging = false
                try {
                    rootFocus.requestFocus()
                } catch (e: IllegalStateException) {
                }
            }
            CompositionLocalProvider(LocalTileConfig provides cfg) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {}) {
                    ArrangeFavourites(
                        favs, columns, bottomPadding = miniHeight,
                        onDone = { order ->
                            if (order != favs.map { it.path }) vm.setFavouriteOrder(order)
                            close()
                        },
                        onCancel = ::close,
                    )
                }
            }
        }
    }
    // Dolphin's information panel (F11), in windows wide enough for it beside the grid.
    if (settings.infoPanel && wide) {
        // Its edge drags it wider or narrower, as the home panel's does (todo §14.6); saved when the drag ends.
        val density = LocalDensity.current
        val widest = with(density) { LocalWindowInfo.current.containerSize.width.toDp() } / 2
        fun fit(w: Dp) = w.coerceIn(SettingsStorage.INFO_PANEL_MIN_DP.dp, widest.coerceAtLeast(SettingsStorage.INFO_PANEL_MIN_DP.dp))
        var dragged by remember { mutableStateOf<Dp?>(null) }
        val panelW = fit(dragged ?: settings.infoPanelDp.dp)
        val drag = rememberDraggableState { px -> dragged = fit((dragged ?: panelW) - with(density) { px.toDp() }) }
        VerticalDivider()
        Box(Modifier.width(panelW).fillMaxHeight()) {
          Column(Modifier.fillMaxSize()) {
            InfoPanel(
                (browser.focused ?: browser.current)?.takeIf { f -> entries.any { it.path == f.path } } ?: browser.selectedEntries().singleOrNull(),
                listing.path, entries, gate, panelW,
                previewDp = settings.infoPreviewDp,
                onPreviewDp = { h -> vm.settingsStore.update { it.copy(infoPreviewDp = h) } },
                onPlay = { e ->
                    if (e.isMedia) browser.openInApp(e) else vm.playAudio(e, orElse = { vm.errors.notify("Can't play ${e.name}", e.path, log = false) }, listed = entries.takeIf { inRecent })
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
                displayPath = vm::displayPath,
            )
            if (operations.isNotEmpty()) {
                HorizontalDivider()
                OperationsList(operations, Modifier.fillMaxWidth().heightIn(max = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.4f).background(MaterialTheme.colorScheme.surfaceContainerLow))
            }
          }
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(8.dp)
                    .fillMaxHeight()
                    .pointerHoverIcon(platform.resizeCursor)
                    .semantics { contentDescription = "Drag to resize the information panel" }
                    .draggable(drag, Orientation.Horizontal, onDragStopped = {
                        dragged?.let { w -> vm.settingsStore.update { it.copy(infoPanelDp = w.value.toInt()) } }
                        dragged = null
                    }),
            )
        }
    }
    }
}

internal val TOP_BAR_HEIGHT = 44.dp
/** The grid's gap between tiles, and its least padding at the sides. */
private val GRID_GAP = 3.dp
private val GRID_EDGE = 2.dp
private val STATUS_HEIGHT = 24.dp

/**
 * With desktop clicks: a press on empty space that moves draws a rubber band, and what it touches is
 * selected; `Ctrl` or `Shift` keeps the selection there was. A plain click there is [onEmptyClick].
 */
private fun Modifier.rubberBand(enabled: Boolean, browser: BrowserState, colour: Color, onEmptyClick: () -> Unit = {}): Modifier {
    if (!enabled) return this
    return pointerInput(browser) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed || browser.isOverItem(down.position)) return@awaitEachGesture
            val add = currentEvent.keyboardModifiers.let { it.isCtrlPressed || it.isShiftPressed }
            val slop = viewConfiguration.touchSlop
            var started = false
            var released = false
            while (true) {
                val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed) {
                    released = true
                    break
                }
                if (!started && (ch.position - down.position).getDistance() > slop) {
                    started = true
                    browser.bandStart(down.position, add)
                }
                if (started) {
                    browser.bandTo(ch.position)
                    ch.consume()
                }
            }
            browser.bandEnd()
            if (released && !started && !add) onEmptyClick()
        }
    }.drawWithContent {
        drawContent()
        browser.band?.let { r ->
            drawRect(colour.copy(alpha = 0.15f), r.topLeft, r.size)
            drawRect(colour, r.topLeft, r.size, style = Stroke(1.dp.toPx()))
        }
    }
}

/** A mouse right-click that no tile took: the folder's own menu at that point. */
private fun Modifier.emptySpaceMenu(onMenu: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val ev = awaitPointerEvent()
            if (ev.type != PointerEventType.Press || !ev.buttons.isSecondaryPressed) continue
            val ch = ev.changes.firstOrNull { it.type == PointerType.Mouse && it.pressed && !it.isConsumed } ?: continue
            ch.consume()
            onMenu(ch.position)
        }
    }
}

/** The folder's own menu (todo §14.2): what applies to the folder rather than to an item in it. */
@Composable
private fun FolderMenu(
    onDismiss: () -> Unit,
    canMake: Boolean,
    remote: Boolean,
    canPaste: Boolean,
    /** The folder to star and whether it is a favourite already; null when it can't be one. */
    favourite: Pair<String, Boolean>?,
    onNew: (NewItem) -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    onSort: () -> Unit,
    onFavourite: (String) -> Unit,
    onCopyPath: (() -> Unit)?,
) {
    DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
        @Composable
        fun Item(label: String, action: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        if (canMake) Item("New folder (F10)") { onNew(NewItem.FOLDER) }
        if (canMake && !remote) Item("New text file (Ctrl+Alt+N)") { onNew(NewItem.FILE) }
        if (canPaste) Item("Paste (Ctrl+V)", onPaste)
        Item("Select all (Ctrl+A)", onSelectAll)
        Item("Sort…", onSort)
        favourite?.let { (path, fav) -> Item(if (fav) "Remove favourite" else "Add favourite") { onFavourite(path) } }
        onCopyPath?.let { Item("Copy path", it) }
    }
}

/**
 * Grid-level touch (README §2, "Folder view"): pinch and `Ctrl` + wheel change the thumbnail size, and a
 * two-finger tap selects the tile under the first finger, the touch alternative to long press.
 * Never consumes plain scrolls; once a second finger is down, the tiles' own taps are cancelled
 * (their up events are consumed), so a two-finger tap never opens anything.
 */
private fun Modifier.densityGestures(onZoom: (Int) -> Unit, onTwoFingerTap: (Offset) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            val start = com.mediaviewer.platform.SystemClock.uptimeMillis()
            val downAt = HashMap<androidx.compose.ui.input.pointer.PointerId, Offset>()
            downAt[first.id] = first.position
            var acc = 1f
            var maxPointers = 1
            var travel = 0f // largest distance any finger moved from where it went down
            var zoomed = false
            do {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                for (c in ev.changes) {
                    val d = downAt.getOrPut(c.id) { c.position }
                    travel = max(travel, (c.position - d).getDistance())
                }
                maxPointers = max(maxPointers, ev.changes.count { it.pressed })
                // A second finger cancels the tiles' own taps.
                if (maxPointers >= 2) ev.changes.forEach { c -> if (!c.pressed && c.previousPressed) c.consume() }
                if (ev.changes.count { it.pressed } >= 2) {
                    acc *= ev.calculateZoom()
                    if (acc > 1.3f) {
                        onZoom(1)
                        acc = 1f
                        zoomed = true
                    } else if (acc < 0.77f) {
                        onZoom(-1)
                        acc = 1f
                        zoomed = true
                    }
                }
            } while (ev.changes.any { it.pressed })
            val quick = com.mediaviewer.platform.SystemClock.uptimeMillis() - start < viewConfiguration.longPressTimeoutMillis
            if (maxPointers == 2 && !zoomed && travel <= viewConfiguration.touchSlop && quick) onTwoFingerTap(first.position)
        }
    }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                if (ev.type == PointerEventType.Scroll && ev.keyboardModifiers.isCtrlPressed) {
                    val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (dy != 0f) onZoom(if (dy < 0) 1 else -1)
                    ev.changes.forEach { it.consume() }
                }
            }
        }
    }

@Composable
private fun TopBar(
    vm: AppViewModel,
    path: String,
    volume: Volume?,
    favourites: Set<String>,
    tileDp: Int,
    compact: Boolean,
    /** A folder on an MTP device (todo §9): no new files, no favourite. */
    remote: Boolean,
    /** A recent files folder (todo §12.1): its own crumbs; new files and folders only in a source folder's real folder. */
    recent: Boolean,
    /** The real folder a recent source folder stands for: *Open folder*, its favourite star and new items there. */
    realFolder: String?,
    /** An archive that takes changes (todo §14.12): new files and folders can be made in it. */
    writableArchive: Boolean,
    /** Folder Play button (todo §3.7); null hides it. */
    play: (() -> Unit)?,
    /** Long press on the Listen button: play and open the player screen (todo §4.1). */
    playAndShow: (() -> Unit)?,
    playLabel: String,
    /** Folders of videos: listen to them as lectures or not (todo §3.6); null = not offered. */
    lecture: LectureChoice?,
    onNew: (NewItem) -> Unit,
    onFilter: () -> Unit,
    sort: SortChoice,
    /** Whether the details view shows, in windows wide enough to offer it; null otherwise. */
    details: Boolean? = null,
    /** Windows wide enough for the home panel: its show / hide button. */
    panelButton: Boolean = false,
    /** The system trash: its own crumb, and *Empty trash* ([onEmptyTrash]) instead of New. */
    trash: Boolean = false,
    /** An AWS bucket S3 refused a change in: nothing new can be made in it. */
    bucket: Boolean = false,
    onEmptyTrash: () -> Unit = {},
    /** The disk usage view's button, on or off; null where nothing can be counted (devices, archives, recent files). */
    diskUsage: Boolean? = null,
) {
    val statusTop = topInset()
    // Inside an archive (todo §14.1) that can't be changed: RAR (todo §14.12).
    val readOnly = remember(path) { Archives.isKnown(path) } && !writableArchive || trash || bucket
    // Breadcrumbs below the volume root (or the file-system root); the root itself is an icon, since
    // a volume name like "Internal storage" can take half a phone's width in some languages.
    val base = volume?.path ?: "/"
    val crumbs = remember(path, base) {
        if (recent) {
            return@remember listOfNotNull(RecentPaths.parent(path), path).map { it to vm.recentFiles.titleOf(it) }
        }
        if (trash) return@remember listOf(path to "Trash")
        val list = ArrayList<Pair<String, String>>()
        val rest = path.removePrefix(base).trim('/')
        var cur = base.trimEnd('/')
        if (rest.isNotEmpty()) for (seg in rest.split('/')) {
            cur = "$cur/$seg"
            list.add(cur to seg)
        }
        list
    }
    val rowState = rememberLazyListState()
    LaunchedEffect(crumbs.size) { rowState.scrollToItem(max(0, crumbs.size - 1)) }
    val canGoBack by vm.canGoBack.collectAsState()
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(top = statusTop).height(TOP_BAR_HEIGHT).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (panelButton) {
                TipIconButton("Side panel (F9)", onClick = vm::toggleHomePanel) { Icon(Icons.Rounded.ViewSidebar, contentDescription = "Side panel") }
            }
            TipIconButton("Back (Alt+←)", onClick = vm::goBack, enabled = canGoBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            // Beside the side panel, Home is the panel itself.
            if (!vm.homePanelShown) {
                TipIconButton("Storage", onClick = vm::goRoot) { Icon(Icons.Rounded.Devices, contentDescription = "Storage") }
            }
            if (!recent && !trash) {
                val rootLabel = volume?.label ?: "/"
                TipIconButton(rootLabel, onClick = { if (base != path) vm.openFolder(base, focus = path) }) {
                    Icon(volumeIcon(volume), contentDescription = rootLabel)
                }
            }
            LazyRow(state = rowState, modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(crumbs) { i, (p, label) ->
                    val last = i == crumbs.size - 1
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .then(if (last) Modifier else Modifier.widthIn(max = 140.dp))
                                // Files dropped on a crumb go into that folder, as in Dolphin.
                                .folderDrop(p, if (last || recent || trash) null else { files: com.mediaviewer.ui.DroppedFiles, shift: Boolean, release: () -> Unit -> vm.importDropped(files, p, shift, release) })
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { if (p != path) vm.openFolder(p, focus = path) }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            val setTile: (Int) -> Unit = { dp -> vm.settingsStore.update { it.copy(tileDp = dp, tileAuto = false) } }
            if (diskUsage != null) {
                TipIconButton(if (diskUsage) "Disk usage: on (Ctrl+3)" else "Disk usage (Ctrl+3)", onClick = vm::toggleDiskUsage) {
                    Icon(
                        Icons.Rounded.PieChart, contentDescription = "Disk usage",
                        tint = if (diskUsage) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
            }
            if (diskUsage == true) {
                // Sizes decide the order; the slider and Sort would do nothing.
            } else if (compact) {
                // Phones: the slider would squeeze the breadcrumbs; it opens from a button instead.
                var open by remember { mutableStateOf(false) }
                Box {
                    TipIconButton("Thumbnail size", onClick = { open = true }) { Icon(Icons.Rounded.GridView, contentDescription = "Thumbnail size") }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            TileSizeSlider(tileDp, width = 200.dp, onChange = setTile)
                        }
                    }
                }
            } else {
                // Wide windows: tiles or the details view (Ctrl + 1 / Ctrl + 2).
                if (details != null) {
                    if (details) {
                        TipIconButton("Icons view (Ctrl+1)", onClick = { vm.settingsStore.update { it.copy(detailsView = false) } }) {
                            Icon(Icons.Rounded.GridView, contentDescription = "Icons view")
                        }
                    } else {
                        TipIconButton("Details view (Ctrl+2)", onClick = { vm.settingsStore.update { it.copy(detailsView = true) } }) {
                            Icon(Icons.AutoMirrored.Rounded.ViewList, contentDescription = "Details view")
                        }
                    }
                }
                if (details != true) TileSizeSlider(tileDp, onChange = setTile)
                Box {
                    TipIconButton("Sort", onClick = { sort.onOpen(true) }) { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort") }
                    SortMenu(sort)
                }
            }
            if (play != null && playAndShow != null) {
                TipIconButton("$playLabel (Ctrl+Shift+P) · hold for the player", onClick = play, onLongClick = playAndShow, longClickLabel = "Listen and open the player") {
                    Icon(Icons.Rounded.Headphones, contentDescription = playLabel)
                }
            } else if (play != null) {
                TipIconButton("$playLabel (Ctrl+Shift+P)", onClick = play) {
                    Icon(if (playLabel == "Listen") Icons.Rounded.Headphones else Icons.Rounded.PlayArrow, contentDescription = playLabel)
                }
            }
            val favPath = realFolder ?: path
            val fav = favPath in favourites
            // A device that is remembered by its serial number can have favourites (todo §11.4).
            val canFav = if (recent) realFolder != null else !remote || MtpPaths.isRememberedPath(path)
            val favLabel = if (fav) "Remove favourite" else "Add favourite"
            val favIcon = if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder
            var menu by remember { mutableStateOf(false) }
            @Composable
            fun Item(label: String, icon: ImageVector, action: () -> Unit) = DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = { Icon(icon, contentDescription = null) },
                onClick = {
                    menu = false
                    action()
                },
            )
            if (!compact) {
                TipIconButton("Filter names (Ctrl+I)", onClick = onFilter) { Icon(Icons.Rounded.FilterList, contentDescription = "Filter names") }
                TipIconButton("Search files (Ctrl+F)", onClick = { vm.showOverlay(Overlay.SEARCH) }) { Icon(Icons.Rounded.Search, contentDescription = "Search files") }
            }
            if (compact) {
                // Phones (todo §6.1): New, the favourite star and Settings share one menu, so the
                // breadcrumbs keep more room than one more icon would leave them.
                Box {
                    TipIconButton("More", onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        Item("Filter names", Icons.Rounded.FilterList, onFilter)
                        Item("Search files", Icons.Rounded.Search) { vm.showOverlay(Overlay.SEARCH) }
                        Item("Sort…", Icons.AutoMirrored.Rounded.Sort) { sort.onOpen(true) }
                        if ((!remote || writableArchive) && !bucket && (!recent || realFolder != null)) Item("New text file", Icons.AutoMirrored.Rounded.NoteAdd) { onNew(NewItem.FILE) }
                        if ((!recent || realFolder != null) && !readOnly) Item("New folder", Icons.Rounded.CreateNewFolder) { onNew(NewItem.FOLDER) }
                        if (realFolder != null) Item("Open folder", Icons.Rounded.FolderOpen) { vm.openFolder(realFolder) }
                        if (canFav) Item(favLabel, favIcon) { vm.toggleFavourite(favPath) }
                        if (trash) Item("Empty trash", Icons.Rounded.DeleteForever, onEmptyTrash)
                        Item("Settings", Icons.Rounded.Settings) { vm.showOverlay(Overlay.SETTINGS) }
                        if (lecture != null) {
                            HorizontalDivider()
                            LectureItems(lecture) { menu = false }
                        }
                    }
                    // Opened from the menu item or `S`, in the menu's place.
                    SortMenu(sort)
                }
            } else if (recent && realFolder == null) {
                TipIconButton("Settings (Ctrl+Shift+,)", onClick = { vm.showOverlay(Overlay.SETTINGS) }) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
            } else if (!remote) {
                if (realFolder != null) {
                    TipIconButton("Open folder", onClick = { vm.openFolder(realFolder) }) { Icon(Icons.Rounded.FolderOpen, contentDescription = "Open folder") }
                }
                Box {
                    TipIconButton("New", onClick = { menu = true }) { Icon(Icons.Rounded.Add, contentDescription = "New") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        Item("New text file (Ctrl+Alt+N)", Icons.AutoMirrored.Rounded.NoteAdd) { onNew(NewItem.FILE) }
                        Item("New folder (F10)", Icons.Rounded.CreateNewFolder) { onNew(NewItem.FOLDER) }
                    }
                }
                TipIconButton(favLabel, onClick = { vm.toggleFavourite(favPath) }) { Icon(favIcon, contentDescription = favLabel) }
                if (lecture != null) {
                    var lectureMenu by remember { mutableStateOf(false) }
                    Box {
                        TipIconButton("Videos: listen as lectures?", onClick = { lectureMenu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "Lecture folder") }
                        DropdownMenu(expanded = lectureMenu, onDismissRequest = { lectureMenu = false }) { LectureItems(lecture) { lectureMenu = false } }
                    }
                }
                TipIconButton("Settings (Ctrl+Shift+,)", onClick = { vm.showOverlay(Overlay.SETTINGS) }) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
            } else {
                if (trash) {
                    TipIconButton("Empty trash", onClick = onEmptyTrash) { Icon(Icons.Rounded.DeleteForever, contentDescription = "Empty trash") }
                }
                // Device folders (todo §9.8 item 2): only folders can be made there; nothing in a RAR.
                if (writableArchive) {
                    TipIconButton("New text file (Ctrl+Alt+N)", onClick = { onNew(NewItem.FILE) }) {
                        Icon(Icons.AutoMirrored.Rounded.NoteAdd, contentDescription = "New text file")
                    }
                }
                if (!readOnly) {
                    TipIconButton("New folder (F10)", onClick = { onNew(NewItem.FOLDER) }) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder")
                    }
                }
                if (canFav) TipIconButton(favLabel, onClick = { vm.toggleFavourite(path) }) { Icon(favIcon, contentDescription = favLabel) }
                TipIconButton("Settings (Ctrl+Shift+,)", onClick = { vm.showOverlay(Overlay.SETTINGS) }) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
            }
        }
    }
}

/** The lecture override of a folder of videos (todo §3.6): its [mode] and how to change it. */
internal class LectureChoice(val mode: Int, val onPick: (Int) -> Unit)

/** *Listen as audio* / *Not a lecture folder* / *Decide automatically*, the current one checked. */
@Composable
private fun LectureItems(choice: LectureChoice, close: () -> Unit) {
    listOf(
        LECTURE_YES to "Listen as audio (lectures)",
        LECTURE_NO to "Not a lecture folder",
        LECTURE_AUTO to "Decide automatically",
    ).forEach { (mode, label) ->
        DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { if (choice.mode == mode) Icon(Icons.Rounded.Check, contentDescription = "Chosen") else Spacer(Modifier.size(24.dp)) },
            onClick = {
                close()
                choice.onPick(mode)
            },
        )
    }
}

/** The folder's sort menu and what it needs; [own] = the folder has its own order, not the default. */
private class SortChoice(
    val spec: SortSpec,
    val own: Boolean,
    val open: Boolean,
    val onOpen: (Boolean) -> Unit,
    val onPick: (SortBy, Boolean) -> Unit,
    val onReset: () -> Unit,
    /** *Arrange favourites…*; null when the folder has fewer than two favourites. */
    val onArrange: (() -> Unit)? = null,
    /** *Favourites in folder order*; null without an order of their own. */
    val onResetFavourites: (() -> Unit)? = null,
)

/**
 * The folder's own order (README §2, "Folder view"): name (natural order) or date modified,
 * ascending or descending. Kept per folder between runs; "Default order" forgets it.
 */
@Composable
private fun SortMenu(c: SortChoice) {
    DropdownMenu(expanded = c.open, onDismissRequest = { c.onOpen(false) }) {
        @Composable
        fun Option(label: String, checked: Boolean, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { if (checked) Icon(Icons.Rounded.Check, contentDescription = null) else Spacer(Modifier.size(24.dp)) },
            enabled = enabled,
            onClick = {
                c.onOpen(false)
                action()
            },
        )
        val by = c.spec.by
        // A new key starts in its natural direction: names A–Z, dates newest first.
        Option("Name", by == SortBy.NAME) { if (by != SortBy.NAME) c.onPick(SortBy.NAME, false) }
        Option("Date modified", by == SortBy.DATE) { if (by != SortBy.DATE) c.onPick(SortBy.DATE, true) }
        HorizontalDivider()
        val (asc, desc) = when (by) {
            SortBy.NAME -> "A to Z" to "Z to A"
            SortBy.DATE -> "Oldest first" to "Newest first"
            else -> "Ascending" to "Descending"
        }
        Option(asc, !c.spec.descending) { c.onPick(by, false) }
        Option(desc, c.spec.descending) { c.onPick(by, true) }
        HorizontalDivider()
        Option("Default order", !c.own, enabled = c.own) { c.onReset() }
        if (c.onArrange != null || c.onResetFavourites != null) HorizontalDivider()
        c.onArrange?.let { Option("Arrange favourites…", checked = false, action = it) }
        c.onResetFavourites?.let { Option("Favourites in folder order", checked = false, action = it) }
    }
}

/**
 * Small thumbnail-size slider in the top bar (README §4). It steps through the same sizes as
 * pinch and `Ctrl` + wheel; the value is a setting, so it is kept between runs.
 */
@Composable
private fun TileSizeSlider(tileDp: Int, width: Dp = 112.dp, onChange: (Int) -> Unit) =
    StepSlider(TILE_STEPS, tileDp, Icons.Rounded.GridView, "Thumbnail size", width, onChange)

/** Contextual bar of selection mode (README §4.6). */
@Composable
private fun SelectionBar(browser: BrowserState, remote: Boolean, recent: Boolean, favourites: Set<String>, manualOrder: Boolean, onResetOrder: () -> Unit) {
    val statusTop = topInset()
    if (browser.placing) {
        // *Place before…*: the next tap on a favourite decides.
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(top = statusTop).height(TOP_BAR_HEIGHT).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TipIconButton("Cancel (Esc)", onClick = { browser.placing = false }) { Icon(Icons.Rounded.Close, contentDescription = "Cancel") }
                Text(
                    "Tap the favourite to place ${browser.selection.size} before",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(top = statusTop).height(TOP_BAR_HEIGHT).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TipIconButton("Cancel (Esc)", onClick = browser::clearSelection) { Icon(Icons.Rounded.Close, contentDescription = "Cancel") }
            // Actions take only what's in sight; ones the filter hides stay selected for when it's cleared.
            val shown = browser.selectedEntries().size
            val hidden = browser.selection.size - shown
            Text(if (hidden > 0) "$shown selected · $hidden hidden by the filter" else "$shown selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            // Selected favourites: one tap per step (README §2, "Favourite files"); Select all moves to ⋮.
            val placeable = browser.canPlace()
            if (placeable) {
                TipIconButton("Place earlier", onClick = { browser.placeStep(-1) }, enabled = browser.canStep(-1)) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Place earlier")
                }
                TipIconButton("Place later", onClick = { browser.placeStep(1) }, enabled = browser.canStep(1)) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Place later")
                }
            } else {
                TipIconButton("Select all (Ctrl+A)", onClick = browser::selectAll) { Icon(Icons.AutoMirrored.Rounded.PlaylistAddCheck, contentDescription = "Select all") }
            }
            val favs = browser.favouriteCandidates(browser.selectedEntries())
            if (favs.isNotEmpty()) {
                val all = favourites.containsAll(favs)
                val label = if (all) "Remove from favourites" else "Add to favourites"
                TipIconButton(label, onClick = { browser.toggleFavourites(browser.selectedEntries()) }) {
                    Icon(if (all) Icons.Rounded.Star else Icons.Rounded.StarBorder, contentDescription = label)
                }
            }
            if (browser.openWithTargets().isNotEmpty()) {
                TipIconButton("Open with… (Ctrl+O)", onClick = browser::openWithTargetFiles) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open with…")
                }
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                TipIconButton("More", onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (placeable) DropdownMenuItem(text = { Text("Select all (Ctrl+A)") }, onClick = { menu = false; browser.selectAll() })
                    DropdownMenuItem(text = { Text("Invert selection") }, onClick = { menu = false; browser.invert() })
                    browser.openWithTargets().singleOrNull()?.takeIf(::canPrint)?.let { e ->
                        DropdownMenuItem(text = { Text("Print…") }, onClick = { menu = false; browser.clearSelection(); browser.print(e) })
                    }
                    // The selected favourites' place among the others (README §2, "Favourite files"), without dragging.
                    if (placeable) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Place first") }, enabled = browser.canStep(-1), onClick = { menu = false; browser.placeAtEnd(last = false) })
                        DropdownMenuItem(text = { Text("Place last") }, enabled = browser.canStep(1), onClick = { menu = false; browser.placeAtEnd(last = true) })
                        DropdownMenuItem(text = { Text("Place before…") }, onClick = { menu = false; browser.placing = true })
                    }
                    if (browser.shownFavourites.size > 1) {
                        DropdownMenuItem(text = { Text("Arrange favourites…") }, onClick = { menu = false; browser.clearSelection(); browser.arranging = true })
                    }
                    if (manualOrder) {
                        DropdownMenuItem(text = { Text("Reset favourites order") }, onClick = { menu = false; browser.clearSelection(); onResetOrder() })
                    }
                    HorizontalDivider()
                    // Recent files (todo §12.1): where the file really is.
                    val single = browser.selectedEntries().singleOrNull()
                    if (recent && single != null) DropdownMenuItem(text = { Text("Open folder") }, onClick = { menu = false; browser.openFolderOf(single) })
                    // Device folders (todo §9): no share, the files aren't on this phone.
                    if (!remote && LocalUiPlatform.current.canShare) DropdownMenuItem(text = { Text("Share") }, onClick = { menu = false; browser.share(browser.selectedEntries()) })
                    if (browser.canDelete) DropdownMenuItem(text = { Text("Move to…") }, onClick = { menu = false; browser.transfer(browser.selectedEntries(), true) })
                    DropdownMenuItem(text = { Text("Copy to…") }, onClick = { menu = false; browser.transfer(browser.selectedEntries(), false) })
                    val platform = LocalUiPlatform.current
                    if (!remote) DropdownMenuItem(text = { Text("Copy path") }, onClick = { menu = false; browser.copyPaths(browser.selectedEntries(), platform); browser.clearSelection() })
                    if (browser.canCompress) DropdownMenuItem(text = { Text("Compress…") }, onClick = { menu = false; browser.compressing = browser.selectedEntries() })
                    if (browser.canTrash(browser.selectedEntries(), platform)) {
                        DropdownMenuItem(text = { Text("Move to trash") }, onClick = { menu = false; browser.trash(browser.selectedEntries(), platform) })
                    }
                    if (browser.canDelete) DropdownMenuItem(text = { Text("Delete (Del)") }, onClick = { menu = false; browser.delete(browser.selectedEntries()) })
                    if (browser.inTrash) {
                        DropdownMenuItem(text = { Text("Put back") }, onClick = { menu = false; browser.restoreFromTrash(browser.selectedEntries()) })
                        DropdownMenuItem(text = { Text("Delete for good (Del)") }, onClick = { menu = false; browser.confirmPurge = browser.selectedEntries() })
                    }
                }
            }
        }
    }
}

/**
 * Draggable fast-scroll thumb with a position bubble (README §8.1): flinging through 29k items
 * by finger alone is not usable.
 */
@Composable
private fun FastScroller(grid: LazyGridState, entries: List<FileEntry>, sortBy: SortBy, gate: ScrollGate, usage: DiskUsage?, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val show = rememberScrolling(grid.isScrollInProgress || gate.dragging, lingerMs = 1500)
    var dragY by remember { mutableFloatStateOf(-1f) }
    val info = grid.layoutInfo
    val total = info.totalItemsCount
    val visible = info.visibleItemsInfo.size
    if (total <= visible * 3 || visible == 0) return
    val density = LocalDensity.current
    val thumbH = with(density) { 48.dp.toPx() }
    BoxWithConstraints(modifier.fillMaxHeight().width(36.dp)) {
        val trackH = constraints.maxHeight.toFloat()
        val range = (total - visible).coerceAtLeast(1)
        val frac = if (dragY >= 0) ((dragY - thumbH / 2) / (trackH - thumbH)).coerceIn(0f, 1f)
        else (grid.firstVisibleItemIndex.toFloat() / range).coerceIn(0f, 1f)
        val y = frac * (trackH - thumbH)

        fun jump(py: Float) {
            dragY = py
            val f = ((py - thumbH / 2) / (trackH - thumbH)).coerceIn(0f, 1f)
            scope.launch { grid.scrollToItem((f * range).roundToInt()) }
        }

        // Only grabbable while visible (after a scroll), so the strip never blocks the tiles under it.
        val grabbable = show || gate.dragging
        Box(
            Modifier
                .fillMaxSize()
                .then(if (!grabbable) Modifier else Modifier.pointerInput(trackH) {
                    detectVerticalDragGestures(
                        onDragStart = { o ->
                            gate.dragging = true
                            jump(o.y)
                        },
                        onDragEnd = {
                            gate.dragging = false
                            dragY = -1f
                        },
                        onDragCancel = {
                            gate.dragging = false
                            dragY = -1f
                        },
                    ) { change, _ ->
                        change.consume()
                        jump(change.position.y)
                    }
                }),
        ) {
            AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .offset { IntOffset(0, y.roundToInt()) }
                            .align(Alignment.TopEnd)
                            .padding(end = 3.dp)
                            .width(8.dp)
                            .height(48.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
                    )
                }
            }
        }
        if (dragY >= 0) {
            val idx = ((frac * range).roundToInt() - 1).coerceIn(0, max(0, entries.size - 1))
            val label = entries.getOrNull(idx)?.let { e -> usage?.label(e) ?: bubbleLabel(e, sortBy) } ?: ""
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .offset { IntOffset(-with(density) { 96.dp.roundToPx() }, y.roundToInt()) }
                    .align(Alignment.TopEnd),
            ) {
                Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

private fun bubbleLabel(e: FileEntry, sortBy: SortBy): String = when (sortBy) {
    SortBy.NAME -> e.name.firstOrNull()?.uppercaseChar()?.toString() ?: ""
    SortBy.DATE -> SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(Date(e.mtime))
    SortBy.SIZE -> TextFormat.size(e.size)
    SortBy.TYPE -> File(e.name).extension.lowercase().ifEmpty { "—" }
}

/** The live player for the book playing, else its saved history; null = never listened to (todo §10.1). */
private fun listenStatus(path: String, now: NowPlaying?, books: Map<String, FolderHistory>): ListenStatus? {
    if (now != null && now.folder == path) {
        return ListenStatus(now.index, now.count, now.positionMs, now.durationMs, finished = false, playing = now.playing)
    }
    val h = books[path] ?: return null
    // A row with only music mode saved, or a book started over: nothing heard yet.
    if (h.currentPath == null && !h.finished) return null
    return ListenStatus(h.index, h.total, h.positionMs, h.durationMs, h.finished)
}

/**
 * The character a key press types into a name, in any keyboard layout, without Ctrl or Alt held; null
 * for Shift, arrows and other keys that type nothing. Those report 0xFFFF on the desktop (AWT's
 * CHAR_UNDEFINED), which is why the code point's type is checked, not only its range.
 */
fun typedText(ev: KeyEvent): String? = if (ev.isCtrlPressed || ev.isAltPressed) null else typedChar(ev.utf16CodePoint)

fun typedChar(c: Int): String? =
    if (c < 0x20 || !Character.isValidCodePoint(c) || Character.getType(c) in NOT_TYPED) null else String(Character.toChars(c))

private val NOT_TYPED = setOf(
    Character.CONTROL, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE, Character.FORMAT,
).map { it.toInt() }.toSet()
