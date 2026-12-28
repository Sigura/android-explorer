package com.mediaviewer.data.thumbs

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.content.ContentResolver
import android.content.ContentUris
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import com.mediaviewer.platform.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.meta.MetaStorage
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.ThumbnailSource.Companion.DECODE_MS
import com.mediaviewer.data.pdf.PdfFile
import com.mediaviewer.data.tags.FileSource
import com.mediaviewer.domain.model.FileEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.mediaviewer.data.fs.Archives

/** Thumbnails on Android: [ThumbnailEngine] with the platform's decoders (ImageDecoder, MediaMetadataRetriever, MediaStore, PdfRenderer, AndroidSVG). */
class Thumbnails(
    meta: MetaStorage,
    errors: ErrorReporter,
) : ThumbnailEngine<Typeface>(meta, errors, Typeface.MONOSPACE) {
    /** MediaStore's own video thumbnails (todo §10.10); set by the app. */
    @Volatile var contentResolver: ContentResolver? = null

    /** APK icons and names (todo §1.0); set by the app. */
    @Volatile var packageManager: PackageManager? = null

    override fun decodeStill(path: String, w: Int, h: Int): Still<ImageBitmap> {
        if (Build.VERSION.SDK_INT >= 28) {
            var sw = 0
            var sh = 0
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { dec, info, _ ->
                sw = info.size.width
                sh = info.size.height
                val s = coverScale(sw, sh, w, h)
                dec.setTargetSize(max(1, (sw * s).roundToInt()), max(1, (sh * s).roundToInt()))
                dec.setOnPartialImageListener { true } // show what was decoded of a truncated file
            }
            return Still(bmp.asImageBitmap(), sw, sh)
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) throw IllegalStateException("unsupported image")
        val s = coverScale(o.outWidth, o.outHeight, w, h)
        var sample = 1
        while (o.outWidth / (sample * 2) >= o.outWidth * s && o.outHeight / (sample * 2) >= o.outHeight * s) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("decode failed")
        return Still(bmp.asImageBitmap(), o.outWidth, o.outHeight)
    }

    override fun decodeRemote(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) throw IllegalStateException("unsupported thumbnail")
        val s = coverScale(o.outWidth, o.outHeight, w, h)
        var sample = 1
        while (o.outWidth / (sample * 2) >= o.outWidth * s && o.outHeight / (sample * 2) >= o.outHeight * s) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("decode failed")
        return Still(bmp.asImageBitmap(), bmp.width, bmp.height)
    }

    override fun gifFrames(file: File, targets: IntArray, w: Int, h: Int): List<Triple<ImageBitmap, Int, Int>> {
        val out = ArrayList<Triple<ImageBitmap, Int, Int>>()
        var full: Bitmap? = null
        try {
            GifCodec.decodeFrames(file, targets, { Thread.currentThread().isInterrupted }) { _, canvas, cw, ch ->
                val b = full ?: Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { full = it }
                b.setPixels(canvas, 0, cw, 0, 0, cw, ch)
                val s = coverScale(cw, ch, w, h)
                val scaled = Bitmap.createScaledBitmap(b, max(1, (cw * s).roundToInt()), max(1, (ch * s).roundToInt()), true)
                out.add(Triple((if (scaled === b) b.copy(Bitmap.Config.ARGB_8888, false) else scaled).asImageBitmap(), cw, ch))
            }
        } finally {
            full?.recycle()
        }
        if (out.isEmpty()) throw GifFormatException("no frames decoded")
        return out
    }

    override fun webpFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap> = RandomAccessFile(file, "r").use { raf ->
        val info = WebpAnim.scan(raf) ?: throw IOException("not an animated WebP")
        val canvas = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(canvas)
        val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        val out = ArrayList<ImageBitmap>()
        var shown: WebpFrame? = null
        try {
            for (step in WebpAnim.plan(WebpAnim.keyFrames(info), targets)) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val fr = info.frames[step.index]
                val prev = shown
                if (step.reset) {
                    canvas.eraseColor(android.graphics.Color.TRANSPARENT)
                } else if (prev != null && prev.disposeToBackground) {
                    c.drawRect(prev.x.toFloat(), prev.y.toFloat(), (prev.x + prev.width).toFloat(), (prev.y + prev.height).toFloat(), clear)
                }
                val bytes = WebpAnim.standalone(raf, fr)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("frame ${step.index} can't be decoded")
                c.drawBitmap(bmp, fr.x.toFloat(), fr.y.toFloat(), if (fr.blend) null else replace)
                bmp.recycle()
                shown = fr
                if (step.emit) {
                    val s = coverScale(info.width, info.height, w, h)
                    val scaled = Bitmap.createScaledBitmap(canvas, max(1, (info.width * s).roundToInt()), max(1, (info.height * s).roundToInt()), true)
                    out.add((if (scaled === canvas) canvas.copy(Bitmap.Config.ARGB_8888, false) else scaled).asImageBitmap())
                }
            }
        } finally {
            canvas.recycle()
        }
        if (out.isEmpty()) throw IOException("no frames decoded")
        out
    }

    override fun apngFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap> = FileSource(file).use { src ->
        val info = ApngAnim.scan(src) ?: throw IOException("not an APNG")
        val canvas = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(canvas)
        val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        val out = ArrayList<ImageBitmap>()
        var backup: Bitmap? = null
        try {
            ApngAnim.render(info, targets, object : FrameOps {
                override fun reset() = canvas.eraseColor(android.graphics.Color.TRANSPARENT)

                override fun clear(x: Int, y: Int, w: Int, h: Int) =
                    c.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), clear)

                override fun save() {
                    backup?.recycle()
                    backup = canvas.copy(Bitmap.Config.ARGB_8888, false)
                }

                override fun restore() {
                    backup?.let { c.drawBitmap(it, 0f, 0f, replace) }
                }

                override fun draw(index: Int, frame: ApngFrame, replace: Boolean) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val bytes = ApngAnim.standalone(src, info, frame)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("frame $index can't be decoded")
                    c.drawBitmap(bmp, frame.x.toFloat(), frame.y.toFloat(), if (replace) this@Thumbnails.srcPaint else null)
                    bmp.recycle()
                }

                override fun emit(index: Int) {
                    val s = coverScale(info.width, info.height, w, h)
                    val scaled = Bitmap.createScaledBitmap(canvas, max(1, (info.width * s).roundToInt()), max(1, (info.height * s).roundToInt()), true)
                    out.add((if (scaled === canvas) canvas.copy(Bitmap.Config.ARGB_8888, false) else scaled).asImageBitmap())
                }
            })
        } finally {
            backup?.recycle()
            canvas.recycle()
        }
        if (out.isEmpty()) throw IOException("no frames decoded")
        out
    }

    /** Draws a frame's pixels in place of the canvas's (blend source). */
    private val srcPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    // ---------------------------------------------------------------- video
    /** Also an audio file's duration, for the player's book total (todo §4.3). */
    override suspend fun videoMeta(entry: FileEntry): MediaMeta {
        if (MtpPaths.isMtp(entry.path)) return deviceMeta(entry)
        meta.get(entry.path, entry.size, entry.mtime)?.let { return it }
        return watchdog(SCAN_MS) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(entry.path)
                readVideoMeta(r)
            } finally {
                r.release()
            }
        }.also { meta.put(entry.path, entry.size, entry.mtime, it) }
    }

    private fun readVideoMeta(r: MediaMetadataRetriever): MediaMeta {
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        var vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) vw = vh.also { vh = vw }
        val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
        return MediaMeta(vw, vh, frames, d)
    }

    /**
     * The whole video decode, including `release()`, runs as one block on one thread: a
     * retriever is not thread-safe, and after a timeout the abandoned decode must still be the
     * only user of it. The first frame is handed over early so the tile shows it at once.
     */
    override suspend fun video(entry: FileEntry, w: Int, h: Int, firstOnly: Boolean, emit: suspend (Thumb<ImageBitmap>) -> Unit) {
        // MediaStore's thumbnail first (usually made by the gallery already): on screen at once.
        mediaStoreFrame(entry, w, h)?.let { ms ->
            val known = meta.get(entry.path, entry.size, entry.mtime)
            val strip = Thumb.Strip(listOf(ms.image), known?.width?.takeIf { it > 0 } ?: ms.srcWidth, known?.height?.takeIf { it > 0 } ?: ms.srcHeight, known?.durationMs, gif = false, complete = false)
            // Still listing: that frame is all the tile wants for now; no video decoder at all.
            if (firstOnly) {
                emit(cachePut(entry, w, strip))
                return
            }
            emit(strip)
        }
        val first = CompletableDeferred<Thumb.Strip<ImageBitmap>>()
        val started = CompletableDeferred<Unit>()
        val job = abandonScope.async {
            started.complete(Unit)
            runInterruptible {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(entry.path)
                    val m = readVideoMeta(r)
                    meta.put(entry.path, entry.size, entry.mtime, m)
                    val frames = ArrayList<ImageBitmap>()
                    val todo = ArrayDeque(FRACTIONS.toList())
                    val t0 = SystemClock.uptimeMillis()
                    var last: Bitmap? = null
                    while (todo.isNotEmpty()) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val us = (m.durationMs * todo.removeFirst() * 1000).toLong()
                        val bmp = distinctFrame(r, us, m, w, h, last) ?: continue
                        frames.add(bmp.asImageBitmap())
                        last = bmp
                        if (frames.size == 1) {
                            first.complete(Thumb.Strip(frames.toList(), m.width, m.height, m.durationMs, gif = false, complete = false))
                            if (firstOnly) break
                            // A slow file (software codec, no seek index): 3 frames instead of 5 (todo §10.3).
                            if (SystemClock.uptimeMillis() - t0 > SLOW_FIRST_FRAME_MS) todo.retainAll { it in SLOW_FRACTIONS }
                        }
                    }
                    if (frames.isEmpty()) throw IllegalStateException("no video frames")
                    Thumb.Strip(frames, m.width, m.height, m.durationMs, gif = false, complete = !firstOnly)
                } finally {
                    r.release()
                }
            }
        }
        try {
            started.await()
            val scale = timeoutScale()
            val early = withTimeout((SCAN_MS + DECODE_MS) * scale) {
                select<Thumb.Strip<ImageBitmap>> {
                    first.onAwait { it }
                    job.onAwait { it }
                }
            }
            emit(early)
            if (!early.complete && !firstOnly) emit(cachePut(entry, w, withTimeout(DECODE_MS * 2 * scale) { job.await() }))
            else cachePut(entry, w, early)
        } catch (e: TimeoutCancellationException) {
            abandon(job)
            throw DecodeTimeout()
        } catch (e: kotlinx.coroutines.CancellationException) {
            job.cancel()
            throw e
        }
    }

    /**
     * The frame at [us], unless it is the same picture as [last]: with keyframes far apart, nearby
     * fractions land on the same keyframe, so the next keyframe after [us] is tried instead, and
     * the fraction is skipped if that is the same picture too (todo §10.3).
     */
    private fun distinctFrame(r: MediaMetadataRetriever, us: Long, m: MediaMeta, w: Int, h: Int, last: Bitmap?): Bitmap? {
        val bmp = videoFrame(r, us, m, w, h) ?: return null
        if (last == null || !bmp.sameAs(last)) return bmp
        bmp.recycle()
        val next = videoFrame(r, us, m, w, h, MediaMetadataRetriever.OPTION_NEXT_SYNC) ?: return null
        if (!next.sameAs(last)) return next
        next.recycle()
        return null
    }

    private fun videoFrame(r: MediaMetadataRetriever, us: Long, m: MediaMeta, w: Int, h: Int, option: Int = MediaMetadataRetriever.OPTION_CLOSEST_SYNC): Bitmap? {
        val sw = if (m.width > 0) m.width else w
        val sh = if (m.height > 0) m.height else h
        val s = coverScale(sw, sh, w, h)
        val dw = max(1, (sw * s).roundToInt())
        val dh = max(1, (sh * s).roundToInt())
        return if (Build.VERSION.SDK_INT >= 27) {
            r.getScaledFrameAtTime(us, option, dw, dh)
        } else {
            r.getFrameAtTime(us, option)?.let { full ->
                Bitmap.createScaledBitmap(full, dw, dh, true).also { if (it !== full) full.recycle() }
            }
        }
    }

    /** Folder → its videos' MediaStore ids by path, one query per folder (todo §10.10). */
    private val mediaIds = LruCache<String, Map<String, Long>>(32)

    /**
     * MediaStore's thumbnail of a video (API 29+), or null: files in `.nomedia` folders, on
     * storage MediaStore doesn't index, not scanned yet, or any error. Its own short watchdog.
     */
    private suspend fun mediaStoreFrame(entry: FileEntry, w: Int, h: Int): Still<ImageBitmap>? {
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = contentResolver ?: return null
        return try {
            watchdog(MEDIASTORE_MS) {
                val dir = File(entry.path).parent ?: return@watchdog null
                val ids = mediaIds.get(dir) ?: videoIds(resolver, dir).also { mediaIds.put(dir, it) }
                val id = ids[entry.path] ?: return@watchdog null
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id)
                val bmp = resolver.loadThumbnail(uri, android.util.Size(max(1, w), max(1, h)), null)
                Still(bmp.asImageBitmap(), bmp.width, bmp.height)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // DecodeTimeout too: the decoder still gets its turn.
            null
        }
    }

    /** The videos directly in [dir] that MediaStore knows, by path. */
    @androidx.annotation.RequiresApi(29)
    private fun videoIds(resolver: ContentResolver, dir: String): Map<String, Long> {
        val uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        @Suppress("DEPRECATION") // `_data` is readable again from Android 11 and still answers on 10.
        val data = MediaStore.MediaColumns.DATA
        val prefix = dir.trimEnd('/') + "/"
        val out = HashMap<String, Long>()
        resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, data), "$data LIKE ? AND $data NOT LIKE ?", arrayOf("$prefix%", "$prefix%/%"), null)?.use { c ->
            while (c.moveToNext()) c.getString(1)?.let { out[it] = c.getLong(0) }
        }
        return out
    }

    override fun videoStill(path: String, w: Int, h: Int): Still<ImageBitmap> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            val m = readVideoMeta(r)
            val b = videoFrame(r, m.durationMs * 100, m, w, h) ?: throw IllegalStateException("no frame")
            return Still(b.asImageBitmap(), m.width, m.height)
        } finally {
            r.release()
        }
    }

    // ---------------------------------------------------------------- text, documents, audio, apps

    override fun renderText(text: String, truncated: Boolean, width: Int, height: Int, textPx: Float, padPx: Int, mono: Typeface?, markdown: Boolean): ImageBitmap? =
        TextPreview.render(text, truncated, width, height, textPx, padPx, mono, markdown)?.asImageBitmap()

    override fun renderFont(file: File, sample: String, width: Int, height: Int, padPx: Int): ImageBitmap? =
        TextPreview.renderSample(file, sample, width, height, padPx)?.asImageBitmap()

    override fun pdf(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap> {
        val p = PdfFile.firstPage(File(path), w, h)
        return Thumb.Cover(Still(p.bitmap.asImageBitmap(), p.size.width, p.size.height), "${p.pageCount} p.", fit = false)
    }

    override fun audioArt(path: String): Pair<ByteArray?, Long> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            r.embeddedPicture to (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
        } finally {
            r.release()
        }
    }

    override fun apk(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>? {
        val ext = path.substringAfterLast('.').lowercase()
        if (ext == "apks" || ext == "xapk") return bundleApk(path, w, h)
        val pm = packageManager ?: return null
        val info = pm.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
        // The archive isn't installed: point the resources at it so the icon and label load.
        info.sourceDir = path
        info.publicSourceDir = path
        val icon = info.loadIcon(pm)
        val size = max(1, min(w, h) / 2)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, size, size)
        icon.draw(Canvas(bmp))
        return Thumb.Cover(Still(bmp.asImageBitmap(), size, size), info.loadLabel(pm).toString(), fit = true)
    }

    /**
     * A split-APK bundle (`.apks`, `.xapk`; todo §1.0): the icon of its base APK, copied out when it is at
     * most [BUNDLE_BASE_MAX] bytes, since Android reads app icons only from a file.
     */
    private fun bundleApk(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>? {
        val dir = Archives.cacheDir ?: return null
        java.util.zip.ZipFile(path).use { z ->
            val base = z.getEntry("base.apk")
                ?: z.entries().asSequence().filter { it.name.endsWith(".apk") && !it.name.substringAfterLast('/').startsWith("config.") }.maxByOrNull { it.size }
                ?: return null
            if (base.size !in 1..BUNDLE_BASE_MAX) return null
            val tmp = File.createTempFile("bundle", ".apk", dir)
            try {
                z.getInputStream(base).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                return apk(tmp.path, w, h)
            } finally {
                tmp.delete()
            }
        }
    }

    /** AndroidSVG (todo §10.10); no file resolver is set, so no external resources are fetched. */
    override fun svg(file: File, gzip: Boolean, w: Int, h: Int): Thumb.Cover<ImageBitmap> {
        val svg = file.inputStream().buffered().use { raw ->
            val input = if (gzip) java.util.zip.GZIPInputStream(raw) else raw
            SVG.getFromInputStream(input)
        }
        // The size it asks for, else its view box; without either, a square.
        val box = svg.documentViewBox
        val sw = svg.documentWidth.takeIf { it > 0 } ?: box?.width() ?: 512f
        val sh = svg.documentHeight.takeIf { it > 0 } ?: box?.height() ?: 512f
        if (box == null) svg.setDocumentViewBox(0f, 0f, sw, sh)
        val scale = min(w / sw, h / sh)
        val bw = max(1, (sw * scale).roundToInt())
        val bh = max(1, (sh * scale).roundToInt())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        svg.renderToCanvas(Canvas(bmp), RenderOptions().viewPort(0f, 0f, bw.toFloat(), bh.toFloat()))
        return Thumb.Cover(Still(bmp.asImageBitmap(), sw.roundToInt(), sh.roundToInt()), "SVG", fit = true)
    }

    /** A picture from bytes (a cover inside a file), sampled down to about the tile. */
    override fun decodeBytes(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        val s = coverScale(o.outWidth, o.outHeight, w, h)
        var sample = 1
        while (o.outWidth / (sample * 2) >= o.outWidth * s && o.outHeight / (sample * 2) >= o.outHeight * s) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return Still(bmp.asImageBitmap(), o.outWidth, o.outHeight)
    }

    override fun onPaper(mask: ImageBitmap): Still<ImageBitmap> {
        val alpha = mask.asAndroidBitmap()
        val page = Bitmap.createBitmap(alpha.width, alpha.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(page)
        c.drawColor(PAPER)
        // An ALPHA_8 bitmap is drawn in the paint's colour.
        c.drawBitmap(alpha, 0f, 0f, Paint().apply { color = INK })
        return Still(page.asImageBitmap(), page.width, page.height)
    }

    private companion object {
        const val PAPER = 0xFFF6F2E9.toInt()
        const val INK = 0xFF2B2B2B.toInt()

        /** MediaStore answers fast or not at all (an uncached thumbnail is made synchronously). */
        private const val MEDIASTORE_MS = 1_500L
    }
}
/** Base APKs of bundles up to this size are copied out for their icon. */
private const val BUNDLE_BASE_MAX = 64L * 1024 * 1024
