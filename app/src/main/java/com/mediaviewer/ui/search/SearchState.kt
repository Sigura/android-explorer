package com.mediaviewer.ui.search

import com.mediaviewer.platform.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.fs.FileFinder
import com.mediaviewer.data.fs.TextFile
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.FileSearch
import com.mediaviewer.domain.NaturalOrder
import com.mediaviewer.domain.SearchPrefs
import com.mediaviewer.domain.SearchQuery
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.ui.AppViewModel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** *Search files* (README §2): the form, the running search and its results. Lives in the view model. */
@Stable
/** How the results are listed: in the order found (folder by folder), or sorted. */
enum class ResultSort(val label: String) { FOUND("Order found"), NAME("Name"), DATE("Newest first"), SIZE("Largest first") }

class SearchState(private val vm: AppViewModel) {
    var query by mutableStateOf(vm.settingsStore.search.value.last)

    /** The form is folded into a summary while results are shown. */
    var formOpen by mutableStateOf(true)

    val hits = mutableStateListOf<FileFinder.Hit>()

    private var sortBy by mutableStateOf(ResultSort.FOUND)
    var sort: ResultSort
        get() = sortBy
        set(v) {
            sortBy = v
            sorted = hits.size
        }

    // While a search runs, results found after the last sort go at the end, so the list doesn't move under the finger.
    private var sorted by mutableIntStateOf(0)

    /** Results as thumbnail tiles instead of rows. */
    var tiles by mutableStateOf(false)

    /** [hits] in [sort] order. */
    val shown: List<FileFinder.Hit> by derivedStateOf {
        val n = sorted.coerceAtMost(hits.size)
        val head = hits.subList(0, n)
        when (sortBy) {
            ResultSort.FOUND -> hits.toList()
            ResultSort.NAME -> head.sortedWith { a, b -> NaturalOrder.compare(a.entry.name, b.entry.name) } + hits.subList(n, hits.size)
            ResultSort.DATE -> head.sortedByDescending { it.entry.mtime } + hits.subList(n, hits.size)
            ResultSort.SIZE -> head.sortedByDescending { if (it.entry.isFolder) -1L else it.entry.size } + hits.subList(n, hits.size)
        }
    }

    /** Kept here so Back from a result returns to the same place in the list. */
    val list = LazyListState()

    // A device can hold two files of the same name in one folder; the list keys by path.
    private val seen = HashSet<String>()

    /** The query the results are for; null before the first search. */
    var searched by mutableStateOf<SearchQuery?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var folders by mutableIntStateOf(0)
        private set
    var files by mutableIntStateOf(0)
        private set
    var dir by mutableStateOf("")
        private set
    var limited by mutableStateOf(false)
        private set
    var stopped by mutableStateOf(false)
        private set
    var tookMs by mutableLongStateOf(0L)
        private set

    private var job: Job? = null

    private val finder = FileFinder(lister = ::list, reader = ::read)

    /** Every storage volume when no folder is picked. */
    fun roots(q: SearchQuery): List<String> = q.locations.ifEmpty { vm.volumes.value.map { it.path } }

    fun start() {
        val q = query
        if (q.isEmpty || FileSearch.problem(q) != null) return
        val roots = roots(q)
        if (roots.isEmpty()) return
        job?.cancel()
        hits.clear()
        sorted = 0
        seen.clear()
        folders = 0
        files = 0
        dir = ""
        limited = false
        stopped = false
        searched = q
        formOpen = false
        running = true
        vm.settingsStore.saveSearch(vm.settingsStore.search.value.after(q))
        val started = SystemClock.elapsedRealtime()
        job = vm.viewModelScope.launch {
            // A search replaced by a newer one must not mark the newer one stopped.
            val me = coroutineContext[Job]
            fun current() = job === me
            try {
                finder.run(roots, q).collect { u ->
                    hits.addAll(u.hits.filter { seen.add(it.entry.path) })
                    folders = u.folders
                    files = u.files
                    dir = u.dir
                    limited = u.limited
                }
            } catch (e: CancellationException) {
                if (current()) stopped = true
                throw e
            } finally {
                if (current()) {
                    running = false
                    sorted = hits.size
                    tookMs = SystemClock.elapsedRealtime() - started
                }
            }
        }
    }

    /** An earlier search: into the form and run. */
    fun rerun(q: SearchQuery) {
        query = q
        start()
    }

    fun forgetSearch(q: SearchQuery) {
        val p = vm.settingsStore.search.value
        vm.settingsStore.saveSearch(p.copy(history = p.history - q))
    }

    fun stop() {
        job?.cancel()
    }

    /** Keeps the form for the next visit. */
    fun keep() {
        vm.settingsStore.search.value.let { if (it.last != query) vm.settingsStore.saveSearch(it.copy(last = query)) }
    }

    /** Drops [path] from the folders searched before, and from this search. */
    fun forget(path: String) {
        val p = vm.settingsStore.search.value
        vm.settingsStore.saveSearch(p.copy(folders = p.folders - path))
        query = query.copy(locations = query.locations - path)
    }

    /** Adds [path] to the folders searched (a folder picked in the picker). */
    fun add(path: String) {
        if (path !in query.locations) query = query.copy(locations = query.locations + path)
        val p = vm.settingsStore.search.value
        if (path !in p.folders) vm.settingsStore.saveSearch(p.copy(folders = (listOf(path) + p.folders).take(SearchPrefs.MAX_FOLDERS)))
    }

    fun toggle(path: String) {
        query = query.copy(locations = if (path in query.locations) query.locations - path else query.locations + path)
    }

    private suspend fun list(dir: String): List<FileEntry>? =
        if (MtpPaths.isMtp(dir)) {
            try {
                vm.mtp.list(dir)
            } catch (e: IOException) {
                // An unplugged device or a folder it won't list: searched as empty.
                null
            }
        } else {
            FileFinder.listLocal(dir)
        }

    /** Text of a local file as the editor would read it; device files aren't read. */
    private fun read(e: FileEntry): String? {
        if (MtpPaths.isMtp(e.path)) return null
        val r = TextFile.load(File(e.path), vm.thumbnails.legacyCharset, TextDecode.cyrillicDetector)
        return (r as? TextFile.Load.Ok)?.doc?.text
    }
}
