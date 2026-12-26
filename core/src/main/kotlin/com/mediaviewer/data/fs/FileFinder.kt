package com.mediaviewer.data.fs

import com.mediaviewer.domain.ContentHits
import com.mediaviewer.domain.FileSearch
import com.mediaviewer.domain.NaturalOrder
import com.mediaviewer.domain.SearchQuery
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * The walk behind *Search files* (README §3, "Search files"): depth first, each folder's entries
 * in natural order, its files before its subfolders. Folders come from [lister] (null = can't be
 * read) and the text of files from [reader] (null = not text, too large or not readable here).
 * Pure JVM, so it is tested on temporary folders.
 */
class FileFinder(
    private val lister: suspend (dir: String) -> List<FileEntry>?,
    private val reader: (FileEntry) -> String?,
) {
    data class Hit(val entry: FileEntry, val root: String, val content: ContentHits? = null)

    /** New [hits] since the last update, and the totals so far. */
    data class Update(
        val hits: List<Hit>,
        val folders: Int,
        val files: Int,
        val dir: String,
        val done: Boolean = false,
        /** Stopped at [LIMIT] hits. */
        val limited: Boolean = false,
    )

    /** Searches [roots] for [q]; patterns that don't compile throw before the walk starts. */
    fun run(roots: List<String>, q: SearchQuery, limit: Int = LIMIT): Flow<Update> {
        val name = FileSearch.nameRegex(q.name, q.nameRegex, q.nameCase)
        val exclude = FileSearch.nameRegex(q.exclude, q.nameRegex, q.nameCase)
        val content = FileSearch.contentRegex(q.content, q.contentRegex, q.contentCase, q.wholeWord)
        return flow {
            val pending = ArrayList<Hit>()
            var folders = 0
            var files = 0
            var found = 0
            var dir = ""
            var last = System.nanoTime()
            suspend fun send(done: Boolean = false, limited: Boolean = false) {
                emit(Update(pending.toList(), folders, files, dir, done, limited))
                pending.clear()
                last = System.nanoTime()
            }
            for (root in FileSearch.outermost(roots)) {
                val stack = ArrayDeque<String>()
                stack.addLast(root)
                while (stack.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    dir = stack.removeLast()
                    folders++
                    val entries = lister(dir) ?: continue
                    val sub = ArrayList<String>()
                    for (e in entries.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }) {
                        if (!q.hidden && FolderScanner.isHidden(e.name)) continue
                        if (exclude?.containsMatchIn(e.name) == true) continue
                        val hit = if (e.isFolder) {
                            if (q.subfolders) sub += e.path
                            // A folder is found by its name or type, never by contents.
                            if (content == null && (name != null || q.kinds.isNotEmpty()) && matches(e, name, q)) Hit(e, root) else null
                        } else {
                            files++
                            if (!matches(e, name, q)) {
                                null
                            } else if (content == null) {
                                Hit(e, root)
                            } else {
                                currentCoroutineContext().ensureActive()
                                (if (readable(e)) reader(e) else null)?.let { lines(e, it, content) }?.let { Hit(e, root, it) }
                            }
                        }
                        if (hit != null) {
                            pending += hit
                            if (++found >= limit) {
                                send(done = true, limited = true)
                                return@flow
                            }
                        }
                        if (System.nanoTime() - last > UPDATE_NS) send()
                    }
                    for (i in sub.indices.reversed()) stack.addLast(sub[i])
                    if (System.nanoTime() - last > UPDATE_NS) send()
                }
            }
            send(done = true)
        }.flowOn(Dispatchers.IO)
    }

    /**
     * java.util.regex recurses for a repeated group with alternatives (`(a|b)*`), so such a
     * pattern on a long line (minified code) overflows the stack: that file is skipped.
     */
    private fun lines(e: FileEntry, text: String, re: Regex): com.mediaviewer.domain.ContentHits? =
        try {
            FileSearch.matchLines(text, re)
        } catch (x: StackOverflowError) {
            com.mediaviewer.platform.Log.w("MediaViewer", "Search: the pattern is too deep for a line of ${e.path}")
            null
        }

    private fun matches(e: FileEntry, name: Regex?, q: SearchQuery): Boolean =
        (name == null || name.containsMatchIn(e.name)) && (q.kinds.isEmpty() || q.kinds.any { it.matches(e) })

    companion object {
        /** Searches stop at this many results. */
        const val LIMIT = 5000
        private const val UPDATE_NS = 150_000_000L

        /** Files worth reading for text: text and code, and files of unknown type (sniffed by the reader). */
        fun readable(e: FileEntry): Boolean =
            e.type == MediaType.OTHER && e.size <= TextFile.READ_LIMIT &&
                (e.other == OtherKind.TEXT || e.other == OtherKind.CODE || e.other == OtherKind.UNKNOWN)

        /**
         * A local folder's entries, typed by extension only (no sniffing, which would open every
         * file); symbolic links are left out so a loop of them can't trap the walk.
         */
        fun listLocal(dir: String): List<FileEntry>? = File(dir).listFiles()?.mapNotNull { f ->
            val a = try {
                Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (e: IOException) {
                return@mapNotNull null
            } catch (e: SecurityException) {
                return@mapNotNull null
            }
            val mtime = a.lastModifiedTime().toMillis()
            when {
                a.isSymbolicLink -> null
                a.isDirectory -> FileEntry(f.path, f.name, MediaType.FOLDER, 0, mtime)
                else -> {
                    val kind = FileTypes.byExtension(f.name) ?: FileTypes.Kind(MediaType.OTHER)
                    FileEntry(f.path, f.name, kind.type, a.size(), mtime, kind.other)
                }
            }
        }
    }
}
