package com.mediaviewer.data.fs

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.mediaviewer.platform.Log
import com.mediaviewer.data.settings.AppSettings
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.RecentSources
import com.mediaviewer.domain.RecentSources.Group
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Recent files of the device (todo §12): one MediaStore query, no walk of the storage. Each file is
 * put in *Mine* or *From apps* by the source table ([RecentSources]); per group the newest
 * [AppSettings.recentPerGroup] files that still exist. The last result serves the source folders
 * and their collages; opening a group or the home screen reads again.
 */
class RecentFiles(private val context: Context, private val settings: () -> AppSettings) {
    data class Item(val entry: FileEntry, val source: String)

    class Result(val groups: Map<Group, List<Item>>, val roots: List<String>) {
        fun items(group: Group): List<Item> = groups[group].orEmpty()

        /** The group's sources, in the order of their newest file, with their files. */
        fun sources(group: Group): List<Pair<String, List<Item>>> {
            val items = items(group)
            val by = items.groupBy { it.source }
            return RecentSources.sourcesInOrder(items) { it.source }.map { it to by.getValue(it) }
        }
    }

    private class Row(val path: String, val size: Long, val time: Long, val owner: String?)

    @Volatile var last: Result? = null
        private set

    private val labels = ConcurrentHashMap<String, String>()

    /** Blocking: call off the main thread. */
    fun load(): Result {
        val s = settings()
        val rules = RecentSources.rulesOf(s.recentRules)
        val roots = Volumes.list(context).filter { !it.device }.map { it.path }
        val rows = query(s.recentDays).sortedByDescending { it.time }
        val classified = rows.asSequence()
            .filter { s.showHidden || !RecentSources.isHidden(it.path) }
            .map { it to RecentSources.classify(RecentSources.relativeFolder(it.path, roots), it.owner, rules) }
        val picked = RecentSources.pick(classified, { it.second.group }, { File(it.first.path).isFile }, s.recentPerGroup)
        return Result(picked.mapValues { (_, list) -> list.map { (row, src) -> Item(entryOf(row), src.name) } }, roots).also { last = it }
    }

    private fun entryOf(r: Row): FileEntry {
        val f = File(r.path)
        val kind = FileTypes.detect(f)
        return FileEntry(r.path, f.name, kind.type, if (r.size > 0) r.size else f.length(), r.time, kind.other)
    }

