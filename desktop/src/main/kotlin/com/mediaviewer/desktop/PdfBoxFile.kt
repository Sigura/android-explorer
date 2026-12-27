package com.mediaviewer.desktop

import com.mediaviewer.data.pdf.PagePoint
import com.mediaviewer.data.pdf.PdfDocument
import com.mediaviewer.data.pdf.PdfError
import com.mediaviewer.data.pdf.PdfLink
import com.mediaviewer.data.pdf.PdfRendering
import com.mediaviewer.data.pdf.PdfSelection
import com.mediaviewer.domain.Box
import com.mediaviewer.domain.PageSize
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One open PDF on Linux (README §3.11), through Apache PDFBox: pages, passwords, and text, search,
 * selection and links on every file. Pure Java, so a broken file throws or times out instead of
 * taking the process down, and `PdfGuard` isn't needed. Not thread-safe: the viewer makes every
 * call on one thread.
 */
class PdfBoxFile private constructor(override val path: String, private val doc: PDDocument) : PdfDocument<BufferedImage> {
    private val renderer = PDFRenderer(doc)
    private val texts = object : LinkedHashMap<Int, PageText>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageText>?) = size > TEXT_PAGES
    }

    override val pageCount: Int = doc.numberOfPages
    override val extended: Boolean get() = true

    override val sizes: List<PageSize> by lazy { List(pageCount) { size(it) } }

    fun size(page: Int): PageSize {
        val p = doc.getPage(page)
        val box = p.cropBox
        val turned = p.rotation.mod(180) == 90
        val w = max(1, (if (turned) box.height else box.width).roundToInt())
        val h = max(1, (if (turned) box.width else box.height).roundToInt())
        return PageSize(w, h)
    }

    override fun render(page: Int, bmp: BufferedImage, scale: Float, left: Float, top: Float) {
        val g = bmp.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, bmp.width, bmp.height)
            // PDFBox clears the page with the background colour, black by default.
            g.background = Color.WHITE
            g.translate(-left.toDouble(), -top.toDouble())
            renderer.renderPageToGraphics(page, g, scale)
        } finally {
            g.dispose()
        }
    }

    override fun search(page: Int, query: String): List<List<Box>> {
        if (query.isBlank()) return emptyList()
        val t = text(page, cached = true)
        val hay = t.lower
        val needle = lower(query)
        val out = ArrayList<List<Box>>()
        var at = hay.indexOf(needle)
        while (at >= 0) {
            out += t.rects(at, at + needle.length)
            at = hay.indexOf(needle, at + needle.length)
        }
        return out
    }

    override fun links(page: Int): List<PdfLink> {
        val p = doc.getPage(page)
        val out = ArrayList<PdfLink>()
        for (a in p.annotations) {
            if (a !is PDAnnotationLink) continue
            val bounds = listOf(viewRect(p, a.rectangle ?: continue))
            when (val action = a.action) {
                is PDActionURI -> action.uri?.let { out += PdfLink.Web(bounds, it) }
                is PDActionGoTo -> pageLink(bounds, action.destination)?.let { out += it }
                null -> pageLink(bounds, a.destination)?.let { out += it }
                else -> Unit
            }
        }
        return out
    }

    private fun pageLink(bounds: List<Box>, d: PDDestination?): PdfLink? {
        val dest = when (d) {
            is PDPageDestination -> d
            is PDNamedDestination -> doc.documentCatalog.findNamedDestinationPage(d)
            else -> null
        } ?: return null
        val index = dest.retrievePageNumber().takeIf { it in 0 until pageCount } ?: return null
        val top = when (dest) {
            is PDPageXYZDestination -> dest.top
            is PDPageFitWidthDestination -> dest.top
            is PDPageFitRectangleDestination -> dest.top
            else -> -1
        }
        val target = doc.getPage(index)
        val y = if (top < 0) 0f else viewPoint(target, target.cropBox.lowerLeftX, top.toFloat()).second
        return PdfLink.Page(bounds, index, max(0f, y))
    }

    override fun select(page: Int, from: PagePoint, to: PagePoint): PdfSelection? {
        val t = text(page, cached = true)
        val a = t.nearest(from.x.toFloat(), from.y.toFloat()) ?: return null
        val (start, end) = if (from == to) {
            t.wordAt(a) ?: return null
        } else {
            val b = t.nearest(to.x.toFloat(), to.y.toFloat()) ?: return null
            min(a, b) to max(a, b) + 1
        }
        val s = t.chars.substring(start, end).trim()
        if (s.isEmpty()) return null
        return PdfSelection(page, s, t.rects(start, end))
    }

    override fun text(page: Int): String = text(page, cached = false).chars.trim()

    private fun text(page: Int, cached: Boolean): PageText {
        texts[page]?.let { return it }
        val t = PageStripper().read(doc, page)
        if (cached) texts[page] = t
        return t
    }

    override fun close() = doc.close()

    companion object : PdfRendering<BufferedImage> {
        private const val TEXT_PAGES = 64

        override val extendedSupported: Boolean get() = true

        override fun open(file: File, password: String?): PdfBoxFile {
            val doc = try {
                // Large streams go to temporary files, not the heap.
                Loader.loadPDF(file, password ?: "", null, null, IOUtils.createTempFileOnlyStreamCache())
            } catch (e: InvalidPasswordException) {
                throw PdfError(if (password != null) PdfError.Kind.WRONG_PASSWORD else PdfError.Kind.PASSWORD, e)
            } catch (e: IOException) {
                throw PdfError(PdfError.Kind.DAMAGED, e)
            } catch (e: RuntimeException) {
                throw PdfError(PdfError.Kind.DAMAGED, e)
            }
            if (doc.numberOfPages <= 0) {
                doc.close()
                throw PdfError(PdfError.Kind.EMPTY)
            }
            return PdfBoxFile(file.path, doc)
        }

        /**
         * A tile's picture: page 1 on white, filling [w] from the top, at most [h] tall, with its
         * size in points and the page count. Blocking: the caller runs it under its watchdog.
         */
        fun firstPage(file: File, w: Int, h: Int): Triple<BufferedImage, PageSize, Int> = open(file).use { pdf ->
            val size = pdf.size(0)
            val scale = w.toFloat() / max(1, size.width)
            val bmp = BufferedImage(max(1, w), max(1, min(h, (size.height * scale).roundToInt())), BufferedImage.TYPE_INT_ARGB)
            pdf.render(0, bmp, scale)
            Triple(bmp, size, pdf.pageCount)
        }

        /** Lower case char by char, so indices stay those of the page's text. */
        private fun lower(s: String): String = buildString(s.length) { for (c in s) append(c.lowercaseChar()) }

        /** A rectangle in PDF user space as a rectangle in points from the shown page's top left (crop box, rotation). */
        private fun viewRect(p: PDPage, r: PDRectangle): Box {
            val (x0, y0) = viewPoint(p, r.lowerLeftX, r.lowerLeftY)
            val (x1, y1) = viewPoint(p, r.upperRightX, r.upperRightY)
            return Box(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
        }

        private fun viewPoint(p: PDPage, x: Float, y: Float): Pair<Float, Float> {
            val box = p.cropBox
            val u = x - box.lowerLeftX
            val v = y - box.lowerLeftY
            return when (p.rotation.mod(360)) {
                90 -> v to u
                180 -> box.width - u to v
                270 -> box.height - v to box.width - u
                else -> u to box.height - v
            }
        }
    }
}

