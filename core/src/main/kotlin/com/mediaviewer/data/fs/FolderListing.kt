package com.mediaviewer.data.fs

import com.mediaviewer.platform.Log
import com.mediaviewer.domain.SlideOrder
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * One open folder: a sorted, streamed list of entries plus live updates (README §2, rules 1 and 8).
 * Batches from [FolderScanner] are inserted into sorted position, so tiles appear in their final
 * order while the scan runs. Lazy-grid items are keyed by path, so an insertion only composes the
 * new tiles.
 */
class FolderListing(
    val path: String,
    private val scope: CoroutineScope,
    comparator: Comparator<FileEntry>,
    private val showHidden: Boolean,
    /** Folders on MTP devices (todo §9) are listed by the device connection and not watched. */
    private val scanner: (String, Boolean) -> Flow<FolderScanner.Event> = FolderScanner::scan,
    /** Null: not watched. */
    private val watcher: FolderWatcher? = null,
    /** Live updates from elsewhere than a folder watcher: device events (todo §9.8 item 3). */
    private val live: Flow<Change>? = null,
    private val onFailed: (path: String, reason: String) -> Unit,
) {
    /** [CAPPED]: stopped at its limit ([PagedListing]); [start] lists the next part. */
    enum class Status { LOADING, DONE, STOPPED, CAPPED, FAILED }

    /** A live update: [Added] replaces an entry with the same path. */
    sealed interface Change {
        data class Added(val entry: FileEntry) : Change
        data class Removed(val path: String) : Change
    }

    private val lock = Any()
    private var comparator: Comparator<FileEntry> = comparator
    private val sorted = ArrayList<FileEntry>()
    private val known = HashSet<String>()

    private val _entries = MutableStateFlow<List<FileEntry>>(emptyList())
    val entries: StateFlow<List<FileEntry>> = _entries.asStateFlow()

    private val _status = MutableStateFlow(Status.LOADING)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** True once the first batch arrived (or the listing finished empty). */
    private val _started = MutableStateFlow(false)
    val started: StateFlow<Boolean> = _started.asStateFlow()

    /**
     * True once a still or animated image was listed. Until then the folder is sorted as one
     * without images (by name), so a folder of audio or documents never reorders when it completes.
     */
    private val _hasImages = MutableStateFlow(false)
    val hasImages: StateFlow<Boolean> = _hasImages.asStateFlow()

    private var job: Job? = null
    /** What is left after the listing stopped at its limit. */
    @Volatile private var rest: Flow<FolderScanner.Event>? = null
    private var liveJob: Job? = null
    private var observer: FolderWatcher.Watch? = null

    fun start() {
        // A listing that stopped at its limit may still be winding down: Load more doesn't wait for it.
        if (job?.isActive == true && _status.value != Status.CAPPED) return
        _status.value = Status.LOADING
        val events = rest ?: scanner(path, showHidden)
        rest = null
        // Sorted insertion and the list snapshot per batch stay off the main thread.
        job = scope.launch(Dispatchers.Default) {
            events.collect { ev ->
                when (ev) {
                    is FolderScanner.Event.Batch -> insertAll(ev.entries)
                    is FolderScanner.Event.Failed -> {
                        _status.value = Status.FAILED
                        onFailed(path, ev.reason)
                    }
                    is FolderScanner.Event.Capped -> rest = ev.rest
                }
                _started.value = true
            }
            _started.value = true
            if (_status.value == Status.LOADING) _status.value = if (rest != null) Status.CAPPED else Status.DONE
        }
        if (watcher != null) startWatching(watcher)
        if (live != null && liveJob == null) {
            liveJob = scope.launch(Dispatchers.Default) {
                live.collect { ch ->
                    when (ch) {
                        is Change.Added -> {
                            remove(ch.entry.path)
                            add(ch.entry)
                        }
                        is Change.Removed -> remove(ch.path)
                    }
                }
            }
        }
    }

    /** Stop button: keep what is loaded (README §2.1, "Folder listing"). Returns immediately. */
    fun stop() {
        if (job?.isActive == true) {
            job?.cancel()
            _status.value = Status.STOPPED
            _started.value = true
        }
    }

    fun close() {
        job?.cancel()
        liveJob?.cancel()
        liveJob = null
        observer?.stop()
        observer = null
    }

    fun resort(newComparator: Comparator<FileEntry>) {
        synchronized(lock) {
            comparator = newComparator
            sorted.sortWith(newComparator)
            publish()
        }
    }

    fun remove(path: String) {
        synchronized(lock) {
            if (!known.remove(path)) return
            sorted.removeAll { it.path == path }
            publish()
        }
    }

    fun add(entry: FileEntry) = insertAll(listOf(entry))

    /** The entry with [entry]'s path, swapped for it (its type changed, todo §14.13); nothing when there is none. */
    fun replace(entry: FileEntry) {
        synchronized(lock) {
            if (entry.path !in known || !sorted.removeAll { it.path == entry.path }) return
            SlideOrder.insertSorted(sorted, entry, comparator)
            if (entry.type == MediaType.IMAGE || entry.type == MediaType.ANIMATED) _hasImages.value = true
            publish()
        }
    }

    fun snapshot(): List<FileEntry> = _entries.value

    private fun insertAll(batch: List<FileEntry>) {
        synchronized(lock) {
            var changed = false
            for (e in batch) {
                if (!known.add(e.path)) continue
                SlideOrder.insertSorted(sorted, e, comparator)
                if (e.type == MediaType.IMAGE || e.type == MediaType.ANIMATED) _hasImages.value = true
                changed = true
            }
            if (changed) publish()
        }
    }

    private fun publish() {
        _entries.value = ArrayList(sorted)
    }

    private fun startWatching(w: FolderWatcher) {
        if (observer != null) return
        observer = w.watch(path, ::handle)
    }

    private fun handle(event: FolderWatcher.Event) {
        val child = when (event) {
            FolderWatcher.Event.Gone -> {
                onFailed(path, "removed")
                return
            }
            is FolderWatcher.Event.Removed -> File(path, event.name)
            is FolderWatcher.Event.Added -> File(path, event.name)
        }
        FolderSizes.shared.changed(listOf(child.path))
        scope.launch(Dispatchers.IO) {
            when (event) {
                is FolderWatcher.Event.Removed -> remove(child.path)
                is FolderWatcher.Event.Added -> {
                    val e = FolderScanner.entryFor(child, showHidden) ?: return@launch
                    if (event.replaces) {
                        // A finished write may change the type (".crdownload" renamed) or size; a
                        // file renamed over an existing one (a safe save) replaces its entry.
                        remove(child.path)
                    }
                    add(e)
                }
                FolderWatcher.Event.Gone -> {}
            }
        }
    }
}
