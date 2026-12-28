package com.mediaviewer.desktop

import androidx.compose.ui.graphics.ImageBitmap
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.history.BookFolder
import com.mediaviewer.data.history.FileHistory
import com.mediaviewer.data.history.HistoryStorage
import com.mediaviewer.data.history.ResumePoint
import com.mediaviewer.data.settings.SettingsStorage
import com.mediaviewer.data.tags.MediaTags
import com.mediaviewer.data.tags.TrackExtras
import com.mediaviewer.data.tags.TrackExtrasReader
import com.mediaviewer.data.tags.TrackPictures
import com.mediaviewer.data.tags.TrackTags
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.Book
import com.mediaviewer.domain.BookTimes
import com.mediaviewer.domain.Chapters
import com.mediaviewer.domain.PlayerSpeed
import com.mediaviewer.domain.ShuffleOrder
import com.mediaviewer.domain.Skip
import com.mediaviewer.domain.SleepTimer
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.playback.BookPlayback
import com.mediaviewer.playback.NowPlaying
import com.mediaviewer.playback.Repeat
import com.mediaviewer.playback.SleepMode
import com.mediaviewer.platform.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.freedesktop.gstreamer.Bus
import org.freedesktop.gstreamer.ClockTime
import org.freedesktop.gstreamer.ElementFactory
import org.freedesktop.gstreamer.Format
import org.freedesktop.gstreamer.Gst
import org.freedesktop.gstreamer.event.SeekType
import org.freedesktop.gstreamer.State
import org.freedesktop.gstreamer.elements.PlayBin
import org.freedesktop.gstreamer.event.SeekFlags
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image as SkImage
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.nio.charset.Charset
import java.util.EnumSet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * One audio file at a time through GStreamer's `playbin`, video switched off, with `scaletempo`
 * so other speeds keep the pitch. [audioSink] replaces the system's output (tests use `fakesink`).
 * [onEnd] and [onError] are called on GStreamer's bus thread. Blocking calls: use one thread.
 */
class GstAudio(audioSink: String? = null) : AutoCloseable {
    var onEnd: () -> Unit = {}
    var onError: (String) -> Unit = {}

    private val playbin = PlayBin("book").apply {
        // GST_PLAY_FLAG_AUDIO | SOFT_VOLUME: lectures are listened to, their video isn't decoded.
        set("flags", 0x2 or 0x10)
        ElementFactory.make("scaletempo", "tempo")?.let { set("audio-filter", it) }
        audioSink?.let { setAudioSink(Gst.parseBinFromDescription(it, true)) }
        bus.connect(Bus.EOS { _ -> onEnd() })
        bus.connect(Bus.ERROR { _, _, message ->
            Log.w(TAG, "GStreamer: $message")
            onError(message)
        })
    }

    private var rate = 1.0

    /** Opens [file] paused at [positionMs] and [speed]; false when it couldn't be read in time. */
    fun open(file: File, positionMs: Long, speed: Float): Boolean {
        playbin.stop()
        playbin.setURI(file.toURI())
        playbin.pause()
        if (playbin.getState(ClockTime.fromSeconds(PREROLL_S)) != State.PAUSED) return false
        rate = speed.toDouble()
        seek(positionMs)
        return true
    }

    fun play() = playbin.play()
    fun pause() = playbin.pause()

    fun stop() {
        playbin.stop()
    }

    /** Also applies the speed: GStreamer sets the rate with a seek. */
    fun seek(ms: Long) {
        playbin.seek(rate, Format.TIME, EnumSet.of(SeekFlags.FLUSH, SeekFlags.ACCURATE), SeekType.SET, TimeUnit.MILLISECONDS.toNanos(ms.coerceAtLeast(0)), SeekType.NONE, -1)
    }

    fun setSpeed(speed: Float) {
        rate = speed.toDouble()
        seek(positionMs())
    }

