package com.mediaviewer.data.pdf

import com.mediaviewer.domain.Box
import com.mediaviewer.domain.PageSize
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Why a PDF can't be shown (README §3.11). */
class PdfError(val kind: Kind, cause: Throwable? = null) : IOException(kind.text, cause) {
    enum class Kind(val text: String) {
        /** Encrypted; [PdfDocument.extended] says whether a password can be given on this device. */
        PASSWORD("This PDF is protected by a password"),
        WRONG_PASSWORD("Wrong password"),
        DAMAGED("This PDF is damaged or not a PDF"),
        EMPTY("This PDF has no pages"),
        /** The app closed while this file was being rendered ([PdfGuard]). */
        CRASHED("This PDF closed the app the last time it was opened"),
        TIMEOUT("This PDF takes too long to render"),
        TOO_LARGE("A page of this PDF is too large to show"),
    }
}

/** A link on a page: a web or mail address, or a page of the same file. Rectangles in page points. */
sealed class PdfLink(val bounds: List<Box>) {
    class Web(bounds: List<Box>, val uri: String) : PdfLink(bounds)
    class Page(bounds: List<Box>, val page: Int, val y: Float) : PdfLink(bounds)
}

/** Selected text and its rectangles in page points. */
class PdfSelection(val page: Int, val text: String, val bounds: List<Box>)

/** A point on a page, in page points. */
data class PagePoint(val x: Int, val y: Int)

/**
 * One open PDF (README §3.11): pages, and where [extended], text, search, selection and links.
 * Not thread-safe: the viewer makes every call on one thread. [B] is the platform's bitmap.
 */
interface PdfDocument<B> : Closeable {
    val path: String
    val pageCount: Int

    /** Text, search, selection and links work on this file. */
    val extended: Boolean

    /** Every page's size in points, read on first use (on the renderer's thread, like every call). */
    val sizes: List<PageSize>

    /**
     * Renders the part of page [page] that starts at ([left], [top]) px, at [scale] px per point,
     * into [bmp], on white.
     */
    fun render(page: Int, bmp: B, scale: Float, left: Float = 0f, top: Float = 0f)
    /** Matches of [query] on [page]: each match's rectangles in points. Empty where [extended] is false. */
    fun search(page: Int, query: String): List<List<Box>>
    fun links(page: Int): List<PdfLink>

    /** The text between two points of [page] (points; the same point = the word there); null when there is none. */
    fun select(page: Int, from: PagePoint, to: PagePoint): PdfSelection?

    /** All the text of [page], for *Copy page text*. */
    fun text(page: Int): String
}

/** Opens PDFs for the viewer. */
interface PdfRendering<B> {
    /** `PdfRendererPreV` and the extended `PdfRenderer` calls on Android: documents can be [PdfDocument.extended]. */
    val extendedSupported: Boolean

    /**
     * Opens [file]. Throws [PdfError]: [PdfError.Kind.PASSWORD] when it is encrypted ([password]
     * given: [PdfError.Kind.WRONG_PASSWORD]), [PdfError.Kind.EMPTY], [PdfError.Kind.CRASHED] for
     * a file that took the app down before, [PdfError.Kind.DAMAGED] for anything else.
     */
    fun open(file: File, password: String? = null): PdfDocument<B>
}
