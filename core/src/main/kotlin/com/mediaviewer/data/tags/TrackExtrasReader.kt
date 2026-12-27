package com.mediaviewer.data.tags

import com.mediaviewer.data.abandonable
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.TextDecode
import com.mediaviewer.domain.Chapter
import com.mediaviewer.domain.Chapters
import com.mediaviewer.domain.Companions
import com.mediaviewer.domain.CueSheet
import com.mediaviewer.domain.Lyrics
import com.mediaviewer.domain.model.MediaType
import java.io.File
import java.nio.charset.Charset
import java.util.Locale

/**
 * Reads a file's [TrackExtras] on IO: chapters (embedded, else a `.cue` sheet in the folder),
 * lyrics or subtitles (a companion `.lrc` / `.srt` / `.vtt`, else embedded lyrics, else a video's
 * own subtitle track), the title tag and the cover (embedded picture, else the image named like
 * the file, else for videos a frame at 10 %, else the folder's cover image). Each slow step runs
 * under a watchdog (a stuck USB drive) and gives nothing on failure.
 */
class TrackExtrasReader<C : Any>(private val pictures: TrackPictures<C>) {
    suspend fun load(path: String, durationMs: Long, legacyCharset: Charset): TrackExtras<C> {
        // A file on a camera or phone (todo §11.4) streams; its tags and neighbours aren't read.
        if (MtpPaths.isMtp(path)) return TrackExtras(path, emptyList(), null, null, null)
        val file = File(path)
        val names = abandonable(READ_MS) { file.parentFile?.list()?.filterNot(FolderScanner::isHidden) } ?: emptyList()
        val chapters = abandonable(READ_MS) { chaptersOf(file, names, durationMs, legacyCharset) } ?: emptyList()
        val lyrics = abandonable(READ_MS) { lyricsOf(file, names, chapters, legacyCharset) }
        val tags = abandonable(READ_MS) { pictures.tags(file, COVER_PX, frame = false) }
        val cover = coverOf(file, names, COVER_PX, tags)
        val title = tags?.title?.trim()?.takeIf { it.isNotEmpty() && it != file.nameWithoutExtension && it != file.name }
        return TrackExtras(path, chapters, lyrics, title, cover)
    }

    private fun isVideo(file: File) = FileTypes.byExtension(file.name)?.type == MediaType.VIDEO

    /**
     * The cover of [file] at about [px]: its embedded picture, the image named like it (`yt-dlp`
     * thumbnails), a frame at 10 % for videos (todo §3.6), then the folder's cover image.
     */
    private suspend fun coverOf(file: File, names: List<String>, px: Int, read: TrackTags<C>? = null): C? {
        (read ?: abandonable(READ_MS) { pictures.tags(file, px, frame = false) })?.cover?.let { return it }
        val base = file.nameWithoutExtension.lowercase()
        val own = Companions.coverFor(names.filter { it.substringBeforeLast('.').lowercase() == base }, file.name)
        if (own != null) abandonable(READ_MS) { pictures.decode(File(file.parentFile, own), px) }?.let { return it }
        if (isVideo(file)) abandonable(READ_MS) { pictures.tags(file, px, frame = true) }?.cover?.let { return it }
        return abandonable(READ_MS) { folderCover(file, names, px) }
    }

    /**
     * A small cover for a book card (*Continue listening*, todo §3.4): [path]'s own picture, else
     * the folder's cover image, decoded at about [px]. Null when there is none.
     */
    suspend fun cover(path: String, px: Int): C? {
        if (MtpPaths.isMtp(path)) return null
        val file = File(path)
        val names = abandonable(READ_MS) { file.parentFile?.list()?.filterNot(FolderScanner::isHidden) } ?: emptyList()
        return coverOf(file, names, px)
    }

    private fun chaptersOf(file: File, names: List<String>, durationMs: Long, legacyCharset: Charset): List<Chapter> {
        val embedded = Chapters.normalize(MediaTags.chapters(file), durationMs)
        if (embedded.isNotEmpty()) return embedded
        for (cue in names.filter { it.endsWith(".cue", ignoreCase = true) }) {
            val text = readText(File(file.parentFile, cue), legacyCharset) ?: continue
            val chapters = Chapters.normalize(CueSheet.chaptersFor(CueSheet.parse(text), cue, file.name), durationMs)
            if (chapters.isNotEmpty()) return chapters
        }
        return emptyList()
    }

    private fun lyricsOf(file: File, names: List<String>, chapters: List<Chapter>, legacyCharset: Charset): Lyrics? {
        Companions.textFor(file.name, names, Locale.getDefault().language)?.let { name -> companion(file, name, legacyCharset)?.let { return it } }
        Companions.perChapter(file.name, names, chapters.size)?.let { parts ->
            Lyrics.joined(chapters.zip(parts) { c, name -> c.startMs to companion(file, name, legacyCharset) })?.let { return it }
        }
        // Possibly in book time; the player screen places it in this file (Lyrics.inFile).
        Companions.bookText(names, file.parentFile?.name.orEmpty())?.let { name -> companion(file, name, legacyCharset)?.let { return it } }
        MediaTags.lyrics(file)?.let(Lyrics::fromText)?.let { return it }
        // A lecture's own subtitle track (MKV / MP4, todo §4.6).
        if (!isVideo(file)) return null
        val lines = MediaTags.subtitles(file, Locale.getDefault().language)
        return if (lines.isEmpty()) null else Lyrics(lines, synced = true)
    }

    private fun companion(file: File, name: String, legacyCharset: Charset): Lyrics? {
        val text = readText(File(file.parentFile, name), legacyCharset) ?: return null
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
    private fun folderCover(file: File, names: List<String>, px: Int): C? {
        val name = Companions.coverFor(names) ?: return null
        return pictures.decode(File(file.parentFile, name), px)
    }

    private companion object {
        const val READ_MS = 8_000L
        const val MAX_TEXT_BYTES = 2 * 1024 * 1024
        const val COVER_PX = 1024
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
}