    fun positionMs(): Long = playbin.queryPosition(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) }
    fun durationMs(): Long = playbin.queryDuration(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) }

    var volume: Double
        get() = playbin.volume
        set(v) {
            playbin.volume = v
        }

    override fun close() {
        playbin.setState(State.NULL)
        playbin.getState(ClockTime.fromSeconds(2))
        playbin.dispose()
    }

    companion object {
        private const val PREROLL_S = 8L

        /** Under the thumbnail scan's 3 s limit, as `GstFrames`' waits are. */
        private const val PROBE_MS = 2_500L

        /**
         * *File info*'s stream lines for an audio or video file (Android's retriever and extractor
         * give the same): duration, codec, bitrate, sample rate and channels, from the first audio
         * stream's tags and caps once paused. Empty without GStreamer; blocking, at most [PROBE_MS].
         */
        fun streamInfo(file: File): List<Pair<String, String>> {
            if (!GstRuntime.available) return emptyList()
            val p = PlayBin("info")
            return try {
                p.set("flags", 0x2)
                p.setAudioSink(ElementFactory.make("fakesink", "out"))
                p.setURI(file.toURI())
                p.pause()
                if (p.getState(ClockTime.fromMillis(PROBE_MS)) != State.PAUSED) return emptyList()
                val out = ArrayList<Pair<String, String>>()
                p.queryDuration(Format.TIME).takeIf { it > 0 }?.let { out += "Duration" to TextFormat.duration(TimeUnit.NANOSECONDS.toMillis(it)) }
                val tags = if (p.nAudio > 0) p.getAudioTags(0) else null
                fun string(tag: String) = tags?.takeIf { it.getValueCount(tag) > 0 }?.getString(tag, 0)?.trim()?.takeIf { it.isNotEmpty() }
                fun number(tag: String) = tags?.takeIf { it.getValueCount(tag) > 0 }?.getNumber(tag, 0)?.toLong()?.takeIf { it > 0 }
                (string("audio-codec") ?: string("container-format"))?.let { out += "Codec" to it }
                (number("bitrate") ?: number("nominal-bitrate"))?.let { out += "Bitrate" to "${it / 1000} kbit/s" }
                val caps = if (p.nAudio > 0) p.getAudioPad(0)?.currentCaps?.takeIf { it.size() > 0 }?.getStructure(0) else null
                if (caps != null) {
                    if (caps.hasField("rate")) out += "Sample rate" to "${caps.getInteger("rate")} Hz"
                    if (caps.hasField("channels")) {
                        out += "Channels" to when (val n = caps.getInteger("channels")) {
                            1 -> "mono"
                            2 -> "stereo"
                            else -> "$n"
                        }
                    }
                }
                out
            } finally {
                p.setState(State.NULL)
                p.dispose()
            }
        }

        /** An audio file's length from GStreamer, or 0; blocking, at most [PROBE_MS]. */
        fun durationOf(file: File): Long {
            val p = PlayBin("probe")
            return try {
                p.set("flags", 0x2)
                p.setAudioSink(ElementFactory.make("fakesink", "out"))
                p.setURI(file.toURI())
                p.pause()
                if (p.getState(ClockTime.fromMillis(PROBE_MS)) != State.PAUSED) 0
                else p.queryDuration(Format.TIME).let { if (it < 0) 0 else TimeUnit.NANOSECONDS.toMillis(it) }
            } finally {
                p.setState(State.NULL)
                p.dispose()
            }
        }
    }
}

/**
 * Books, albums and lectures on Linux (spec §4.2, milestone 4), with the Android player's rules:
 * the queue and resume point from [BookFolder], positions saved to `history.db` every 5 s while
 * playing and at once on pause, seek, speed and file change, smart rewind after a pause (books
 * only), a file marked heard when it plays to its end and the book when its last file does, music
 * mode's shuffle and repeat, chapters, and the sleep timer with its fade. Everything runs on one
 * thread of its own, so GStreamer's blocking calls never hold the UI. Without GStreamer nothing plays.
 */