/** A page's text in reading order, each char with its rectangle in points (null for the spaces and line breaks between words). */
private class PageText(val chars: String, val boxes: List<Box?>) {
    val lower: String = buildString(chars.length) { for (c in chars) append(c.lowercaseChar()) }

    /** The rectangles of chars [start] until [end], one per line. */
    fun rects(start: Int, end: Int): List<Box> {
        val out = ArrayList<Box>()
        var cur: Box? = null
        for (i in start until min(end, boxes.size)) {
            val b = boxes[i] ?: continue
            val c = cur
            cur = if (c != null && sameLine(c, b)) Box(min(c.left, b.left), min(c.top, b.top), max(c.right, b.right), max(c.bottom, b.bottom)) else {
                c?.let(out::add)
                b
            }
        }
        cur?.let(out::add)
        return out
    }

    private fun sameLine(a: Box, b: Box): Boolean {
        val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        return overlap > 0.5f * min(a.height, b.height) && b.left >= a.left - 1f
    }

    /** The char at ([x], [y]), else the closest one; null on a page without text. */
    fun nearest(x: Float, y: Float): Int? {
        var best = -1
        var bestD = Float.MAX_VALUE
        for ((i, b) in boxes.withIndex()) {
            if (b == null) continue
            if (b.contains(x, y)) return i
            val dx = if (x < b.left) b.left - x else if (x > b.right) x - b.right else 0f
            val dy = if (y < b.top) b.top - y else if (y > b.bottom) y - b.bottom else 0f
            // A line counts more than a column: the end of the line beside the point wins over the line below.
            val d = dx + dy * 4
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best.takeIf { it >= 0 }
    }

    /** The word around char [i]: start inclusive, end exclusive. */
    fun wordAt(i: Int): Pair<Int, Int>? {
        if (!chars[i].isLetterOrDigit()) return if (chars[i].isWhitespace()) null else i to i + 1
        var s = i
        var e = i + 1
        while (s > 0 && chars[s - 1].isLetterOrDigit()) s--
        while (e < chars.length && chars[e].isLetterOrDigit()) e++
        return s to e
    }
}

/** PDFBox's text stripper, keeping each char's rectangle instead of writing the text out. */
private class PageStripper : PDFTextStripper() {
    private val chars = StringBuilder()
    private val boxes = ArrayList<Box?>()

    init {
        sortByPosition = true
    }

    fun read(doc: PDDocument, page: Int): PageText {
        startPage = page + 1
        endPage = page + 1
        getText(doc)
        return PageText(chars.toString(), boxes)
    }

    override fun writeString(text: String, textPositions: List<TextPosition>) {
        for (tp in textPositions) {
            val h = tp.heightDir.takeIf { it > 0f } ?: tp.fontSizeInPt
            val box = Box(tp.xDirAdj, tp.yDirAdj - h, tp.xDirAdj + abs(tp.widthDirAdj), tp.yDirAdj + h * DESCENT)
            for (c in tp.unicode) {
                chars.append(c)
                boxes += box
            }
        }
    }

    override fun writeWordSeparator() = gap(' ')
    override fun writeLineSeparator() = gap('\n')
    override fun writeParagraphEnd() = gap('\n')

    private fun gap(c: Char) {
        if (chars.isNotEmpty() && chars.last() != c && !chars.last().isWhitespace()) {
            chars.append(c)
            boxes += null
        }
    }

    private companion object {
        /** How far below the baseline a char's rectangle goes, as a share of its height. */
        const val DESCENT = 0.25f
    }
}
