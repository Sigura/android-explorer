package com.mediaviewer.data.fs

import com.mediaviewer.data.sftp.RemoteFiles
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException

/** A folder listed a page at a time, as S3 lists a bucket's keys ([com.mediaviewer.data.aws.S3Files]). */
fun interface FolderPages {
    class Page(val entries: List<RemoteFiles.Entry>, val next: String?)

    /** [dir] inside the mount (`/photos`), from [token] (null: the start). Blocking; throws [IOException]. */
    fun page(dir: String, token: String?): Page
}

/**
 * A bucket folder listed straight from S3, not through sshfs, which reads a folder to its end before the app sees any
 * of it: each page shows as it comes, and after [limit] entries the listing stops with [FolderScanner.Event.Capped]
 * ("Load more"). Types come from the names: sniffing an unknown one would be a request per file.
 */
object PagedListing {
    const val DEFAULT_LIMIT = 25_000

    /** The choices in Settings, beside a number of one's own within [MIN_LIMIT]..[MAX_LIMIT]. */
    val LIMITS = listOf(10_000, DEFAULT_LIMIT, 50_000, 100_000)
    const val MIN_LIMIT = 1_000
    const val MAX_LIMIT = 10_000_000

    /** Entries listed before a folder stops and offers more; 0: no limit. Set from the settings. */
    @Volatile var limit: Int = DEFAULT_LIMIT

    /** [dir] of [pages], its entries under [local], this computer's folder of it. */
    fun scan(local: String, dir: String, pages: FolderPages, showHidden: Boolean, limit: Int = this.limit, token: String? = null): Flow<FolderScanner.Event> = flow {
        var next = token
        var listed = 0
        do {
            val page = try {
                pages.page(dir, next)
            } catch (e: IOException) {
                emit(FolderScanner.Event.Failed(e.message ?: e.javaClass.simpleName))
                return@flow
            }
            val batch = page.entries.mapNotNull { entryOf(local, it, showHidden) }
            if (batch.isNotEmpty()) emit(FolderScanner.Event.Batch(batch))
            listed += page.entries.size
            next = page.next
            if (next != null && limit > 0 && listed >= limit) {
                emit(FolderScanner.Event.Capped(scan(local, dir, pages, showHidden, limit, next)))
                return@flow
            }
        } while (next != null)
    }.flowOn(Dispatchers.IO)

    fun entryOf(local: String, e: RemoteFiles.Entry, showHidden: Boolean): FileEntry? {
        if (!showHidden && FolderScanner.isHidden(e.name)) return null
        val path = "${local.trimEnd('/')}/${e.name}"
        val mtime = e.attrs.mtime * 1000
        if (e.attrs.isDirectory) return FileEntry(path, e.name, MediaType.FOLDER, 0, mtime)
        val kind = FileTypes.byNameOnly(e.name)
        return FileEntry(path, e.name, kind.type, e.attrs.size, mtime, kind.other)
    }
}
