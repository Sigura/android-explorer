package com.mediaviewer.ui

import com.mediaviewer.platform.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.UiMessage
import com.mediaviewer.data.abandonable
import com.mediaviewer.data.fs.Drafts
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.fs.TextDoc
import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.fs.Archive
import com.mediaviewer.data.fs.ArchiveFormat
import com.mediaviewer.data.fs.Trash
import com.mediaviewer.data.fs.TrashBin
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerMounts
import com.mediaviewer.data.docker.DockerRules
import com.mediaviewer.data.ssh.AlreadyConnecting
import com.mediaviewer.data.ssh.HostKeyDeclined
import com.mediaviewer.data.ssh.HostColors
import com.mediaviewer.data.ssh.HostPaths
import com.mediaviewer.data.ssh.HostKeyQuestion
import com.mediaviewer.data.ssh.SshMounts
import com.mediaviewer.data.fs.FileOperations
import com.mediaviewer.data.fs.FileOps
import com.mediaviewer.data.fs.FolderSizes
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
import com.mediaviewer.domain.FolderSort
import com.mediaviewer.domain.HomeOrder
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.TrashPaths
import com.mediaviewer.data.fs.TrashPlace
import com.mediaviewer.data.fs.TrashedFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.charset.Charset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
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

    override val homeSections = HomeOrder.SECTIONS.filter {
        when (it) {
            HomeOrder.RECENT_FILES -> mv.hasRecentFiles
            HomeOrder.SSH -> mv.remoteHosts?.available == true
            HomeOrder.DOCKER -> mv.docker != null
            HomeOrder.INSTANCES, HomeOrder.BUCKETS -> mv.aws != null
            else -> true
        }
    }

    /** SSH hosts mounted with sshfs (Linux, spec §5.2 item 8); null on Android. */
    val remoteHosts = mv.remoteHosts?.takeIf { it.available }

    /** The alias of the SSH host [path] is on; null for local paths. */
    fun hostOf(path: String?): String? = remoteHosts?.hostOf(path)

    /** [path] as the user reads it: `anton:~/photos`, `docker:web:/etc` on a host or in a container ([HostPaths]); else as it is. */
    fun displayPath(path: String): String {
        val hosts = remoteHosts ?: return path
        val name = hosts.hostOf(path) ?: return path
        return HostPaths.display(path, name, hosts.folderOf(name), hosts.homeOf(name))
    }

    /** The host or container [path] is on when it isn't connected (`anton`, `docker:web`); null when it is, or [path] is local. */
    fun notConnected(path: String): String? {
        val hosts = remoteHosts ?: return null
        val name = hosts.hostOf(path) ?: return null
        return if (name in hosts.connected.value) null else HostPaths.label(name)
    }

    /** What the user typed in the location bar, as a path here; null for a host path that would leave its mount. */
    fun localPath(text: String): String? {
        val hosts = remoteHosts ?: return text
        val names = hosts.hosts.value.map { it.alias } + hosts.connected.value
        val all = names.distinct()
        return HostPaths.local(text, all.associateWith { hosts.folderOf(it) }, all.mapNotNull { n -> hosts.homeOf(n)?.let { n to it } }.toMap())
    }

    /** Docker containers of this computer and the SSH hosts (Linux, spec §5.2 item 9); null on Android. */
    val docker = mv.docker

    override val dockerHosts: StateFlow<List<DockerHost>>? get() = docker?.hosts

    /** AWS profiles through the AWS CLI (Linux, spec §5.2 item 10); null on Android. */
    val aws = mv.aws

    override val awsAccounts: StateFlow<AwsAccounts>? get() = aws?.accounts

    /** Sign-in, instances and account colours for the home screen ([AwsController]). */
    val awsUi = AwsController(this)

    /** An unknown host key waiting for the user's answer, and where the answer goes. */
    private val _hostKey = MutableStateFlow<HostKeyQuestion?>(null)
    val hostKey: StateFlow<HostKeyQuestion?> = _hostKey.asStateFlow()
    private var hostKeyAnswer: CompletableDeferred<Boolean>? = null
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

    /** Folders left for another one, newest last: the top bar's Back and `Alt` + ← go through them (owner, 2027-01-01). */
    private val history = ArrayList<String>()
    private var goingBack = false
    /** Folders Back left, newest last, for [goForward]; any other move to a folder clears them. */
    private val forward = ArrayList<String>()
    private var goingForward = false
    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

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
        FileOperations.thermal = mv.thermal
        FolderSizes.shared.thermal = mv.thermal
        FolderSizes.shared.readers = mv.driveReaders
        viewModelScope.launch {
            settingsStore.load()
            thumbnails.largeGifBytes = settings.value.largeGifMb * 1024L * 1024L
            launch(Dispatchers.IO) { mv.trash } // purge leftovers off the main thread
            launch(Dispatchers.IO) { FolderSizes.shared.load(File(mv.appFilesDir, "folder-sizes.bin")) }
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
            settings.map { it.heavyModes }.distinctUntilChanged().collect { thumbnails.heavyModes = it }
        }
        viewModelScope.launch {
            settings.map { it.largeGifMb }.distinctUntilChanged().collect {
                thumbnails.largeGifBytes = it * 1024L * 1024L
            }
        }
        viewModelScope.launch {
            settings.map { it.bucketListLimit }.distinctUntilChanged().collect { com.mediaviewer.data.fs.PagedListing.limit = it }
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
        own ?: if (RecentPaths.isRecent(path) || TrashPaths.isTrash(path)) FolderSort(SortBy.DATE, descending = true) else null

    /** Off the main thread, with a short timeout so a slow USB drive can't block startup. */
    private suspend fun isAvailable(path: String): Boolean {
        // A folder on an SSH host at start: only while the host is mounted, never by connecting.
        hostOf(path)?.let { alias -> if (remoteHosts?.isMounted(alias) != true) return false }
        return abandonable(AVAILABILITY_TIMEOUT_MS) { File(path).let { it.isDirectory && it.canRead() } } == true
    }

    fun refreshVolumes() {
        viewModelScope.launch {
            _volumes.value = withContext(Dispatchers.IO) { mv.volumes.list() }.also { v ->
                Volumes.roots = v.filter { it.mounted }.map { it.path }
                Volumes.remoteRoots = v.filter { it.mounted && it.remoteHost }.map { it.path }
            }
        }
    }

    // ------------------------------------------------------------------ navigation

    fun openFolder(path: String, focus: String? = null, showBusy: Boolean = true) {
        // A folder on an SSH host that isn't mounted (a favourite, the location bar, Back): connect first.
        hostOf(path)?.let { alias -> if (remoteHosts?.isMounted(alias) != true) return openHost(alias, path, focus) }
        // Back returns to the search results only from the folder a result opened ([openSearchHit] sets it again).
        searchReturn = null
        val from = _listing.value?.path
        if (!goingBack && from != null && from != path) {
            history.remove(from)
            history.add(from)
            if (history.size > MAX_HISTORY) history.removeAt(0)
            _canGoBack.value = true
            if (!goingForward) forward.clear()
        }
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
            val trash = TrashPaths.isTrash(path)
            // A folder in an archive (todo §14.1); the check reads the disk only for a path that isn't a folder.
            val archive = !remote && !recent && !trash && Archives.split(path) != null
            val hosts = remoteHosts?.takeIf { it.hostOf(path) != null }
            FolderListing(
                path, viewModelScope, Sorting.comparator(spec), settings.value.showHidden,
                scanner = when {
                    remote -> mtp::scan
                    hosts != null -> hosts::scan
                    recent -> { p, _ -> recentFiles.scan(p) }
                    trash -> { _, _ -> scanTrash() }
                    archive -> Archives::scan
                    else -> { p, h -> com.mediaviewer.data.fs.FolderScanner.scan(p, h) }
                },
                watcher = if (!remote && !recent && !trash && !archive) mv.folderWatcher else null,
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
        remoteHosts?.touch(path)
        // Device paths are recent only when they stay valid after unplugging (todo §11.4).
        if (!RecentPaths.isRecent(path) && !TrashPaths.isTrash(path) && (!MtpPaths.isMtp(path) || MtpPaths.isRememberedPath(path))) touchRecent(path)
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

    /** Back to the folder open before this one, focused on where it was left for this one when that is in it. */
    fun goBack() {
        val here = _listing.value?.path
        val to = generateSequence { history.removeLastOrNull() }.firstOrNull { it != here }
        _canGoBack.value = history.isNotEmpty()
        if (to == null) return
        if (here != null) forward.add(here)
        goingBack = true
        try {
            if (MtpPaths.isMtp(to)) openRemembered(to, focus = here) else openFolder(to, focus = here)
        } finally {
            goingBack = false
        }
    }

    /** Forward again to the folder [goBack] left (`Alt` + →, the mouse's forward button). */
    fun goForward() {
        val here = _listing.value?.path
        val to = generateSequence { forward.removeLastOrNull() }.firstOrNull { it != here } ?: return
        val focus = leftFocus[to]
        goingForward = true
        try {
            if (MtpPaths.isMtp(to)) openRemembered(to, focus = focus) else openFolder(to, focus = focus)
        } finally {
            goingForward = false
        }
    }

    fun goUp() {
        val l = _listing.value ?: run {
            _screen.value = Screen.Root
            return
        }
        parentOf(l.path)?.let { openFolder(it, focus = l.path) } ?: run { if (!homePanelShown) goRoot() }
    }

    /**
     * The folder Up opens from [path]; null at the top of a device or the recent files, where Up goes home. At the
     * top of a storage too, unless *Up past the top of a storage* is on: then up to `/`, as far as folders can be read.
     */
    fun parentOf(path: String): String? {
        if (MtpPaths.isMtp(path)) return MtpPaths.parent(path)
        if (RecentPaths.isRecent(path)) return RecentPaths.parent(path)
        if (TrashPaths.isTrash(path)) return null
        val vols = _volumes.value
        val parent = File(path).parentFile ?: return null
        val top = vols.any { it.path == path } && !settings.value.upPastRoots
        // A folder inside an archive isn't on disk, so canRead is false for it; the archive is what must be readable.
        val readable = parent.canRead() || Archives.split(parent.path) != null
        if (top || (Volumes.rootOf(path, vols) == null || settings.value.upPastRoots) && !readable) return null
        return parent.path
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

    internal fun updateBusy(id: Long, label: String, progress: Float?) {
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
        if (archived.isNotEmpty()) transfers.deleteInArchive(archived, onRestored)
        val (onHost, local) = rest.partition { hostOf(it.path) != null }
        if (onHost.isNotEmpty()) deleteOnHost(onHost)
        val (onDevice, entries) = local.partition { MtpPaths.isMtp(it.path) || mtp.isMirror(it.path) }
        if (onDevice.isNotEmpty()) deleteOnDevice(onDevice, onRestored)
        if (entries.isNotEmpty()) removeWithUndo(entries, mv.trash, onRestored)
    }

    /**
     * Delete on an SSH host (spec §5.2 item 8): for good, with no Undo, as there is no trash there; the folder
     * view asked first. Each file or folder has [HOST_DELETE_TIMEOUT_MS]: a host that stops answering fails the rest.
     */
    private fun deleteOnHost(entries: List<FileEntry>) {
        val listing = _listing.value
        val hosts = remoteHosts
        viewModelScope.launch {
            val failed = ArrayList<FileEntry>()
            for (e in entries) {
                // Never this computer's files: the host must answer, and no link on the way may lead out of its mount.
                val ok = abandonable(HOST_DELETE_TIMEOUT_MS) { hosts?.insideMount(e.path) == true && FileOps.deleteTree(File(e.path)) } == true
                if (ok) listing?.remove(e.path) else failed.add(e)
            }
            val done = entries.size - failed.size
            val deleted = when (done) {
                0 -> null
                1 -> "Deleted ${entries.first { it !in failed }.name} for good"
                else -> "Deleted $done items for good"
            }
            val failure = when (failed.size) {
                0 -> null
                1 -> "Couldn't delete ${failed[0].name}"
                else -> "Couldn't delete ${failed.size} items"
            }
            errors.notify(listOfNotNull(deleted, failure).joinToString(". "), failed.firstOrNull()?.path ?: "", log = failure != null, important = failure != null)
        }
    }

    /** *Move to trash* where the trash is [AppServices.systemTrash]: with Undo, and restorable from other apps afterwards. */
    val hasSystemTrash: Boolean get() = mv.systemTrash != null

    /** What the trash folder lists, by the path of the file in the trash. */
    private val trashed = java.util.concurrent.ConcurrentHashMap<String, TrashedFile>()

    /** The system trash (Linux) as a folder: tiles or rows as any folder, newest deletion first (owner, 2027-01-01). */
    fun openTrash() = openFolder(TrashPaths.PATH)

    /** Every trashed file as an entry of the trash folder: its file in the trash, its own name, its deletion time. */
    private fun scanTrash(): Flow<FolderScanner.Event> = flow {
        val place = mv.trashPlace ?: return@flow emit(FolderScanner.Event.Batch(emptyList()))
        val list = withContext(Dispatchers.IO) { place.list() }
        trashed.clear()
        list.forEach { trashed[it.trashed] = it }
        val entries = withContext(Dispatchers.IO) {
            list.mapNotNull { f ->
                FolderScanner.entryFor(File(f.trashed), showHidden = true)?.let { e -> e.copy(name = f.name, mtime = f.deletedAt.takeIf { it > 0 } ?: e.mtime) }
            }
        }
        emit(FolderScanner.Event.Batch(entries))
    }

    /** *Put back*: each to where it was deleted from. */
    fun restoreFromTrash(list: List<FileEntry>) = trashAction(list, "Put back") { place, f -> place.restore(f) }

    /** *Delete for good* and *Empty trash*, after the user's yes. */
    fun deleteFromTrash(list: List<FileEntry>) = trashAction(list, "Deleted for good") { place, f -> if (place.delete(f)) null else "couldn't be deleted" }

    private fun trashAction(list: List<FileEntry>, done: String, act: (TrashPlace, TrashedFile) -> String?) {
        val place = mv.trashPlace ?: return
        val listing = _listing.value
        viewModelScope.launch {
            val (problems, gone) = withContext(Dispatchers.IO) {
                val problems = list.mapNotNull { e ->
                    val f = trashed[e.path] ?: return@mapNotNull "${e.name}: no longer in the trash"
                    act(place, f)?.let { "${e.name}: $it" }
                }
                problems to list.filter { e -> trashed[e.path]?.let { File(it.trashed).exists() } != true }
            }
            gone.forEach { listing?.remove(it.path) }
            val ok = list.size - problems.size
            val message = listOfNotNull(
                when {
                    ok == 0 -> null
                    list.size == 1 -> "$done: ${list[0].name}"
                    else -> "$done: $ok items"
                },
                problems.firstOrNull()?.let { if (problems.size == 1) it else "$it, and ${problems.size - 1} more" },
            ).joinToString(". ")
            if (message.isNotEmpty()) errors.notify(message, log = false, important = problems.isNotEmpty())
        }
    }

    fun moveToTrash(all: List<FileEntry>) {
        val bin = mv.systemTrash ?: return
        val local = all.filter { !MtpPaths.isMtp(it.path) && !mtp.isMirror(it.path) && !RecentPaths.isRecent(it.path) && hostOf(it.path) == null }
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

    // ------------------------------------------------------------------ move / copy (FileTransfers)

    private val transfers = FileTransfers(this)

    fun transfer(entries: List<FileEntry>, destDir: String, move: Boolean) = transfers.transfer(entries, destDir, move)

    fun importDropped(files: DroppedFiles, destDir: String, shift: Boolean, release: () -> Unit) = transfers.importDropped(files, destDir, shift, release)

    fun pasteInto(destDir: String) = transfers.pasteInto(destDir)

    fun copyArchived(entries: List<FileEntry>, put: (List<FileEntry>) -> Unit) = transfers.copyArchived(entries, put)

    /** Files cut with `Ctrl` + X: the next paste moves them instead of copying the clipboard. */
    val cut: StateFlow<List<FileEntry>> get() = transfers.cut

    fun cut(entries: List<FileEntry>) = transfers.cut(entries)

    fun clearCut() = transfers.clearCut()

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

    /**
     * The side panel is beside the open folder, so ← from the folder's first column can go to it ([focusPanel]). The home
     * screen is in it then: nothing in the folder leads to Home, which would leave only *Choose a folder* beside the panel.
     */
    var homePanelShown by mutableStateOf(false)

    private val _panelFocus = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** ← from the file list's left edge: the side panel takes the focus, back on the item it had. */
    val panelFocus: SharedFlow<Unit> = _panelFocus.asSharedFlow()

    fun focusPanel() {
        _panelFocus.tryEmit(Unit)
    }

    /** Selections left behind in folders, with when: back within [LEFT_SELECTION_MS], the folder gets its selection again. */
    private val leftSelections = HashMap<String, Pair<Set<String>, Long>>()

    fun leaveSelection(folder: String, paths: Set<String>) {
        if (paths.isEmpty()) leftSelections.remove(folder) else leftSelections[folder] = paths to SystemClock.uptimeMillis()
    }

    /** The item focused in each folder when it was left: `Alt` + → comes back on it. */
    private val leftFocus = HashMap<String, String>()

    fun leaveFocus(folder: String, path: String?) {
        if (leftFocus.size > 500) leftFocus.clear()
        if (path == null) leftFocus.remove(folder) else leftFocus[folder] = path
    }

    fun takeLeftSelection(folder: String): Set<String> =
        leftSelections.remove(folder)?.takeIf { SystemClock.uptimeMillis() - it.second < LEFT_SELECTION_MS }?.first.orEmpty()

    /** F5: the open folder listed again from disk, back on the [focus]ed item and with its [filter]. */
    fun reload(focus: String? = null, filter: String = "") {
        val l = _listing.value ?: return
        val target = focus ?: _focusTarget.value
        reloadFilter = l.path to filter
        reopen(l.path)
        _focusTarget.value = target
    }

    private var reloadFilter: Pair<String, String>? = null

    /** The filter [reload] keeps for the folder view it opens, once. */
    fun takeReloadFilter(path: String): String? = reloadFilter?.takeIf { it.first == path }?.second.also { reloadFilter = null }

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

    /**
     * The disk usage view (owner, 2026-12-29): folders with their sizes, biggest first, in the details
     * view. On, [FolderSizes] counts the folders on screen; off, it stops, and what it counted stays.
     * For this run only.
     */
    var diskUsage by mutableStateOf(false)
        private set

    fun toggleDiskUsage() {
        diskUsage = !diskUsage
        FolderSizes.shared.use(diskUsage)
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

    /** Reads the SSH hosts again, off the main thread (spec §5.2 item 8). */
    fun refreshHosts() {
        val hosts = remoteHosts ?: return
        viewModelScope.launch(Dispatchers.IO) {
            hosts.reload()
            updateHostKeys()
            hosts.probe()
            // Docker on the SSH hosts where it was found before, now that the probe says which answer.
            DockerRules.toCheck(settings.value.dockerHosts, hosts.hosts.value).forEach { launch { checkDocker(it) } }
        }
    }

    /** Docker on this computer, when the home screen opens (spec §5.2 item 9). */
    fun refreshDocker() {
        val docker = docker ?: return
        viewModelScope.launch(Dispatchers.IO) { docker.check(null) }
    }

    /** AWS profiles, when the home screen opens (at most every 5 minutes) and on Refresh ([force]) (spec §5.2 item 10). */
    override fun refreshAws(force: Boolean) = awsUi.refresh(force)

    override fun signInAws(profile: String) = awsUi.signIn(profile)

    override fun cancelAwsSignIn(profile: String) = awsUi.cancelSignIn(profile)

    /** SSH hosts checked for Docker after a mount in this run: the first mount checks a host Docker wasn't found on yet. */
    private val dockerChecked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Checks [alias] for Docker and remembers it when the daemon answers, so the home screen checks it from then on. Blocking. */
    private fun checkDocker(alias: String) {
        val host = docker?.check(alias) ?: return
        if (host.state.daemonAnswers && alias !in settings.value.dockerHosts) settingsStore.update { it.copy(dockerHosts = it.dockerHosts + alias) }
    }

    /** The fingerprint each host's colour comes from, by alias; null for a host whose key isn't accepted yet. */
    private val hostFingerprints = MutableStateFlow<Map<String, String?>>(emptyMap())

    /** A hue index per SSH host (`HostColors`), null for neutral grey (spec §5.2 item 8). */
    val hostHues: StateFlow<Map<String, Int?>> = combine(hostFingerprints, settings.map { it.hostHues to it.hostAssignedHues }.distinctUntilChanged()) { fps, (chosen, given) ->
        HostColors.assign(fps, chosen, given)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The hue of the SSH host [path] is on; null for local paths and hosts without a known key. */
    fun hostHueOf(hues: Map<String, Int?>, path: String?): Int? {
        val name = hostOf(path) ?: return null
        // A bucket takes its account's colour, as on the home screen.
        AwsMounts.parse(name)?.let { b ->
            val account = awsUi.accounts.value.profiles.firstOrNull { it.name == b.profile }?.account ?: return null
            return awsUi.hues.value[account]
        }
        // A container takes its SSH host's colour; this computer's stay neutral.
        val container = DockerMounts.parse(name) ?: return hues[name]
        return container.host?.let { hues[it] }
    }

    /**
     * Reads known_hosts for every host and keeps the fingerprint its colour comes from ([SshMounts.chooseKey]), and the
     * hue each host is first given ([HostColors.remember]), so a host added to the configuration moves no other's. Blocking.
     */
    private fun updateHostKeys() {
        val hosts = remoteHosts ?: return
        val s = settings.value
        val saved = s.hostKeys
        val chosen = hosts.hosts.value.associate { h -> h.alias to SshMounts.chooseKey(saved[h.alias], hosts.hostKeys(h.alias)) }
        val picked = chosen.mapNotNull { (a, fp) -> fp?.let { a to it } }.toMap()
        val kept = HostColors.stillValid(s.hostAssignedHues, saved, picked)
        val given = HostColors.remember(HostColors.assign(chosen, s.hostHues, kept), s.hostHues, kept)
        if (picked.any { (a, fp) -> saved[a] != fp } || given != s.hostAssignedHues) {
            settingsStore.update { it.copy(hostKeys = it.hostKeys + picked, hostAssignedHues = given) }
        }
        hostFingerprints.value = chosen
    }

    override fun sshHostAliases(): List<String> = remoteHosts?.hosts?.value?.map { it.alias }.orEmpty()

    /**
     * A tap on an SSH host, or on a remembered folder of one: mounted (asking about an unknown host key first),
     * then [path] opened, else the host's home folder. Passwords and passphrases go to the desktop's askpass program.
     */
    fun openHost(alias: String, path: String? = null, focus: String? = null) {
        val container = DockerMounts.parse(alias)
        val bucket = AwsMounts.parse(alias)
        val hosts = remoteHosts
        if (hosts == null) {
            if (container != null) errors.notify("Browsing a container needs sshfs (the sshfs package)", log = false)
            if (bucket != null) errors.notify("Browsing a bucket needs sshfs (the sshfs package)", log = false)
            return
        }
        // A second tap while it connects: the first one carries on, with its own Stop.
        if (!connecting.add(alias)) return
        val label = DockerMounts.label(alias)
        var job: Job? = null
        setBusy("Connecting to $label…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                try {
                    val home = if (container != null) {
                        (docker ?: throw java.io.IOException("Docker isn't available")).mount(container.host, container.container)
                    } else if (bucket != null) {
                        (aws ?: throw java.io.IOException("the AWS CLI isn't available")).mount(bucket.profile, bucket.bucket)
                    } else {
                        hosts.mount(alias, ::askHostKey).also {
                            // A key accepted just now gives the host its colour.
                            withContext(Dispatchers.IO) { updateHostKeys() }
                            if (docker != null && alias !in settings.value.dockerHosts && dockerChecked.add(alias)) {
                                viewModelScope.launch(Dispatchers.IO) { checkDocker(alias) }
                            }
                        }
                    }
                    refreshVolumes()
                    openFolder(path ?: home, focus)
                } catch (e: HostKeyDeclined) {
                    // The user said no: nothing to report.
                } catch (e: AlreadyConnecting) {
                    // Another window is connecting to it; that one opens its folder.
                } catch (e: java.io.IOException) {
                    errors.notify("Couldn't connect to $label: ${e.message}", log = false)
                } finally {
                    connecting.remove(alias)
                }
            }
            job?.join()
        }
    }

    /** Hosts [openHost] is connecting to from this window. */
    private val connecting = HashSet<String>()

    private suspend fun askHostKey(q: HostKeyQuestion): Boolean {
        val answer = CompletableDeferred<Boolean>()
        hostKeyAnswer = answer
        _hostKey.value = q
        return try {
            answer.await()
        } finally {
            _hostKey.value = null
            hostKeyAnswer = null
        }
    }

    /** The user's answer to [hostKey]. */
    fun answerHostKey(accept: Boolean) {
        hostKeyAnswer?.complete(accept)
    }

    /** *Disconnect* on an SSH host or a Docker container: unmounted like a drive, leaving its folders first. */
    fun disconnectHost(alias: String) {
        val hosts = remoteHosts ?: return
        unmount(Volume(hosts.folderOf(alias), DockerMounts.label(alias), removable = false, freeBytes = 0, totalBytes = 0, remoteHost = true))
    }

    /** A tap on a container of the home screen's *Docker* section: mounted with sshfs beside the SSH hosts, then its `/` opened. */
    fun openContainer(host: String?, container: String) = openHost(DockerMounts.name(host, container))

    /** ⏏ on a drive: unmounted (and powered off when it can be), leaving its folders first. */
    fun unmount(v: Volume) {
        _listing.value?.let { l ->
            if (l.path == v.path || l.path.startsWith(v.path + "/")) {
                l.close()
                _listing.value = null
                _screen.value = Screen.Root
                viewModelScope.launch { openFirstStorage(except = v.path) }
            }
        }
        var job: Job? = null
        setBusy("Unmounting ${v.label}…", onStop = { job?.cancel() }) {
            job = viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) { mv.volumes.unmount(v) }
                    errors.notify(if (v.ejectable) "${v.label} can be removed" else if (v.remoteHost) "Disconnected from ${v.label}" else "${v.label} unmounted", log = false)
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


    // ------------------------------------------------------------------ errors

    /** Folder unreadable or removed (README §2.1, "Removed volume"). */
    private fun onListingFailed(path: String, reason: String) {
        if (RecentPaths.isRecent(path)) return errors.readError(path, "Can't read recent files: $reason")
        if (MtpPaths.isMtp(path)) {
            if (mtp.isConnected(path)) errors.readError(path, "Can't read folder: $reason") else errors.notify("Device not responding — unplug it and plug it in again", path)
            return
        }
        hostOf(path)?.let { alias ->
            if (remoteHosts?.isResponding(alias) == false) return errors.notify("$alias is not responding", path)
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
            if (p == null || Volumes.rootOf(p.path, vols) == null) openFirstStorage(except = path) else openFolder(p.path, showBusy = false)
            // Back would only find it gone again.
            history.remove(path)
            _canGoBack.value = history.isNotEmpty()
        }
    }

    /**
     * A drive unmounted or pulled out: the first storage the side panel lists that is still there opens (owner,
     * 2027-01-01), as `Alt` + Home would; the home screen only when there is none.
     */
    private suspend fun openFirstStorage(except: String) {
        val vols = withContext(Dispatchers.IO) { mv.volumes.list() }
        val dead = Volumes.rootOf(except, vols)?.path ?: except
        val next = vols.firstOrNull { it.mounted && !it.device && it.path != dead && isAvailable(it.path) }
        if (next != null) openFolder(next.path, showBusy = false) else goRoot()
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
        if (diskUsage) FolderSizes.shared.use(false)
        Archives.onChanged -= archiveChanged
        mounts?.close()
        _listing.value?.close()
        prefetchJob?.cancel()
    }

    companion object {
        const val AVAILABILITY_TIMEOUT_MS = 400L

        /** Folders Back remembers; the oldest go first. */
        const val MAX_HISTORY = 100

        /** Deleting one file or folder on an SSH host, with everything in it. */
        private const val HOST_DELETE_TIMEOUT_MS = 120_000L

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
        private const val LEFT_SELECTION_MS = 5 * 60_000L
    }
}