class GstBookPlayer(
    private val history: HistoryStorage,
    private val settings: SettingsStorage,
    private val thumbnails: ThumbnailSource<*, *>,
    private val legacyCharset: () -> Charset,
    audioSink: String? = null,
    /** A message for the user and the file it is about. */
    private val notify: (String, String) -> Unit = { _, _ -> },
) : BookPlayback<ImageBitmap>, AutoCloseable {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "book-player").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private val audio: GstAudio? = if (GstRuntime.available) GstAudio(audioSink) else null
    private val reader = TrackExtrasReader(DesktopTrackPictures)

    private val _state = MutableStateFlow<NowPlaying?>(null)
    override val state: StateFlow<NowPlaying?> = _state.asStateFlow()
    private val _times = MutableStateFlow<BookTimes?>(null)
    override val times: StateFlow<BookTimes?> = _times.asStateFlow()
    private val _extras = MutableStateFlow<TrackExtras<ImageBitmap>?>(null)
    override val extras: StateFlow<TrackExtras<ImageBitmap>?> = _extras.asStateFlow()

    private var folder: String? = null
    /** The queue is a recent folder's files ([ResumePoint.listed]): its end marks no book finished. */
    private var listed = false
    private var queue: List<FileEntry> = emptyList()
    private var index = 0
    private var speed = 1f
    private var music = false
    private var repeat = Repeat.OFF
    private var cc = true
    private var playing = false
    private var ended = false
    private var loading = false

    /** When the user paused, for smart rewind on resume; 0 = not paused by the user. */
    private var pausedAt = 0L
    private var saveJob: Job? = null
    private var timesJob: Job? = null
    private var extrasJob: Job? = null
    private var extrasFor: String? = null

    private var sleepMode = SleepMode.OFF
    private var sleepAt = 0L
    private var sleepPath: String? = null
    private var sleepFading = false
    private var sleepJob: Job? = null

    init {
        audio?.onEnd = { scope.launch { onFileEnded() } }
        audio?.onError = { message ->
            scope.launch {
                Log.w(TAG, "Book playback failed: ${current()?.path}: $message")
                failed(play = true)
            }
        }
    }

    private fun current(): FileEntry? = queue.getOrNull(index)

    // Everything below runs on [thread]; the public calls only hand their work to it.
    private fun on(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    override fun connectIfRunning() = Unit

    override suspend fun play(folder: String): String? {
        val point = withContext(Dispatchers.IO) { BookFolder.resume(folder, history, legacyCharset(), settings.settings.value.smartRewind) } ?: return null
        withContext(thread) { start(point) }
        return point.queue.getOrNull(point.index)?.path
    }

    override suspend fun playFrom(path: String, listed: List<FileEntry>?): Boolean {
        val point = withContext(Dispatchers.IO) {
            if (listed != null) BookFolder.startIn(path, listed, history) else BookFolder.startAt(path, history, legacyCharset())
        } ?: return false
        withContext(thread) { start(point) }
        return true
    }

    private suspend fun start(point: ResumePoint) {
        if (audio == null) return
        save()
        folder = point.folder
        listed = point.listed
        queue = point.queue
        speed = point.speed
        music = point.music
        repeat = if (point.music) point.repeat else Repeat.OFF
        cc = withContext(Dispatchers.IO) { history.folder(point.folder)?.cc } ?: true
        pausedAt = 0
        open(point.index, point.positionMs, play = true)
    }

    private fun open(i: Int, positionMs: Long, play: Boolean) {
        val a = audio ?: return
        val e = queue.getOrNull(i) ?: return
        index = i
        ended = false
        loading = true
        // Moved to another file by hand: an end-of-file timer follows it (at a file's own end it was cancelled first).
        if (sleepMode == SleepMode.END_OF_FILE || sleepMode == SleepMode.END_OF_CHAPTER) sleepPath = e.path
        publish()
        if (!a.open(File(e.path), positionMs, speed)) {
            Log.w(TAG, "Can't open ${e.path}")
            failed(play)
            return
        }
        loading = false
        if (play) resume() else {
            playing = false
            publish()
        }
        save()
    }

    /** The current file can't be played: the next one, or a stop when its folder is gone ([Book.afterFailure]). */
    private fun failed(play: Boolean) {
        val e = current() ?: return
        val file = File(e.path)
        val (skip, message) = Book.afterFailure(file.name, file.exists(), file.parentFile?.isDirectory == true, index + 1 < queue.size)
        notify(message, e.path)
        if (skip) return open(index + 1, 0, play)
        loading = false
        playing = false
        publish()
    }

    private fun resume() {
        val a = audio ?: return
        if (current() == null) return
        // As on Android: a book played to its end plays again only from the queue or after *Start over*.
        if (ended) return
        if (pausedAt > 0) {
            // Music mode resumes where it stopped (todo §3.1).
            val back = if (music) 0L else Book.rewindMs(System.currentTimeMillis() - pausedAt, settings.settings.value.smartRewind)
            if (back > 0) a.seek((a.positionMs() - back).coerceAtLeast(0))
            pausedAt = 0
        }
        a.play()
        playing = true
        startSaving()
        publish()
    }

    private fun pause() {
        audio?.pause() ?: return
        playing = false
        pausedAt = System.currentTimeMillis()
        saveJob?.cancel()
        save()
        publish()
    }

    override suspend fun isFinished(folder: String): Boolean = withContext(Dispatchers.IO) { BookFolder.isFinished(folder, history) }

    override fun togglePlay() = on { if (playing) pause() else resume() }

    private fun skipMs() = settings.settings.value.let { Skip.ms(music, it.skipBookSec, it.skipMusicSec) }

    override fun skipBack() = on { seek((audio?.positionMs() ?: 0) - skipMs()) }

    override fun skipForward() = on {
        val a = audio ?: return@on
        val dur = a.durationMs()
        val target = a.positionMs() + skipMs()
        when {
            dur <= 0 || target < dur -> seek(target)
            index + 1 < queue.size -> open(index + 1, 0, playing)
        }
    }

    private fun seek(ms: Long) {
        audio?.seek(ms.coerceAtLeast(0)) ?: return
        ended = false
        save()
        publish()
    }

    override fun setCc(on: Boolean) = on {
        cc = on
        val f = folder ?: return@on
        withContext(Dispatchers.IO) { history.setCc(f, on) }
        publish()
    }

    override fun cycleRepeat() = on {
        if (!music) return@on
        repeat = when (repeat) {
            Repeat.OFF -> Repeat.ALL
            Repeat.ALL -> Repeat.ONE
            else -> Repeat.OFF
        }
        val f = folder ?: return@on
        withContext(Dispatchers.IO) { history.setRepeat(f, repeat) }
        publish()
    }

    private fun chapters() = _extras.value?.takeIf { it.path == current()?.path }?.chapters.orEmpty()

    override fun previous() = on {
        val a = audio ?: return@on
        val pos = a.positionMs()
        val ch = chapters()
        if (ch.isNotEmpty()) {
            val to = Chapters.previousStart(ch, pos)
            if (to != null) seek(to) else if (index > 0) open(index - 1, 0, playing)
            return@on
        }
        // Media3's rule: within the first 3 s, the previous file; later, the start of this one.
        if (pos <= Chapters.RESTART_MS && index > 0) open(index - 1, 0, playing) else seek(0)
    }

    override fun next() = on {
        val a = audio ?: return@on
        val to = chapters().takeIf { it.isNotEmpty() }?.let { Chapters.nextStart(it, a.positionMs()) }
        when {
            to != null -> seek(to)
            index + 1 < queue.size -> open(index + 1, 0, playing)
            music && repeat == Repeat.ALL && queue.isNotEmpty() -> open(0, 0, playing)
        }
    }

    override fun positionMs(): Long? = if (current() == null) null else audio?.positionMs()

    override fun seekTo(positionMs: Long) = on { seek(positionMs) }

    override fun playFile(index: Int, positionMs: Long) = on { open(index, positionMs, play = true) }

    override fun setSpeed(speed: Float) = on {
        this.speed = PlayerSpeed.snap(speed)
        audio?.setSpeed(this.speed)
        save()
        publish()
    }

    override fun setShuffle(on: Boolean) = on {
        val f = folder ?: return@on
        val now = current()?.path ?: return@on
        val seed = if (on) Random.nextLong() else 0L
        val order = withContext(Dispatchers.IO) {
            val plain = BookFolder.queue(f, legacyCharset())
            history.setShuffle(f, on, seed, if (on) now else null)
            (if (on) ShuffleOrder.of(plain, seed, now) else plain).map { it.path }
        }
        // Files not in the new order (gone meanwhile) go to the end.
        val rank = order.withIndex().associate { it.value to it.index }
        queue = queue.sortedBy { rank[it.path] ?: Int.MAX_VALUE }
        index = queue.indexOfFirst { it.path == now }.coerceAtLeast(0)
        if (!on) repeat = Repeat.OFF
        music = on
        publish()
    }

    // ------------------------------------------------------------------ sleep timer

    override fun sleepIn(minutes: Int) = on {
        cancelSleepNow()
        sleepMode = SleepMode.TIME
        sleepAt = System.currentTimeMillis() + minutes.coerceIn(1, SleepTimer.MAX_MINUTES) * 60_000L
        startSleepWatch()
    }

    override fun sleepAtEndOfFile() = on {
        cancelSleepNow()
        sleepMode = SleepMode.END_OF_FILE
        sleepPath = current()?.path
        startSleepWatch()
    }

    override fun sleepAtEndOfChapter() = on {
        cancelSleepNow()
        sleepMode = SleepMode.END_OF_CHAPTER
        sleepPath = current()?.path
        startSleepWatch()
    }

    override fun extendSleep() = on {
        if (sleepMode == SleepMode.OFF) return@on
        sleepMode = SleepMode.TIME
        sleepAt = maxOf(sleepAt, System.currentTimeMillis()) + SleepTimer.EXTEND_MS
        sleepFading = false
        audio?.volume = 1.0
        publish()
    }

    override fun cancelSleep() = on { cancelSleepNow() }

    private fun cancelSleepNow() {
        sleepJob?.cancel()
        sleepJob = null
        if (sleepFading) audio?.volume = 1.0
        sleepFading = false
        sleepMode = SleepMode.OFF
        sleepAt = 0
        sleepPath = null
        publish()
    }

    /** Time left until the timer pauses, at the playback speed; null while it can't be known. */
    private fun sleepLeftMs(): Long? {
        val a = audio ?: return null
        return when (sleepMode) {
            SleepMode.OFF -> null
            SleepMode.TIME -> sleepAt - System.currentTimeMillis()
            SleepMode.END_OF_FILE, SleepMode.END_OF_CHAPTER -> {
                val dur = a.durationMs()
                if (dur <= 0 || !playing || current()?.path != sleepPath) {
                    null
                } else {
                    val pos = a.positionMs()
                    val end = if (sleepMode == SleepMode.END_OF_CHAPTER && chapters().isNotEmpty()) Chapters.endAt(chapters(), pos, dur) else dur
                    ((end - pos) / speed.coerceAtLeast(0.1f)).toLong()
                }
            }
        }
    }

    /** Far from the end once a second; in the last 10 s four times a second, to fade the sound out. */
    private fun startSleepWatch() {
        sleepJob?.cancel()
        sleepJob = scope.launch {
            while (isActive && sleepMode != SleepMode.OFF) {
                val left = sleepLeftMs()
                if (left != null) {
                    if (left <= 0) {
                        pause()
                        audio?.volume = 1.0
                        sleepJob = null
                        cancelSleepNow()
                        return@launch
                    }
                    val fading = left < SleepTimer.FADE_MS && playing
                    if (fading || sleepFading) audio?.volume = if (fading) SleepTimer.volume(left).toDouble() else 1.0
                    if (fading != sleepFading) {
                        sleepFading = fading
                        publish()
                    }
                }
                delay(if (left != null && left < SleepTimer.FADE_MS + 1_000) 250 else 1_000)
            }
        }
        publish()
    }

    // ------------------------------------------------------------------ the end of a file

    private fun onFileEnded() {
        val e = current() ?: return
        // Played to the end: the next time this file starts from the beginning.
        write(e.path, 0, finished = true)
        val atEndOfFile = sleepMode == SleepMode.END_OF_FILE || sleepMode == SleepMode.END_OF_CHAPTER
        when {
            music && repeat == Repeat.ONE -> {
                audio?.seek(0)
                audio?.play()
            }
            index + 1 < queue.size -> {
                // A timer set to the end of this file pauses at the start of the next one.
                if (atEndOfFile) cancelSleepNow()
                open(index + 1, 0, play = !atEndOfFile)
            }
            music && repeat == Repeat.ALL -> {
                if (atEndOfFile) cancelSleepNow()
                open(0, 0, play = !atEndOfFile)
            }
            else -> {
                playing = false
                ended = true
                saveJob?.cancel()
                folder?.takeIf { !listed }?.let { f -> scope.launch(Dispatchers.IO) { history.markBookFinished(f, true) } }
                if (atEndOfFile) cancelSleepNow()
                publish()
            }
        }
    }

    // ------------------------------------------------------------------ history

    override suspend fun fileHistory(folder: String): Map<String, FileHistory> = withContext(Dispatchers.IO) { history.files(folder) }

    override suspend fun setFileFinished(path: String, finished: Boolean) = withContext(Dispatchers.IO) { history.setFileFinished(path, finished) }

    override fun startOver() = on {
        val f = folder ?: return@on
        withContext(Dispatchers.IO) { history.reset(f) }
        open(0, 0, play = true)
    }

    override fun markFinished() = on {
        val f = folder ?: return@on
        stopNow()
        withContext(Dispatchers.IO) { history.markBookFinished(f, true) }
    }

    override fun stop() = on { stopNow() }

    private fun stopNow() {
        save()
        audio?.stop()
        saveJob?.cancel()
        cancelSleepNow()
        playing = false
        queue = emptyList()
        folder = null
        timesJob?.cancel()
        _times.value = null
        extrasJob?.cancel()
        extrasFor = null
        _extras.value = null
        _state.value = null
    }

    override fun refresh() = on { publish() }

    /** Saves where the book is and closes the player: called when the app quits. */
    override fun close() {
        runBlocking(thread) {
            if (!ended) save()
            audio?.close()
        }
        scope.coroutineContext[Job]?.cancel()
        thread.close()
    }

    private fun startSaving() {
        saveJob?.cancel()
        saveJob = scope.launch {
            while (isActive) {
                delay(SAVE_EVERY_MS)
                save()
            }
        }
    }

    private fun save() {
        val a = audio ?: return
        val e = current() ?: return
        if (loading) return
        val position = a.positionMs()
        val duration = a.durationMs()
        write(e.path, position, finished = duration > 0 && Book.isFinished(position, duration))
    }

    private fun write(path: String, positionMs: Long, finished: Boolean) {
        val f = BookFolder.parentOf(path) ?: return
        val i = queue.indexOfFirst { it.path == path }
        val duration = if (i == index) audio?.durationMs() ?: 0 else 0
        val total = queue.size
        val rate = speed
        // Waits for the write: a save at quit must be on disk before the process ends.
        runBlocking(Dispatchers.IO) { history.save(f, path, File(path).length(), positionMs, finished, rate, i, total, duration) }
    }

    // ------------------------------------------------------------------ what the screens show

    private fun publish() {
        val e = current()
        val f = folder
        if (e == null || f == null) {
            _state.value = null
            return
        }
        val a = audio
        val duration = a?.durationMs() ?: 0
        _state.value = NowPlaying(
            path = e.path,
            folder = f,
            title = e.name,
            index = index,
            count = queue.size,
            playing = playing,
            positionMs = if (loading) 0 else a?.positionMs() ?: 0,
            durationMs = duration,
            speed = speed,
            buffering = loading,
            sleepAtMs = if (sleepMode == SleepMode.TIME) sleepAt else 0,
            sleepEndOfFile = sleepMode == SleepMode.END_OF_FILE,
            sleepMode = sleepMode,
            sleepFading = sleepFading,
            music = music,
            skipMs = skipMs(),
            repeat = repeat,
            cc = cc,
        )
        val t = _times.value
        if (t == null || t.paths.size != queue.size || t.paths.getOrNull(index) != e.path) loadTimes()
        if (extrasFor != e.path && !loading) loadExtras(e.path, duration)
    }

    private fun loadExtras(path: String, durationMs: Long) {
        extrasFor = path
        extrasJob?.cancel()
        _extras.value = null
        extrasJob = scope.launch {
            val x = withContext(Dispatchers.IO) { reader.load(path, durationMs, legacyCharset()) }
            if (extrasFor == path) _extras.value = x
        }
    }

    /** Every file's length, read one at a time and cached in `meta.db`; published as it goes. */
    private fun loadTimes() {
        val files = queue
        val paths = files.map { it.path }
        val known = _times.value?.let { t -> t.paths.indices.associate { t.paths[it] to t.durationsMs[it] } }.orEmpty()
        val durations = Array(paths.size) { known[paths[it]] }
        timesJob?.cancel()
        _times.value = BookTimes(paths, durations.toList())
        if (durations.all { it != null }) return
        timesJob = scope.launch(Dispatchers.IO) {
            var published = System.currentTimeMillis()
            paths.forEachIndexed { i, path ->
                if (durations[i] != null) return@forEachIndexed
                durations[i] = try {
                    thumbnails.videoMeta(files[i]).durationMs.takeIf { it > 0 }
                } catch (e: Exception) {
                    ensureActive()
                    null
                }
                if (i == paths.lastIndex || System.currentTimeMillis() - published > 500) {
                    _times.value = BookTimes(paths, durations.toList())
                    published = System.currentTimeMillis()
                }
            }
            _times.value = BookTimes(paths, durations.toList())
        }
    }

    private companion object {
        const val SAVE_EVERY_MS = 5_000L
    }
}

