package com.mediaviewer.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.mediaviewer.platform.Log
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * Printing through the system print dialog (README §3.11): a PDF as it is, text and code laid
 * out on pages, an image fitted to one page. No dependency: `PrintManager` with our own
 * `PrintDocumentAdapter`s. Layout and writing run on a background thread; the callbacks are
 * posted back to the main thread.
 */
object Printing {
    /** Local PDFs, text and code, and still images. */
    fun canPrint(e: FileEntry): Boolean = !MtpPaths.isMtp(e.path) && !e.isFolder && when (e.type) {
        MediaType.IMAGE, MediaType.ANIMATED -> true
        MediaType.OTHER -> e.other == OtherKind.PDF || e.other == OtherKind.TEXT || e.other == OtherKind.CODE
        else -> false
    }

    /** Prints [e]; [text] reads a text file (the editor's charset rules), or gives the editor's unsaved text. */
    fun print(context: Context, e: FileEntry, text: () -> String?) {
        val adapter = when {
            e.type == MediaType.OTHER && e.other == OtherKind.PDF -> PdfAdapter(File(e.path))
            e.type == MediaType.IMAGE || e.type == MediaType.ANIMATED -> ImageAdapter(context.applicationContext, File(e.path))
            else -> TextAdapter(context.applicationContext, e.name, text, mono = e.other == OtherKind.CODE || FileTypes.extension(e.name) in MONO)
        }
        val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(e.name, adapter, null)
    }

    private val MONO = setOf("log", "csv", "tsv", "json", "xml", "yaml", "yml", "srt", "vtt", "lrc", "cue", "diff", "patch", "ini", "conf", "toml")
}

/** Runs [work] off the main thread and hands its result to [done] on it; an exception goes to [failed]. */
private fun <T> background(work: () -> T, done: (T) -> Unit, failed: (Exception) -> Unit) {
    val main = Handler(Looper.getMainLooper())
    Thread({
        try {
            val r = work()
            main.post { done(r) }
        } catch (e: Exception) {
            Log.w(TAG, "Printing failed", e)
            main.post { failed(e) }
        }
    }, "print").start()
}

private fun info(name: String, pages: Int): PrintDocumentInfo =
    PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pages).build()

/** A PDF needs no layout: its bytes go to the printer. */
private class PdfAdapter(private val file: File) : PrintDocumentAdapter() {
    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, cb: LayoutResultCallback, extras: Bundle?) {
        if (cancel.isCanceled) cb.onLayoutCancelled() else cb.onLayoutFinished(info(file.name, PrintDocumentInfo.PAGE_COUNT_UNKNOWN), old == null)
    }

    override fun onWrite(pages: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal, cb: WriteResultCallback) {
        background(
            work = {
                FileInputStream(file).use { i -> FileOutputStream(dest.fileDescriptor).use { o -> i.copyTo(o) } }
            },
            done = { if (cancel.isCanceled) cb.onWriteCancelled() else cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) },
            failed = { cb.onWriteFailed(it.message) },
        )
    }
}

/** Pages drawn by [draw] into a [PrintedPdfDocument]: the base of the text and image adapters. */
private abstract class DrawnAdapter(private val context: Context, private val name: String) : PrintDocumentAdapter() {
    private var attrs: PrintAttributes? = null
    @Volatile private var pageCount = 0

    /** Lays the document out for [a] (off the main thread); returns the number of pages. */
    abstract fun layout(a: PrintAttributes, content: RectF): Int

    /** Draws page [i] into a canvas of [content] (points). */
    abstract fun draw(i: Int, canvas: android.graphics.Canvas, content: RectF)

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, cb: LayoutResultCallback, extras: Bundle?) {
        attrs = new
        background(
            work = { layout(new, contentRect(new)) },
            done = { n ->
                if (cancel.isCanceled) return@background cb.onLayoutCancelled()
                val changed = n != pageCount || old != new
                pageCount = n
                cb.onLayoutFinished(info(name, n), changed)
            },
            failed = { cb.onLayoutFailed(it.message) },
        )
    }

    override fun onWrite(pages: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal, cb: WriteResultCallback) {
        val a = attrs ?: return cb.onWriteFailed("No layout")
        background(
            work = {
                val doc = PrintedPdfDocument(context, a)
                try {
                    val content = contentRect(a)
                    for (i in 0 until pageCount) {
                        if (cancel.isCanceled) return@background
                        if (pages.none { r -> r == PageRange.ALL_PAGES || i in r.start..r.end }) continue
                        val page = doc.startPage(i)
                        draw(i, page.canvas, content)
                        doc.finishPage(page)
                    }
                    FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                } finally {
                    doc.close()
                }
            },
            done = { if (cancel.isCanceled) cb.onWriteCancelled() else cb.onWriteFinished(pages) },
            failed = { cb.onWriteFailed(it.message) },
        )
    }

    /** The page minus 12 mm margins, in points (1/72 inch), as [PrintedPdfDocument] pages are measured. */
    private fun contentRect(a: PrintAttributes): RectF {
        val media = a.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
        val w = media.widthMils * 72f / 1000f
        val h = media.heightMils * 72f / 1000f
        val m = 12f / 25.4f * 72f
        return RectF(m, m, max(m + 1, w - m), max(m + 1, h - m))
    }
}

