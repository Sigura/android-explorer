package com.mediaviewer.data.fs

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.mediaviewer.domain.model.FileEntry

/**
 * Android's trash (Android 11 and later): MediaStore keeps a trashed file 30 days, renamed to
 * `.trashed-…`, and Files by Google or Photos can restore it. Only files MediaStore has indexed can go.
 */
@RequiresApi(30)
object MediaTrash {
    /** The MediaStore item of each of [entries] it knows, in a volume of its own. Blocks on the provider. */
    fun itemsOf(resolver: ContentResolver, entries: List<FileEntry>): Map<FileEntry, Uri> {
        val byPath = entries.associateBy { it.path }
        val out = LinkedHashMap<FileEntry, Uri>()
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.VOLUME_NAME)
        // SQLite takes at most 999 arguments in one query.
        for (chunk in byPath.keys.chunked(500)) {
            val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
            resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), cols, where, chunk.toTypedArray(), null)?.use { c ->
                while (c.moveToNext()) {
                    val e = byPath[c.getString(1)] ?: continue
                    out[e] = ContentUris.withAppendedId(MediaStore.Files.getContentUri(c.getString(2)), c.getLong(0))
                }
            }
        }
        return out
    }
}
