package com.mediaviewer.data.settings

import com.mediaviewer.data.fs.PagedListing
import com.mediaviewer.data.thumbs.HeavyWork
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.mediaviewer.data.settings.SettingsStorage.Companion.HOME_PANEL_MAX_DP
import com.mediaviewer.data.settings.SettingsStorage.Companion.HOME_PANEL_MIN_DP
import com.mediaviewer.data.settings.SettingsStorage.Companion.INFO_PANEL_MIN_DP
import com.mediaviewer.data.settings.SettingsStorage.Companion.MAX_RECENT
import com.mediaviewer.data.settings.SettingsStorage.Companion.MAX_RECENT_FILES
import com.mediaviewer.domain.FolderSort
import com.mediaviewer.domain.SearchKind
import com.mediaviewer.domain.SearchPrefs
import com.mediaviewer.domain.SearchQuery
import com.mediaviewer.domain.SortBy
import com.mediaviewer.domain.SortSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings in a preferences DataStore: the app's `settings` store on Android, a file under `~/.config` on Linux.
 * [defaults] holds what a platform starts with where it differs from [AppSettings]'s own defaults.
 */
class SettingsStore(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
    private val defaults: AppSettings = AppSettings(),
) : SettingsStorage {
    private val mutex = Mutex()

    private val _settings = MutableStateFlow(defaults)
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _recent = MutableStateFlow<List<RecentFolder>>(emptyList())
    override val recent: StateFlow<List<RecentFolder>> = _recent.asStateFlow()

    override var session: SlideshowSession? = null
        private set

    /** The recent files folder open when the app stopped (todo §12): restored before *Recent*, which it never enters. */
    override var lastRecentFolder: String? = null
        private set

    private val _folderSorts = MutableStateFlow<Map<String, FolderSort>>(emptyMap())
    /** Sort chosen in a folder's top bar, by folder path (README §2, "Folder view"); oldest dropped first. */
    override val folderSorts: StateFlow<Map<String, FolderSort>> = _folderSorts.asStateFlow()

    private val _favouriteOrders = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Favourite files put in order by hand, by folder path; oldest dropped first. */
    override val favouriteOrders: StateFlow<Map<String, List<String>>> = _favouriteOrders.asStateFlow()

    private val _homeOrders = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    override val homeOrders: StateFlow<Map<String, List<String>>> = _homeOrders.asStateFlow()

    private val _search = MutableStateFlow(SearchPrefs())
    /** *Search files*: the last search, folders searched before and earlier searches. */
    override val search: StateFlow<SearchPrefs> = _search.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    /** The splash screen stays up until this is true, so the UI never flashes defaults. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private object K {
        val interval = intPreferencesKey("interval_sec")
        val transition = stringPreferencesKey("transition")
        val invertSwipe = booleanPreferencesKey("invert_swipe")
        val random = booleanPreferencesKey("random")
        val restore = stringPreferencesKey("restore")
        val largeGif = intPreferencesKey("large_gif_mb")
        val bucketListLimit = intPreferencesKey("bucket_list_limit")
        val longVideo = intPreferencesKey("long_video_min")
        val textCharset = stringPreferencesKey("text_charset")
        val muted = booleanPreferencesKey("muted")
        val fullScreenSlideshow = booleanPreferencesKey("slideshow_full_screen")
        val slideshowStartPaused = booleanPreferencesKey("slideshow_start_paused")
        val tileDp = intPreferencesKey("tile_dp")
        val tileAuto = booleanPreferencesKey("tile_auto")
        val cropMode = stringPreferencesKey("crop_mode")
        val cropThreshold = intPreferencesKey("crop_threshold")
        val sortBy = stringPreferencesKey("sort_by")
        val sortDesc = booleanPreferencesKey("sort_desc")
        val foldersFirst = booleanPreferencesKey("folders_first")
        val showHidden = booleanPreferencesKey("show_hidden")
        val upPastRoots = booleanPreferencesKey("up_past_roots")
        val homePanel = booleanPreferencesKey("home_panel")
        val homePanelDp = intPreferencesKey("home_panel_dp")
        val homeHidden = stringSetPreferencesKey("home_hidden")
        val heavyModes = stringSetPreferencesKey("heavy_modes")
        val showUnavailableHosts = booleanPreferencesKey("show_unavailable_hosts")
        val hostKeys = stringSetPreferencesKey("host_keys")
        val hostHues = stringSetPreferencesKey("host_hues")
        val hostAssignedHues = stringSetPreferencesKey("host_assigned_hues")
        val dockerHosts = stringSetPreferencesKey("docker_hosts")
        val awsHues = stringSetPreferencesKey("aws_hues")
        val awsAssignedHues = stringSetPreferencesKey("aws_assigned_hues")
        val infoPanel = booleanPreferencesKey("info_panel")
        val infoPanelDp = intPreferencesKey("info_panel_dp")
        val infoPreviewDp = intPreferencesKey("info_preview_dp")
        val detailsHidden = stringSetPreferencesKey("details_hidden")
        val detailsView = booleanPreferencesKey("details_view")
        val theme = stringPreferencesKey("theme")
        val favourites = stringSetPreferencesKey("favourites")
        val favouriteFiles = stringSetPreferencesKey("favourite_files")
        /** `key<TAB>name` per remembered device (todo §11.4). */
        val knownDevices = stringSetPreferencesKey("known_devices")
        val recentCount = intPreferencesKey("recent_count")
        val showNames = booleanPreferencesKey("show_names")
        val zonesHint = booleanPreferencesKey("zones_hint_shown")
        val mouseMode = stringPreferencesKey("mouse_mode")
        val windowHint = booleanPreferencesKey("window_hint_shown")
        val editorTextSp = intPreferencesKey("editor_text_sp")
        /**
         * `_v2` (todo §11.2): every settings write stores every key, so an *off* written once under
         * `editor_wrap` stuck; the new key starts each install wrapped once, as the default says.
         */
        val editorWrap = booleanPreferencesKey("editor_wrap_v2")
        val codeFontBundled = booleanPreferencesKey("code_font_bundled")
        val editorTheme = stringPreferencesKey("editor_theme")
        val editorLineNumbers = booleanPreferencesKey("editor_line_numbers")
        val pdfNight = booleanPreferencesKey("pdf_night")
        val editorWhitespace = booleanPreferencesKey("editor_whitespace")
        val textInApp = booleanPreferencesKey("text_open_in_app")
        val playerCompact = booleanPreferencesKey("player_compact")
        val skipBookSec = intPreferencesKey("skip_book_sec")
        val skipMusicSec = intPreferencesKey("skip_music_sec")
        val skipSilence = booleanPreferencesKey("skip_silence")
        val smartRewind = booleanPreferencesKey("smart_rewind")
        val batteryHint = booleanPreferencesKey("battery_hint_shown")
        val recentFiles = booleanPreferencesKey("recent_files")
        val recentDays = intPreferencesKey("recent_files_days")
        val recentPerGroup = intPreferencesKey("recent_files_per_group")
        val recentRules = stringPreferencesKey("recent_files_rules")
        val pinnedFilter = stringPreferencesKey("pinned_filter")
        val recent = stringPreferencesKey("recent")
        val session = stringPreferencesKey("session")
        val lastRecentFolder = stringPreferencesKey("last_recent_files_folder")
        val search = stringPreferencesKey("search")
        val folderSorts = stringPreferencesKey("folder_sorts")
        val favouriteOrders = stringPreferencesKey("favourite_orders")
        val homeOrders = stringPreferencesKey("home_orders")
    }

    override suspend fun load() {
        val p = try {
            store.data.first()
        } catch (e: Exception) {
            null
        }
        if (p != null) {
            _settings.value = read(p)
            _recent.value = p[K.recent]?.let(::parseRecent) ?: emptyList()
            session = p[K.session]?.let(::parseSession)
            lastRecentFolder = p[K.lastRecentFolder]
            _folderSorts.value = p[K.folderSorts]?.let(::parseFolderSorts) ?: emptyMap()
            _favouriteOrders.value = p[K.favouriteOrders]?.let(::parseFavouriteOrders) ?: emptyMap()
            _homeOrders.value = p[K.homeOrders]?.let(::parseFavouriteOrders) ?: emptyMap()
            _search.value = p[K.search]?.let(::parseSearch) ?: SearchPrefs()
        }
        _loaded.value = true
    }

    override fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        write { write(it, next) }
    }

    override fun updateRecent(transform: (List<RecentFolder>) -> List<RecentFolder>) {
        val next = transform(_recent.value).sortedByDescending { it.lastOpened }.take(MAX_RECENT)
        _recent.value = next
        val json = JSONArray().apply {
            next.forEach { r ->
                put(
                    JSONObject().put("path", r.path).put("t", r.lastOpened).put("ak", r.anchorKey ?: JSONObject.NULL)
                        .put("ao", r.anchorOffset).put("lv", r.lastViewed ?: JSONObject.NULL),
                )
            }
        }.toString()
        write { it[K.recent] = json }
    }

    /** Remembers [sort] for [path]; null goes back to the default order. */
    override fun setFolderSort(path: String, sort: FolderSort?) {
        val next = LinkedHashMap(_folderSorts.value)
        next.remove(path)
        if (sort != null) next[path] = sort
        while (next.size > MAX_FOLDER_SORTS) next.remove(next.keys.first())
        _folderSorts.value = next
        val json = JSONArray().apply {
            next.forEach { (p, f) -> put(JSONObject().put("path", p).put("by", f.by.name).put("desc", f.descending)) }
        }.toString()
        write { it[K.folderSorts] = json }
    }

    /** Remembers the order of [path]'s favourite files; null or empty goes back to the folder's sort. */
    override fun setFavouriteOrder(path: String, order: List<String>?) {
        val next = LinkedHashMap(_favouriteOrders.value)
        next.remove(path)
        if (!order.isNullOrEmpty()) next[path] = order
        while (next.size > MAX_FOLDER_SORTS) next.remove(next.keys.first())
        _favouriteOrders.value = next
        val json = JSONArray().apply {
            next.forEach { (p, o) -> put(JSONObject().put("path", p).put("order", JSONArray(o))) }
        }.toString()
        write { it[K.favouriteOrders] = json }
    }

    override fun setHomeOrder(section: String, order: List<String>) {
        val next = _homeOrders.value + (section to order)
        _homeOrders.value = next
        val json = JSONArray().apply {
            next.forEach { (p, o) -> put(JSONObject().put("path", p).put("order", JSONArray(o))) }
        }.toString()
        write { it[K.homeOrders] = json }
    }

    override fun saveSearch(prefs: SearchPrefs) {
        if (prefs == _search.value) return
        _search.value = prefs
        val json = JSONObject().put("last", queryJson(prefs.last)).put("folders", JSONArray(prefs.folders))
            .put("history", JSONArray().apply { prefs.history.forEach { put(queryJson(it)) } }).toString()
        write { it[K.search] = json }
    }

    private fun queryJson(q: SearchQuery): JSONObject = JSONObject().put("name", q.name).put("exclude", q.exclude)
        .put("nameRegex", q.nameRegex).put("nameCase", q.nameCase).put("kinds", JSONArray(q.kinds.map { it.name }))
        .put("content", q.content).put("contentRegex", q.contentRegex).put("contentCase", q.contentCase)
        .put("wholeWord", q.wholeWord).put("subfolders", q.subfolders).put("hidden", q.hidden)
        .put("locations", JSONArray(q.locations))

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else List(a.length()) { a.getString(it) }

    private fun parseQuery(o: JSONObject): SearchQuery = SearchQuery(
        name = o.optString("name"),
        exclude = o.optString("exclude"),
        nameRegex = o.optBoolean("nameRegex"),
        nameCase = o.optBoolean("nameCase"),
        kinds = strings(o.optJSONArray("kinds")).mapNotNullTo(LinkedHashSet()) { n -> SearchKind.entries.firstOrNull { it.name == n } },
        content = o.optString("content"),
        contentRegex = o.optBoolean("contentRegex"),
        contentCase = o.optBoolean("contentCase"),
        wholeWord = o.optBoolean("wholeWord"),
        subfolders = o.optBoolean("subfolders", true),
        hidden = o.optBoolean("hidden"),
        locations = strings(o.optJSONArray("locations")),
    )

    private fun parseSearch(json: String): SearchPrefs = try {
        val o = JSONObject(json)
        val h = o.optJSONArray("history")
        SearchPrefs(
            last = o.optJSONObject("last")?.let(::parseQuery) ?: SearchQuery(),
            folders = strings(o.optJSONArray("folders")),
            history = if (h == null) emptyList() else List(h.length()) { parseQuery(h.getJSONObject(it)) },
        )
    } catch (e: Exception) {
        SearchPrefs()
    }

    override fun saveLastRecentFolder(path: String?) {
        if (path == lastRecentFolder) return
        lastRecentFolder = path
        write { if (path == null) it.remove(K.lastRecentFolder) else it[K.lastRecentFolder] = path }
    }

    override fun saveSession(s: SlideshowSession?) {
        session = s
        val json = s?.let {
            JSONObject().put("active", it.active).put("folder", it.folder).put("current", it.current)
                .put("random", it.random).put("seed", it.seed).put("pinned", it.pinnedFirst ?: JSONObject.NULL)
                .put("pos", it.positionMs).put("count", it.listCount).put("hash", it.listHash).toString()
        }
        write { if (json == null) it.remove(K.session) else it[K.session] = json }
    }

    private fun write(block: (MutablePreferences) -> Unit) {
        scope.launch {
            mutex.withLock {
                try {
                    store.edit(block)
                } catch (e: Exception) {
                    com.mediaviewer.platform.Log.w("MediaViewer", "Settings write failed", e)
                }
            }
        }
    }

    private fun read(p: Preferences): AppSettings {
        val d = defaults
        return AppSettings(
            intervalSec = (p[K.interval] ?: d.intervalSec).coerceIn(1, 40),
            transition = enumOr(p[K.transition], d.transition),
            invertSwipe = p[K.invertSwipe] ?: d.invertSwipe,
            random = p[K.random] ?: d.random,
            restore = enumOr(p[K.restore], d.restore),
            largeGifMb = p[K.largeGif] ?: d.largeGifMb,
            bucketListLimit = (p[K.bucketListLimit] ?: d.bucketListLimit).coerceIn(PagedListing.MIN_LIMIT, PagedListing.MAX_LIMIT),
            longVideoMin = (p[K.longVideo] ?: d.longVideoMin).coerceIn(0, 60),
            textCharset = p[K.textCharset] ?: d.textCharset,
            muted = p[K.muted] ?: d.muted,
            fullScreenSlideshow = p[K.fullScreenSlideshow] ?: d.fullScreenSlideshow,
            slideshowStartPaused = p[K.slideshowStartPaused] ?: d.slideshowStartPaused,
            tileDp = p[K.tileDp] ?: d.tileDp,
            tileAuto = p[K.tileAuto] ?: d.tileAuto,
            cropMode = enumOr(p[K.cropMode], d.cropMode),
            cropThresholdPct = p[K.cropThreshold] ?: d.cropThresholdPct,
            sort = SortSpec(
                enumOr(p[K.sortBy], SortBy.DATE),
                p[K.sortDesc] ?: true,
                p[K.foldersFirst] ?: true,
            ),
            showHidden = p[K.showHidden] ?: d.showHidden,
            upPastRoots = p[K.upPastRoots] ?: d.upPastRoots,
            heavyModes = p[K.heavyModes]?.let(HeavyWork::parse) ?: d.heavyModes,
            showUnavailableHosts = p[K.showUnavailableHosts] ?: d.showUnavailableHosts,
            hostKeys = p[K.hostKeys]?.let(::pairs) ?: d.hostKeys,
            hostHues = p[K.hostHues]?.let(::intPairs) ?: d.hostHues,
            hostAssignedHues = p[K.hostAssignedHues]?.let(::intPairs) ?: d.hostAssignedHues,
            awsHues = p[K.awsHues]?.let(::intPairs) ?: d.awsHues,
            awsAssignedHues = p[K.awsAssignedHues]?.let(::intPairs) ?: d.awsAssignedHues,
            dockerHosts = p[K.dockerHosts] ?: d.dockerHosts,
            homePanel = p[K.homePanel] ?: d.homePanel,
            homePanelDp = (p[K.homePanelDp] ?: d.homePanelDp).coerceIn(HOME_PANEL_MIN_DP, HOME_PANEL_MAX_DP),
            homeHidden = p[K.homeHidden] ?: d.homeHidden,
            infoPanel = p[K.infoPanel] ?: d.infoPanel,
            infoPanelDp = (p[K.infoPanelDp] ?: d.infoPanelDp).coerceIn(INFO_PANEL_MIN_DP, HOME_PANEL_MAX_DP),
            infoPreviewDp = (p[K.infoPreviewDp] ?: d.infoPreviewDp).coerceIn(0, HOME_PANEL_MAX_DP),
            detailsHidden = p[K.detailsHidden] ?: d.detailsHidden,
            detailsView = p[K.detailsView] ?: d.detailsView,
            theme = enumOr(p[K.theme], d.theme),
            favourites = p[K.favourites] ?: emptySet(),
            favouriteFiles = p[K.favouriteFiles] ?: emptySet(),
            knownDevices = p[K.knownDevices].orEmpty().mapNotNull { e -> e.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(),
            recentCount = (p[K.recentCount] ?: d.recentCount).coerceIn(1, MAX_RECENT),
            showNames = p[K.showNames] ?: d.showNames,
            zonesHintShown = p[K.zonesHint] ?: false,
            mouseMode = enumOr(p[K.mouseMode], d.mouseMode),
            windowHintShown = p[K.windowHint] ?: false,
            editorTextSp = (p[K.editorTextSp] ?: d.editorTextSp).coerceIn(8, 40),
            editorWrap = p[K.editorWrap] ?: d.editorWrap,
            codeFontBundled = p[K.codeFontBundled] ?: d.codeFontBundled,
            editorTheme = p[K.editorTheme] ?: d.editorTheme,
            editorLineNumbers = p[K.editorLineNumbers] ?: d.editorLineNumbers,
            pdfNight = p[K.pdfNight] ?: d.pdfNight,
            editorWhitespace = p[K.editorWhitespace] ?: d.editorWhitespace,
            textInApp = p[K.textInApp] ?: d.textInApp,
            playerCompact = p[K.playerCompact] ?: d.playerCompact,
            skipBookSec = (p[K.skipBookSec] ?: d.skipBookSec).coerceIn(5, 60),
            skipMusicSec = (p[K.skipMusicSec] ?: d.skipMusicSec).coerceIn(5, 60),
            skipSilence = p[K.skipSilence] ?: d.skipSilence,
            smartRewind = p[K.smartRewind] ?: d.smartRewind,
            batteryHintShown = p[K.batteryHint] ?: false,
            recentFiles = p[K.recentFiles] ?: d.recentFiles,
            recentDays = (p[K.recentDays] ?: d.recentDays).coerceIn(1, 365),
            recentPerGroup = (p[K.recentPerGroup] ?: d.recentPerGroup).coerceIn(10, MAX_RECENT_FILES),
            recentRules = p[K.recentRules] ?: d.recentRules,
            pinnedFilter = p[K.pinnedFilter]?.let(::parsePinnedFilter),
        )
    }

    private fun write(p: MutablePreferences, s: AppSettings) {
        p[K.interval] = s.intervalSec
        p[K.transition] = s.transition.name
        p[K.invertSwipe] = s.invertSwipe
        p[K.random] = s.random
        p[K.restore] = s.restore.name
        p[K.largeGif] = s.largeGifMb
        p[K.bucketListLimit] = s.bucketListLimit
        p[K.longVideo] = s.longVideoMin
        p[K.textCharset] = s.textCharset
        p[K.muted] = s.muted
        p[K.fullScreenSlideshow] = s.fullScreenSlideshow
        p[K.slideshowStartPaused] = s.slideshowStartPaused
        p[K.tileDp] = s.tileDp
        p[K.tileAuto] = s.tileAuto
        p[K.cropMode] = s.cropMode.name
        p[K.cropThreshold] = s.cropThresholdPct
        p[K.sortBy] = s.sort.by.name
        p[K.sortDesc] = s.sort.descending
        p[K.foldersFirst] = s.sort.foldersFirst
        p[K.showHidden] = s.showHidden
        p[K.upPastRoots] = s.upPastRoots
        p[K.heavyModes] = HeavyWork.save(s.heavyModes)
        p[K.showUnavailableHosts] = s.showUnavailableHosts
        p[K.hostKeys] = saved(s.hostKeys)
        p[K.hostHues] = saved(s.hostHues)
        p[K.hostAssignedHues] = saved(s.hostAssignedHues)
        p[K.awsHues] = saved(s.awsHues)
        p[K.awsAssignedHues] = saved(s.awsAssignedHues)
        p[K.dockerHosts] = s.dockerHosts
        p[K.homePanel] = s.homePanel
        p[K.homePanelDp] = s.homePanelDp
        p[K.homeHidden] = s.homeHidden
        p[K.infoPanel] = s.infoPanel
        p[K.infoPanelDp] = s.infoPanelDp
        p[K.infoPreviewDp] = s.infoPreviewDp
        p[K.detailsHidden] = s.detailsHidden
        p[K.detailsView] = s.detailsView
        p[K.theme] = s.theme.name
        p[K.favourites] = s.favourites
        p[K.favouriteFiles] = s.favouriteFiles
        p[K.knownDevices] = s.knownDevices.mapTo(HashSet()) { (k, name) -> k + "\t" + name.replace('\t', ' ') }
        p[K.recentCount] = s.recentCount
        p[K.showNames] = s.showNames
        p[K.zonesHint] = s.zonesHintShown
        p[K.mouseMode] = s.mouseMode.name
        p[K.windowHint] = s.windowHintShown
        p[K.editorTextSp] = s.editorTextSp
        p[K.editorWrap] = s.editorWrap
        p[K.codeFontBundled] = s.codeFontBundled
        p[K.editorTheme] = s.editorTheme
        p[K.editorLineNumbers] = s.editorLineNumbers
        p[K.pdfNight] = s.pdfNight
        p[K.editorWhitespace] = s.editorWhitespace
        p[K.textInApp] = s.textInApp
        p[K.playerCompact] = s.playerCompact
        p[K.skipBookSec] = s.skipBookSec
        p[K.skipMusicSec] = s.skipMusicSec
        p[K.skipSilence] = s.skipSilence
        p[K.smartRewind] = s.smartRewind
        p[K.batteryHint] = s.batteryHintShown
        p[K.recentFiles] = s.recentFiles
        p[K.recentDays] = s.recentDays
        p[K.recentPerGroup] = s.recentPerGroup
        p[K.recentRules] = s.recentRules
        val pin = s.pinnedFilter
        if (pin == null) {
            p.remove(K.pinnedFilter)
        } else {
            p[K.pinnedFilter] = JSONObject().put("folder", pin.folder).put("text", pin.text).put("regex", pin.regex).put("until", pin.untilMs).toString()
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    private fun parseRecent(json: String): List<RecentFolder> = try {
        val a = JSONArray(json)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            RecentFolder(
                o.getString("path"),
                o.optLong("t"),
                o.optString("ak").takeIf { !o.isNull("ak") && it.isNotEmpty() },
                o.optInt("ao"),
                o.optString("lv").takeIf { !o.isNull("lv") && it.isNotEmpty() },
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun parseFolderSorts(json: String): Map<String, FolderSort> = try {
        val a = JSONArray(json)
        val out = LinkedHashMap<String, FolderSort>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out[o.getString("path")] = FolderSort(enumOr(o.optString("by"), SortBy.NAME), o.optBoolean("desc"))
        }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    private fun parseFavouriteOrders(json: String): Map<String, List<String>> = try {
        val a = JSONArray(json)
        val out = LinkedHashMap<String, List<String>>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val order = o.getJSONArray("order")
            out[o.getString("path")] = List(order.length()) { order.getString(it) }
        }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    private fun parsePinnedFilter(json: String): PinnedFilter? = try {
        val o = JSONObject(json)
        PinnedFilter(o.getString("folder"), o.getString("text"), o.optBoolean("regex"), o.getLong("until"))
    } catch (e: Exception) {
        null
    }

    private fun parseSession(json: String): SlideshowSession? = try {
        val o = JSONObject(json)
        SlideshowSession(
            o.getBoolean("active"),
            o.getString("folder"),
            o.getString("current"),
            o.optBoolean("random"),
            o.optLong("seed"),
            o.optString("pinned").takeIf { !o.isNull("pinned") && it.isNotEmpty() },
            o.optLong("pos"),
            o.optInt("count"),
            o.optInt("hash"),
        )
    } catch (e: Exception) {
        null
    }

    companion object {
        /** Folders whose own sort is kept; a few dozen bytes each. */
        const val MAX_FOLDER_SORTS = 2000
    }
}

/** `key<TAB>value` entries of a string set, as saved for per-host settings; an SSH alias has no tab. */
private fun pairs(saved: Set<String>): Map<String, String> =
    saved.filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }

private fun intPairs(saved: Set<String>): Map<String, Int> =
    pairs(saved).mapNotNull { (k, v) -> v.toIntOrNull()?.let { k to it } }.toMap()

/** The "key\tvalue" strings [pairs] reads back. */
private fun saved(map: Map<String, Any>): Set<String> = map.map { (k, v) -> "$k\t$v" }.toSet()
