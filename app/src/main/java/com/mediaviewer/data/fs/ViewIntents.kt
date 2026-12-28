package com.mediaviewer.data.fs

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.mediaviewer.domain.ViewUri
import com.mediaviewer.platform.Log
import java.io.File

/** A VIEW intent's `file:` or `content:` URI as a path the app can read, so it opens in its folder (README §2). */
object ViewIntents {
    private const val TAG = "ViewIntents"

    /** The readable file or folder [uri] stands for, or null. Blocks on the provider. */
    fun pathOf(context: Context, uri: Uri): String? {
        val data = if (uri.scheme == "content") dataColumn(context, uri) else null
        val docId = if (uri.scheme == "content" && DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else null
        val tried = listOfNotNull(data) + ViewUri.candidates(uri.scheme, uri.authority, uri.path, docId)
        return tried.firstOrNull { File(it).canRead() }
    }

    /** MediaStore and many other providers still answer the old `_data` column with the file's path. */
    private fun dataColumn(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.columnCount > 0) c.getString(0) else null
        }
    } catch (e: IllegalArgumentException) {
        Log.d(TAG, "no _data for $uri", e)
        null
    } catch (e: SecurityException) {
        Log.d(TAG, "no _data for $uri", e)
        null
    } catch (e: UnsupportedOperationException) {
        Log.d(TAG, "no _data for $uri", e)
        null
    }
}