    private fun query(days: Int): List<Row> {
        val cutoff = (System.currentTimeMillis() / 1000 - days * 86_400L).toString()
        val m = MediaStore.MediaColumns.DATE_MODIFIED
        val a = MediaStore.MediaColumns.DATE_ADDED
        val owner = Build.VERSION.SDK_INT >= 29
        val cols = listOfNotNull(
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, a, m,
            if (owner) MediaStore.MediaColumns.OWNER_PACKAGE_NAME else null,
        ).toTypedArray()
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "($a >= ? OR $m >= ?)")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(cutoff, cutoff))
            // The same time as the file's (the later date), so the row limit cuts the oldest; that the
            // provider takes a function here is todo §12 verify.
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "MAX($a, $m) DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, MAX_ROWS)
        }
        val out = ArrayList<Row>()
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(uri, cols, args, null)?.use { c ->
            // Before Android 11 the provider may ignore the limit (todo §12.2, verify).
            while (out.size < MAX_ROWS && c.moveToNext()) {
                val path = c.getString(0) ?: continue
                val time = maxOf(c.getLong(2), c.getLong(3)) * 1000
                out += Row(path, c.getLong(1), time, if (owner) c.getString(4) else null)
            }
        } ?: Log.w(TAG, "Recent files: MediaStore query returned nothing")
        return out
    }

    /**
     * The listing of a `recent://` folder: a group lists its sources as folders, then all its
     * files; a source, its files. A group reads MediaStore again, a source uses the last result.
     */
    fun scan(path: String): Flow<FolderScanner.Event> = flow {
        val group = RecentPaths.groupOf(path)
        if (group == null) {
            emit(FolderScanner.Event.Failed("not a recent files folder"))
            return@flow
        }
        val source = RecentPaths.sourceOf(path)
        val result = try {
            if (source == null) load() else last ?: load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // MediaStore refuses (no access) or its provider failed.
            Log.w(TAG, "Recent files: query failed", e)
            emit(FolderScanner.Event.Failed(e.message ?: e.javaClass.simpleName))
            return@flow
        }
        emit(FolderScanner.Event.Batch(listingOf(path, group, result)))
    }.flowOn(Dispatchers.IO)

    private fun listingOf(path: String, group: Group, result: Result): List<FileEntry> =
        if (RecentPaths.sourceOf(path) == null) {
            val folders = result.sources(group).map { (name, items) ->
                FileEntry(RecentPaths.of(group, name), labelOf(name), MediaType.FOLDER, 0, items.first().entry.mtime)
            }
            folders + result.items(group).map { it.entry }
        } else {
            result.sources(group).firstOrNull { RecentPaths.of(group, it.first) == path }?.second.orEmpty().map { it.entry }
        }

    /** Fires when files in MediaStore change; bursts are merged. */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.conflate()

    /** Live updates of an open `recent://` folder: MediaStore is read again a moment after its files change. */
    fun watch(path: String): Flow<FolderListing.Change> = flow {
        val group = RecentPaths.groupOf(path) ?: return@flow
        var shown = last?.let { listingOf(path, group, it) }.orEmpty()
        changes().collect {
            delay(SETTLE_MS)
            val now = try {
                listingOf(path, group, load())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Recent files: query after a change failed", e)
                return@collect
            }
            val (changed, removed) = RecentSources.changes(shown, now)
            removed.forEach { emit(FolderListing.Change.Removed(it)) }
            changed.forEach { emit(FolderListing.Change.Added(it)) }
            shown = now
        }
    }.flowOn(Dispatchers.IO)

    /** Collage candidates and the file count of a `recent://` folder, from the last result. */
    fun preview(path: String): Pair<List<FileEntry>, Int>? {
        val r = last ?: return null
        val group = RecentPaths.groupOf(path) ?: return null
        val items = if (RecentPaths.sourceOf(path) == null) r.items(group)
        else r.sources(group).firstOrNull { RecentPaths.of(group, it.first) == path }?.second.orEmpty()
        return items.map { it.entry }.filter { it.isMedia }.take(PREVIEWS) to items.size
    }

    /** The files of a source folder, from the last result. */
    fun filesOf(path: String): List<String> {
        val group = RecentPaths.groupOf(path) ?: return emptyList()
        return last?.sources(group)?.firstOrNull { RecentPaths.of(group, it.first) == path }?.second.orEmpty().map { it.entry.path }
    }

    /** The real folder a source folder (`recent://mine/Camera`) stands for, from the last result; null when there is none. */
    fun realFolder(path: String): String? {
        val r = last ?: return null
        if (RecentPaths.sourceOf(path) == null) return null
        return RecentSources.commonFolder(filesOf(path), r.roots)
    }

    /** A package's app name when it is installed; other sources as they are. */
    fun labelOf(source: String): String = labels.getOrPut(source) {
        if (!PACKAGE.matches(source)) return@getOrPut source
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(source, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            source
        }
    }

    /** The name of a `recent://` folder for titles. */
    fun titleOf(path: String): String {
        val group = RecentPaths.groupOf(path) ?: return path
        return RecentPaths.sourceOf(path)?.let(::labelOf) ?: if (group == Group.MINE) "Mine" else "From apps"
    }

    companion object {
        private const val MAX_ROWS = 20_000
        private const val PREVIEWS = 16
        /** MediaStore changes come in bursts while a file is written. */
        const val SETTLE_MS = 1000L
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    }
}
