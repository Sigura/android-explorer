package com.mediaviewer.ui.common

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.net.Uri
import android.os.Build
import com.mediaviewer.platform.Log
import android.view.View
import android.widget.Toast
import androidx.core.content.FileProvider
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.domain.model.FileEntry
import java.io.File

fun shareFiles(context: Context, entries: List<FileEntry>) {
    val uris = entries.mapNotNull { uriFor(context, it.path) }
    if (uris.isEmpty()) return
    val mime = entries.map { FileTypes.mimeType(it.name, it.type) }.distinct().singleOrNull() ?: "*/*"
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }.apply {
        type = mime
        clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(intent, null))
    } catch (e: ActivityNotFoundException) {
        // Nothing can receive it; ignore.
    } catch (e: RuntimeException) {
        // Thousands of files overflow the Binder transaction limit (TransactionTooLargeException).
        Log.w(TAG, "Can't share ${entries.size} files", e)
        Toast.makeText(context, "Too many files to share at once", Toast.LENGTH_SHORT).show()
    }
}

/** Null (and logged) for a path the provider can't resolve; that file is left out. */
fun uriFor(context: Context, path: String): Uri? = try {
    FileProvider.getUriForFile(context, context.packageName + ".files", File(path))
} catch (e: IllegalArgumentException) {
    Log.w(TAG, "No content URI for $path", e)
    null
}

/** *Copy path*: the full path as text. Android 13 and later confirm a copy themselves. */
fun copyPath(context: Context, path: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Path", path))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Path copied", Toast.LENGTH_SHORT).show()
}

/** `Ctrl` + C: the files go to the clipboard as content URIs, for pasting into another app (README §2, "Desktops"). */
fun copyFiles(context: Context, entries: List<FileEntry>) {
    val files = entries.filter { !it.isFolder }
    if (files.isEmpty()) return
    val uris = files.mapNotNull { uriFor(context, it.path) }
    if (uris.isEmpty()) return
    val clip = ClipData.newUri(context.contentResolver, files[0].name, uris[0])
    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
    try {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    } catch (e: RuntimeException) {
        Log.w(TAG, "Can't copy ${files.size} files", e)
        Toast.makeText(context, "Too many files to copy at once", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Starts a system drag of [entries] that other apps can accept, e.g. My Files or a mail app next
 * to this window in DeX (README §3.9). Must be called while the mouse button is still down.
 */
fun startFileDrag(view: View, entries: List<FileEntry>) {
    val files = entries.filter { !it.isFolder }
    if (files.isEmpty()) return
    val uris = files.mapNotNull { uriFor(view.context, it.path) }
    if (uris.isEmpty()) return
    val mimes = files.map { FileTypes.mimeType(it.name, it.type) }.distinct().toTypedArray()
    val clip = ClipData(ClipDescription(files[0].name, mimes), ClipData.Item(uris[0]))
    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
    val label = if (files.size == 1) middleEllipsis(files[0].name, 24) else "${files.size} files"
    try {
        view.startDragAndDrop(clip, LabelShadow(view.resources.displayMetrics.density, label), null, View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
    } catch (e: RuntimeException) {
        Log.w(TAG, "Can't drag ${files.size} files", e)
    }
}

/** Drag shadow: a small dark label with the file name or count. */
private class LabelShadow(density: Float, private val label: String) : View.DragShadowBuilder() {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 14 * density
    }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE0303030.toInt() }
    private val pad = 12 * density
    private val w = (text.measureText(label) + 2 * pad).toInt()
    private val h = (text.descent() - text.ascent() + 2 * pad).toInt()

    override fun onProvideShadowMetrics(size: Point, touch: Point) {
        size.set(w, h)
        touch.set(w / 2, h)
    }

    override fun onDrawShadow(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), pad, pad, bg)
        canvas.drawText(label, pad, pad - text.ascent(), text)
    }
}
