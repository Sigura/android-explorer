package com.mediaviewer.data.thumbs

import com.mediaviewer.domain.model.FileEntry
import java.util.concurrent.ConcurrentHashMap

class Still<out I>(val image: I, val srcWidth: Int, val srcHeight: Int)

sealed interface Thumb<out I> {
    class Image<out I>(val still: Still<I>) : Thumb<I>

    /** 5 frames at 10/30/50/70/90 % (README §4.3). [complete] is false while only the first frame is known. */
    class Strip<out I>(
        val frames: List<I>,
        val srcWidth: Int,
        val srcHeight: Int,
        val durationMs: Long?,
        /** An animated image (GIF, animated WebP): the tile shows [badge] instead of a duration. */
        val gif: Boolean,
        val complete: Boolean,
        val badge: String = "GIF",
    ) : Thumb<I>

    /**
     * First lines of a text file (README §3.10): glyph coverage only (`ALPHA_8`), tinted by the tile.
     * [textPx] is the font size it was drawn with; a new system font size draws it again. [mono]: the
     * monospace font it was drawn with, compared by identity, or null.
     */
    class Text<out I>(val image: I, val textPx: Float, val mono: Any?) : Thumb<I>

    /**
     * The picture of a document, book, audio file or app (todo §1.0) and a [badge] (pages,
     * duration, the app's name, the format). [fit]: show it whole (book covers, icons); otherwise
     * it fills the tile from the top (a PDF page, album art).
     */
    class Cover<out I>(val still: Still<I>, val badge: String?, val fit: Boolean) : Thumb<I>

    /**
     * Folder collage (README §4.1): candidates chosen cheap-first, shown 4 at a time. [audioCount]:
     * audio files directly inside (counted during the same scan), for the tile's ▶ button (todo §3.2).
     */
    class Folder<I>(
        val candidates: List<FileEntry>,
        val itemCount: Int,
        val groups: ConcurrentHashMap<Int, List<Still<I>>>,
        val audioCount: Int = 0,
    ) : Thumb<I> {
        val groupCount: Int get() = (candidates.size + 3) / 4
    }
}
