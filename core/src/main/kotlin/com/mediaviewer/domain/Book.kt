package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind

/** How a folder plays in the audio player (todo §3.1, §3.6). */
enum class BookKind {
    /** Audio files only (plus covers, subtitles, playlists…). */
    AUDIO,

    /** Audio files and videos: one queue, book mode. */
    MIXED,

    /** Only long videos: listened to, the picture is never shown. */
    LECTURE,
}

/** Book rules: which folders play as books, in what order, and where to resume. Pure Kotlin. */
object Book {
    /** Lecture detection when the long-video setting is off. */
    const val DEFAULT_LONG_MS = 3 * 60_000L

    fun isAudio(e: FileEntry) = e.type == MediaType.OTHER && e.other == OtherKind.AUDIO
    fun isPlayable(e: FileEntry) = isAudio(e) || e.type == MediaType.VIDEO

    /**
     * The queue of files a recent folder lists (todo §12), in their order: its audio files, or its
     * videos when it has no audio, so a voice note among camera videos doesn't queue the videos.
     */
    fun listedQueue(listed: List<FileEntry>): List<FileEntry> =
        listed.filter(::isAudio).ifEmpty { listed.filter { it.type == MediaType.VIDEO } }

    /**
     * Null when the folder's Play button starts the slideshow instead. Images count as covers
     * while there are no more of them than playable files (`yt-dlp` writes one thumbnail per video).
     * @param durationMs a video's duration, or null while it isn't known yet.
     */
    fun classify(entries: List<FileEntry>, longMs: Long, durationMs: (FileEntry) -> Long?): BookKind? {
        val audio = entries.count(::isAudio)
        val videos = entries.filter { it.type == MediaType.VIDEO }
        val images = entries.count { it.type == MediaType.IMAGE || it.type == MediaType.ANIMATED }
        if (images > audio + videos.size) return null
        if (audio > 0) return if (videos.isEmpty()) BookKind.AUDIO else BookKind.MIXED
        if (videos.size < 2) return null
        val limit = if (longMs > 0) longMs else DEFAULT_LONG_MS
        return if (videos.all { (durationMs(it) ?: 0) > limit }) BookKind.LECTURE else null
    }

    /**
     * Queue order (todo §3.5): playlist entries first (missing ones skipped), then the files it
     * doesn't list, by natural name order. Without a playlist: natural name order only.
     * @param playlist absolute paths from [Playlist.parse], or null.
     */
    fun order(playable: List<FileEntry>, playlist: List<String>?): List<FileEntry> {
        val byName = playable.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        if (playlist.isNullOrEmpty()) return byName
        val byPath = playable.associateBy { it.path }
        val listed = LinkedHashSet<FileEntry>()
        for (p in playlist) byPath[p]?.let { listed.add(it) }
        return listed.toList() + byName.filter { it !in listed }
    }

    /**
     * A folder holding the book twice, as chapter files and as one `.m4b` named like the folder or
     * its playlist (text-to-speech tools write both): the `.m4b` is left out, so the book doesn't
     * play again after the last chapter. Kept when the playlist lists it.
     */
    fun withoutWholeBookCopy(playable: List<FileEntry>, folderName: String, playlistName: String?, playlist: List<String>?): List<FileEntry> {
        val names = listOfNotNull(folderName, playlistName?.substringBeforeLast('.')).map { it.lowercase() }
        val copies = playable.filter { e ->
            e.name.endsWith(".m4b", ignoreCase = true) && e.name.substringBeforeLast('.').lowercase() in names && playlist?.contains(e.path) != true
        }.toSet()
        if (copies.isEmpty() || playable.none { isAudio(it) && it !in copies }) return playable
        return playable.filter { it !in copies }
    }

    /**
     * A place in a whole-book `.m4b` left out by [withoutWholeBookCopy], as the same place in its
     * chapter files: the file's index and the position in it. Null unless there is one file per chapter.
     */
    fun chapterFilePosition(chapterStarts: List<Long>, fileCount: Int, positionMs: Long): Pair<Int, Long>? {
        if (chapterStarts.size < 2 || chapterStarts.size != fileCount) return null
        val i = chapterStarts.indexOfLast { it <= positionMs }.coerceAtLeast(0)
        return i to (positionMs - chapterStarts[i]).coerceAtLeast(0)
    }

    /** The playlist to follow: the one named like the folder, otherwise the first by name. */
    fun choosePlaylist(names: List<String>, folderName: String): String? {
        val lists = names.filter { n -> n.substringAfterLast('.', "").lowercase().let { it == "m3u" || it == "m3u8" } }
        return lists.firstOrNull { it.substringBeforeLast('.').equals(folderName, ignoreCase = true) }
            ?: lists.minWithOrNull(NaturalOrder)
    }

    /**
     * Smart rewind on resume (todo §3.4): nothing after a short pause, a few seconds after a
     * longer one, more after hours, so the listener finds the thread again.
     */
    fun rewindMs(pausedForMs: Long, on: Boolean = true): Long = when {
        !on || pausedForMs < 60_000L -> 0L
        pausedForMs < 3_600_000L -> 5_000L
        else -> 20_000L
    }

    /**
     * A file of the book that can't be played (todo §5, *Files changing during playback*): skip to the next one,
     * unless its folder is gone with it (a removed SD card or drive), which stops, keeping the saved position.
     * Returns whether to skip and the message for the user.
     */
    fun afterFailure(name: String, fileExists: Boolean, folderExists: Boolean, hasNext: Boolean): Pair<Boolean, String> = when {
        !folderExists -> false to "Playback stopped: the folder of “$name” is gone. The place is kept."
        !hasNext -> false to (if (fileExists) "Can't play “$name”" else "“$name” is gone")
        fileExists -> true to "Can't play “$name”: skipped to the next file"
        else -> true to "“$name” is gone: skipped to the next file"
    }

    /** A file counts as finished within 2 % or 30 s of its end, whichever is less. */
    fun isFinished(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && durationMs - positionMs <= minOf(30_000L, durationMs / 50)
}

/** `.m3u` / `.m3u8` playlists (todo §3.5). Pure Kotlin. */
object Playlist {
    /**
     * Absolute local paths in playlist order. `#` lines are comments (`#EXTINF` titles are not
     * needed: the player shows file names); URLs are skipped; `\` separators are accepted.
     * @param dir the playlist's folder, for relative paths.
     */
    fun parse(text: String, dir: String): List<String> {
        val base = dir.trimEnd('/')
        val out = ArrayList<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("#")) continue
            if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(line)) continue
            var p = line.replace('\\', '/')
            if (p.startsWith("file://")) p = p.removePrefix("file://")
            p = when {
                // A Windows path (`C:\Books\…`) can't exist here: match the file by name in this folder.
                Regex("^[a-zA-Z]:/").containsMatchIn(p) -> "$base/${p.substringAfterLast('/')}"
                p.startsWith("/") -> p
                else -> "$base/$p"
            }
            out.add(normalize(p))
        }
        return out
    }

    private fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (seg in path.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(seg)
            }
        }
        return "/" + parts.joinToString("/")
    }
}
