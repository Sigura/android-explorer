package com.mediaviewer.data.fs

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import com.mediaviewer.platform.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Tells the media index about files the app changed ([FileChanges]), on Android 8–10 only:
 * from Android 11 on, the system sees changes made through file paths by itself. A file that is
 * there is scanned (a folder: the files in it, up to [MAX_FILES]); one that is gone has its index
 * entries removed, folder contents included. App-private files (`/data/…`) are left out.
 */
object MediaScan {
    private const val TAG = "MediaViewer"
    private const val MAX_FILES = 5000

    fun install(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        val app = context.applicationContext
        // Off the caller's thread: a renamed folder is walked, and the index is a database.
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "media-scan").apply { isDaemon = true } }
        FileChanges.listener = { paths -> worker.execute { scan(app, paths) } }
    }

    private fun scan(context: Context, paths: List<String>) {
        val there = ArrayList<String>()
        for (p in paths) {
            if (p.startsWith("/data/")) continue
            val f = File(p)
            when {
                f.isDirectory -> f.walkTopDown().filter { it.isFile }.take(MAX_FILES - there.size).mapTo(there) { it.path }
                f.exists() -> there.add(p)
                else -> forget(context, p)
            }
            if (there.size >= MAX_FILES) break
        }
        if (there.isNotEmpty()) MediaScannerConnection.scanFile(context, there.toTypedArray(), null, null)
    }

    private fun forget(context: Context, path: String) {
        val like = path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"
        try {
            context.contentResolver.delete(
                MediaStore.Files.getContentUri("external"),
                "${MediaStore.MediaColumns.DATA} = ? OR ${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'",
                arrayOf(path, like),
            )
        } catch (e: SecurityException) {
            // Not ours to delete on this version: the index catches up at its next full scan.
            Log.w(TAG, "Can't update the media index for $path", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Can't update the media index for $path", e)
        }
    }
}
