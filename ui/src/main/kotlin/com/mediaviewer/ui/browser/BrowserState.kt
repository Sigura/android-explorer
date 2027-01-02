package com.mediaviewer.ui.browser

import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.platform.OtherApps
import com.mediaviewer.ui.common.canPrint
import java.io.File
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.OpenWith
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.Sorting
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.UiPlatform
import kotlinx.coroutines.launch
import com.mediaviewer.data.fs.Archives
import com.mediaviewer.data.fs.TrashPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A move or copy waiting for its destination in the folder picker. */
data class Transfer(val move: Boolean, val entries: List<FileEntry>)

/** Selection mode and tile actions of the folder view (README §4.5, §4.6). */
@Stable
class BrowserState(
    private val vm: AppViewModel,
    private val apps: OtherApps,
    val grid: LazyGridState,
) {
    private var picked by mutableStateOf<Set<String>>(emptySet())

    /** In the order picked (insertion-ordered sets): *Open with…* hands the files over in that order. */
    var selection: Set<String>
        get() = picked
        private set(value) {
            picked = value
            vm.saveSelection(vm.listing.value?.path, value)
        }
    val selectionMode: Boolean get() = selection.isNotEmpty()

    /** Current entries, without the back tile (grid index = entry index + [lead]). */
    var entries: List<FileEntry> = emptyList()

    /** 1 with the back tile in front of the entries, 0 in a top folder, which has none. */
    var lead = 1

    /** An arrow at the grid's edge from the focused item: true when it took the focus out (side panel, top bar). */
    var leaveGrid: (Key) -> Boolean = { false }

    /** The folder's favourites, in the order on screen; worked out once per listing or favourites change (see [favouritesOf]). */
    var shownFavourites: List<String> = emptyList()

    /** Root position of the grid, for drag-to-select hit testing. */
    var gridOrigin: Offset = Offset.Zero

    /** The tile with keyboard focus, for Delete, `Ctrl` + C and Page Up / Down (README §2, "Desktops"). */
    var focused: FileEntry? by mutableStateOf(null)

    /**
     * The last focused file, kept while the focus is in the information panel (its video's buttons, the name
     * being selected) or outside the folder: the panel shows it and its tile keeps the focus mark. Only another
     * tile's focus replaces it.
     */
    var current: FileEntry? by mutableStateOf(null)

    var pendingTransfer by mutableStateOf<Transfer?>(null)

    /** *Compress*: the items whose archive name and format the dialog asks for. */
    var compressing by mutableStateOf<List<FileEntry>?>(null)

    /** *Rename* (F2, the item menu): the item whose new name the dialog asks for. */
    var renaming by mutableStateOf<FileEntry?>(null)

    /** Set by the folder view: items here can be renamed, and Ctrl + V pastes here. */
    var canRename by mutableStateOf(false)
    var canPaste by mutableStateOf(false)

    /**
     * The folder is on an MTP device (todo §9): share, the clipboard, new text files, favourites
     * and editing are left out, and files are fetched before they open. Delete, move, copy and
     * new folders work (todo §9.8 items 1, 2).
     */
    val remote: Boolean get() = MtpPaths.isMtp(vm.listing.value?.path) || inArchive || inTrash

    /** The system trash as a folder (owner, 2027-01-01): nothing is made or dropped there; items go back or go for good. */
    val inTrash: Boolean get() = TrashPaths.isTrash(vm.listing.value?.path)

    /** *Delete for good* or *Empty trash*, waiting for the user's yes. */
    var confirmPurge by mutableStateOf<List<FileEntry>?>(null)

    fun restoreFromTrash(list: List<FileEntry>) {
        if (list.isEmpty()) return
        clearSelection()
        focusAfter(list)
        vm.restoreFromTrash(list)
    }

    fun deleteFromTrash(list: List<FileEntry>) {
        confirmPurge = null
        if (list.isEmpty()) return
        clearSelection()
        focusAfter(list)
        vm.deleteFromTrash(list)
    }

    /**
     * A folder inside an archive (todo §14.1): read-only, so nothing is made, pasted, dropped, renamed, moved
     * or deleted there; files are unpacked before they open, as device files are fetched ([remote]).
     */
    val inArchive: Boolean get() = vm.listing.value?.path?.let(Archives::isKnown) == true

    /** The alias of the SSH host the folder is on (spec §5.2 item 8): Delete is for good and always asks. */
    val host: String? get() = vm.hostOf(vm.listing.value?.path)

    /** A recent files folder (todo §12.1): its source folders open but can't be selected; files offer *Open folder*. */
    val inRecent: Boolean get() = RecentPaths.isRecent(vm.listing.value?.path)

    private fun selectable(e: FileEntry) = !RecentPaths.isRecent(e.path)

    private var dragAnchor = -1
    /** Where `Shift` + arrows start ([extendTo]): the last clicked item, or the focused one when the range began. */
    private var rangeAnchor: String? = null
    /** The selection from before the range began: `Shift` + arrows add the range to it, never drop it. */
    private var rangeBase: Set<String> = emptySet()
    private var dragSelecting = true
    private var dragBase: Set<String> = emptySet()

    /** A selected favourite held down: dragged onto another favourite, the selected favourites move there. */
    private var reorder: FileEntry? = null
    private var reorderMoved = false
    /** The favourite the held one would land at, for its tile's mark. */
    var reorderTarget by mutableStateOf<String?>(null)
        private set

    /** *Place before…*: the next tap on a favourite puts the selected favourites in front of it. */
    var placing by mutableStateOf(false)

    /** The item whose right-click menu the menu key or `Shift` + F10 asked for; its tile opens it and clears this. */
    var menuRequest by mutableStateOf<String?>(null)

    /** *Arrange favourites* is open. */
    var arranging by mutableStateOf(false)

    /** A favourite just placed from the menu, for the grid to scroll to. */
    var reveal by mutableStateOf<String?>(null)

    fun goUp() = vm.goUp()

    /** The Up tile's name line (owner, 2027-01-01): the folder Up opens, then the one it leaves. */
    fun upLabel(): String {
        val here = vm.listing.value?.path ?: return ".."
        val parent = vm.parentOf(here) ?: return ".."
        fun name(p: String) = when {
            RecentPaths.isRecent(p) -> vm.recentFiles.titleOf(p)
            else -> vm.volumes.value.firstOrNull { it.path == p }?.label ?: File(p).name.ifEmpty { p }
        }
        return "${name(parent)} / ${name(here)}"
    }

    /** [anyway]: a desktop double-click, which opens in selection mode too (owner, 2027-01-02); taps there only toggle. */
    fun open(e: FileEntry, anyway: Boolean = false) {
        val selecting = selectionMode && !anyway
        if (MtpPaths.isMtp(e.path) || Archives.isInside(e.path)) return openRemote(e, selecting)
        when {
            e.isFolder -> vm.openFolder(e.path)
            // An archive this app reads opens as a folder (todo §14.1); others go to other apps.
            Archives.isArchive(e) && !selecting -> vm.viewModelScope.launch {
                if (withContext(Dispatchers.IO) { Archives.split(e.path) } != null) vm.openFolder(e.path) else openWith(e, chooser = false)
            }
            e.isMedia -> vm.openSlideshow(e)
            e.type == MediaType.PARTIAL || selecting -> Unit
            // The book player (todo §4.1); other apps from the context menu.
            e.type == MediaType.OTHER && e.other == OtherKind.AUDIO -> vm.playAudio(e, orElse = { openWith(e, chooser = false) }, listed = entries.takeIf { inRecent })
            // The viewer (README §3.11); other apps from the context menu.
            e.type == MediaType.OTHER && e.other == OtherKind.PDF -> vm.openPdf(e)
            canEdit(e) && vm.settings.value.textInApp -> edit(e)
            else -> openWith(e, chooser = false)
        }
    }

    private fun openRemote(e: FileEntry, selecting: Boolean = selectionMode) {
        when {
            e.isFolder -> vm.openFolder(e.path)
            e.isMedia -> vm.openSlideshow(e)
            e.type == MediaType.PARTIAL || selecting -> Unit
            // The book player streams from the device (todo §11.4); other apps get a copy, as they do of a file in an archive.
            e.type == MediaType.OTHER && e.other == OtherKind.AUDIO && !Archives.isInside(e.path) ->
                vm.playAudio(e, orElse = { vm.openDeviceFileWith(e) { local -> apps.open(local, chooser = false) } })
            e.type == MediaType.OTHER && e.other == OtherKind.PDF -> {
                val folder = vm.listing.value?.path
                vm.openDeviceFileWith(e) { local -> vm.openPdf(local, folder).let { true } }
            }
            else -> vm.openDeviceFileWith(e) { local -> apps.open(local, chooser = false) }
        }
    }

    /**
     * Text, code, and files of unknown type, which may turn out to be text (todo §6.2). The editor
     * checks the content: binary or very large files still open with another app.
     */
    fun canEdit(e: FileEntry): Boolean =
        !MtpPaths.isMtp(e.path) && e.type == MediaType.OTHER && (e.other.hasTextPreview || e.other == OtherKind.UNKNOWN)

    /** The context menu offers Edit when a tap opens text files with other apps. */
    fun offersEdit(e: FileEntry): Boolean = canEdit(e) && !vm.settings.value.textInApp

    fun edit(e: FileEntry) {
        if (selectionMode) return
        vm.openText(e, orElse = { openWith(e, chooser = false) })
    }

    /** *Open folder*: the file's own folder, focused on it (todo §12.1). */
    fun openFolderOf(e: FileEntry) {
        clearSelection()
        vm.openContainingFolder(e)
    }

    /** `Shift` + Enter and "Play in slideshow": media never leave the app. */
    fun openInApp(e: FileEntry) {
        if (e.isMedia) vm.openSlideshow(e) else open(e)
    }

    /** *Print* (README §3.11): a PDF, a text or code file, or an image, through the system print dialog. */
    fun print(e: FileEntry) {
        if (selectionMode || !canPrint(e)) return
        val charset = vm.thumbnails.legacyCharset
        apps.print(e) { (TextFile.load(File(e.path), charset, TextDecode.cyrillicDetector) as? TextFile.Load.Ok)?.doc?.text }
    }

    /** Context menu "Open with…": always the system chooser. */
    fun openWith(e: FileEntry, chooser: Boolean = true) {
        if (selectionMode) return
        if (MtpPaths.isMtp(e.path)) return vm.openDeviceFileWith(e) { local -> apps.open(local, chooser) }
        vm.viewModelScope.launch {
            // A video watched halfway starts there in the other player too (todo §3.6).
            val position = if (e.type == MediaType.VIDEO) vm.listenPosition(e.path) else 0L
            if (!apps.open(e, chooser, position)) vm.errors.notify("No app can open ${e.name}", e.path, log = false)
        }
    }

    /** Long press / double-click / right-click / Space: enter selection mode, or toggle. */
    fun select(e: FileEntry) {
        dragBase = selection
        dragAnchor = entries.indexOfFirst { it.path == e.path }
        dragSelecting = e.path !in selection
        toggle(e)
    }

    /**
     * A desktop mouse click (README §2, "Desktops"); the double-click that opens a file or folder is the tile's.
     * A plain click only focuses the item, which becomes where `Shift` + arrows start ([extendTo]); folders
     * too (owner, 2027-01-02). With a selection it also clears it, as in Dolphin, so Delete never acts on items
     * out of sight; a double-click brings it back ([undoClickClear]) and opens, and the selection waits in its folder.
     * `Ctrl` + click toggles, `Shift` + click
     * adds a range ([selectRangeTo]). Returns whether the click did something at once, so the second
     * click of a double-click is left alone.
     */
    fun desktopClick(e: FileEntry, ctrl: Boolean, shift: Boolean): Boolean {
        val acted = when {
            ctrl -> toggle(e).let { true }
            shift -> selectRangeTo(e).let { true }
            placing -> placeBefore(e).let { true }
            else -> false
        }
        clearedByClick = if (!ctrl && !shift && !placing && selection.isNotEmpty()) selection.also { selection = emptySet() } else null
        rangeAnchor = e.path
        rangeBase = selection
        return acted
    }

    private var clearedByClick: Set<String>? = null

    /** The second click of a double-click: the selection the first one cleared comes back, to be left in this folder. */
    fun undoClickClear() {
        clearedByClick?.let { selection = it }
        clearedByClick = null
    }

    /**
     * `Shift` + click and `Shift` + Tab: every item from the last selected one (or, with nothing selected,
     * the last clicked or the focused one) to [e] joins the selection.
     */
    fun selectRangeTo(e: FileEntry) {
        val idx = entries.indexOfFirst { it.path == e.path }
        if (idx < 0) return
        val from = (selection.lastOrNull() ?: rangeAnchor ?: focused?.path)
            ?.let { a -> entries.indexOfFirst { it.path == a } }?.takeIf { it >= 0 } ?: idx
        val range = if (from <= idx) from..idx else from downTo idx
        selection = selection + range.map { entries[it] }.filter(::selectable).map { it.path }
    }

    /**
     * `Shift` + arrows: the range from where it started (the last click, or the focused item when the range
     * began) to [e], added to what was selected before the range began (owner, 2027-01-01).
     */
    fun extendTo(e: FileEntry) {
        val idx = entries.indexOfFirst { it.path == e.path }
        if (idx < 0) return
        val anchorPath = rangeAnchor?.takeIf { a -> entries.any { it.path == a } } ?: run {
            rangeBase = selection
            focused?.path ?: e.path
        }
        rangeAnchor = anchorPath
        val anchor = entries.indexOfFirst { it.path == anchorPath }.takeIf { it >= 0 } ?: idx
        selection = rangeBase + (minOf(anchor, idx)..maxOf(anchor, idx)).map { entries[it] }.filter(::selectable).map { it.path }
    }

    /** A plain arrow, Esc or a new selection: the next `Shift` + arrow starts from the focused item. */
    fun resetRange() {
        rangeAnchor = null
    }

    /** What a context-menu action applies to: the selection if [e] is part of it, else [e] alone. */
    fun targets(e: FileEntry): List<FileEntry> = if (e.path in selection) selectedEntries() else listOf(e)

    /**
     * The files *Open with…* in the selection bar and `O` act on: the selected ones in the order picked, or the
     * focused tile. Empty when a folder is among them, or for several files on a device (they'd need fetching first).
     */
    fun openWithTargets(): List<FileEntry> =
        openable(if (selectionMode) OpenWith.inSelectionOrder(selection, entries) { it.path } else listOfNotNull(focused))

    /** [list], or empty when *Open with…* can't take it: a folder among them, or several files on a device. */
    fun openable(list: List<FileEntry>): List<FileEntry> =
        if (list.any { it.isFolder || it.type == MediaType.PARTIAL } || list.size > 1 && remote) emptyList() else list

    /**
     * Touch has no context menu: the selection bar and `O` reach other apps (README §3.11). One file opens as
     * before (`ACTION_VIEW`, the chooser); several go to one app together. Ends the selection.
     */
    fun openWithTargetFiles() = openWithFiles(openWithTargets())

    /** *Open with…* in the selection bar, `O` and the right-click menu: one file to the chooser, several to one app together. */
    fun openWithFiles(files: List<FileEntry>) {
        val list = openable(files)
        if (list.isEmpty()) return
        clearSelection()
        if (list.size == 1) return openWith(list[0])
        vm.viewModelScope.launch {
            if (!apps.openAll(list)) vm.errors.notify("No app can open these ${list.size} files", log = false)
        }
    }

    /** Delete key and `Ctrl` + C: the selection, or the focused tile. */
    fun keyTargets(): List<FileEntry> = if (selectionMode) selectedEntries() else listOfNotNull(focused)

    /** Set by the folder view: what's cut and waiting for a paste, drawn faded. */
    var cutPaths by mutableStateOf<Set<String>>(emptySet())

    /**
     * `Ctrl` + X: cut here, and on the system clipboard as a cut where the platform has one, so other apps see it. Another
     * copy or cut, here or in any app, replaces it there, and then the cut here ends too.
     */
    fun cut(list: List<FileEntry>, platform: UiPlatform) {
        vm.cut(list)
        val mine = vm.cut.value
        if (mine.isNotEmpty()) platform.cutFiles(mine) { if (vm.cut.value === mine) vm.clearCut() }
    }

    /** *Paste into folder* in a folder's menu: what Ctrl + V would paste here goes into [folder]. */
    fun pasteInto(folder: FileEntry) = vm.pasteInto(folder.path)

    /** Entries of an archive to the clipboard: unpacked first (todo §14.12), unless the platform [UiPlatform.copiesFoldersAndArchived]. */
    fun copyArchived(list: List<FileEntry>, platform: UiPlatform) {
        if (!platform.copiesFoldersAndArchived) return vm.copyArchived(list, platform::copyFiles)
        vm.clearCut()
        platform.copyFiles(list)
    }

    /** An archive that takes changes (todo §14.12), set by the folder view: Delete works in it. */
    var archiveWritable by mutableStateOf(false)

    /** Delete in the menus and the Delete key: not in an archive that can't be changed (RAR). */
    val canDelete: Boolean get() = (!inArchive || archiveWritable) && !inTrash && bucketReadOnly == null

    /** In an AWS bucket (spec §5.2 item 10) that S3 refused a change in: its reason; nothing is moved or deleted there. */
    val bucketReadOnly: String? get() = vm.awsUi.accounts.value.readOnlyReason(host)

    /**
     * A Delete on an SSH host, waiting for the user's yes: nothing can be undone there. Everywhere else files and
     * folders go without asking, with Undo; a Delete without Undo asks (owner, 2027-01-01).
     */
    var confirmDelete by mutableStateOf<List<FileEntry>?>(null)

    fun delete(list: List<FileEntry>, confirmed: Boolean = false) {
        if (list.isEmpty() || !canDelete) return
        if (!confirmed && host != null) {
            confirmDelete = list
            return
        }
        confirmDelete = null
        clearSelection()
        focusAfter(list)
        vm.delete(list)
    }

    /**
     * Before [list] is deleted or trashed: the item after the focused one (or after the last of them) takes the
     * focus, or the one before them at the end of the folder (owner, 2027-01-01).
     */
    private fun focusAfter(list: List<FileEntry>) {
        val gone = list.mapTo(HashSet()) { it.path }
        val at = focused?.path?.takeIf { it in gone }?.let { f -> entries.indexOfFirst { it.path == f } }
            ?: entries.indexOfLast { it.path in gone }
        if (at < 0) return
        val next = entries.subList(at + 1, entries.size).firstOrNull { it.path !in gone }
            ?: entries.subList(0, at).lastOrNull { it.path !in gone }
        next?.let { vm.setFocusTarget(it.path) }
    }

    /** *Copy path* and *Compress* in the menus: files on this phone or computer, all in this folder. */
    val canCompress: Boolean get() = !remote && !inRecent

    fun copyPaths(list: List<FileEntry>, platform: UiPlatform) {
        if (list.isNotEmpty()) platform.copyPath(list.joinToString("\n") { it.path })
    }

    /** *Move to trash* in the menus: not on a device, where there is no trash. */
    fun canTrash(list: List<FileEntry>, platform: UiPlatform): Boolean =
        list.isNotEmpty() && !remote && host == null && (vm.hasSystemTrash || platform.canTrash(list))

    fun trash(list: List<FileEntry>, platform: UiPlatform) {
        if (list.isEmpty()) return
        clearSelection()
        focusAfter(list)
        if (vm.hasSystemTrash) return vm.moveToTrash(list)
        vm.viewModelScope.launch {
            val (moved, left) = platform.moveToTrash(list)
            vm.trashedElsewhere(moved, left)
        }
    }

    fun share(list: List<FileEntry>) {
        if (remote) return
        clearSelection()
        apps.share(list.filter { !it.isFolder })
    }

    fun transfer(list: List<FileEntry>, move: Boolean) {
        if (list.isNotEmpty() && (!move || canDelete)) pendingTransfer = Transfer(move, list)
    }

    fun toggle(e: FileEntry) {
        if (!selectable(e)) return
        selection = if (e.path in selection) selection - e.path else selection + e.path
    }

    fun selectAll() {
        selection = entries.filter(::selectable).mapTo(LinkedHashSet()) { it.path }
    }

    /** In a recent group, the listed files of the source folder [e] join the selection. */
    fun selectFilesOf(e: FileEntry) {
        val files = vm.recentFiles.filesOf(e.path).toHashSet()
        selection = selection + entries.filter { it.path in files }.map { it.path }
    }

    fun invert() {
        selection = entries.mapNotNullTo(LinkedHashSet()) { if (it.path in selection || !selectable(it)) null else it.path }
    }

    fun clearSelection() {
        selection = emptySet()
        rangeAnchor = null
        rangeBase = emptySet()
        placing = false
    }

    /** Leaving the folder or deleting ends selection mode (README §4.6). */
    fun prune(valid: List<FileEntry>) {
        if (selection.isEmpty()) return
        val paths = valid.mapTo(HashSet()) { it.path }
        val kept = selection.filterTo(LinkedHashSet()) { it in paths }
        if (kept.size != selection.size) selection = kept
        if (kept.isEmpty()) placing = false
    }

    fun selectedEntries(): List<FileEntry> = entries.filter { it.path in selection }

    /** The selection saved before the process was killed, once [entries] are listed in full. */
    fun restoreSelection() {
        val folder = vm.listing.value?.path ?: return
        val saved = vm.takeSavedSelection(folder).ifEmpty { vm.takeLeftSelection(folder).toList() }
        if (saved.isEmpty()) {
            // Drops a selection left in another folder, so it never comes back here.
            vm.saveSelection(folder, selection)
            return
        }
        // Against the whole listing, not what a filter shows: hidden ones stay selected.
        val paths = (vm.listing.value?.entries?.value ?: entries).mapTo(HashSet()) { it.path }
        selection = saved.filterTo(LinkedHashSet()) { it in paths }
    }

    /** Files of [list] that can be favourites: no folders; on a device, only one remembered by its serial number (todo §11.4). */
    fun favouriteCandidates(list: List<FileEntry>): List<String> =
        list.filter { !it.isFolder && (!remote || MtpPaths.isRememberedPath(it.path)) }.map { it.path }

    /** The real folder a recent source folder [e] stands for (todo §12.1); null for other entries or when there is none. */
    fun realFolderOf(e: FileEntry): String? = if (RecentPaths.isRecent(e.path)) vm.recentFiles.realFolder(e.path) else null

    fun isFavouriteFolder(path: String) = path in vm.settings.value.favourites

    fun toggleFavouriteFolder(path: String) = vm.toggleFavourite(path)

    fun openRealFolder(path: String) {
        clearSelection()
        vm.openFolder(path)
    }

    fun toggleFavourites(list: List<FileEntry>) {
        clearSelection()
        vm.toggleFavouriteFiles(favouriteCandidates(list))
    }

    fun dragSelectTo(root: Offset) {
        if (dragAnchor < 0) return
        var info = grid.layoutInfo
        val local = root - gridOrigin
        // Near the top or bottom edge the grid scrolls, so a range can span more than one screen.
        val edge = info.viewportSize.height * 0.12f
        val delta = when {
            local.y < edge -> -(edge - local.y) / 2f
            local.y > info.viewportSize.height - edge -> (local.y - (info.viewportSize.height - edge)) / 2f
            else -> 0f
        }
        if (delta != 0f) {
            grid.dispatchRawDelta(delta)
            info = grid.layoutInfo
        }
        val y = local.y + info.viewportStartOffset
        val hit = info.visibleItemsInfo.firstOrNull {
            local.x >= it.offset.x && local.x < it.offset.x + it.size.width &&
                y >= it.offset.y && y < it.offset.y + it.size.height
        } ?: return
        val idx = hit.index - lead
        if (idx < 0 || idx >= entries.size) return
        reorder?.let { held ->
            if (idx != dragAnchor) reorderMoved = true
            reorderTarget = entries[idx].takeIf { it.path != held.path && isFavourite(it) }?.path
            return
        }
        val range = (minOf(dragAnchor, idx)..maxOf(dragAnchor, idx)).map { entries[it] }.filter(::selectable).map { it.path }
        selection = if (dragSelecting) dragBase + range else dragBase - range.toSet()
    }

    /**
     * Long press on a tile: like [select], except that with desktop clicks (DeX, Chromebooks) a selected
     * favourite waits to see whether it is dragged. On phones a drag fights the scrolling, so there
     * favourites are placed from the menu or in *Arrange favourites*.
     */
    fun pressSelect(e: FileEntry, desktop: Boolean) {
        if (desktop && e.path in selection && isFavourite(e)) {
            reorder = e
            reorderMoved = false
            reorderTarget = null
            dragAnchor = entries.indexOfFirst { it.path == e.path }
        } else {
            select(e)
        }
    }

    fun isFavourite(e: FileEntry) = isFavourite(e, vm.settings.value.favouriteFiles, remote)

    private fun isFavourite(e: FileEntry, favourites: Set<String>, remote: Boolean) =
        !e.isFolder && e.path in favourites && (!remote || MtpPaths.isRememberedPath(e.path))

    /** The favourites among [list], in its order: one pass, for [shownFavourites]. */
    fun favouritesOf(list: List<FileEntry>, favourites: Set<String>): List<String> {
        if (favourites.isEmpty()) return emptyList()
        val remote = remote
        return list.mapNotNull { e -> e.path.takeIf { isFavourite(e, favourites, remote) } }
    }

    /** The selection is all favourites, of a folder with more than one: the *Place* actions apply. */
    fun canPlace(): Boolean {
        if (selection.isEmpty()) return false
        val shown = shownFavourites
        return shown.size > 1 && shown.containsAll(selection)
    }

    /** *Place first* / *Place last*; the selection stays, so the next step can follow. */
    fun placeAtEnd(last: Boolean) {
        val shown = shownFavourites
        place(Sorting.moveFavourites(shown, selection, if (last) shown.size else 0))
    }

    /** *Place earlier* (-1) / *Place later* (+1). */
    fun placeStep(step: Int) = place(Sorting.stepFavourites(shownFavourites, selection, step))

    /** Whether [placeStep] by [step] would change anything (it doesn't at the ends). */
    fun canStep(step: Int): Boolean {
        val shown = shownFavourites
        return Sorting.stepFavourites(shown, selection, step) != shown
    }

    /** A tap during [placing]: the selected favourites go in front of [target]; a tap elsewhere is ignored. */
    fun placeBefore(target: FileEntry) {
        if (!isFavourite(target)) return
        placing = false
        if (target.path in selection) return
        val shown = shownFavourites
        place(Sorting.moveFavourites(shown, selection, shown.subList(0, shown.indexOf(target.path)).count { it !in selection }))
    }

    private fun place(order: List<String>) {
        if (order == shownFavourites) return
        vm.setFavouriteOrder(order)
        reveal = order.firstOrNull { it in selection }
    }

    private fun endReorder(held: FileEntry) {
        val target = reorderTarget
        reorder = null
        reorderTarget = null
        if (!reorderMoved) return toggle(held)
        if (target == null || target == held.path) return
        val shown = shownFavourites
        val moving = shown.filter { it in selection }
        val from = shown.indexOf(held.path)
        val to = shown.indexOf(target)
        // Moving down, the held ones go after the target; moving up, before it.
        val before = shown.subList(0, if (to > from) to + 1 else to).count { it !in moving }
        clearSelection()
        vm.moveFavourites(shown, moving, before)
    }

    /** Two-finger tap at [local] (grid coordinates): like a long press on that tile. */
    fun twoFingerTap(local: Offset) {
        val info = grid.layoutInfo
        val y = local.y + info.viewportStartOffset
        val hit = info.visibleItemsInfo.firstOrNull {
            local.x >= it.offset.x && local.x < it.offset.x + it.size.width &&
                y >= it.offset.y && y < it.offset.y + it.size.height
        } ?: return
        entries.getOrNull(hit.index - lead)?.let { select(it) }
    }

    fun dragSelectEnd() {
        dragAnchor = -1
        reorder?.let(::endReorder)
    }

    /** Whether [local], in the grid's coordinates, is on an item (the Back tile too) rather than empty space. */
    fun isOverItem(local: Offset): Boolean {
        val info = grid.layoutInfo
        val y = local.y + info.viewportStartOffset
        return info.visibleItemsInfo.any {
            local.x >= it.offset.x && local.x < it.offset.x + it.size.width && y >= it.offset.y && y < it.offset.y + it.size.height
        }
    }

    /** The rubber band being dragged over empty space (desktop clicks), in the grid's coordinates; null when none. */
    var band: Rect? by mutableStateOf(null)
        private set
    private var bandFrom = Offset.Zero
    private var bandBase: Set<String> = emptySet()
    /** Items the band covers, also ones scrolled out of view since. */
    private var bandHits: Set<String> = emptySet()

    /** A press on empty space moved: the band starts there; [add] (`Ctrl`, `Shift`) keeps the selection. */
    fun bandStart(local: Offset, add: Boolean) {
        bandFrom = local
        bandBase = if (add) selection else emptySet()
        bandHits = emptySet()
        band = Rect(local, local)
    }

    /** The band's free corner moved to [local]: every item it touches is selected, besides the kept selection. */
    fun bandTo(local: Offset) {
        var info = grid.layoutInfo
        val edge = info.viewportSize.height * 0.12f
        val delta = when {
            local.y < edge -> -(edge - local.y) / 2f
            local.y > info.viewportSize.height - edge -> (local.y - (info.viewportSize.height - edge)) / 2f
            else -> 0f
        }
        if (delta != 0f) {
            // The band's start stays on the same spot of the content.
            bandFrom = bandFrom.copy(y = bandFrom.y - grid.dispatchRawDelta(delta))
            info = grid.layoutInfo
        }
        val r = Rect(minOf(bandFrom.x, local.x), minOf(bandFrom.y, local.y), maxOf(bandFrom.x, local.x), maxOf(bandFrom.y, local.y))
        band = r
        val shown = info.visibleItemsInfo.mapNotNull { item ->
            val e = entries.getOrNull(item.index - lead) ?: return@mapNotNull null
            val y = (item.offset.y - info.viewportStartOffset).toFloat()
            e.path to Rect(item.offset.x.toFloat(), y, (item.offset.x + item.size.width).toFloat(), y + item.size.height)
        }
        val inside = shown.filter { (_, rect) -> rect.overlaps(r) }.map { it.first }
        bandHits = bandHits - shown.map { it.first }.toSet() + inside
        selection = bandBase + entries.filter { it.path in bandHits && selectable(it) }.map { it.path }
    }

    fun bandEnd() {
        band = null
    }

    fun focusConsumed() = vm.consumeFocusTarget()
}
