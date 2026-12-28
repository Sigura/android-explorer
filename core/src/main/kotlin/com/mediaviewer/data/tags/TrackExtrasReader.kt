package com.mediaviewer.data.tags

import com.mediaviewer.data.abandonable
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.history.BookFolder
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.Chapter
import com.mediaviewer.domain.Chapters
import com.mediaviewer.domain.Companions
import com.mediaviewer.domain.CueSheet
import com.mediaviewer.domain.Lyrics
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import java.io.File
import java.nio.charset.Charset
import java.util.Locale

/**
 * Reads a file's [TrackExtras] on IO: chapters (embedded, else a `.cue` sheet in the folder),
 * lyrics or subtitles (a companion `.lrc` / `.srt` / `.vtt`, else embedded lyrics, else a video's
 * own subtitle track), the title tag and the cover (embedded picture, else the image named like
 * the file, else for videos a frame at 10 %, else the folder's cover image). Each slow step runs
 * under a watchdog (a stuck USB drive) and gives nothing on failure. Files on a camera or phone
 * are read through the device (todo §13.3).
 */
class TrackExtrasReader<C : Any>(private val pictures: TrackPictures<C>) {
    suspend fun load(path: String, durationMs: Long, legacyCharset: Charset): TrackExtras<C> {
        if (MtpPaths.isMtp(path)) return loadDevice(path, durationMs, legacyCharset)
        val file = File(path)
        val names = abandonable(READ_MS) { file.parentFile?.list()?.filterNot(FolderScanner::isHidden) } ?: emptyList()
        val place = LocalPlace(file, names)
        val chapters = abandonable(READ_MS) { chaptersOf(place, durationMs, legacyCharset) } ?: emptyList()
        val lyrics = abandonable(READ_MS) { lyricsOf(place, chapters, legacyCharset) }
        val tags = abandonable(READ_MS) { pictures.tags(file, COVER_PX, frame = false) }
        val cover = coverOf(file, place, COVER_PX, tags)
        return TrackExtras(path, chapters, lyrics, titleOf(tags?.title, file.name), cover)
    }

    /**
     * A file on a camera or phone (todo §13.3): its chapters, lyrics, title and picture through
     * partial reads ([BookFolder.Device.source]); `.cue`, `.lrc` and cover images from the
     * device's listing, copied through the mirror. No video frame: that would need the whole file.
     */
    private suspend fun loadDevice(path: String, durationMs: Long, legacyCharset: Charset): TrackExtras<C> {
        val place = devicePlace(path) ?: return TrackExtras(path, emptyList(), null, null, null)
        val chapters = abandonable(READ_MS) { chaptersOf(place, durationMs, legacyCharset) } ?: emptyList()
        val lyrics = abandonable(READ_MS) { lyricsOf(place, chapters, legacyCharset) }
        val tags = abandonable(READ_MS) { place.read { MediaTags.tags(it) } }
        val cover = deviceCover(place, tags, COVER_PX)
        return TrackExtras(path, chapters, lyrics, titleOf(tags?.title, place.name), cover)
    }

    private fun titleOf(tag: String?, name: String): String? =
        tag?.trim()?.takeIf { it.isNotEmpty() && it != name.substringBeforeLast('.') && it != name }

    private fun isVideo(name: String) = FileTypes.byExtension(name)?.type == MediaType.VIDEO

    /**
     * The cover of [file] at about [px]: its embedded picture, the image named like it (`yt-dlp`
     * thumbnails), a frame at 10 % for videos (todo §3.6), then the folder's cover image.
     */
    private suspend fun coverOf(file: File, place: Place, px: Int, read: TrackTags<C>? = null): C? {
        (read ?: abandonable(READ_MS) { pictures.tags(file, px, frame = false) })?.cover?.let { return it }
        ownCover(place, px)?.let { return it }
        if (isVideo(file.name)) abandonable(READ_MS) { pictures.tags(file, px, frame = true) }?.cover?.let { return it }
        return abandonable(READ_MS) { folderCover(place, px) }
    }

    private suspend fun deviceCover(place: Place, tags: FileTags?, px: Int): C? {
        tags?.picture?.let { b -> abandonable(READ_MS) { pictures.decode(b, px) } }?.let { return it }
        ownCover(place, px)?.let { return it }
        return abandonable(READ_MS) { folderCover(place, px) }
    }

    /** The image named like the file. */
    private suspend fun ownCover(place: Place, px: Int): C? {
        val base = place.name.substringBeforeLast('.').lowercase()
        val own = Companions.coverFor(place.names.filter { it.substringBeforeLast('.').lowercase() == base }, place.name) ?: return null
        return abandonable(READ_MS) { place.neighbour(own)?.let { pictures.decode(it, px) } }
    }

    /**
     * A small cover for a book card (*Continue listening*, todo §3.4) and the notification: [path]'s
     * own picture, else the folder's cover image, decoded at about [px]. Null when there is none.
     */
    suspend fun cover(path: String, px: Int): C? {
        if (MtpPaths.isMtp(path)) {
            val place = devicePlace(path) ?: return null
            return deviceCover(place, abandonable(READ_MS) { place.read { MediaTags.tags(it) } }, px)
        }
        val file = File(path)
        val names = abandonable(READ_MS) { file.parentFile?.list()?.filterNot(FolderScanner::isHidden) } ?: emptyList()
        return coverOf(file, LocalPlace(file, names), px)
    }

    private suspend fun devicePlace(path: String): DevicePlace? {
        val device = BookFolder.device ?: return null
        val folder = BookFolder.parentOf(path) ?: return null
        val listing = abandonable(READ_MS) { device.list(folder) } ?: return null
        return DevicePlace(path, listing, device)
    }