/** Text and code: wrapped lines, page numbers at the foot; Markdown headings in bold. */
private class TextAdapter(context: Context, private val name: String, private val text: () -> String?, private val mono: Boolean) : DrawnAdapter(context, name) {
    /** Each page's pieces: a laid-out chunk of lines and where it starts on the page. */
    private var pages: List<List<Pair<StaticLayout, Float>>> = emptyList()
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF
        textSize = if (mono) 8.5f else 10.5f
        color = android.graphics.Color.BLACK
    }
    private val bold = TextPaint(paint).apply { typeface = Typeface.create(paint.typeface, Typeface.BOLD) }
    private val footPaint = TextPaint(paint).apply { textSize = 8f; color = android.graphics.Color.DKGRAY; typeface = Typeface.SANS_SERIF }

    override fun layout(a: PrintAttributes, content: RectF): Int {
        val body = text() ?: throw IOException("Can't read $name")
        val width = content.width().toInt()
        val height = content.height() - FOOT
        val out = ArrayList<List<Pair<StaticLayout, Float>>>()
        var page = ArrayList<Pair<StaticLayout, Float>>()
        var y = 0f
        val markdown = name.endsWith(".md", true) || name.endsWith(".markdown", true)
        // Chunks of at most CHUNK characters, so a minified file's one long line can still be split between pages.
        for (line in body.split('\n')) {
            val chunks = if (line.length <= CHUNK) listOf(line) else line.chunked(CHUNK)
            for (c in chunks) {
                val p = if (markdown && c.startsWith("#")) bold else paint
                val l = StaticLayout.Builder.obtain(c.ifEmpty { " " }, 0, c.ifEmpty { " " }.length, p, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .build()
                if (y + l.height > height && page.isNotEmpty()) {
                    out += page
                    page = ArrayList()
                    y = 0f
                }
                page += l to y
                y += l.height
            }
        }
        if (page.isNotEmpty() || out.isEmpty()) out += page
        pages = out
        return out.size
    }

    override fun draw(i: Int, canvas: android.graphics.Canvas, content: RectF) {
        for ((l, y) in pages.getOrNull(i).orEmpty()) {
            canvas.save()
            canvas.translate(content.left, content.top + y)
            l.draw(canvas)
            canvas.restore()
        }
        val foot = "$name · ${i + 1} / ${pages.size}"
        canvas.drawText(foot, content.right - footPaint.measureText(foot), content.bottom - 2f, footPaint)
    }

    private companion object {
        const val CHUNK = 2000
        const val FOOT = 16f
    }
}

/** An image fitted into one page, centred; decoded at most [MAX_SIDE] px on its long side. */
private class ImageAdapter(context: Context, private val file: File) : DrawnAdapter(context, file.name) {
    private var bitmap: Bitmap? = null

    override fun layout(a: PrintAttributes, content: RectF): Int {
        if (bitmap == null) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            var sample = 1
            while (max(o.outWidth, o.outHeight) / sample > MAX_SIDE) sample *= 2
            val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IOException("Can't decode ${file.name}")
            bitmap = upright(raw)
        }
        return 1
    }

    override fun draw(i: Int, canvas: android.graphics.Canvas, content: RectF) {
        val b = bitmap ?: return
        val s = min(content.width() / b.width, content.height() / b.height)
        val w = b.width * s
        val h = b.height * s
        val l = content.left + (content.width() - w) / 2
        val t = content.top + (content.height() - h) / 2
        canvas.drawBitmap(b, null, RectF(l, t, l + w, t + h), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    override fun onFinish() {
        bitmap?.recycle()
        bitmap = null
    }

    /** Camera photos often keep their pixels sideways with an EXIF orientation; BitmapFactory ignores it. */
    private fun upright(b: Bitmap): Bitmap {
        val o = try {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    private companion object {
        const val MAX_SIDE = 3000
    }
}
