package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.data.meta.MetaStorage
import com.mediaviewer.data.tags.FileSource
import com.mediaviewer.data.tags.MediaTags
import com.mediaviewer.data.thumbs.ApngAnim
import com.mediaviewer.data.thumbs.ApngFrame
import com.mediaviewer.data.thumbs.FrameOps
import com.mediaviewer.data.thumbs.GifCodec
import com.mediaviewer.data.thumbs.GifFormatException
import com.mediaviewer.data.thumbs.Still
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.data.thumbs.Thumb
import com.mediaviewer.data.thumbs.ThumbnailEngine
import com.mediaviewer.data.thumbs.ThumbnailSource.Companion.DECODE_MS
import com.mediaviewer.data.thumbs.WebpAnim
import com.mediaviewer.data.thumbs.WebpFrame
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.OtherKind
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.ParagraphBuilder
import org.jetbrains.skia.paragraph.ParagraphStyle
import org.jetbrains.skia.paragraph.TextStyle
import org.jetbrains.skia.svg.SVGDOM
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream
import javax.imageio.IIOException
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thumbnails on Linux: [ThumbnailEngine] with Skia, which Compose Desktop draws with. Stills, GIF,
 * animated WebP and APNG strips, SVG, text previews, covers inside documents and folder collages.
 * Video frames come from GStreamer ([GstFrames]), PDF pages from PDFBox ([PdfBoxFile]). Pictures
 * inside audio files and APK icons keep their icons.
 */
