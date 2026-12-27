package com.mediaviewer.ui.pdf

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mediaviewer.data.pdf.PdfFile
import com.mediaviewer.data.pdf.PdfRendering
import com.mediaviewer.platform.Log
import com.mediaviewer.ui.common.uriFor
import kotlin.math.max

/** `PdfRenderer` ([PdfFile]) into Android bitmaps, and the activity's clipboard, share sheet and system bars. */
class AndroidPdfPlatform(private val activity: Activity) : PdfPlatform<Bitmap> {
    private val main = Handler(Looper.getMainLooper())

    override val rendering: PdfRendering<Bitmap> = PdfFile

    override fun bitmap(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    override fun image(b: Bitmap): ImageBitmap = b.asImageBitmap()

    override fun row(b: Bitmap, y: Int, out: IntArray): Boolean {
        if (b.isRecycled) return false
        b.getPixels(out, 0, b.width, 0, y, b.width, 1)
        return true
    }

    // Recycling a bitmap still in a display list would crash: a little later, once the frame drawn
    // without it has reached the render thread.
    override fun free(b: Bitmap) {
        main.postDelayed({ b.recycle() }, 500)
    }

    override fun copyText(label: String, text: String) {
        activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    override val canShareText: Boolean get() = true

    override fun shareText(text: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return try {
            activity.startActivity(Intent.createChooser(send, null))
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    override fun openLink(uri: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            Log.w("MediaViewer", "No app for $uri", e)
        } catch (e: SecurityException) {
            Log.w("MediaViewer", "Not allowed to open $uri", e)
        }
    }

    override val canEdit: Boolean get() = true

    /** `ACTION_EDIT` of the file as `application/pdf`, through the chooser, for a PDF editor to open (README §3.11). */
    override fun edit(path: String) {
        val uri = uriFor(activity, path) ?: return
        val edit = Intent(Intent.ACTION_EDIT)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            activity.startActivity(Intent.createChooser(edit, "Edit with"))
        } catch (e: ActivityNotFoundException) {
            // Nothing takes PDFs.
        }
    }

    @Composable
    override fun OnStartStop(onChange: (Boolean) -> Unit) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val change by rememberUpdatedState(onChange)
        DisposableEffect(lifecycle) {
            // A new observer is replayed ON_START.
            val obs = LifecycleEventObserver { _, e ->
                when (e) {
                    Lifecycle.Event.ON_START -> change(true)
                    Lifecycle.Event.ON_STOP -> change(false)
                    else -> Unit
                }
            }
            lifecycle.addObserver(obs)
            onDispose { lifecycle.removeObserver(obs) }
        }
    }

    @Composable
    override fun isStarted(): Boolean = LocalLifecycleOwner.current.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // Reading: the status and navigation bars go too, and come back for a moment with a swipe from the edge.
    @Composable
    override fun HideSystemBars(hidden: Boolean) {
        val view = LocalView.current
        DisposableEffect(hidden) {
            val window = (view.context as? Activity)?.window
            val ctl = window?.let { WindowCompat.getInsetsController(it, view) }
            if (ctl != null && hidden) {
                ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctl.hide(WindowInsetsCompat.Type.systemBars())
            }
            onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }

    /** The theme's own TextView selection handles (`textSelectHandleLeft` / `Right`), so they look as elsewhere on the phone. */
    @Composable
    override fun selectionHandles(): Pair<ImageBitmap, ImageBitmap>? {
        val context = LocalContext.current
        return remember(context) {
            fun load(attr: Int): ImageBitmap? {
                val a = context.obtainStyledAttributes(intArrayOf(attr))
                val d = try {
                    a.getDrawable(0)
                } finally {
                    a.recycle()
                } ?: return null
                val w = max(1, d.intrinsicWidth)
                val h = max(1, d.intrinsicHeight)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, w, h)
                d.draw(Canvas(bmp))
                return bmp.asImageBitmap()
            }
            val l = load(android.R.attr.textSelectHandleLeft)
            val r = load(android.R.attr.textSelectHandleRight)
            if (l != null && r != null) l to r else null
        }
    }
}
