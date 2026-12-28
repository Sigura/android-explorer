package com.mediaviewer.ui

import com.mediaviewer.platform.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.UiMessage
import com.mediaviewer.data.abandonable
import com.mediaviewer.data.fs.Drafts
import com.mediaviewer.data.fs.FileChanges
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.TextDoc
import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.fs.Archive
import com.mediaviewer.data.fs.ArchiveFormat
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.TrashBin
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.history.FolderHistory
import com.mediaviewer.data.history.LECTURE_AUTO
import com.mediaviewer.data.history.LECTURE_NO
import com.mediaviewer.data.history.LECTURE_YES
import com.mediaviewer.data.mtp.MtpDeviceAccess
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.settings.RecentFolder
import com.mediaviewer.data.settings.RestoreMode
import com.mediaviewer.data.settings.SlideshowSession
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.DropRules
import com.mediaviewer.domain.FolderSort
import com.mediaviewer.domain.HomeOrder
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.SortBy
import com.mediaviewer.domain.SortSpec
import com.mediaviewer.domain.Sorting
import com.mediaviewer.domain.Book
import com.mediaviewer.domain.BookKind
import com.mediaviewer.domain.PlayerReturn
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.ui.editor.EditorState
import com.mediaviewer.ui.search.SearchState
import com.mediaviewer.domain.PdfAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import java.io.File
import java.nio.charset.Charset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.mediaviewer.data.fs.Archives

sealed interface Screen {
    data object Loading : Screen
    data object Permission : Screen
    data object Root : Screen
    data class Folder(val path: String) : Screen
    data class Slideshow(val folder: String, val start: String, val resume: SlideshowSession? = null) : Screen

    /**
     * The text editor (todo §6) over [folder]'s listing; [draft] is unsaved text kept from an
     * earlier visit; [find] opens Find on a *Search files* match.
     */
    data class Editor(val folder: String, val doc: TextDoc, val isNew: Boolean, val draft: String? = null, val find: FindAt? = null) : Screen

    /** The PDF viewer (README §3.11) over [folder]'s listing; [entry] is a local file (a device's file: its copy). */
    data class Pdf(val folder: String, val entry: FileEntry) : Screen
}

/** Find [query] in the editor, starting at [line] (from 1) and [column] (from 0). */
data class FindAt(val query: String, val line: Int, val column: Int)

/** Screens over the current one: Back closes them and returns where it was. PLAYER = the player screen (todo §4.1). */
/** Play was pressed on the finished book in [folder] (todo §3.4). */
data class StartOver(val folder: String, val showPlayer: Boolean)

