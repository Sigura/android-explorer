package com.mediaviewer.ui.common

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.TransactionTooLargeException
import com.mediaviewer.platform.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.domain.OpenWith
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.platform.OtherApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "ExternalApps"

/**
 * Opening files in other apps (README §3.11). Package queries run on [Dispatchers.IO]; only
 * `startActivity` runs on the main thread.
 */
object ExternalApps {
    /** MX Player reads `"position"` as an `Int`; VLC and most others as a `Long`. */
    private val INT_POSITION_PACKAGES = listOf("com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro")

    /**
     * Opens [e] in another app. A plain `ACTION_VIEW` keeps the system's "Always" choice;
     * [chooser] always asks. For video, [positionMs] is passed so the player resumes there, and
     * with [forResult] the player is started for its result, which reports where it stopped
     * (todo §13.4). Returns false when no app could open it (the caller shows a snackbar).
     */
    suspend fun open(context: Context, e: FileEntry, chooser: Boolean = false, positionMs: Long = 0, forResult: ((Intent) -> Unit)? = null): Boolean {
        val uri = try {
            FileProvider.getUriForFile(context, context.packageName + ".files", File(e.path))
        } catch (ex: IllegalArgumentException) {
            Log.w(TAG, "No content URI for ${e.path}", ex)
            return false
        }
        val (mime, target) = withContext(Dispatchers.IO) {
            val m = mimeFor(e)
            val probe = Intent(Intent.ACTION_VIEW).setDataAndType(uri, m)
            // Null when the system would show its resolver (no default app yet).
            val pkg = if (chooser) null else try {
                context.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName?.takeIf { it != "android" }
            } catch (ex: RuntimeException) {
                null
            }
            m to pkg
        }
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtras(videoExtras(e, positionMs, intPosition = target in INT_POSITION_PACKAGES))
        val launch = forResult?.takeIf { e.type == MediaType.VIDEO }
        // MX Player (and players copying its API) return a result only when asked.
        if (launch != null) view.putExtra("return_result", true)
        val intent = if (chooser) {
            Intent.createChooser(view, null).apply {
                if (positionMs > 0) {
                    // Per-package extras: the chooser can't know the target in advance.
                    val replacements = Bundle()
                    INT_POSITION_PACKAGES.forEach { replacements.putBundle(it, videoExtras(e, positionMs, intPosition = true)) }
                    putExtra(Intent.EXTRA_REPLACEMENT_EXTRAS, replacements)
                }
            }
        } else {
            view
        }
        if (if (launch != null) start(launch, intent) else start(context, intent)) return true
        // No app for this type: let the user pick any app.
        if (mime != "*/*") {
            val any = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (start(context, Intent.createChooser(any, null))) return true
        }
        return false
    }

    /**
     * *Open with…* for several files: one `ACTION_SEND_MULTIPLE` through the chooser, the URIs in [entries]' order.
     * Every URI is also in the clip data, or the read grant would cover only the first. False when no app
     * takes them, a file has no content URI, or the list is too large for one Binder transaction.
     */
    suspend fun openAll(context: Context, entries: List<FileEntry>): Boolean {
        val files = entries.map { e -> (uriFor(context, e.path) ?: return false) to e }
        val (send, takers) = withContext(Dispatchers.IO) {
            val plan = OpenWith.send(files.map { (uri, e) -> uri to mimeFor(e) })
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(plan.mime)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(plan.uris))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = ClipData.newRawUri(null, plan.uris[0]).also { c -> plan.uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
            intent to context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).size
        }
        // An empty chooser only says "No apps can perform this action"; the caller's snackbar names the files.
        if (takers == 0) return false
        return try {
            start(context, Intent.createChooser(send, null))
        } catch (e: RuntimeException) {
            // Thousands of files overflow the Binder transaction limit; the system wraps that in a RuntimeException.
            if (e.cause !is TransactionTooLargeException) throw e
            Log.w(TAG, "Can't open ${entries.size} files", e)
            false
        }
    }

    private fun start(launch: (Intent) -> Unit, intent: Intent): Boolean = try {
        launch(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Can't start $intent", e)
        false
    }

    private fun videoExtras(e: FileEntry, positionMs: Long, intPosition: Boolean) = Bundle().apply {
        putString("title", e.name)
        if (positionMs > 0) {
            if (intPosition) putInt("position", positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) else putLong("position", positionMs)
        }
    }

    private fun mimeFor(e: FileEntry): String {
        val m = FileTypes.mimeType(e.name, e.type)
        if (m != "*/*") return m
        val ext = FileTypes.extension(e.name) ?: return m
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: m
    }
}

/** [OtherApps] through intents started from [context] (an activity). */
class AndroidOtherApps(
    private val context: Context,
    /** Starts a video player for its result (todo §13.4), so the position it stopped at can be read back. */
    private val forResult: ((Intent, FileEntry) -> Unit)? = null,
) : OtherApps {
    override suspend fun open(e: FileEntry, chooser: Boolean, positionMs: Long): Boolean =
        ExternalApps.open(context, e, chooser, positionMs, forResult?.let { f -> { intent: Intent -> f(intent, e) } })
    override suspend fun openAll(entries: List<FileEntry>): Boolean = ExternalApps.openAll(context, entries)
    override fun share(entries: List<FileEntry>) = shareFiles(context, entries)
    override fun print(e: FileEntry, text: () -> String?) = Printing.print(context, e, text)
}