/** Covers on Linux: the picture inside an audio file ([MediaTags]) and image files through Skia, a video's frame at 10 % through GStreamer. */
object DesktopTrackPictures : TrackPictures<ImageBitmap> {
    override fun tags(file: File, px: Int, frame: Boolean): TrackTags<ImageBitmap> {
        if (!frame) {
            val tags = MediaTags.tags(file)
            return TrackTags(tags.title, if (px > 0) tags.picture?.let { decode(it, px) } else null)
        }
        if (px <= 0 || !GstRuntime.available) return TrackTags(null, null)
        val image = try {
            GstFrames(file, px, px).use { g -> g.frameAt(g.meta.durationMs / 10) }
        } catch (e: IOException) {
            null
        }
        return TrackTags(null, image?.use { it.toComposeImageBitmap() })
    }

    override fun decode(file: File, px: Int): ImageBitmap? = try {
        decode(file.readBytes(), px)
    } catch (e: IOException) {
        null
    }

    override fun decode(bytes: ByteArray, px: Int): ImageBitmap? = try {
        SkImage.makeFromEncoded(bytes).use { image ->
            val s = minOf(1f, px.toFloat() / maxOf(image.width, image.height))
            if (s >= 1f) return@use image.toComposeImageBitmap()
            val w = maxOf(1, (image.width * s).roundToInt())
            val h = maxOf(1, (image.height * s).roundToInt())
            Surface.makeRasterN32Premul(w, h).use { surface ->
                surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
                surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
            }
        }
    } catch (e: IllegalArgumentException) {
        null
    }
}
