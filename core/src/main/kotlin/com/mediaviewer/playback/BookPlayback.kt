package com.mediaviewer.playback

import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.tags.TrackExtras
import com.mediaviewer.domain.BookTimes
import com.mediaviewer.domain.model.FileEntry
import kotlinx.coroutines.flow.StateFlow

/** Music mode's repeat values, the same numbers as Media3's `Player.REPEAT_MODE_*`. */
object Repeat {
    const val OFF = 0
    const val ONE = 1
    const val ALL = 2
}

/** What the sleep timer waits for (todo §4.2). */
enum class SleepMode { OFF, TIME, END_OF_FILE, END_OF_CHAPTER }

/** What the mini player and the player screen show. */
data class NowPlaying(
    /** The file playing; the folder view marks and focuses its tile. */
    val path: String,
    val folder: String,
    val title: String,
    val index: Int,
    val count: Int,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float = 1f,
    /** Loading or waiting for data (slow USB storage): the play button shows a spinner. */
    val buffering: Boolean = false,
    /** Sleep timer: wall-clock time it pauses at, 0 = off (only for [SleepMode.TIME]). */
    val sleepAtMs: Long = 0,
    /** Sleep timer: pauses when this file ends. */
    val sleepEndOfFile: Boolean = false,
    val sleepMode: SleepMode = SleepMode.OFF,
    /** The sleep timer is fading the sound out: a shake or a tap on the timer adds 5 min. */
    val sleepFading: Boolean = false,
    /** Music mode (todo §3.1): shuffled, shorter skips, no resume rewind, no book bar. */
    val music: Boolean = false,
    /** The skip buttons' length (settings, by mode; todo §4.6). */
    val skipMs: Long = 30_000,
    /** Music mode's repeat: [Repeat.OFF] / [Repeat.ONE] / [Repeat.ALL], Media3's values. */
    val repeat: Int = 0,
    /** The player screen shows lyrics / subtitle lines (todo §4.6); per folder. */
    val cc: Boolean = true,
)

/**
 * The book and music player as the folder Play button, the mini player and the player screen use it
 * (todo §3.3). [C] is the platform's cover image.
 */
interface BookPlayback<out C> {
    val state: StateFlow<NowPlaying?>

    /** Durations of the queue's files, for the book's total and the segmented bar. */
    val times: StateFlow<BookTimes?>

    /** Chapters, lyrics, title tag and cover of the file playing (todo §4.1, §4.4, §4.5); null while read. */
    val extras: StateFlow<TrackExtras<C>?>

    /** On app start: show the mini player if the service is still playing from before. */
    fun connectIfRunning()

    /** Starts or continues the book in [folder]. Returns the file it starts with, or null when it has nothing to play. */
    suspend fun play(folder: String): String?

    /**
     * Plays [path]'s folder from that file (a tap on an audio file, todo §4.1), or the [listed] files of
     * a recent folder ([com.mediaviewer.data.history.BookFolder.startIn]). False when it can't be played.
     */
    suspend fun playFrom(path: String, listed: List<FileEntry>? = null): Boolean

    /** True when [folder]'s book was heard to the end: Play asks *Start over?* first (todo §3.4). */
    suspend fun isFinished(folder: String): Boolean
    fun togglePlay()

    /** Back by the skip length of the settings and the mode. */
    fun skipBack()

    /** Forward by the skip length; past the end of a file, the next one. */
    fun skipForward()

    /** Lyrics / subtitle lines on the player screen on or off; kept per folder. */
    fun setCc(on: Boolean)

    /** Music mode's repeat: off → all → one → off; kept per folder. */
    fun cycleRepeat()

    /**
     * ⏮: inside a file with chapters, the start of this chapter (or the previous one within its
     * first 3 s); otherwise the previous file within the first 3 s of this one, else its start.
     */
    fun previous()

    /** ⏭: the next chapter, else the next file in the queue. */
    fun next()

    /** The position right now, between the polls of [refresh]; null without a connection. */
    fun positionMs(): Long?

    /** The seek bar: a position in the file playing. */
    fun seekTo(positionMs: Long)

    /** The book bar and the queue list: file [index] — from its start, or at [positionMs]. */
    fun playFile(index: Int, positionMs: Long = 0)

    /** Saved with the position, so the book resumes at this speed. */
    fun setSpeed(speed: Float)

    /**
     * Shuffle on: music mode, the queue reordered in place around the file playing (no reload, no
     * gap), a new seed. Off: book mode, back to the folder's playlist / name order. Saved per folder.
     */
    fun setShuffle(on: Boolean)

    /** Pauses in [minutes]; replaces a timer already set. */
    fun sleepIn(minutes: Int)

    /** Pauses when the file playing ends. */
    fun sleepAtEndOfFile()

    /** Pauses when the chapter playing ends (the file's end when it has no chapters). */
    fun sleepAtEndOfChapter()

    /** While fading: 5 more minutes (a shake, or a tap on the timer). */
    fun extendSleep()
    fun cancelSleep()

    /** Saved positions of the files in [folder]: ✓ heard, ◐ partly heard (todo §4.1). */
    suspend fun fileHistory(folder: String): Map<String, FileHistory>

    /** Marks one file heard or not heard. */
    suspend fun setFileFinished(path: String, finished: Boolean)

    /** ⋮ *Start over*: the book's history forgotten, playing from its first file. */
    fun startOver()

    /** ⋮ *Mark as finished*: the book ends here; the next Play starts it over. */
    fun markFinished()

    /** Stops playback and hides the mini player; the position is saved by the service. */
    fun stop()

    /** Position for the mini player's progress line; polled by the UI while it is visible. */
    fun refresh()
}