    private fun chaptersOf(place: Place, durationMs: Long, legacyCharset: Charset): List<Chapter> {
        val embedded = Chapters.normalize(place.read { MediaTags.chapters(it) }.orEmpty(), durationMs)
        if (embedded.isNotEmpty()) return embedded
        for (cue in place.names.filter { it.endsWith(".cue", ignoreCase = true) }) {
            val text = place.neighbour(cue)?.let { readText(it, legacyCharset) } ?: continue
            val chapters = Chapters.normalize(CueSheet.chaptersFor(CueSheet.parse(text), cue, place.name), durationMs)
            if (chapters.isNotEmpty()) return chapters
        }
        return emptyList()
    }

    private fun lyricsOf(place: Place, chapters: List<Chapter>, legacyCharset: Charset): Lyrics? {
        val names = place.names
        Companions.textFor(place.name, names, Locale.getDefault().language)?.let { name -> companion(place, name, legacyCharset)?.let { return it } }
        Companions.perChapter(place.name, names, chapters.size)?.let { parts ->
            Lyrics.joined(chapters.zip(parts) { c, name -> c.startMs to companion(place, name, legacyCharset) })?.let { return it }
        }
        // Possibly in book time; the player screen places it in this file (Lyrics.inFile).
        Companions.bookText(names, place.folderName)?.let { name -> companion(place, name, legacyCharset)?.let { return it } }
        place.read { MediaTags.lyrics(it) }?.let(Lyrics::fromText)?.let { return it }
        // A lecture's own subtitle track (MKV / MP4, todo §4.6).
        if (!isVideo(place.name)) return null
        val lines = place.read { MediaTags.subtitles(it, Locale.getDefault().language) }.orEmpty()
        return if (lines.isEmpty()) null else Lyrics(lines, synced = true)
    }

    private fun companion(place: Place, name: String, legacyCharset: Charset): Lyrics? {
        val text = place.neighbour(name)?.let { readText(it, legacyCharset) } ?: return null
        return if (name.endsWith(".lrc", ignoreCase = true)) Lyrics.parseLrc(text) ?: Lyrics.plain(text) else Lyrics.parseSubtitles(text)
    }

    private fun readText(f: File, legacyCharset: Charset): String? = try {
        if (f.length() > MAX_TEXT_BYTES) {
            null
        } else {
            val bytes = f.readBytes()
            TextDecode.decode(bytes, bytes.size, legacyCharset, TextDecode.cyrillicDetector)
        }
    } catch (e: Exception) {
        null
    }

    /** The folder's cover image (`cover` / `folder` / `front`, `AlbumArt…`, the only image). */
    private fun folderCover(place: Place, px: Int): C? {
        val name = Companions.coverFor(place.names) ?: return null
        return place.neighbour(name)?.let { pictures.decode(it, px) }
    }

    /** Where a track's bytes and its neighbours come from. Blocking. */
    private interface Place {
        val name: String
        val folderName: String
        /** The visible files of its folder. */
        val names: List<String>

        /** A file of the folder as a local file; null when it can't be had. */
        fun neighbour(name: String): File?

        /** [block] on the track's bytes; null when they can't be read. */
        fun <T> read(block: (ByteSource) -> T): T?
    }

    private class LocalPlace(private val file: File, override val names: List<String>) : Place {
        override val name: String get() = file.name
        override val folderName: String get() = file.parentFile?.name.orEmpty()
        override fun neighbour(name: String) = File(file.parentFile, name)
        override fun <T> read(block: (ByteSource) -> T): T? = try {
            FileSource(file).use(block)
        } catch (e: java.io.IOException) {
            null
        }
    }

    /** A device folder: neighbours copied into the mirror (small files only), the track read in blocks. */
    private class DevicePlace(private val path: String, listing: List<FileEntry>, private val device: BookFolder.Device) : Place {
        private val entries = listing.filterNot { FolderScanner.isHidden(it.name) }
        override val name: String = path.substringAfterLast('/')
        override val folderName: String = BookFolder.parentOf(path)?.trimEnd('/')?.substringAfterLast('/').orEmpty()
        override val names: List<String> = entries.map { it.name }
        private val source by lazy { device.source(path) }

        override fun neighbour(name: String): File? =
            entries.firstOrNull { it.name == name }?.takeIf { it.size <= MAX_NEIGHBOUR_BYTES }?.let(device::copyOf)

        override fun <T> read(block: (ByteSource) -> T): T? = source?.let(block)
    }

    private companion object {
        const val READ_MS = 8_000L
        const val MAX_TEXT_BYTES = 2 * 1024 * 1024
        const val COVER_PX = 1024
        /** Neighbours of a device file that are copied to read them: cue sheets, lyrics, cover images. */
        const val MAX_NEIGHBOUR_BYTES = 16L * 1024 * 1024
    }
}

/** A file's title tag and picture, read by the platform's media library. */
class TrackTags<out C>(val title: String?, val cover: C?)

/** What [TrackExtrasReader] needs from the platform: tags, pictures and frames as its image type [C]. */
interface TrackPictures<C : Any> {
    /**
     * Title tag and, when [px] > 0, the embedded picture at about [px]; with [frame], a video
     * frame at 10 % (the nearest key frame) instead. Blocking.
     */
    fun tags(file: File, px: Int, frame: Boolean): TrackTags<C>

    /** An image file decoded at about [px]; null when it can't be. Blocking. */
    fun decode(file: File, px: Int): C?

    /** An encoded image (an embedded JPEG or PNG) decoded at about [px]; null when it can't be. */
    fun decode(bytes: ByteArray, px: Int): C?
}