class DesktopThumbnails(meta: MetaStorage, errors: ErrorReporter) :
    ThumbnailEngine<Typeface>(meta, errors, FontMgr.default.matchFamilyStyle("monospace", FontStyle.NORMAL) ?: FontMgr.default.legacyMakeTypeface("", FontStyle.NORMAL)!!) {

    private val fonts = FontCollection().apply { setDefaultFontManager(FontMgr.default) }

    override fun decodeStill(path: String, w: Int, h: Int): Still<ImageBitmap> =
        decodeBytes(File(path).readBytes(), w, h) ?: throw IllegalStateException("unsupported image")

    override fun decodeRemote(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap> =
        decodeBytes(bytes, w, h) ?: throw IllegalStateException("unsupported thumbnail")

    override fun decodeBytes(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap>? {
        decodeSmaller(bytes, w, h)?.let { return it }
        val image = try {
            Image.makeFromEncoded(bytes)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return image.use { Still(scaled(it, w, h), it.width, it.height) }
    }

    /**
     * A JPEG read with only every n-th pixel kept (ImageIO subsampling; Skiko's Codec has no scaled decode), the
     * coarsest that still covers the tile, then turned as its EXIF orientation says: a 24 MP photo no longer takes
     * ~96 MB of pixels per decode. Null for other formats, JPEGs ImageIO can't read (CMYK), or when the picture is
     * within twice the tile's size.
     */
    private fun decodeSmaller(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap>? {
        val codec = try {
            Codec.makeFromData(Data.makeFromBytes(bytes))
        } catch (e: IllegalArgumentException) {
            return null
        }
        codec.use { c ->
            if (c.encodedImageFormat != EncodedImageFormat.JPEG) return null
            val origin = c.encodedOrigin
            val turned = origin in TURNED
            val shownW = if (turned) c.height else c.width
            val shownH = if (turned) c.width else c.height
            val scale = coverScale(shownW, shownH, w, h)
            if (scale > 0.5f) return null
            val pixels = jpegSubsampled(bytes, floor(1f / scale).toInt()) ?: return null
            Image.makeFromBitmap(pixels.toComposeImageBitmap().asSkiaBitmap()).use { decoded ->
                if (origin == EncodedOrigin.TOP_LEFT || origin == EncodedOrigin.UNUSED) return Still(scaled(decoded, w, h), shownW, shownH)
                return upright(decoded, origin).use { Still(scaled(it, w, h), shownW, shownH) }
            }
        }
    }

    private fun jpegSubsampled(bytes: ByteArray, step: Int): BufferedImage? {
        val input = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)) ?: return null
        try {
            val reader = ImageIO.getImageReadersByFormatName("jpeg").asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                val param = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
                return try {
                    reader.read(0, param)
                } catch (e: IIOException) {
                    null
                }
            } finally {
                reader.dispose()
            }
        } finally {
            input.close()
        }
    }

    /** [image] as shown: each EXIF orientation mapped from the stored pixels (x, y) of a W×H picture. */
    private fun upright(image: Image, origin: EncodedOrigin): Image {
        val w = image.width.toFloat()
        val h = image.height.toFloat()
        val m = when (origin) {
            EncodedOrigin.TOP_RIGHT -> Matrix33(-1f, 0f, w, 0f, 1f, 0f, 0f, 0f, 1f)
            EncodedOrigin.BOTTOM_RIGHT -> Matrix33(-1f, 0f, w, 0f, -1f, h, 0f, 0f, 1f)
            EncodedOrigin.BOTTOM_LEFT -> Matrix33(1f, 0f, 0f, 0f, -1f, h, 0f, 0f, 1f)
            EncodedOrigin.LEFT_TOP -> Matrix33(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
            EncodedOrigin.RIGHT_TOP -> Matrix33(0f, -1f, h, 1f, 0f, 0f, 0f, 0f, 1f)
            EncodedOrigin.RIGHT_BOTTOM -> Matrix33(0f, -1f, h, -1f, 0f, w, 0f, 0f, 1f)
            EncodedOrigin.LEFT_BOTTOM -> Matrix33(0f, 1f, 0f, -1f, 0f, w, 0f, 0f, 1f)
            EncodedOrigin.TOP_LEFT, EncodedOrigin.UNUSED -> Matrix33.IDENTITY
        }
        val turned = origin in TURNED
        val dw = if (turned) image.height else image.width
        val dh = if (turned) image.width else image.height
        return Surface.makeRasterN32Premul(dw, dh).use { surface ->
            surface.canvas.concat(m)
            surface.canvas.drawImage(image, 0f, 0f)
            surface.makeImageSnapshot()
        }
    }

    /** [image] scaled to cover the tile ([coverScale]). */
    private fun scaled(image: Image, w: Int, h: Int): ImageBitmap {
        val s = coverScale(image.width, image.height, w, h)
        val dw = max(1, (image.width * s).roundToInt())
        val dh = max(1, (image.height * s).roundToInt())
        return Surface.makeRasterN32Premul(dw, dh).use { surface ->
            surface.canvas.drawImageRect(image, Rect.makeWH(dw.toFloat(), dh.toFloat()))
            surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
    }

    override fun gifFrames(file: File, targets: IntArray, w: Int, h: Int): List<Triple<ImageBitmap, Int, Int>> {
        val out = ArrayList<Triple<ImageBitmap, Int, Int>>()
        GifCodec.decodeFrames(file, targets, { Thread.currentThread().isInterrupted }) { _, canvas, cw, ch ->
            argbImage(canvas, cw, ch).use { out.add(Triple(scaled(it, w, h), cw, ch)) }
        }
        if (out.isEmpty()) throw GifFormatException("no frames decoded")
        return out
    }

    /** An image of `0xAARRGGBB` pixels, unpremultiplied (GifCodec's canvas). */
    private fun argbImage(pixels: IntArray, width: Int, height: Int): Image {
        val bytes = ByteArray(pixels.size * 4)
        for (i in pixels.indices) {
            val p = pixels[i]
            bytes[i * 4] = (p and 0xFF).toByte()
            bytes[i * 4 + 1] = (p shr 8 and 0xFF).toByte()
            bytes[i * 4 + 2] = (p shr 16 and 0xFF).toByte()
            bytes[i * 4 + 3] = (p ushr 24).toByte()
        }
        return Image.makeRaster(ImageInfo.makeN32(width, height, ColorAlphaType.UNPREMUL), bytes, width * 4)
    }

    /** One full-size canvas that animation frames are composited on. */
    internal class FrameCanvas(val width: Int, val height: Int) : AutoCloseable {
        val bitmap = Bitmap().apply { allocN32Pixels(this@FrameCanvas.width, this@FrameCanvas.height) }
        val canvas = Canvas(bitmap)
        private val replace = Paint().apply { blendMode = BlendMode.SRC }
        private val erase = Paint().apply { blendMode = BlendMode.CLEAR }
        private var backup: Image? = null

        fun reset() {
            canvas.clear(Color.TRANSPARENT)
        }

        fun clear(x: Int, y: Int, w: Int, h: Int) {
            canvas.drawRect(Rect.makeXYWH(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat()), erase)
        }

        fun draw(encoded: ByteArray, x: Int, y: Int, replacePixels: Boolean, what: String) {
            val frame = try {
                Image.makeFromEncoded(encoded)
            } catch (e: IllegalArgumentException) {
                throw IOException("$what can't be decoded")
            }
            frame.use { canvas.drawImage(it, x.toFloat(), y.toFloat(), if (replacePixels) replace else null) }
        }

        fun save() {
            backup?.close()
            backup = Image.makeFromBitmap(bitmap.makeClone())
        }

        fun restore() {
            backup?.let { canvas.drawImage(it, 0f, 0f, replace) }
        }

        fun snapshot(): Image = Image.makeFromBitmap(bitmap)

        /** `0xAARRGGBB`, not premultiplied: the canvas's premultiplied N32 (BGRA) bytes converted. */
        fun pixels(): IntArray {
            val bytes = bitmap.readPixels() ?: throw IOException("can't read the canvas")
            val out = IntArray(width * height)
            for (i in out.indices) {
                val a = bytes[i * 4 + 3].toInt() and 0xFF
                fun un(c: Byte) = if (a == 0) 0 else ((c.toInt() and 0xFF) * 255 + a / 2) / a
                out[i] = (a shl 24) or (un(bytes[i * 4 + 2]) shl 16) or (un(bytes[i * 4 + 1]) shl 8) or un(bytes[i * 4])
            }
            return out
        }

        override fun close() {
            backup?.close()
            canvas.close()
            bitmap.close()
        }
    }

    override fun webpFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap> = RandomAccessFile(file, "r").use { raf ->
        val info = WebpAnim.scan(raf) ?: throw IOException("not an animated WebP")
        val out = ArrayList<ImageBitmap>()
        FrameCanvas(info.width, info.height).use { fc ->
            var shown: WebpFrame? = null
            for (step in WebpAnim.plan(WebpAnim.keyFrames(info), targets)) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val fr = info.frames[step.index]
                val prev = shown
                if (step.reset) fc.reset() else if (prev != null && prev.disposeToBackground) fc.clear(prev.x, prev.y, prev.width, prev.height)
                fc.draw(WebpAnim.standalone(raf, fr), fr.x, fr.y, replacePixels = !fr.blend, what = "frame ${step.index}")
                shown = fr
                if (step.emit) fc.snapshot().use { out.add(scaled(it, w, h)) }
            }
        }
        if (out.isEmpty()) throw IOException("no frames decoded")
        out
    }

    override fun apngFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap> = FileSource(file).use { src ->
        val info = ApngAnim.scan(src) ?: throw IOException("not an APNG")
        val out = ArrayList<ImageBitmap>()
        FrameCanvas(info.width, info.height).use { fc ->
            ApngAnim.render(info, targets, object : FrameOps {
                override fun reset() = fc.reset()

                override fun clear(x: Int, y: Int, w: Int, h: Int) = fc.clear(x, y, w, h)

                override fun save() = fc.save()

                override fun restore() = fc.restore()

                override fun draw(index: Int, frame: ApngFrame, replace: Boolean) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    fc.draw(ApngAnim.standalone(src, info, frame), frame.x, frame.y, replace, "frame $index")
                }

                override fun emit(index: Int) {
                    fc.snapshot().use { out.add(scaled(it, w, h)) }
                }
            })
        }
        if (out.isEmpty()) throw IOException("no frames decoded")
        out
    }

    override suspend fun videoMeta(entry: FileEntry): MediaMeta {
        if (!GstRuntime.available) return MediaMeta(0, 0, 0, 0)
        meta.get(entry.path, entry.size, entry.mtime)?.let { return it }
        return watchdog(SCAN_MS) {
            // An audio file has no frame to wait for: only its length, which the book bar needs.
            if (entry.other == OtherKind.AUDIO) MediaMeta(0, 0, 0, GstAudio.durationOf(File(entry.path)))
            else GstFrames(File(entry.path), 64, 64).use { it.meta }
        }.also { meta.put(entry.path, entry.size, entry.mtime, it) }
    }

    /** Without GStreamer the tile keeps its icon. Frames are key frames, so nearby fractions can repeat: those are skipped. */
    override suspend fun video(entry: FileEntry, w: Int, h: Int, firstOnly: Boolean, emit: suspend (Thumb<ImageBitmap>) -> Unit) {
        if (!GstRuntime.available) return
        val strip = watchdog(if (firstOnly) DECODE_MS else DECODE_MS * 3) {
            GstFrames(File(entry.path), w, h).use { g ->
                val m = g.meta
                meta.put(entry.path, entry.size, entry.mtime, m)
                val fractions = if (firstOnly) floatArrayOf(0f) else FRACTIONS
                val frames = ArrayList<Image>()
                for (f in fractions) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val image = g.frameAt((m.durationMs * f).toLong()) ?: continue
                    if (frames.lastOrNull()?.let(image::samePixels) != true) frames.add(image)
                }
                if (frames.isEmpty()) throw IOException("no video frames")
                Thumb.Strip(frames.map { it.toComposeImageBitmap() }, m.width, m.height, m.durationMs, gif = false, complete = !firstOnly)
            }
        }
        emit(cachePut(entry, w, strip))
    }

    override fun videoStill(path: String, w: Int, h: Int): Still<ImageBitmap> {
        if (!GstRuntime.available) throw IllegalStateException("GStreamer isn't installed")
        return GstFrames(File(path), w, h).use { g ->
            val image = g.frameAt(g.meta.durationMs / 10) ?: g.frameAt(0)!!
            Still(image.toComposeImageBitmap(), g.meta.width, g.meta.height)
        }
    }

    override fun renderText(text: String, truncated: Boolean, width: Int, height: Int, textPx: Float, padPx: Int, mono: Typeface?, markdown: Boolean): ImageBitmap? {
        val lineH = textPx * LINE_HEIGHT
        val innerW = width - 2 * padPx
        val innerH = height - 2 * padPx
        val maxLines = floor(innerH / lineH).toInt()
        if (maxLines < MIN_LINES || innerW <= textPx * 4) return null
        val lines = TextDecode.lines(text, maxLines, truncated)
        if (lines.isEmpty()) return null
        return Surface.makeRasterN32Premul(width, height).use { surface ->
            val canvas = surface.canvas
            canvas.clipRect(Rect.makeLTRB(padPx.toFloat(), padPx.toFloat(), (width - padPx).toFloat(), (height - padPx).toFloat()))
            if (mono != null) {
                // Code and logs: one line per line, the end cut off at the edge, never wrapped.
                val font = org.jetbrains.skia.Font(mono, textPx)
                val paint = Paint().apply { color = Color.BLACK }
                val m = font.metrics
                val baseline = (lineH - (m.descent - m.ascent)) / 2 - m.ascent
                lines.forEachIndexed { i, line -> canvas.drawString(line, padPx.toFloat(), padPx + i * lineH + baseline, font, paint) }
            } else {
                // Prose: soft-wrapped; only lines that fit completely are drawn.
                val style = ParagraphStyle().apply { maxLinesCount = maxLines }
                val plain = TextStyle().apply {
                    fontSize = textPx
                    this.height = LINE_HEIGHT
                    color = Color.BLACK
                }
                val bold = TextStyle().apply {
                    fontSize = textPx
                    this.height = LINE_HEIGHT
                    color = Color.BLACK
                    fontStyle = FontStyle.BOLD
                }
                val p = ParagraphBuilder(style, fonts).use { b ->
                    lines.forEachIndexed { i, line ->
                        val heading = markdown && line.startsWith("#")
                        b.pushStyle(if (heading) bold else plain)
                        b.addText((if (i > 0) "\n" else "") + if (heading) line.trimStart('#').trimStart() else line)
                        b.popStyle()
                    }
                    b.build()
                }
                p.use {
                    it.layout(innerW.toFloat())
                    val bottoms = it.lineMetrics.map { lm -> (lm.baseline + lm.descent).toFloat() }
                    val shown = bottoms.indexOfLast { b -> ceil(b) <= innerH } + 1
                    if (shown == 0) return null
                    canvas.save()
                    canvas.translate(padPx.toFloat(), padPx.toFloat())
                    canvas.clipRect(Rect.makeWH(innerW.toFloat(), bottoms[shown - 1]))
                    it.paint(canvas, 0f, 0f)
                    canvas.restore()
                }
            }
            surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
    }

    override fun renderFont(file: File, sample: String, width: Int, height: Int, padPx: Int): ImageBitmap? {
        val face = FontMgr.default.makeFromFile(file.path) ?: return null
        val innerW = width - 2 * padPx
        val innerH = height - 2 * padPx
        if (innerW <= 0 || innerH <= 0) return null
        return face.use {
            val font = org.jetbrains.skia.Font(it, 100f)
            val measured = font.measureTextWidth(sample)
            if (measured <= 0f) return null
            font.size = min(100f * innerW / measured, innerH * 0.45f)
            val m = font.metrics
            val x = (width - font.measureTextWidth(sample)) / 2
            val baseline = (height - (m.descent - m.ascent)) / 2 - m.ascent
            Surface.makeRasterN32Premul(width, height).use { surface ->
                surface.canvas.drawString(sample, x, baseline, font, Paint().apply { color = Color.BLACK })
                surface.makeImageSnapshot().use { snap -> snap.toComposeImageBitmap() }
            }
        }
    }

    override fun pdf(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap> {
        val (bmp, size, pages) = PdfBoxFile.firstPage(File(path), w, h)
        return Thumb.Cover(Still(bmp.toComposeImageBitmap(), size.width, size.height), "$pages p.", fit = false)
    }

    override fun audioArt(path: String): Pair<ByteArray?, Long> {
        val file = File(path)
        return MediaTags.tags(file).picture to (if (GstRuntime.available) GstAudio.durationOf(file) else 0L)
    }

    // APK icons need Android's package parser: the tile keeps its icon.
    override fun apk(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>? = null

    override fun svg(file: File, gzip: Boolean, w: Int, h: Int): Thumb.Cover<ImageBitmap>? {
        val bytes = file.inputStream().buffered().use { raw -> (if (gzip) GZIPInputStream(raw) else raw).readBytes() }
        val dom = SVGDOM(Data.makeFromBytes(bytes))
        return dom.use {
            val root = it.root ?: return null
            // The size it asks for, else its view box; without either, a square.
            val box = root.viewBox
            val sw = root.width.value.takeIf { v -> v > 0 } ?: box?.width ?: 512f
            val sh = root.height.value.takeIf { v -> v > 0 } ?: box?.height ?: 512f
            val scale = min(w / sw, h / sh)
            val bw = max(1, (sw * scale).roundToInt())
            val bh = max(1, (sh * scale).roundToInt())
            it.setContainerSize(bw.toFloat(), bh.toFloat())
            val image = Surface.makeRasterN32Premul(bw, bh).use { surface ->
                if (box == null) surface.canvas.scale(scale, scale)
                it.render(surface.canvas)
                surface.makeImageSnapshot().use { snap -> snap.toComposeImageBitmap() }
            }
            Thumb.Cover(Still(image, sw.roundToInt(), sh.roundToInt()), "SVG", fit = true)
        }
    }

    override fun onPaper(mask: ImageBitmap): Still<ImageBitmap> {
        val alpha = mask.asSkiaBitmap()
        val image = Surface.makeRasterN32Premul(alpha.width, alpha.height).use { surface ->
            surface.canvas.clear(PAPER)
            Image.makeFromBitmap(alpha).use { a ->
                surface.canvas.drawImage(a, 0f, 0f, Paint().apply { colorFilter = ColorFilter.makeBlend(INK, BlendMode.SRC_IN) })
            }
            surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
        return Still(image, alpha.width, alpha.height)
    }

    private companion object {
        const val MIN_LINES = 3
        const val LINE_HEIGHT = 1.2f
        const val PAPER = 0xFFF6F2E9.toInt()
        const val INK = 0xFF2B2B2B.toInt()
    }
}

private fun Image.samePixels(other: Image): Boolean =
    width == other.width && height == other.height && readPixelsBytes().contentEquals(other.readPixelsBytes())

private fun Image.readPixelsBytes(): ByteArray = Bitmap.makeFromImage(this).use { it.readPixels() ?: ByteArray(0) }

/** EXIF orientations that swap width and height. */
private val TURNED = setOf(EncodedOrigin.LEFT_TOP, EncodedOrigin.RIGHT_TOP, EncodedOrigin.RIGHT_BOTTOM, EncodedOrigin.LEFT_BOTTOM)