/** A user-started operation that may be slow (README §2.1): shown after ~300 ms with Stop. */
data class Busy(
    val label: String,
    val startedAt: Long,
    val onStop: () -> Unit,
    /** 0..1 when progress is known: a progress bar instead of a spinner. */
    val progress: Float? = null,
    val id: Long = startedAt,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(val services: AppServices, private val savedState: SavedValues) : ViewModel(), SettingsHost {
    private val mv = services
    override val settingsStore = mv.settings
    override val settings = mv.settings.settings
    override val errors = mv.errors
    override val thumbnails = mv.thumbnails
    val bookPlayer = mv.bookPlayer
    val drafts = Drafts(File(mv.appFilesDir, "drafts"))

    /** Cameras and phones over USB (todo §9), shown on the home screen. */
    val mtp = mv.mtp

    /** Recent files, grouped by who made them (todo §12). */
    val recentFiles = mv.recentFiles

    override val homeSections = if (mv.hasRecentFiles) HomeOrder.SECTIONS else HomeOrder.SECTIONS - HomeOrder.RECENT_FILES
    val devices: StateFlow<List<MtpDeviceAccess.Device>> = mtp.devices

    /** The folder view's selection from before the process was killed, for the folder it was made in to take once. */
    private var restoredSelection: Pair<String, List<String>>? =
        savedState.get<String>(SELECTION_FOLDER)?.let { folder -> savedState.get<ArrayList<String>>(SELECTION)?.let { folder to it } }

    /** Keeps the selection, in the order picked, through process death. A larger one is dropped: the saved state must fit one Binder transaction. */
    fun saveSelection(folder: String?, paths: Collection<String>) {
        val keep = folder != null && paths.isNotEmpty() && paths.size <= MAX_SAVED_SELECTION
        savedState[SELECTION_FOLDER] = if (keep) folder else null
        savedState[SELECTION] = if (keep) ArrayList(paths) else null
    }

    fun takeSavedSelection(folder: String): List<String> {
        val saved = restoredSelection
        restoredSelection = null
        return if (saved?.first == folder) saved.second else emptyList()
    }

    /** The open editor's state (todo §6), kept here so it survives the activity being recreated. */
    var editorState: EditorState? = null

    /** The open PDF's state (README §3.11): its place survives the activity being recreated. */
    var pdfState: Any? = null

    /** *Search files* (README §2): its form and results stay while the app runs. */
    val search by lazy { SearchState(this) }

    /** The folder, or the file in the editor, a search result opened: Back from it returns to the results. */
    private var searchReturn: String? = null

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _overlay = MutableStateFlow<Overlay?>(null)
    val overlay: StateFlow<Overlay?> = _overlay.asStateFlow()

    private val _busy = MutableStateFlow<Busy?>(null)
    val busy: StateFlow<Busy?> = _busy.asStateFlow()

    private val _listing = MutableStateFlow<FolderListing?>(null)
    val listing: StateFlow<FolderListing?> = _listing.asStateFlow()

    private val _volumes = MutableStateFlow<List<Volume>>(emptyList())
    val volumes: StateFlow<List<Volume>> = _volumes.asStateFlow()

    private val _startOver = MutableStateFlow<StartOver?>(null)
    /** A finished book's Play waits for *Start over?* (todo §3.4). */
    val startOver: StateFlow<StartOver?> = _startOver.asStateFlow()

    /** Item the folder view should scroll to and focus (README §4.7), consumed once. */
    private val _focusTarget = MutableStateFlow<String?>(null)
    val focusTarget: StateFlow<String?> = _focusTarget.asStateFlow()

    private val _ready = MutableStateFlow(false)
    /** The splash screen stays up until settings are loaded and the first screen is chosen. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _folderSort = MutableStateFlow(SortSpec())
    /** The order the open folder is shown in (README §2, "Folder view"); the slideshow follows it. */
    val folderSort: StateFlow<SortSpec> = _folderSort.asStateFlow()

    /** The listing and the order it was last sorted by, so an unchanged order isn't sorted again. */
    private var applied: Pair<FolderListing, SortSpec>? = null

    private var started = false
    private var busyJob: Job? = null

    /** Downloads a device slideshow's images ahead into the mirror (todo §9.6). */
    private var prefetchJob: Job? = null

    /** Mounting and removal of USB drives and SD cards refresh [volumes]. */
    private var mounts: AutoCloseable? = null

    /** A change written into an archive (todo §14.12): a folder of it that is open is listed again. */
    private val archiveChanged: (String) -> Unit = { archive ->
        viewModelScope.launch { if (_listing.value?.path?.let { it == archive || it.startsWith("$archive/") } == true) reload() }
    }

    init {
        // Before anything lists a folder: the first previews may fail already.
        thumbnails.onRetype = { e -> _listing.value?.replace(e) }
        Archives.onChanged += archiveChanged
        viewModelScope.launch {
            settingsStore.load()
            thumbnails.largeGifBytes = settings.value.largeGifMb * 1024L * 1024L
            launch(Dispatchers.IO) { mv.trash } // purge leftovers off the main thread
            if (hasStoragePermission()) start() else _screen.value = Screen.Permission
            _ready.value = true
        }
        mtp.start()
        // USB drives and SD cards: the home screen's Storage list follows mounting and removal.
        mounts = mv.watchMounts(::refreshVolumes)
        viewModelScope.launch {
            // An unplugged device (todo §9.7): leave its folders, like a removed SD card.
            devices.collect { list ->
                val ready = list.filter { it.state == MtpDeviceAccess.State.READY }.mapNotNullTo(HashSet()) { it.key }
                fun gone(path: String?) = MtpPaths.deviceOf(path)?.let { it !in ready } == true
                // A device folder, or a slideshow over one (todo §11.4), closes.
                val l = _listing.value
                if (l != null && gone(l.path)) {
                    errors.notify("Device disconnected", l.path, log = false)
                    if (_screen.value is Screen.Pdf) {
                        // The viewer shows a copy and stays; closing it goes home (closePdf).
                        l.close()
                        _listing.value = null
                    } else {
                        goRoot()
                    }
                }
            }
        }
        viewModelScope.launch {
            // However the viewer is left (Back, an unplugged card, a device), its state goes with it.
            // Only on leaving it: before the start, the saved path is what reopens the viewer.
            var wasPdf = false
            _screen.collect { s ->
                if (wasPdf && s !is Screen.Pdf) {
                    pdfState = null
                    savedState[PDF_PATH] = null
                    savedState[PDF_FOLDER] = null
                }
                wasPdf = s is Screen.Pdf
            }
        }
        viewModelScope.launch {
            // The open folder's order: settings, its own choice, and whether images turned up.
            _listing.flatMapLatest { l ->
                if (l == null) {
                    flowOf(null)
                } else {
                    combine(
                        settings.map { it.sort }, settingsStore.folderSorts.map { ownSort(l.path, it[l.path]) }, l.hasImages,
                        settings.map { it.favouriteFiles }.distinctUntilChanged(),
                        settingsStore.favouriteOrders.map { it[l.path].orEmpty() },
                    ) { global, own, images, favourites, manual ->
                        l to Sorting.effective(global, own, images).copy(favourites = favourites, favouriteOrder = manual)
                    }
                }
            }.distinctUntilChanged().collect { pair ->
                val (l, spec) = pair ?: return@collect
                _folderSort.value = spec
                if (applied?.first === l && applied?.second == spec) return@collect
                applied = l to spec
                withContext(Dispatchers.Default) { l.resort(Sorting.comparator(spec)) }
            }
        }
        viewModelScope.launch {
            settings.map { it.showHidden }.distinctUntilChanged().collect {
                val l = _listing.value ?: return@collect
                reopen(l.path)
            }
        }
        viewModelScope.launch {
            settings.map { it.largeGifMb }.distinctUntilChanged().collect {
                thumbnails.largeGifBytes = it * 1024L * 1024L
            }
        }
        viewModelScope.launch {
            var first = true
            settings.map { it.textCharset }.distinctUntilChanged().collect { name ->
                thumbnails.legacyCharset = try {
                    Charset.forName(name.ifEmpty { TextDecode.defaultLegacyCharset() })
                } catch (e: Exception) {
                    Charsets.ISO_8859_1
                }
                // Text previews already on screen are drawn again with the new charset.
                if (!first) thumbnails.clearMemory()
                first = false
            }
        }
    }

    fun hasStoragePermission(): Boolean = mv.hasStoragePermission()

    /**
     * How the folder's Play button plays (todo §3.7): as a book, or null for the slideshow.
     * Lecture folders need every video's duration: read from MetaStore, or under the thumbnail
     * watchdog on IO. Never on the main thread.
     */
    suspend fun bookKind(entries: List<FileEntry>, lecture: Int = LECTURE_AUTO): BookKind? = withContext(Dispatchers.IO) {
        // Device folders (todo §11.4, §13.3) too: video durations come from their headers through partial reads.
        val longMs = settings.value.longVideoMin * 60_000L
        val videos = entries.filter { it.type == MediaType.VIDEO }
        // The folder's own choice (todo §3.6) decides for folders of videos without audio.
        if (entries.none(Book::isAudio) && videos.isNotEmpty()) {
            if (lecture == LECTURE_YES) return@withContext BookKind.LECTURE
            if (lecture == LECTURE_NO) return@withContext null
        }
        val durations = HashMap<String, Long>()
        // Durations matter only for a folder of videos alone; very large folders aren't lecture series.
        if (entries.none(Book::isAudio) && videos.size in 2..MAX_LECTURE_VIDEOS) {
            for (v in videos) {
                val d = try {
                    thumbnails.videoMeta(v).durationMs
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    0L
                }
                durations[v.path] = d
                if (d <= (if (longMs > 0) longMs else Book.DEFAULT_LONG_MS)) break // one short video decides it
            }
        }
        Book.classify(entries, longMs) { durations[it.path] }
    }

    /**
     * The folder's Play button: the book, or the slideshow from the first media item. [showPlayer]
     * (a long press, `Shift` + P) opens the player screen as well (todo §4.1).
     */
    fun playFolder(path: String, entries: List<FileEntry>, kind: BookKind?, showPlayer: Boolean = false) {
        if (kind == null) {
            entries.firstOrNull { it.isMedia }?.let(::openSlideshow)
            return
        }
        playBook(path, showPlayer)
    }

    /**
     * Plays or continues the book in [path] — the folder bar, a folder tile's ▶ (todo §3.2) and
     * *Continue listening* (§3.4). A finished book asks *Start over?* first.
     */
    fun playBook(path: String, showPlayer: Boolean = false) {
        viewModelScope.launch {
            if (bookPlayer.isFinished(path)) _startOver.value = StartOver(path, showPlayer) else startBook(path, showPlayer)
        }
    }

    /** *Start over?* answered: [yes] plays the book from its first file. */
    fun answerStartOver(yes: Boolean) {
        val s = _startOver.value ?: return
        _startOver.value = null
        if (yes) viewModelScope.launch { startBook(s.folder, s.showPlayer) }
    }

    /** A recent folder's *Listen* (todo §12): the files [listed] there, from the first. */
    fun playListed(listed: List<FileEntry>, showPlayer: Boolean = false) {
        val first = Book.listedQueue(listed).firstOrNull() ?: return errors.notify("Nothing to play here", _listing.value?.path ?: "", log = false)
        viewModelScope.launch {
            if (!bookPlayer.playFrom(first.path, listed)) return@launch errors.notify("Can't play ${first.name}", first.path, log = false)
            _focusTarget.value = first.path
            if (showPlayer) _overlay.value = Overlay.PLAYER
            batteryHint()
        }
    }

    private suspend fun startBook(path: String, showPlayer: Boolean) {
        val first = bookPlayer.play(path)
        // The folder view focuses the file playing (README §2, "Listening").
        if (first == null) {
            errors.notify("Nothing to play here", path, log = false)
        } else {
            if (_listing.value?.path == path) _focusTarget.value = first
            if (showPlayer) _overlay.value = Overlay.PLAYER
            batteryHint()
        }
    }

    /**
     * Once (todo §3.3): phones whose battery savers are known to stop background playback get a
     * hint with a way to the battery optimisation list, unless the app is already exempt.
     */
    private fun batteryHint() {
        if (settings.value.batteryHintShown) return
        val openSettings = mv.backgroundPlaybackSettings() ?: return
        settingsStore.update { it.copy(batteryHintShown = true) }
        errors.message(
            UiMessage(
                "If playback stops with the screen off, allow the app to run in the background",
                actionLabel = "Settings",
                durationMs = 10_000,
                onAction = openSettings,
            ),
        )
    }

    /**
     * A tap on an audio file: its folder plays from that file, and the player screen opens (todo §4.1).
     * In a recent folder (todo §12) the files [listed] there play instead of the file's real folder.
     */
    fun playAudio(entry: FileEntry, orElse: () -> Unit, listed: List<FileEntry>? = null) {
        viewModelScope.launch {
            if (bookPlayer.playFrom(entry.path, listed)) {
                _overlay.value = Overlay.PLAYER
                batteryHint()
            } else {
                orElse()
            }
        }
    }

    /** Listening positions of [folder]'s files, for the slideshow (todo §3.6). */
    suspend fun listenPositions(folder: String): Map<String, FileHistory> = withContext(Dispatchers.IO) { mv.history.files(folder) }

    /** The listening positions of [paths], read from each one's folder. */
    suspend fun listenPositionsOf(paths: List<String>): Map<String, FileHistory> = withContext(Dispatchers.IO) {
        val wanted = paths.toHashSet()
        paths.mapNotNullTo(HashSet()) { File(it).parent }.flatMap { mv.history.files(it).entries }
            .filter { it.key in wanted }.associate { it.key to it.value }
    }

    /** A video's listening position, or 0: *Open with…* starts other players there (todo §3.6). */
    suspend fun listenPosition(path: String): Long = withContext(Dispatchers.IO) { mv.history.file(path)?.takeIf { !it.finished }?.positionMs ?: 0L }

    /** The slideshow reached [positionMs] in a video that has a listening position. */
    fun saveListenPosition(path: String, positionMs: Long, finished: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { mv.history.updateFilePosition(path, positionMs, finished) }
    }

    /**
     * An external player that [path] was opened in has returned (todo §13.4): the position it
     * reports goes to the book like the slideshow's ([PlayerReturn]); one that reports nothing
     * leaves the old position.
     */
    fun externalPlayerReturned(path: String, extras: Map<String, Any?>) {
        val report = PlayerReturn.read(extras) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val listened = mv.history.file(path) != null
            val known = if (report.durationMs != null) null else try {
                val f = File(path)
                thumbnails.videoMeta(FileEntry(path, f.name, MediaType.VIDEO, f.length(), f.lastModified())).durationMs
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val (position, finished) = PlayerReturn.toSave(report, known, listened, settings.value.longVideoMin * 60_000L) ?: return@launch
            mv.history.updateFilePosition(path, position, finished)
        }
    }

    /** The folder's lecture override (todo §3.6): [LECTURE_AUTO], [LECTURE_YES] or [LECTURE_NO]. */
    suspend fun lectureMode(folder: String): Int = withContext(Dispatchers.IO) { mv.history.folder(folder)?.lecture ?: LECTURE_AUTO }

    fun setLectureMode(folder: String, mode: Int) {
        viewModelScope.launch(Dispatchers.IO) { mv.history.setLecture(folder, mode) }
    }

    /** *Continue listening* (todo §3.4): the last books played whose folder and file still exist, newest first. */
    suspend fun continueListening(limit: Int = 5): List<FolderHistory> = withContext(Dispatchers.IO) {
        mv.history.recentFolders(limit * 3).filter { h ->
            val p = h.currentPath ?: return@filter false
            // A book on a camera or phone (todo §11.4) shows while the device is connected.
            if (MtpPaths.isMtp(p)) mtp.isReady(p) else File(p).isFile
        }.take(limit)
    }

    /** Books inside [parent] with listening history, by folder path (folder tiles, todo §10.1). */
    suspend fun booksIn(parent: String): Map<String, FolderHistory> = withContext(Dispatchers.IO) { mv.history.foldersIn(parent) }

    /** Called on resume: the mini player shows if the service is still playing. */
    fun connectPlayerIfRunning() {
        bookPlayer.connectIfRunning()
    }

    /** Called on resume: the user may have granted "All files access" in system settings. */
    fun onPermissionMaybeChanged() {
        if (_screen.value == Screen.Permission && hasStoragePermission()) {
            viewModelScope.launch { start() }
        }
    }

    private suspend fun start() {
        if (started) return
        started = true
        refreshVolumes()
        val s = settings.value
        val session = settingsStore.session
        // A PDF that was open when the process was killed opens again, at its saved page.
        val pdf = savedState.get<String>(PDF_PATH)?.let(::File)
        val pdfFolder = savedState.get<String>(PDF_FOLDER)
        if (pdf != null && pdfFolder != null && abandonable(AVAILABILITY_TIMEOUT_MS) { pdf.isFile } == true) {
            if (!MtpPaths.isMtp(pdfFolder)) openFolder(pdfFolder, focus = pdf.path, showBusy = false)
            _screen.value = Screen.Pdf(pdfFolder, pdfEntry(pdf))
            return
        }
        // README §7.3: straight back into the slideshow if that is where the app stopped.
        if (s.restore == RestoreMode.FOLDER_AND_SLIDESHOW && session != null && session.active && !MtpPaths.isMtp(session.folder) && !mtp.isMirror(session.folder) && isAvailable(session.folder)) {
            openFolder(session.folder, focus = session.current, showBusy = false)
            _screen.value = Screen.Slideshow(session.folder, session.current, session)
            errors.message(
                UiMessage(
                    "Resumed slideshow — tap to go to folder",
                    actionLabel = "Folder",
                    durationMs = 3000,
                    onAction = { closeSlideshow(null) },
                ),
            )
            return
        }
        // README §7.2: the first recent folder that is still available.
        if (s.restore != RestoreMode.OFF) {
            settingsStore.lastRecentFolder?.takeIf { s.recentFiles && mv.hasRecentFiles && hasStoragePermission() }?.let {
                openFolder(it, showBusy = false)
                return
            }
            for (r in settingsStore.recent.value) {
                if (!MtpPaths.isMtp(r.path) && isAvailable(r.path)) {
                    openFolder(r.path, focus = r.lastViewed, showBusy = false)
                    return
                }
            }
        }
        _screen.value = Screen.Root
    }

    /** A recent files folder is newest first until the user picks another order for it. */
    private fun ownSort(path: String, own: FolderSort?): FolderSort? =
        own ?: if (RecentPaths.isRecent(path)) FolderSort(SortBy.DATE, descending = true) else null

    /** Off the main thread, with a short timeout so a slow USB drive can't block startup. */
    private suspend fun isAvailable(path: String): Boolean =
        abandonable(AVAILABILITY_TIMEOUT_MS) { File(path).let { it.isDirectory && it.canRead() } } == true

    fun refreshVolumes() {
        viewModelScope.launch {
            _volumes.value = withContext(Dispatchers.IO) { mv.volumes.list() }
        }
    }

    // ------------------------------------------------------------------ navigation

    fun openFolder(path: String, focus: String? = null, showBusy: Boolean = true) {
        // Back returns to the search results only from the folder a result opened ([openSearchHit] sets it again).
        searchReturn = null
        _listing.value?.let { if (it.path != path) it.close() }
        val current = _listing.value
        val listing = if (current != null && current.path == path) {
            current
        } else {
            // Until an image is listed, the folder is ordered as one without images.
            val spec = Sorting.effective(settings.value.sort, ownSort(path, settingsStore.folderSorts.value[path]), hasImages = false)
                .copy(favourites = settings.value.favouriteFiles, favouriteOrder = settingsStore.favouriteOrders.value[path].orEmpty())
            val remote = MtpPaths.isMtp(path)
            val recent = RecentPaths.isRecent(path)
            // A folder in an archive (todo §14.1); the check reads the disk only for a path that isn't a folder.
            val archive = !remote && !recent && Archives.split(path) != null
            FolderListing(
                path, viewModelScope, Sorting.comparator(spec), settings.value.showHidden,
                scanner = when {
                    remote -> mtp::scan
                    recent -> { p, _ -> recentFiles.scan(p) }
                    archive -> Archives::scan
                    else -> com.mediaviewer.data.fs.FolderScanner::scan
                },
                watcher = if (!remote && !recent && !archive) mv.folderWatcher else null,
                live = when {
                    remote -> mtp.watch(path, settings.value.showHidden)
                    recent -> recentFiles.watch(path)
                    else -> null
                },
                onFailed = ::onListingFailed,
            )
                .also {
                    applied = it to spec
                    _folderSort.value = spec
                    it.start()
                }
        }
        _listing.value = listing
        _focusTarget.value = focus
        _screen.value = Screen.Folder(path)
        // Device paths are recent only when they stay valid after unplugging (todo §11.4).
        if (!RecentPaths.isRecent(path) && (!MtpPaths.isMtp(path) || MtpPaths.isRememberedPath(path))) touchRecent(path)
        settingsStore.saveLastRecentFolder(path.takeIf { RecentPaths.isRecent(it) })
        if (showBusy) {
            setBusy("Reading folder…", onStop = { listing.stop() }) { listing.started.first { it } }
        }
    }

    private fun reopen(path: String) {
        _listing.value?.close()
        _listing.value = null
        openFolder(path, showBusy = false)
    }

    /** Continue a stopped listing ("Listing stopped — tap to continue"). */
    fun continueListing() {
        _listing.value?.start()
    }

    /**
     * A recent folder or favourite on a camera or phone (todo §11.4): opened when the device is
     * connected; plugged in without access, the permission prompt; else a message.
     */
    fun openRemembered(path: String, focus: String? = null) {
        if (!MtpPaths.isMtp(path) || mtp.isReady(path)) return openFolder(path, focus)
        if (mtp.requestAccessFor(path)) return
        errors.notify("Plug in ${mtp.nameOf(path) ?: "the device"} to open ${path.substringAfterLast('/')}", path, log = false)
    }

    fun goUp() {
        val l = _listing.value ?: run {
            _screen.value = Screen.Root
            return
        }
        val path = l.path
        if (MtpPaths.isMtp(path)) {
            MtpPaths.parent(path)?.let { openFolder(it, focus = path) } ?: goRoot()
            return
        }
        if (RecentPaths.isRecent(path)) {
            RecentPaths.parent(path)?.let { openFolder(it, focus = path) } ?: goRoot()
            return
        }
        val vols = _volumes.value
        val isVolumeRoot = vols.any { it.path == path }
        val parent = File(path).parentFile
        if (isVolumeRoot || parent == null || (Volumes.rootOf(path, vols) == null && !parent.canRead())) {
            goRoot()
        } else {
            openFolder(parent.path, focus = path)
        }
    }

    /** *Open folder* in the recent files (todo §12.1): the file's own folder, focused on it. */
    fun openContainingFolder(e: FileEntry) {
        File(e.path).parent?.let { openFolder(it, focus = e.path) }
    }

    /** The newest recent files, for the home screen; null while turned off. Reads MediaStore. */
    suspend fun loadRecentFiles(): com.mediaviewer.data.fs.RecentFilesSource.Result? {
        if (!settings.value.recentFiles || !mv.hasRecentFiles || !hasStoragePermission()) return null
        return try {
            withContext(Dispatchers.IO) { recentFiles.load() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            errors.readError(RecentPaths.SCHEME, "Can't read recent files: ${e.message}", e)
            null
        }
    }

    fun goRoot() {
        searchReturn = null
        _listing.value?.close()
        _listing.value = null
        prefetchJob?.cancel()
        _screen.value = Screen.Root
        refreshVolumes()
    }

    /**
     * A path another app gave (Android's VIEW, Linux's file manager): a folder opens; a file opens its
     * folder with it focused, then a picture or video plays, a PDF opens, audio plays.
     */
    suspend fun openGiven(path: String) {
        val f = File(path)
        ready.first { it }
        openFolder(if (f.isDirectory) f.path else f.parent ?: return, focus = f.path.takeIf { f.isFile })
        if (!f.isFile) return
        val e = withTimeoutOrNull(GIVEN_FILE_MS) {
            val l = listing.filterNotNull().first { it.path == f.parent }
            l.entries.first { list -> list.any { it.path == f.path } }.first { it.path == f.path }
        } ?: return
        when {
            e.isMedia -> openSlideshow(e)
            e.type == MediaType.OTHER && e.other == OtherKind.PDF -> openPdf(e)
            e.type == MediaType.OTHER && e.other == OtherKind.AUDIO -> playAudio(e, orElse = {})
        }
    }

    fun openSlideshow(entry: FileEntry) {
        val l = _listing.value ?: return
        if (MtpPaths.isMtp(entry.path)) return openDeviceSlideshow(l, entry)
        if (Archives.isInside(entry.path)) return openArchiveSlideshow(l, entry)
        thumbnails.clearFailure(entry.path)
        _screen.value = Screen.Slideshow(l.path, entry.path)
    }

    /** Back to the folder view, scrolled to and focused on the last viewed item (README §4.7). */
    fun closeSlideshow(lastViewed: String?) {
        val s = _screen.value as? Screen.Slideshow ?: return
        val session = settingsStore.session
        session?.let { settingsStore.saveSession(it.copy(active = false)) }
        if (MtpPaths.isMtp(s.folder)) prefetchJob?.cancel()
        // System Back doesn't know the item: the session always holds the last one shown.
        val lastViewed = lastViewed ?: session?.current?.takeIf { session.folder == s.folder }
        if (lastViewed != null) {
            _focusTarget.value = lastViewed
            settingsStore.updateRecent { list -> list.map { if (it.path == s.folder) it.copy(lastViewed = lastViewed) else it } }
        }
        _screen.value = Screen.Folder(s.folder)
    }

    fun consumeFocusTarget() {
        _focusTarget.value = null
    }

    fun setFocusTarget(key: String) {
        _focusTarget.value = key
    }

    override fun showOverlay(o: Overlay?) {
        _overlay.value = o
    }

    /** System Back. Returns false when the app should handle it (exit from root). */
    fun back(): Boolean {
        if (_busy.value != null) {
            stopBusy()
            return true
        }
        if (_overlay.value != null) {
            _overlay.value = null
            return true
        }
        return when (val s = _screen.value) {
            is Screen.Slideshow -> {
                closeSlideshow(null)
                true
            }
            is Screen.Folder -> {
                if (searchReturn == s.path) {
                    searchReturn = null
                    _overlay.value = Overlay.SEARCH
                } else {
                    goUp()
                }
                true
            }
            is Screen.Pdf -> {
                closePdf()
                true
            }
            // The editor handles Back itself (unsaved changes); this is only a fallback.
            is Screen.Editor -> {
                closeEditor()
                true
            }
            else -> false
        }
    }

    // ------------------------------------------------------------------ text editor (todo §6)

    /**
     * Opens [entry] in the editor; files that turn out not to be text, or are too large, go to
     * [orElse] (another app). Read on IO under a watchdog, with the wait indicator.
     */
    fun openText(entry: FileEntry, orElse: () -> Unit, find: FindAt? = null) {
        val folder = _listing.value?.path ?: return
        setBusy("Opening ${entry.name}…", onStop = {}) {
            val r = abandonable(TEXT_IO_TIMEOUT_MS) {
                TextFile.load(File(entry.path), thumbnails.legacyCharset, TextDecode.cyrillicDetector)
            }
            when (r) {
                is TextFile.Load.Ok -> {
                    val draft = if (r.doc.readOnly) null else withContext(Dispatchers.IO) { drafts.get(entry.path) }
                    _screen.value = Screen.Editor(folder, r.doc, isNew = false, draft = draft?.text, find = find)
                }
                TextFile.Load.NotText, TextFile.Load.TooLarge -> orElse()
                is TextFile.Load.Failed -> errors.notify("Can't open ${entry.name}: ${r.reason}", entry.path)
                null -> errors.notify("${entry.name} took too long to read", entry.path)
            }
        }
    }

    /**
     * A *Search files* result: a folder opens; a file is shown in its folder, or with [find] opens
     * in the editor there. Back returns to the results.
     */
    /** *Open folder* on a search result: its folder, scrolled to it, with it selected; Back returns to the results. */
    fun openSearchHitFolder(entry: FileEntry) {
        val parent = if (MtpPaths.isMtp(entry.path)) MtpPaths.parent(entry.path) else File(entry.path).parent
        if (parent == null) return
        _overlay.value = null
        // The folder view takes this selection once, as after process death.
        restoredSelection = parent to listOf(entry.path)
        openFolder(parent, focus = entry.path)
        searchReturn = parent
    }

    fun openSearchHit(entry: FileEntry, find: FindAt? = null) {
        _overlay.value = null
        if (entry.isFolder) {
            openFolder(entry.path)
            searchReturn = entry.path
            return
        }
        val parent = if (MtpPaths.isMtp(entry.path)) MtpPaths.parent(entry.path) else File(entry.path).parent
        if (parent == null) return
        val local = !MtpPaths.isMtp(entry.path)
        val text = find != null || (local && settings.value.textInApp && entry.other in TEXT_KINDS)
        val pdf = !text && local && entry.other == com.mediaviewer.domain.model.OtherKind.PDF
        // The folder under a viewer isn't what the user looks at: no wait indicator for it.
        openFolder(parent, focus = entry.path, showBusy = !text && !pdf)
        searchReturn = parent
        when {
            text -> {
                // A matching line, or a text file: the editor; Back returns to the results.
                searchReturn = entry.path
                openText(entry, orElse = { searchReturn = parent }, find = find)
            }
            pdf -> {
                searchReturn = entry.path
                openPdf(entry, parent)
            }
        }
    }

    /** New text file in [into], the current folder by default (todo §6.1); [onError] gets the reason it failed. */
    fun createFile(name: String, onError: (String) -> Unit, into: String? = null) {
        val folder = into ?: _listing.value?.path ?: return
        val file = File(folder, name)
        viewModelScope.launch {
            when (val r = abandonable(TEXT_IO_TIMEOUT_MS) { TextFile.create(file) ?: TextFile.newDoc(file) }) {
                null -> onError("The storage didn't answer")
                is String -> onError(r)
                is TextDoc -> _screen.value = Screen.Editor(folder, r, isNew = true)
            }
        }
    }

    /** New folder in [into], the current folder by default, then opens it (todo §6.1). */
    fun createFolder(name: String, onError: (String) -> Unit, into: String? = null) {
        val folder = into ?: _listing.value?.path ?: return
        if (MtpPaths.isMtp(folder)) {
            viewModelScope.launch {
                try {
                    openFolder(withContext(Dispatchers.IO) { mtp.mkdir(folder, name) })
                } catch (e: java.io.IOException) {
                    onError(e.message ?: "The device didn't create the folder")
                }
            }
            return
        }
        val dir = File(folder, name)
        viewModelScope.launch {
            when (val r = abandonable(TEXT_IO_TIMEOUT_MS) { TextFile.mkdir(dir) ?: "" }) {
                null -> onError("The storage didn't answer")
                "" -> openFolder(dir.path)
                else -> onError(r)
            }
        }
    }

    /** The open file was renamed from the editor: Back focuses it under its new name. */
    fun editorRenamed(path: String) {
        val s = _screen.value as? Screen.Editor ?: return
        _screen.value = s.copy(doc = s.doc.copy(path = path))
    }

    /** Back to the folder, scrolled to and focused on the file. */
    fun closeEditor() {
        val s = _screen.value as? Screen.Editor ?: return
        editorState = null
        _focusTarget.value = s.doc.path
        _screen.value = Screen.Folder(s.folder)
        if (searchReturn == s.doc.path) {
            searchReturn = null
            _overlay.value = Overlay.SEARCH
        }
    }

    // ------------------------------------------------------------------ PDF viewer (README §3.11)

    /** Opens [entry], a local PDF, over the current folder; [folder] for a device file's copy. */
    fun openPdf(entry: FileEntry, folder: String? = null) {
        val f = folder ?: _listing.value?.path ?: return
        savedState[PDF_PATH] = entry.path
        savedState[PDF_FOLDER] = f
        _screen.value = Screen.Pdf(f, entry)
    }

    /** Back to the folder, focused on the file. */
    fun closePdf() {
        val s = _screen.value as? Screen.Pdf ?: return
        val toSearch = searchReturn == s.entry.path
        pdfState = null
        savedState[PDF_PATH] = null
        savedState[PDF_FOLDER] = null
        // After process death the folder of a device file isn't listed: the home screen instead.
        if (_listing.value?.path == s.folder) {
            _focusTarget.value = s.entry.path
            _screen.value = Screen.Folder(s.folder)
        } else if (!MtpPaths.isMtp(s.folder)) {
            openFolder(s.folder, focus = s.entry.path)
        } else {
            goRoot()
        }
        if (toSearch) {
            searchReturn = null
            _overlay.value = Overlay.SEARCH
        }
    }

    private fun pdfEntry(f: File) = FileEntry(f.path, f.name, MediaType.OTHER, f.length(), f.lastModified(), com.mediaviewer.domain.model.OtherKind.PDF)

    suspend fun docPosition(path: String): PdfAnchor? = withContext(Dispatchers.IO) { mv.history.docPosition(path) }

    fun saveDocPosition(path: String, a: PdfAnchor) {
        viewModelScope.launch(Dispatchers.IO) { mv.history.saveDocPosition(path, a) }
    }

    // ------------------------------------------------------------------ busy indicator

    /** Runs [work]; shows the wait indicator if it takes more than ~300 ms. */
    fun setBusy(label: String, onStop: () -> Unit, work: suspend () -> Unit) {
        busyJob?.cancel()
        val busy = Busy(label, SystemClock.uptimeMillis(), onStop, id = ++busyIds)
        _busy.value = busy
        busyJob = viewModelScope.launch {
            try {
                work()
            } finally {
                if (_busy.value?.id == busy.id) _busy.value = null
            }
        }
    }

    private var busyIds = 0L

    private fun updateBusy(id: Long, label: String, progress: Float?) {
        val b = _busy.value ?: return
        if (b.id == id) _busy.value = b.copy(label = label, progress = progress)
    }

    /** Stop: the UI returns to its previous state immediately (README §2.1). */
    fun stopBusy() {
        val b = _busy.value ?: return
        _busy.value = null
        busyJob?.cancel()
        b.onStop()
    }

    /** The operation finished on its own: hide the indicator without running Stop. */
    fun stopBusyQuietly() {
        _busy.value = null
        busyJob?.cancel()
    }

    // ------------------------------------------------------------------ folder sort

    /** The open folder's own order, kept between runs; the "folders first" setting stays global. */
    fun setFolderSort(by: SortBy, descending: Boolean) {
        val l = _listing.value ?: return
        settingsStore.setFolderSort(l.path, FolderSort(by, descending))
    }

    /** Back to the default order: by name without images, otherwise the sort from settings. */
    fun resetFolderSort() {
        val l = _listing.value ?: return
        settingsStore.setFolderSort(l.path, null)
    }

    /** Moves [moving] among the open folder's favourites [shown] so that [before] others precede them; the order then stays. */
    fun moveFavourites(shown: List<String>, moving: Collection<String>, before: Int) =
        setFavouriteOrder(Sorting.moveFavourites(shown, moving, before))

    /** The open folder's favourites in [order] (all of them, as on screen); it then stays. No message: moving back is the undo. */
    fun setFavouriteOrder(order: List<String>) = changeFavouriteOrder(order)

    /** The open folder's favourites go back to its sort. */
    fun resetFavouriteOrder() = changeFavouriteOrder(null)

    private fun changeFavouriteOrder(order: List<String>?) {
        val path = _listing.value?.path ?: return
        settingsStore.setFavouriteOrder(path, order)
    }

    // ------------------------------------------------------------------ recent folders

    private fun touchRecent(path: String) {
        settingsStore.updateRecent { list ->
            val old = list.firstOrNull { it.path == path }
            listOf((old ?: RecentFolder(path, 0)).copy(lastOpened = System.currentTimeMillis())) + list.filter { it.path != path }
        }
    }

    fun recentFor(path: String): RecentFolder? = settingsStore.recent.value.firstOrNull { it.path == path }

    fun saveAnchor(path: String, key: String?, offset: Int) {
        settingsStore.updateRecent { list ->
            list.map { if (it.path == path) it.copy(anchorKey = key, anchorOffset = offset) else it }
        }
    }

    fun removeRecent(path: String) {
        settingsStore.updateRecent { list -> list.filter { it.path != path } }
    }

    override fun toggleFavourite(path: String) {
        settingsStore.update { s ->
            s.copy(favourites = if (path in s.favourites) s.favourites - path else s.favourites + path)
        }
    }

    /** Adds [paths] to the favourite files, or removes them when they all are favourites already. */
    fun toggleFavouriteFiles(paths: Collection<String>) {
        if (paths.isEmpty()) return
        val removing = settings.value.favouriteFiles.containsAll(paths)
        settingsStore.update { s ->
            s.copy(favouriteFiles = if (removing) s.favouriteFiles - paths.toSet() else s.favouriteFiles + paths)
        }
        // A file starred again later goes to the end of its folder's order, not back to its old place.
        if (removing) {
            settingsStore.favouriteOrders.value.filterValues { o -> o.any { it in paths } }
                .forEach { (folder, o) -> settingsStore.setFavouriteOrder(folder, o.filter { it !in paths }) }
        }
    }

    // ------------------------------------------------------------------ delete with undo

    /**
     * Deletes without a confirmation dialog; an "Undo" snackbar is shown for 5 s and the files are
     * only removed for good when it closes (README §6, item 3).
     */
    fun delete(all: List<FileEntry>, onRestored: (List<FileEntry>) -> Unit = {}) {
        val (archived, rest) = all.partition { Archives.isInside(it.path) }
        if (archived.isNotEmpty()) deleteInArchive(archived, onRestored)
        val (onDevice, entries) = rest.partition { MtpPaths.isMtp(it.path) || mtp.isMirror(it.path) }
        if (onDevice.isNotEmpty()) deleteOnDevice(onDevice, onRestored)
        if (entries.isNotEmpty()) removeWithUndo(entries, mv.trash, onRestored)
    }

    /** *Move to trash* where the trash is [AppServices.systemTrash]: with Undo, and restorable from other apps afterwards. */
    val hasSystemTrash: Boolean get() = mv.systemTrash != null

    fun moveToTrash(all: List<FileEntry>) {
        val bin = mv.systemTrash ?: return
        val local = all.filter { !MtpPaths.isMtp(it.path) && !mtp.isMirror(it.path) && !RecentPaths.isRecent(it.path) }
        if (local.isNotEmpty()) removeWithUndo(local, bin) {}
    }

    /** The screen moved [moved] to the system trash ([UiPlatform.moveToTrash]); [left] couldn't go. */
    fun trashedElsewhere(moved: List<FileEntry>, left: Int) {
        val listing = _listing.value
        moved.forEach { listing?.remove(it.path) }
        val done = when (moved.size) {
            0 -> null
            1 -> "Moved to the trash: ${moved[0].name}"
            else -> "Moved ${moved.size} files to the trash"
        }
        val failure = if (left == 0) null else if (left == 1) "1 couldn't go to the trash" else "$left couldn't go to the trash"
        errors.notify(listOfNotNull(done, failure).joinToString(". ").ifEmpty { return }, log = false, important = failure != null)
    }

    private fun removeWithUndo(entries: List<FileEntry>, bin: TrashBin, onRestored: (List<FileEntry>) -> Unit) {
        val listing = _listing.value
        viewModelScope.launch {
            val tickets = ArrayList<Pair<FileEntry, Trash.Ticket>>()
            val failed = ArrayList<FileEntry>()
            withContext(Dispatchers.IO) {
                for (e in entries) {
                    val t = bin.moveToTrash(e.path)
                    if (t != null) tickets.add(e to t) else failed.add(e)
                }
            }
            tickets.forEach { listing?.remove(it.first.path) }
            val failure = when (failed.size) {
                0 -> null
                1 -> "Couldn't delete ${failed[0].name}"
                else -> "Couldn't delete ${failed.size} files"
            }
            if (tickets.isEmpty()) {
                if (failure != null) errors.notify(failure, failed[0].path, important = true)
                return@launch
            }
            // One message at a time: a failure goes into the Undo message rather than being replaced by it at once.
            if (failure != null) errors.log(failure, failed[0].path)
            // A file the trash couldn't take (no trash folder, or the rename failed) is already gone: no Undo for it.
            val (undoable, gone) = tickets.partition { it.second.trashed.isNotEmpty() }
            val verb = if (bin.isSystemTrash) "Moved to the trash:" else "Deleted"
            val deleted = if (tickets.size == 1) "$verb ${tickets[0].first.name}" else "$verb ${tickets.size} files"
            val permanent = when {
                gone.isEmpty() -> null
                gone.size == tickets.size -> "Deleted for good: it couldn't go to the trash"
                gone.size == 1 -> "${gone[0].first.name} was deleted for good: it couldn't go to the trash"
                else -> "${gone.size} were deleted for good: they couldn't go to the trash"
            }
            if (permanent != null) errors.log(permanent, gone[0].first.path)
            val text = listOfNotNull(deleted, permanent, failure).joinToString(". ")
            if (undoable.isEmpty()) {
                errors.notify(text, log = false, important = true)
                return@launch
            }
            errors.message(
                UiMessage(
                    text,
                    actionLabel = "Undo",
                    durationMs = 5000,
                    important = true,
                    onAction = {
                        viewModelScope.launch {
                            val back = withContext(Dispatchers.IO) { undoable.filter { bin.restore(it.second) }.map { it.first } }
                            back.forEach { listing?.add(it) }
                            onRestored(back)
                        }
                    },
                    onDismiss = {
                        viewModelScope.launch(Dispatchers.IO) { undoable.forEach { bin.purge(it.second) } }
                    },
                ),
            )
        }
    }

    /** *Compress*: [entries] into [name] in their folder, behind the wait indicator with progress and Stop. */
    fun compress(entries: List<FileEntry>, name: String, format: ArchiveFormat) {
        val dir = entries.firstOrNull()?.path?.let { File(it).parent } ?: return
        val target = File(dir, name)
        var job: Job? = null
        setBusy("Compressing…", onStop = { job?.cancel() }) {
            val id = _busy.value?.id ?: 0L
            job = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val n = Archive.create(entries.map { it.path }, target, format) { i, total, file ->
                        viewModelScope.launch { updateBusy(id, "Compressing ${i + 1} / $total: ${file.substringAfterLast('/')}", i.toFloat() / total) }
                    }
                    errors.notify(if (n == 1) "Compressed 1 file into $name" else "Compressed $n files into $name", log = false)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors.notify("Couldn't compress into $name: ${e.message}", target.path, important = true)
                }
            }
            job?.join()
        }
    }

    /**
     * Delete on a device (todo §9.8 item 1), with the same 5 s *Undo* as local files: there is no
     * trash on a device, so the files only leave the listing until the snackbar closes, and are
     * deleted then; a mirror copy goes with its device file. A failed delete is reported and the
     * file comes back.
     */
    private fun deleteOnDevice(entries: List<FileEntry>, onRestored: (List<FileEntry>) -> Unit) {
        val listing = _listing.value
        class Held(val shown: FileEntry, val remote: String)
        val held = entries.mapNotNull { e ->
            val remote = if (MtpPaths.isMtp(e.path)) e.path else mtp.remoteOf(e.path) ?: return@mapNotNull null
            Held(e, remote)
        }
        if (held.isEmpty()) return
        fun restore(list: List<Held>) = list.forEach { h -> listing?.add(h.shown) }
        held.forEach { h -> listing?.remove(h.shown.path) }
        val text = if (held.size == 1) "Deleted ${held[0].shown.name}" else "Deleted ${held.size} files"
        errors.message(
            UiMessage(
                text,
                actionLabel = "Undo",
                durationMs = 5000,
                important = true,
                onAction = {
                    restore(held)
                    onRestored(held.map { it.shown })
                },
                onDismiss = {
                    viewModelScope.launch {
                        val failed = withContext(Dispatchers.IO) {
                            held.filter { h ->
                                try {
                                    mtp.delete(h.remote)
                                    false
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    errors.readError(h.remote, "Couldn't delete: ${e.message}", e)
                                    true
                                }
                            }
                        }
                        if (failed.isEmpty()) return@launch
                        restore(failed)
                        errors.notify(
                            if (failed.size == 1) "Couldn't delete ${failed[0].shown.name}" else "Couldn't delete ${failed.size} files",
                            failed[0].remote,
                            log = false,
                        )
                    }
                },
            ),
        )
    }

    // ------------------------------------------------------------------ changes in archives (todo §14.12)

    /** Entries of one archive: it is written again without them at once, and *Undo* puts the old archive back. */
    private fun deleteInArchive(entries: List<FileEntry>, onRestored: (List<FileEntry>) -> Unit) {
        val archive = archiveOf(entries[0].path) ?: return
        var job: Job? = null
        val op = FileOperations.start(
            FileOperations.Kind.DELETE,
            "Deleting ${if (entries.size == 1) entries[0].name else "${entries.size} items"} in ${archive.substringAfterLast('/')}",
            count = 1,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            try {
                // What is left is written again.
                op.total(bytesOrUnknown { Archives.contentSize(archive) - (bytesIn(entries) ?: 0L) })
                val backup = try {
                    Archives.delete(entries.map { it.path }, archiveCheck(op)) { n -> op.addBytes(n) }
                } catch (e: java.io.IOException) {
                    errors.notify("Couldn't delete: ${e.message}", entries[0].path, important = true)
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    archiveUndo(if (entries.size == 1) "Deleted ${entries[0].name}" else "Deleted ${entries.size} items", backup) { onRestored(entries) }
                }
            } finally {
                op.finish()
            }
        }
    }

    private fun archiveOf(path: String): String? = Archives.split(path)?.first

    /** The message after a change in an archive: *Undo* within 5 s restores it as it was. */
    private fun archiveUndo(text: String, backup: Archives.Backup, onRestored: () -> Unit = {}) {
        errors.message(
            UiMessage(
                text,
                actionLabel = "Undo",
                durationMs = 5000,
                important = true,
                onAction = {
                    viewModelScope.launch {
                        if (withContext(Dispatchers.IO) { Archives.restore(backup) }) onRestored()
                        else errors.notify("Can't undo: the archive changed since", backup.archive, log = false)
                    }
                },
                onDismiss = { viewModelScope.launch(Dispatchers.IO) { Archives.discard(backup) } },
            ),
        )
    }

    /**
     * Files into the folder [destDir] of an archive: [local] files as they are, or what [stage] copies into a
     * temporary folder (files dropped from other apps). An entry of the same name is replaced, and then the
     * message offers *Undo*. A [move] deletes the [local] files once they are in, and offers no Undo, which
     * couldn't bring them back.
     */
    private fun addToArchive(
        destDir: String,
        local: List<File>?,
        stage: (suspend (String, (Int, Int, String) -> Unit) -> FileOps.Result)? = null,
        move: Boolean = false,
        after: () -> Unit = {},
    ) {
        val listing = _listing.value
        val archiveName = Archives.split(destDir)?.first?.substringAfterLast('/') ?: destDir.substringAfterLast('/')
        var job: Job? = null
        val count = local?.size ?: 0
        val op = FileOperations.start(
            if (move) FileOperations.Kind.MOVE else FileOperations.Kind.ARCHIVE,
            "${if (move) "Moving" else "Adding"} ${if (count == 0) "files" else if (count == 1) "1 item" else "$count items"} to $archiveName",
            count = count,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "adding-${System.nanoTime()}")
            try {
                val files = local ?: run {
                    staging.mkdirs()
                    val r = stage!!(staging.path) { i, n, name -> op.progress(i, n, name) }
                    r.failed.forEach { (p, why) -> errors.readError(p, why) }
                    staging.listFiles()?.toList().orEmpty()
                }
                if (files.isEmpty()) return@launch
                op.progress(0, 1, "writing $archiveName")
                // The rewrite copies what the archive holds and adds the files; a drop's staging copy is already counted.
                val staged = FileOperations.ops.value.firstOrNull { it.id == op.id }?.bytesDone ?: 0L
                op.total(staged + (archiveOf(destDir)?.let(Archives::contentSize) ?: 0L) + files.sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } })
                val replaced = files.count { Archives.stat("$destDir/${it.name}") != null }
                val backup = Archives.add(destDir, files, archiveCheck(op)) { n -> op.addBytes(n) }
                if (move) {
                    Archives.discard(backup)
                    files.forEach { it.deleteRecursively() }
                    FileChanges.changed(*files.map { it.path }.toTypedArray())
                }
                withContext(Dispatchers.Main) {
                    val text = "${if (move) "Moved" else "Added"} ${files.size} to $archiveName"
                    if (move) {
                        files.forEach { listing?.remove(it.path) }
                        errors.notify(text, log = false)
                    } else if (replaced == 0) {
                        Archives.discard(backup)
                        errors.notify(text, log = false)
                    } else {
                        archiveUndo("$text, $replaced replaced", backup)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errors.notify("Couldn't add to $archiveName: ${e.message}", destDir, important = true)
            } finally {
                op.finish()
                staging.deleteRecursively()
                withContext(NonCancellable + Dispatchers.Main) { after() }
            }
        }
    }

    /** An archive that can't be read leaves the total unknown; the operation itself then reports why. */
    private fun bytesOrUnknown(count: () -> Long?): Long? = try {
        count()
    } catch (e: java.io.IOException) {
        null
    }

    /** The bytes of [entries]: local files and folders, archive entries, files on a device; null when a device folder is among them. */
    private fun bytesIn(entries: List<FileEntry>): Long? = entries.sumOf { e ->
        when {
            Archives.isInside(e.path) -> Archives.sizeOf(e.path) ?: 0L
            MtpPaths.isMtp(e.path) -> if (e.isFolder) return null else e.size
            else -> File(e.path).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    /**
     * What an archive rewrite runs between entries for [op]: Stop throws, and a pause holds the
     * writing thread until it continues (the rewrite itself doesn't suspend).
     */
    private suspend fun archiveCheck(op: FileOperations.Handle): () -> Unit {
        val job = coroutineContext[Job]
        return {
            job?.ensureActive()
            if (FileOperations.ops.value.any { it.id == op.id && it.state == FileOperations.State.PAUSED }) kotlinx.coroutines.runBlocking { op.awaitRunning() }
            job?.ensureActive()
        }
    }

    // ------------------------------------------------------------------ move / copy

    /**
     * Move or copy to [destDir] (README §4.6) with a progress indicator and Stop. Stop keeps what
     * was already done. Failures are one snackbar, never a dialog.
     */
    fun transfer(entries: List<FileEntry>, destDir: String, move: Boolean) {
        if (entries.isEmpty()) return
        val listing = _listing.value
        if (Archives.isKnown(destDir) && entries.none { MtpPaths.isMtp(it.path) || Archives.isInside(it.path) }) {
            // Into an archive (todo §14.12): a move takes the files away once they are in it.
            return addToArchive(destDir, entries.map { File(it.path) }, move = move)
        }
        if (entries.any { Archives.isInside(it.path) }) return transferOutOfArchive(entries, destDir, move)
        if (MtpPaths.isMtp(destDir) || entries.any { MtpPaths.isMtp(it.path) }) {
            // A device on either side (todo §9.5, §9.8 item 2); moved files leave the listing.
            val moved = java.util.Collections.synchronizedList(ArrayList<String>())
            copyWithSummary(destDir, entries.size, move, after = { moved.forEach { listing?.remove(it) } }, bytes = { bytesIn(entries) }) { progress ->
                mtp.transfer(entries, destDir, move, progress) { moved.add(it) }
            }
            return
        }
        copyWithSummary(destDir, entries.size, move, after = {
            if (move) entries.forEach { e -> if (!File(e.path).exists()) listing?.remove(e.path) }
        }, bytes = { bytesIn(entries) }) { progress -> FileOps.transfer(entries.map { it.path }, destDir, move, progress) }
    }

    /**
     * *Copy to…* and *Move to…* from an archive into a folder (todo §14.12): the entries are unpacked
     * there. A move then writes the archive again without them; its *Undo* puts the old archive back
     * and deletes the unpacked copies.
     */
    private fun transferOutOfArchive(entries: List<FileEntry>, destDir: String, move: Boolean) {
        if (Archives.isKnown(destDir)) return transferBetweenArchives(entries, destDir, move)
        if (MtpPaths.isMtp(destDir)) return transferArchivedToDevice(entries, destDir, move)
        val out = java.util.Collections.synchronizedList(ArrayList<Pair<String, File>>())
        var backup: Archives.Backup? = null
        copyWithSummary(
            destDir, entries.size, move,
            bytes = { bytesIn(entries)?.let { b -> b + if (move) archiveOf(entries[0].path)!!.let(Archives::contentSize) - b else 0L } },
            undo = if (!move) null else ({
                val b = backup
                if (b != null) viewModelScope.launch {
                    val back = withContext(Dispatchers.IO) {
                        Archives.restore(b).also { ok ->
                            if (ok) out.forEach { it.second.deleteRecursively() }
                            if (ok) FileChanges.changed(*out.map { it.second.path }.toTypedArray())
                        }
                    }
                    if (!back) errors.notify("Can't undo: the archive changed since", b.archive, log = false)
                }
            }),
            undoDismissed = { backup?.let { b -> viewModelScope.launch(Dispatchers.IO) { Archives.discard(b) } } },
        ) { progress ->
            val op = FileOperations.current()
            val check = archiveCheck(op!!)
            val r = Archives.unpack(entries.map { it.path }, File(destDir), progress) { s, t -> out += s to t }
            if (move && out.isNotEmpty()) {
                try {
                    val b = Archives.delete(out.map { it.first }, check) { n -> op?.addBytes(n) }
                    // Undo is offered only when all of it moved.
                    if (r.failed.isEmpty()) backup = b else Archives.discard(b)
                } catch (e: java.io.IOException) {
                    return@copyWithSummary FileOps.Result(0, out.map { it.first to "unpacked, but the archive couldn't be written: ${e.message}" } + r.failed)
                }
            }
            r
        }
    }

    /**
     * Entries of an archive into a folder of an archive (todo §14.12). A move within one archive renames
     * them in one rewrite; otherwise they are unpacked into a temporary folder and added, and a move then
     * writes the first archive again without them. *Undo* puts both archives back as they were.
     */
    private fun transferBetweenArchives(entries: List<FileEntry>, destDir: String, move: Boolean) {
        val listing = _listing.value
        val from = Archives.split(entries[0].path)?.first
        val backups = java.util.Collections.synchronizedList(ArrayList<Archives.Backup>())
        val moved = java.util.Collections.synchronizedList(ArrayList<String>())
        copyWithSummary(
            destDir, entries.size, move,
            after = { moved.forEach { listing?.remove(it) } },
            undo = {
                val bs = backups.toList()
                viewModelScope.launch {
                    // The later change goes back first, so a failure leaves the earlier one untouched.
                    val back = withContext(Dispatchers.IO) { bs.reversed().all(Archives::restore) }
                    if (!back) errors.notify("Can't undo: the archive changed since", bs.last().archive, log = false)
                }
            },
            undoDismissed = { backups.toList().let { bs -> viewModelScope.launch(Dispatchers.IO) { bs.forEach(Archives::discard) } } },
        ) { progress ->
            // Undo, and with it the backups, only when all of it went; Stop or a failure keeps what was done.
            var r: FileOps.Result? = null
            try {
                r = betweenArchives(entries, destDir, move, from, backups, moved, progress)
                r
            } finally {
                if (r == null || r.failed.isNotEmpty()) backups.toList().forEach(Archives::discard)
            }
        }
    }

    private suspend fun betweenArchives(
        entries: List<FileEntry>,
        destDir: String,
        move: Boolean,
        from: String?,
        backups: MutableList<Archives.Backup>,
        moved: MutableList<String>,
        progress: (Int, Int, String) -> Unit,
    ): FileOps.Result {
        val check = coroutineContext[FileOperations.Context]?.handle?.let { archiveCheck(it) } ?: coroutineContext[Job].let { j -> { j?.ensureActive(); Unit } }
        if (!Archives.isWritable(destDir)) return FileOps.Result(0, entries.map { it.path to "the archive can't be changed" })
        val op = FileOperations.current()
        if (move && from == Archives.split(destDir)?.first) {
            progress(0, 1, destDir.substringAfterLast('/'))
            op?.total(bytesOrUnknown { Archives.contentSize(from!!) })
            return try {
                backups += Archives.move(entries.map { it.path }, destDir, check) { n -> op?.addBytes(n) }
                moved += entries.map { it.path }
                FileOps.Result(entries.size, emptyList())
            } catch (e: java.io.IOException) {
                FileOps.Result(0, entries.map { it.path to (e.message ?: "can't be moved") })
            }
        }
        val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "moving-${System.nanoTime()}")
        return try {
            staging.mkdirs()
            // Unpacked, then the other archive written with them, then for a move this one without them.
            val size = bytesOrUnknown { bytesIn(entries) } ?: 0L
            op?.total(bytesOrUnknown { size + Archives.contentSize(archiveOf(destDir)!!) + size + if (move && from != null) Archives.contentSize(from) - size else 0L })
            val out = ArrayList<Pair<String, File>>()
            val r = Archives.unpack(entries.map { it.path }, staging, progress) { s, t -> out += s to t }
            if (out.isEmpty()) return r
            progress(out.size - 1, out.size, "writing ${destDir.substringAfterLast('/')}")
            try {
                backups += Archives.add(destDir, out.map { it.second }, check) { n -> op?.addBytes(n) }
            } catch (e: java.io.IOException) {
                return FileOps.Result(0, out.map { it.first to "the archive couldn't be written: ${e.message}" } + r.failed)
            }
            if (!move) return r
            try {
                backups += Archives.delete(out.map { it.first }, check) { n -> op?.addBytes(n) }
                moved += out.map { it.first }
            } catch (e: java.io.IOException) {
                return FileOps.Result(0, out.map { it.first to "copied, but it couldn't be taken out of its archive: ${e.message}" } + r.failed)
            }
            r
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * Entries of an archive onto a device (todo §14.12): unpacked into a temporary folder and sent from
     * there. A move then writes the archive again without them, with no *Undo*: the copies on the device stay.
     */
    private fun transferArchivedToDevice(entries: List<FileEntry>, destDir: String, move: Boolean) {
        val listing = _listing.value
        val moved = java.util.Collections.synchronizedList(ArrayList<String>())
        copyWithSummary(destDir, entries.size, move, after = { moved.forEach { listing?.remove(it) } }, bytes = { bytesIn(entries)?.let { b -> 2 * b + if (move) Archives.contentSize(archiveOf(entries[0].path)!!) - b else 0L } }) { progress ->
            val staging = File(Archives.cacheDir ?: File(System.getProperty("java.io.tmpdir")), "sending-${System.nanoTime()}")
            try {
                staging.mkdirs()
                val out = ArrayList<Pair<String, File>>()
                val r = Archives.unpack(entries.map { it.path }, staging, progress) { s, t -> out += s to t }
                if (out.isEmpty()) return@copyWithSummary r
                val bySource = entries.associateBy { it.path }
                val local = out.map { (s, t) -> bySource.getValue(s).copy(path = t.path) }
                val sourceOf = out.associate { (s, t) -> t.path to s }
                val sent = mtp.transfer(local, destDir, move = false, progress) {}
                val failed = sent.failed.map { (p, why) -> (sourceOf[p] ?: p) to why } + r.failed
                if (!move || sent.failed.isNotEmpty()) return@copyWithSummary FileOps.Result(sent.done, failed)
                try {
                    val op = coroutineContext[FileOperations.Context]!!.handle
                    Archives.discard(Archives.delete(out.map { it.first }, archiveCheck(op)) { n -> op.addBytes(n) })
                    moved += out.map { it.first }
                } catch (e: java.io.IOException) {
                    return@copyWithSummary FileOps.Result(0, out.map { it.first to "copied, but it couldn't be taken out of its archive: ${e.message}" } + failed)
                }
                FileOps.Result(sent.done, failed)
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /**
     * Files or folders dropped on the folder view, a folder tile or a home screen folder (todo
     * §10.5, §11.3): copied into [destDir] with the same progress, Stop and summary as *Copy to…*;
     * this app's own tiles with [shift] held are moved instead, with *Undo*. [release] gives up the
     * drag's read permission at the end.
     */
    fun importDropped(files: DroppedFiles, destDir: String, shift: Boolean, release: () -> Unit) {
        if (files.count == 0) return release()
        // Into an archive (todo §14.12): always copied in.
        if (Archives.isKnown(destDir)) return addToArchive(destDir, null, stage = { dir, progress -> files.copyIn(dir, progress) }, after = release)
        val own = if (shift) files.ownPaths() else null
        val plan = DropRules.plan(own, destDir, MtpPaths.isMtp(destDir), shift)
        when (plan.action) {
            DropRules.Action.REFUSE -> {
                errors.notify(plan.reason ?: "Can't drop here", destDir, log = false)
                release()
            }
            DropRules.Action.NOTHING -> {
                plan.refused.firstOrNull()?.let { (p, why) -> errors.notify("Can't move ${p.substringAfterLast('/')}: $why", p, log = false) }
                release()
            }
            DropRules.Action.MOVE -> moveDropped(plan, destDir, release)
            DropRules.Action.COPY -> copyWithSummary(destDir, files.count, move = false, quietIfNothing = true, after = release) { progress ->
                files.copyIn(destDir, progress)
            }
        }
    }

    /** Own tiles dropped with `Shift` (todo §11.3): the move of *Move to…*, then *Undo* moves them back. */
    private fun moveDropped(plan: DropRules.Plan, destDir: String, release: () -> Unit) {
        val listing = _listing.value
        val moved = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
        copyWithSummary(
            destDir, plan.paths.size + plan.refused.size, move = true,
            bytes = { plan.paths.sumOf { p -> File(p).walkTopDown().filter { it.isFile }.sumOf { it.length() } } },
            after = {
                release()
                moved.forEach { (src, _) -> listing?.remove(src) }
            },
            undo = { undoMove(moved.toList()) },
        ) { progress ->
            val r = FileOps.transfer(plan.paths, destDir, move = true, progress) { src, target -> moved.add(src to target.path) }
            FileOps.Result(r.done, plan.refused + r.failed)
        }
    }

    /** Moves files back where a drop took them from: under their old name when it is still free. */
    private fun undoMove(moved: List<Pair<String, String>>) {
        if (moved.isEmpty()) return
        viewModelScope.launch {
            val failed = withContext(Dispatchers.IO) {
                moved.filter { (src, now) ->
                    val back = File(src)
                    if (!back.exists() && File(now).renameTo(back)) return@filter false
                    val r = FileOps.transfer(listOf(now), back.parent ?: return@filter true, move = true, { _, _, _ -> })
                    r.done == 0
                }
            }
            if (failed.isEmpty()) errors.notify(if (moved.size == 1) "Moved back" else "Moved ${moved.size} back", log = false)
            else errors.notify("${failed.size} of ${moved.size} couldn't be moved back", failed[0].second)
        }
    }

    /**
     * `Ctrl` + V in the folder view (todo §10.10): files on the clipboard — `content://` and
     * `file://` URIs, our own `Ctrl` + C included — are copied into [destDir] like a drop.
     */
    fun pasteInto(destDir: String) {
        val cut = _cut.value
        if (cut.isNotEmpty()) {
            _cut.value = emptyList()
            transfer(cut.filter { File(it.path).parent != destDir }, destDir, move = true)
            return
        }
        val files = mv.clipboardFiles()
        if (files == null || files.count == 0) {
            errors.notify("Nothing to paste: copy files first", log = false)
            return
        }
        importDropped(files, destDir, shift = false) {}
    }

    /**
     * `Ctrl` + C on entries of an archive (todo §14.12): the files are unpacked into the cache, as for
     * *Open with…*, and [put] gets those copies for the clipboard. Folders stay behind, as they do outside archives.
     */
    fun copyArchived(entries: List<FileEntry>, put: (List<FileEntry>) -> Unit) {
        val files = entries.filter { !it.isFolder }
        if (files.isEmpty()) return
        _cut.value = emptyList()
        var job: Job? = null
        setBusy("Copying…", onStop = { job?.cancel() }) {
            val id = _busy.value?.id ?: 0L
            job = viewModelScope.launch(Dispatchers.IO) {
                val out = ArrayList<FileEntry>()
                for ((i, e) in files.withIndex()) {
                    ensureActive()
                    viewModelScope.launch { updateBusy(id, "Unpacking ${i + 1} / ${files.size}: ${e.name}", i.toFloat() / files.size) }
                    try {
                        out += e.copy(path = Archives.extract(e.path).path)
                    } catch (x: java.io.IOException) {
                        errors.readError(e.path, x.message ?: "can't be unpacked")
                    }
                }
                withContext(Dispatchers.Main) {
                    if (out.isNotEmpty()) put(out)
                    if (out.size < files.size) errors.notify("${files.size - out.size} of ${files.size} couldn't be copied", files[0].path)
                }
            }
            job?.join()
        }
    }

    private val _cut = MutableStateFlow<List<FileEntry>>(emptyList())

    /** Files cut with `Ctrl` + X: the next paste moves them instead of copying the clipboard. */
    val cut: StateFlow<List<FileEntry>> = _cut.asStateFlow()

    fun cut(entries: List<FileEntry>) {
        _cut.value = entries.filter { !MtpPaths.isMtp(it.path) && !RecentPaths.isRecent(it.path) }
        if (_cut.value.isNotEmpty()) errors.notify("Cut ${_cut.value.size}: paste with Ctrl+V to move", log = false)
    }

    fun clearCut() {
        _cut.value = emptyList()
    }

    private val _undoRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** `Ctrl` + Z: the Undo of the message on screen, if it has one ([ShowMessages]). */
    val undoRequests: SharedFlow<Unit> = _undoRequests.asSharedFlow()

    fun requestUndo() {
        _undoRequests.tryEmit(Unit)
    }

    private val _folderTyping = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Letters typed while focus was outside the file list (side panel, toolbar, none): the open folder filters by them. */
    val folderTyping: SharedFlow<String> = _folderTyping.asSharedFlow()

    fun typeInFolder(text: String) {
        if (screen.value is Screen.Folder) _folderTyping.tryEmit(text)
    }

    /** The open folder's file list has the focus: its arrows are its own ([focusFolder] is for the others). */
    var folderListFocused = false

    private val _folderFocus = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** An arrow key pressed while focus was outside the file list: the open folder's first visible item takes the focus. */
    val folderFocus: SharedFlow<Unit> = _folderFocus.asSharedFlow()

    fun focusFolder() {
        if (screen.value is Screen.Folder) _folderFocus.tryEmit(Unit)
    }

    /** Selections left behind in folders, with when: back within [LEFT_SELECTION_MS], the folder gets its selection again. */
    private val leftSelections = HashMap<String, Pair<Set<String>, Long>>()

    fun leaveSelection(folder: String, paths: Set<String>) {
        if (paths.isEmpty()) leftSelections.remove(folder) else leftSelections[folder] = paths to SystemClock.uptimeMillis()
    }

    fun takeLeftSelection(folder: String): Set<String> =
        leftSelections.remove(folder)?.takeIf { SystemClock.uptimeMillis() - it.second < LEFT_SELECTION_MS }?.first.orEmpty()

    /** F5: the open folder listed again from disk. */
    fun reload() {
        val l = _listing.value ?: return
        val focus = _focusTarget.value
        reopen(l.path)
        _focusTarget.value = focus
    }

    /** F2 in the folder view: renames [e] in place, with Undo; its tile keeps the focus. */
    fun rename(e: FileEntry, name: String, onDone: () -> Unit, onError: (String) -> Unit) {
        val from = File(e.path)
        viewModelScope.launch {
            when (val r = abandonable(TEXT_IO_TIMEOUT_MS) { TextFile.rename(from, name) ?: "" }) {
                null -> onError("The storage didn't answer")
                "" -> {
                    onDone()
                    val to = File(from.parentFile, name)
                    _focusTarget.value = to.path
                    errors.message(
                        UiMessage("Renamed to $name", actionLabel = "Undo", durationMs = 5000, important = true, onAction = {
                            viewModelScope.launch {
                                val back = abandonable(TEXT_IO_TIMEOUT_MS) { TextFile.rename(to, from.name) ?: "" }
                                if (back != "") errors.notify("Couldn't rename ${to.name} back: ${back ?: "the storage didn't answer"}", to.path)
                                else _focusTarget.value = from.path
                            }
                        }),
                    )
                }
                else -> onError(r)
            }
        }
    }

    /** F9: the home panel beside the folder in wide windows, shown or hidden. */
    /** The window is too narrow for the home panel beside the folder, so it gave way (`WithHomePanel`). */
    var homePanelAutoHidden = false

    /** Shown anyway with the panel button or F9 while [homePanelAutoHidden]; for this run only. */
    var homePanelForced by mutableStateOf(false)
        private set

    /** F9 and the panel button: show or hide the home panel; one that gave way to a narrow window comes back. */
    fun toggleHomePanel() {
        val on = settings.value.homePanel
        when {
            on && homePanelAutoHidden && !homePanelForced -> homePanelForced = true
            on -> hideHomePanel()
            else -> settingsStore.update { it.copy(homePanel = true) }
        }
    }

    /** F9, the panel button, or its edge dragged far past its narrowest width. */
    fun hideHomePanel() {
        homePanelForced = false
        settingsStore.update { it.copy(homePanel = false) }
    }

    fun canUnmount(v: Volume): Boolean = mv.volumes.canUnmount(v)

    /** A drive plugged in but not mounted: mounted, then opened. */
    fun mountAndOpen(v: Volume) {
        var job: Job? = null
        setBusy("Mounting ${v.label}…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                try {
                    val path = withContext(Dispatchers.IO) { mv.volumes.mount(v) }
                    refreshVolumes()
                    openFolder(path)
                } catch (e: java.io.IOException) {
                    errors.notify("Couldn't mount ${v.label}: ${e.message}", log = false)
                }
            }
            job?.join()
        }
    }

    /** ⏏ on a drive: unmounted (and powered off when it can be), leaving its folders first. */
    fun unmount(v: Volume) {
        _listing.value?.let { l ->
            if (l.path == v.path || l.path.startsWith(v.path + "/")) {
                l.close()
                _listing.value = null
                _screen.value = Screen.Root
            }
        }
        var job: Job? = null
        setBusy("Unmounting ${v.label}…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { mv.volumes.unmount(v) }
                    errors.notify(if (v.ejectable) "${v.label} can be removed" else "${v.label} unmounted", log = false)
                } catch (e: java.io.IOException) {
                    errors.notify("Couldn't unmount ${v.label}: ${e.message}", log = false)
                }
                refreshVolumes()
            }
            job?.join()
        }
    }

    /** Ctrl + H: hidden files shown or not, as the setting in Settings. */
    fun toggleHidden() {
        settingsStore.update { it.copy(showHidden = !it.showHidden) }
    }

    /**
     * Runs a move or copy on IO behind the wait indicator with Stop and `n / total: name` progress,
     * then one snackbar: done, or the failures (each also in the error log). [after] runs on the
     * main thread at the end, also after Stop or a crash of [work].
     */
    private fun copyWithSummary(
        destDir: String,
        total: Int,
        move: Boolean,
        quietIfNothing: Boolean = false,
        after: () -> Unit = {},
        /** Offered as *Undo* on the summary when everything went (a drop moved with Shift). */
        undo: (() -> Unit)? = null,
        undoDismissed: () -> Unit = {},
        /** What the work will write, for the speed chart; null when it isn't known. */
        bytes: (() -> Long?)? = null,
        work: suspend (onProgress: (index: Int, total: Int, name: String) -> Unit) -> FileOps.Result,
    ) {
        val verb = if (move) "Moving" else "Copying"
        val name = destDir.substringAfterLast('/')
        // In the list of operations (todo §14.18), in the app's scope: it goes on when this window closes.
        var job: Job? = null
        val op = FileOperations.start(
            if (move) FileOperations.Kind.MOVE else FileOperations.Kind.COPY,
            "$verb ${if (total == 1) "1 item" else "$total items"} to $name",
            count = total,
            onStop = { job?.cancel() },
        )
        job = FileOperations.scope.launch(FileOperations.Context(op)) {
            try {
                // Bytes make the bar move inside large files; counted for plain copies, which write them all.
                if (bytes != null) op.total(bytesOrUnknown(bytes))
                val r = work { i, n, item -> op.progress(i, n, item) }
                withContext(Dispatchers.Main) {
                    when {
                        r.failed.isEmpty() && undo != null && r.done > 0 ->
                            errors.message(UiMessage("${if (move) "Moved" else "Copied"} ${r.done} to $name", actionLabel = "Undo", durationMs = 5000, onAction = undo, onDismiss = undoDismissed, important = true))
                        r.failed.isEmpty() -> if (r.done > 0 || !quietIfNothing) errors.notify("${if (move) "Moved" else "Copied"} ${r.done} to $name", log = false)
                        else -> {
                            r.failed.forEach { (p, why) -> errors.readError(p, why) }
                            errors.notify("${r.failed.size} of $total couldn't be ${if (move) "moved" else "copied"}: ${r.failed[0].second}", r.failed[0].first)
                        }
                    }
                }
            } finally {
                op.finish()
                withContext(NonCancellable + Dispatchers.Main) { after() }
            }
        }
    }

    // ------------------------------------------------------------------ errors

    /** Folder unreadable or removed (README §2.1, "Removed volume"). */
    private fun onListingFailed(path: String, reason: String) {
        if (RecentPaths.isRecent(path)) return errors.readError(path, "Can't read recent files: $reason")
        if (MtpPaths.isMtp(path)) {
            if (mtp.isConnected(path)) errors.readError(path, "Can't read folder: $reason") else errors.notify("Device not responding — unplug it and plug it in again", path)
            return
        }
        viewModelScope.launch {
            val gone = withContext(Dispatchers.IO) { abandonable(1000) { !File(path).isDirectory } ?: true }
            if (!gone) {
                errors.readError(path, "Can't read folder: $reason")
                return@launch
            }
            errors.notify("Storage removed", path)
            refreshVolumes()
            var p: File? = File(path).parentFile
            while (p != null && abandonable(500) { p!!.isDirectory } != true) p = p.parentFile
            val vols = withContext(Dispatchers.IO) { mv.volumes.list() }
            if (p == null || Volumes.rootOf(p.path, vols) == null) goRoot() else openFolder(p.path, showBusy = false)
        }
    }

    // ------------------------------------------------------------------ MTP devices (todo §9)

    /**
     * Media on a device (todo §9.6, §11.4): the slideshow runs over the device folder itself, so
     * its order knows every file from the start. Images and GIFs are decoded from copies in the
     * local mirror, downloaded as they come up and ahead in the folder's order; videos stream
     * from the device when it reads partially, else they are mirrored too. A tapped image is
     * downloaded with the wait indicator before the slideshow opens.
     */
    private fun openDeviceSlideshow(l: FolderListing, entry: FileEntry) {
        if (entry.type == MediaType.VIDEO && mtp.streams(entry.path)) return startDeviceSlideshow(l, entry)
        var job: Job? = null
        setBusy("Loading ${entry.name}…", onStop = { job?.cancel() }) {
            val id = _busy.value?.id ?: 0L
            job = viewModelScope.launch {
                val local = try {
                    withContext(Dispatchers.IO) {
                        mtp.mirror.of(l.path)?.let(mtp.mirror::makeRoomFor)
                        mtp.mirror.fetch(entry) { done, total ->
                            if (total > 0) viewModelScope.launch { updateBusy(id, "Loading ${entry.name}…", done.toFloat() / total) }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors.readError(entry.path, e.message ?: "read error", e)
                    errors.notify("Can't load ${entry.name}: ${e.message}", entry.path, log = false)
                    return@launch
                }
                if (local == null) {
                    errors.notify("Device disconnected", entry.path, log = false)
                    return@launch
                }
                startDeviceSlideshow(l, entry)
            }
            job?.join()
        }
    }

    /**
     * Media in an archive (todo §14.1): the slideshow runs over the folder in the archive; each slide is
     * unpacked as it comes up ([com.mediaviewer.ui.slideshow.SlideshowController.localFile]). The tapped
     * one is unpacked first, with the wait indicator.
     */
    private fun openArchiveSlideshow(l: FolderListing, entry: FileEntry) {
        var job: Job? = null
        setBusy("Unpacking ${entry.name}…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { Archives.extract(entry.path) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors.notify("Can't unpack ${entry.name}: ${e.message}", entry.path)
                    return@launch
                }
                thumbnails.clearFailure(entry.path)
                _screen.value = Screen.Slideshow(l.path, entry.path)
            }
            job?.join()
        }
    }

    private fun startDeviceSlideshow(l: FolderListing, entry: FileEntry) {
        thumbnails.clearFailure(entry.path)
        _screen.value = Screen.Slideshow(l.path, entry.path)
        prefetch(l, entry)
    }

    /**
     * The folder's other images and GIFs (and videos the device can't stream), from the one after
     * [start] round to the one before it, within the mirror budget.
     */
    private fun prefetch(l: FolderListing, start: FileEntry) {
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            mtp.mirror.of(l.path)?.let(mtp.mirror::makeRoomFor)
            l.status.first { it != FolderListing.Status.LOADING }
            val media = l.snapshot().filter { it.isMedia && !(it.type == MediaType.VIDEO && mtp.streams(it.path)) }
            mtp.mirror.prefetch(media, start) { e, ex ->
                errors.readError(e.path, ex.message ?: "read error", ex)
                mtp.isConnected(e.path)
            }
        }
    }

    /**
     * Android opened the app for a camera just plugged in (todo §9.8 item 6), which also granted
     * access. Once the device is ready, a single storage opens in the folder view; several, or a
     * device that can't be opened, show the home screen with its *Devices* section. A slideshow or
     * the editor is left alone.
     */
    fun deviceAttached(id: Int) {
        mtp.refresh()
        viewModelScope.launch {
            _ready.first { it }
            val d = withTimeoutOrNull(DEVICE_OPEN_WAIT_MS) {
                devices.first { list -> list.any { it.id == id && (it.state == MtpDeviceAccess.State.READY || it.state == MtpDeviceAccess.State.FAILED) } }
            }?.firstOrNull { it.id == id }
            val s = _screen.value
            if (s !is Screen.Root && s !is Screen.Folder) return@launch
            val storage = d?.storages?.singleOrNull()
            if (d?.state == MtpDeviceAccess.State.READY && storage != null) openFolder(storage.path) else goRoot()
        }
    }

    /**
     * Files other than media on a device, or in an archive (todo §14.1), open with other apps (README §3.11)
     * from a local copy.
     */
    fun openDeviceFileWith(entry: FileEntry, open: suspend (FileEntry) -> Boolean) {
        var job: Job? = null
        setBusy("Loading ${entry.name}…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                val local = try {
                    withContext(Dispatchers.IO) { if (Archives.isInside(entry.path)) Archives.extract(entry.path) else mtp.mirror.fetch(entry) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors.notify("Can't load ${entry.name}: ${e.message}", entry.path)
                    return@launch
                }
                if (local == null) return@launch errors.notify("Device disconnected", entry.path, log = false)
                if (!open(entry.copy(path = local.path))) errors.notify("No app can open ${entry.name}", entry.path, log = false)
            }
            job?.join()
        }
    }

    override fun onCleared() {
        Archives.onChanged -= archiveChanged
        mounts?.close()
        _listing.value?.close()
        prefetchJob?.cancel()
    }

    companion object {
        const val AVAILABILITY_TIMEOUT_MS = 400L

        /** How long a plugged-in device may take to open before the home screen shows it instead. */
        private const val DEVICE_OPEN_WAIT_MS = 15_000L

        /** A file another app gave must show in its folder's listing within this. */
        private const val GIVEN_FILE_MS = 10_000L

        /** Reading or writing a text file of up to 10 MB; a hung USB drive is given up after this. */
        const val TEXT_IO_TIMEOUT_MS = 20_000L

        /** Folders with more videos aren't checked for lectures (each needs its duration). */
        private const val MAX_LECTURE_VIDEOS = 300

        private const val SELECTION_FOLDER = "selectionFolder"
        private val TEXT_KINDS = setOf(com.mediaviewer.domain.model.OtherKind.TEXT, com.mediaviewer.domain.model.OtherKind.CODE)
        private const val PDF_PATH = "pdfPath"
        private const val PDF_FOLDER = "pdfFolder"
        private const val SELECTION = "selection"

        /** About 100 KB of paths, well under the 1 MB the saved state shares with the rest of the activity. */
        private const val MAX_SAVED_SELECTION = 1000
        private const val LEFT_SELECTION_MS = 60_000L
    }
}
