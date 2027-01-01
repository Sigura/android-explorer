package com.mediaviewer.data.thumbs

import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import kotlinx.coroutines.flow.Flow
import java.nio.charset.Charset

/**
 * Thumbnail scheduler and cache (README §2, rules 3–6, and §2.1 watchdogs): the tiles ask for visible
 * thumbnails and cancel when a tile leaves the screen. [I] is the platform's image, [F] its font.
 */
interface ThumbnailSource<I, F> {
    var largeGifBytes: Long

    /** Text previews (README §3.10): font size and padding in px, set by the folder view. */
    var textPx: Float
    var textPadPx: Int

    /** Font of monospace text previews (todo §10.9); a new one draws them again. */
    var monoTypeface: F

    /** Text files without a detectable encoding (setting "Text files without encoding"). */
    var legacyCharset: Charset

    /** A file whose content isn't what its extension says, with the type its first bytes give (todo §14.13). */
    var onRetype: ((FileEntry) -> Unit)?

    /** Settings → Performance ([HeavyWork]); a missing entry is [HeavyMode.AUTO]. */
    var heavyModes: Map<Heavy, HeavyMode>

    /** Whether [heavy] runs for the file of [size] bytes at [path]: its mode, then the read speed of its drive or host. */
    fun allows(heavy: Heavy, path: String, size: Long = 0): Boolean

    /** Any cached thumbnail, also one decoded for a smaller tile; it is shown while a sharper one loads. */
    fun cached(path: String): Thumb<I>?
    fun failure(path: String): Boolean?

    /**
     * A cached thumbnail that is good enough for this request: a first-frame strip only satisfies
     * [firstOnly], or a large GIF that the user hasn't asked to animate yet ([full]).
     */
    fun usable(entry: FileEntry, width: Int, full: Boolean, firstOnly: Boolean): Thumb<I>?

    /** Opening a file manually retries it (README §2.1). */
    fun clearFailure(path: String)

    /** Suspends until a timed-out [path] may be tried again. The caller then calls [load] again. */
    suspend fun awaitRetry(path: String)

    /** A file saved in the editor (todo §6.4): its preview is drawn again from the new content. */
    fun forget(path: String)

    /** Grow the cache when more tiles are on screen (README §2, rule 6). */
    fun ensureCapacity(visibleTiles: Int)
    fun clearMemory()

    /**
     * Thumbnail for [entry], emitted progressively (first frame, then the full strip).
     * @param full for large GIFs: run the full frame pass (the user hovered or swiped the tile).
     * @param firstOnly GIFs and videos: stop after the first frame (the folder is still being listed).
     */
    fun load(entry: FileEntry, width: Int, height: Int, full: Boolean = false, firstOnly: Boolean = false): Flow<Thumb<I>>

    /** GIF block scan, cached per path + size + mtime. */
    suspend fun gifMeta(entry: FileEntry): MediaMeta

    /** A PNG's chunk scan, cached like [gifMeta]; null for a still PNG. */
    suspend fun apngMeta(entry: FileEntry): MediaMeta?

    /** Also an audio file's duration, for the player's book total (todo §4.3). */
    suspend fun videoMeta(entry: FileEntry): MediaMeta

    /** Decodes the previews of one group of 4 (scrubbing moves through the groups). */
    suspend fun loadFolderGroup(t: Thumb.Folder<I>, group: Int, w: Int, h: Int): List<Still<I>>

    /** What [load] throws when a file can't be decoded; [timedOut]: its watchdog ran out, so it may be retried. */
    class DecodeFailed(val timedOut: Boolean) : Exception()

    companion object {
        const val DECODE_MS = 5_000L

        /** WebP and PNG files may be animated (todo §10.2, §10.10): the tile takes the strip path and finds out. */
        fun mayAnimate(entry: FileEntry) = entry.type == MediaType.IMAGE && FileTypes.extension(entry.name).let { it == "webp" || it == "png" || it == "apng" }

        /** A PNG that may be an APNG (todo §10.10). */
        fun mayBeApng(entry: FileEntry) = entry.type == MediaType.IMAGE && FileTypes.extension(entry.name).let { it == "png" || it == "apng" }
    }
}
