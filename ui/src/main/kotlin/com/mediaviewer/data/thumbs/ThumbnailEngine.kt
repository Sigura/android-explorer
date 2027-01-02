package com.mediaviewer.data.thumbs

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import com.mediaviewer.data.ErrorReporter
import com.mediaviewer.data.StuckDrives
import com.mediaviewer.data.blockingThreads
import com.mediaviewer.data.fs.FileTypes
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.TAG
import com.mediaviewer.data.fs.Volumes
import com.mediaviewer.data.history.BookFolder
import com.mediaviewer.data.meta.MediaMeta
import com.mediaviewer.data.meta.MetaStorage
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.thumbs.ThumbnailSource.Companion.DECODE_MS
import com.mediaviewer.data.thumbs.ThumbnailSource.Companion.mayAnimate
import com.mediaviewer.data.thumbs.ThumbnailSource.DecodeFailed
import com.mediaviewer.data.tags.FileSource
import com.mediaviewer.data.tags.MediaDuration
import com.mediaviewer.domain.Companions
import com.mediaviewer.domain.CsvPreview
import com.mediaviewer.domain.RecentPaths
import com.mediaviewer.domain.TextFormat
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.domain.model.OtherKind
import com.mediaviewer.platform.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import com.mediaviewer.data.fs.Archives

class DecodeTimeout : Exception("decode timed out")

/** The file a [ThumbnailEngine.load] decodes and how much longer its watchdogs allow after earlier timeouts. */
private class DecodeAttempt(val path: String, val scale: Int, val priority: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DecodeAttempt>
}

/**
 * Thumbnail scheduler and cache (README §2, rules 3–6, and §2.1 watchdogs). The UI only asks
 * for visible tiles once scrolling has stopped, and cancels the request when a tile leaves the
 * screen; this class bounds parallelism, applies watchdog timeouts and caches the last 100
 * results within a memory budget ([cacheBytes]). A watchdog counts only the time a decode runs, not the time it waits for a thread.
 * A broken file is not retried automatically during the session; a timed-out one is, once no
 * other thumbnail work is running ([awaitRetry]), with a longer watchdog each time.
 *
 * Shared by the Android and desktop apps: each platform decodes the pictures ([decodeStill] and the
 * other abstract members); [F] is its font type for monospace text previews.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ThumbnailEngine<F>(
    protected val meta: MetaStorage,
    private val errors: ErrorReporter,
    /** The platform's monospace font, until the folder view sets the bundled one. */
    defaultMono: F,
) : ThumbnailSource<ImageBitmap, F> {
    /** A thumbnail, the tile width it was decoded for, and the file's size and mtime then. */
    private class Cached(val thumb: Thumb<ImageBitmap>, val width: Int, val size: Long, val mtime: Long)

    private val cache = Lru<String, Cached>(MIN_CACHE, cacheBytes()) { bytesOf(it.thumb) }
    private val failed = ConcurrentHashMap<String, Boolean>() // path -> timed out
    /** Timeouts so far per path; each one doubles the watchdogs of the next attempt, up to ×8 ([MAX_SCALE_SHIFT]). */
    private val timeouts = ConcurrentHashMap<String, Int>()
    /** Paths whose timed-out decode is still running; not retried until it ends. */
    private val abandoned: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Thumbnail loads that are decoding right now; 0 = idle. */
    private val active = MutableStateFlow(0)
    private val decodes = DecodeSlots()

    @Volatile override var largeGifBytes: Long = 40L * 1024 * 1024

    /** Text previews (README §3.10): font size and padding in px, set by the folder view. */
    @Volatile override var textPx: Float = 30f
    @Volatile override var textPadPx: Int = 18

    /** Font of monospace text previews (todo §10.9); a new one draws them again. */
    @Volatile override var monoTypeface: F = defaultMono

    /** Text files without a detectable encoding (setting "Text files without encoding"). */
    @Volatile override var legacyCharset: Charset = Charsets.ISO_8859_1

    @Volatile override var onRetype: ((FileEntry) -> Unit)? = null


    /** The device's own thumbnail of a file on an MTP device (todo §9.4, §9.8 item 8); null when it has none. */
    @Volatile var remote: (suspend (FileEntry) -> ByteArray?)? = null

    /** Collage candidates of a folder on an MTP device and its item count (todo §9.8 item 5). */
    @Volatile var remoteFolder: (suspend (String) -> Pair<List<FileEntry>, Int>)? = null

    /** The same for the `recent://` folders (todo §12); not cached, since they change all the time. */
    @Volatile var recentFolder: ((String) -> Pair<List<FileEntry>, Int>?)? = null

    @Volatile override var heavyModes: Map<Heavy, HeavyMode> = emptyMap()

    /** Read speeds per drive or SSH host, from the pictures decoded there. */
    val speeds = ReadSpeeds()

    override fun allows(heavy: Heavy, path: String, size: Long): Boolean =
        HeavyWork.allows(heavy, heavyModes[heavy] ?: HeavyMode.AUTO, speeds.of(Volumes.driveOf(path)), size, Volumes.isRemote(path))

    /** Files whose content turned out not to be text: no preview, no retry this session. */
    private val notText: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Any cached thumbnail, also one decoded for a smaller tile; it is shown while a sharper one loads. */
    override fun cached(path: String): Thumb<ImageBitmap>? = cache.get(path)?.thumb

    /**
     * A cached thumbnail sharp enough for a tile [width] px wide (README §3.4). After the window
     * or the thumbnail size grows, smaller ones are decoded again instead of being upscaled.
     */
    fun cached(path: String, width: Int): Thumb<ImageBitmap>? = cache.get(path)?.takeIf { it.width * UPSCALE_SLACK >= width }?.thumb

    override fun failure(path: String): Boolean? = failed[path]

    /**
     * A cached thumbnail that is good enough for this request: a first-frame strip only satisfies
     * [firstOnly], or a large GIF that the user hasn't asked to animate yet ([full]).
     */
    override fun usable(entry: FileEntry, width: Int, full: Boolean, firstOnly: Boolean): Thumb<ImageBitmap>? {
        // A file changed in place by another app (same path): decode the new content. Not folders:
        // the home screen asks for their collages without a size or mtime.
        if (!entry.isFolder) cache.get(entry.path)?.takeIf { it.size != entry.size || it.mtime != entry.mtime }?.let { forget(entry.path) }
        val hit = cached(entry.path, width) ?: return null
        if (hit is Thumb.Text) return hit.takeIf { it.textPx == textPx && (it.mono == null || it.mono === monoTypeface) }
        if (hit !is Thumb.Strip || hit.complete || firstOnly) return hit
        return hit.takeIf { it.gif && entry.size > largeGifBytes && !full }
    }

    /** Opening a file manually retries it (README §2.1). */
    override fun clearFailure(path: String) {
        failed.remove(path)
    }

    /**
     * Suspends until a timed-out [path] may be tried again: no thumbnail work has run for
     * [IDLE_RETRY_MS] and its previous decode has ended. The caller then calls [load] again.
     */
    override suspend fun awaitRetry(path: String) {
        while (true) {
            active.first { it == 0 }
            delay(IDLE_RETRY_MS)
            if (active.value == 0 && path !in abandoned) break
        }
        failed.remove(path, true)
    }

    /** A file saved in the editor (todo §6.4): its preview is drawn again from the new content. */
    override fun forget(path: String) {
        cache.remove(path)
        notText.remove(path)
        failed.remove(path)
        timeouts.remove(path)
    }

    /** Grow the cache when more tiles than [MIN_CACHE] are on screen (README §2, rule 6). */
    override fun ensureCapacity(visibleTiles: Int) {
        val want = max(MIN_CACHE, visibleTiles)
        if (want > cache.maxSize()) cache.resize(want)
        cache.keep(visibleTiles)
    }

    override fun clearMemory() = cache.evictAll()

    /**
     * Thumbnail for [entry], emitted progressively (first frame, then the full strip).
     * @param full for large GIFs: run the full frame pass (the user hovered or swiped the tile).
     * @param firstOnly GIFs and videos: stop after the first frame (the folder is still being listed).
     */
    override fun load(entry: FileEntry, width: Int, height: Int, full: Boolean, firstOnly: Boolean): Flow<Thumb<ImageBitmap>> = flow {
        usable(entry, width, full, firstOnly)?.let {
            emit(it)
            return@flow
        }
        if (failed.containsKey(entry.path)) throw DecodeFailed(failed[entry.path] == true)
        active.update { it + 1 }
        try {
            if (RecentPaths.isRecent(entry.path)) {
                if (entry.isFolder) listedFolder(recentFolder?.invoke(entry.path), width, height)?.let { emit(it) }
            } else if (MtpPaths.isMtp(entry.path)) {
                // Device files: the thumbnail the device made; folders get a collage of those, other files keep their icon.
                if (entry.isMedia) remoteStill(entry, width, height)?.let { emit(cachePut(entry, width, Thumb.Image(it))) }
                else if (entry.isFolder) remoteFolder(entry.path, width, height)?.let { emit(cachePut(entry, width, it)) }
            } else if (Archives.isInside(entry.path)) {
                // In an archive (todo §14.1): pictures up to Archives.PREVIEW_MAX, read whole; folders get a collage of those, other files keep their icon.
                if (entry.type == MediaType.IMAGE) archiveStill(entry, width, height)?.let { emit(cachePut(entry, width, Thumb.Image(it))) }
                else if (entry.isFolder) archiveFolder(entry.path, width, height)?.let { emit(cachePut(entry, width, it)) }
            } else when (entry.type) {
                // Settings → Performance: a big picture on a slow drive or host keeps its icon until it is selected (full).
                MediaType.IMAGE -> if (full || allows(Heavy.BIG_PREVIEWS, entry.path, entry.size)) {
                    if (mayAnimate(entry)) animatedStill(entry, width, height, full, firstOnly) { emit(it) }
                    else emit(cachePut(entry, width, Thumb.Image(measuredStill(entry, width, height))))
                }
                MediaType.ANIMATED -> if (full || allows(Heavy.BIG_PREVIEWS, entry.path, entry.size)) gif(entry, width, height, full, firstOnly) { emit(it) }
                MediaType.VIDEO -> if (allows(Heavy.VIDEO_THUMBS, entry.path)) video(entry, width, height, firstOnly) { emit(it) }
                MediaType.FOLDER -> if (allows(Heavy.COLLAGES, entry.path)) emit(cachePut(entry, width, folder(entry.path, width, height)))
                MediaType.OTHER ->
                    if (Archives.isArchive(entry)) archiveFolder(entry.path, width, height)?.let { emit(cachePut(entry, width, it)) }
                    else other(entry, width, height)?.let { emit(cachePut(entry, width, it)) }
                else -> return@flow
            }
            timeouts.remove(entry.path)
        } catch (e: DecodeTimeout) {
            // Reported once; the retries after it stay quiet.
            val n = timeouts.merge(entry.path, 1, Int::plus) ?: 1
            failed[entry.path] = true
            if (n == 1) errors.readError(entry.path, "timed out", e)
            throw DecodeFailed(true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            fail(entry.path, false, "out of memory", null)
        } catch (e: Exception) {
            if (retype(entry)) throw DecodeFailed(false)
            fail(entry.path, false, e.message ?: e.javaClass.simpleName, e)
        } finally {
            active.update { it - 1 }
        }
    }.flowOn(DecodeAttempt(entry.path, 1 shl min(timeouts[entry.path] ?: 0, MAX_SCALE_SHIFT), HeavyWork.priority(entry.type, entry.size)))

    /**
     * A local file that failed as its extension says: when its first bytes say otherwise (todo §14.13), the
     * listing gets it with that type and its tile loads again. One small read, only after a failure.
     */
    private fun retype(entry: FileEntry): Boolean {
        val hook = onRetype ?: return false
        if (MtpPaths.isMtp(entry.path) || RecentPaths.isRecent(entry.path) || Archives.isInside(entry.path) || entry.isFolder) return false
        val real = FileTypes.recheck(File(entry.path), FileTypes.Kind(entry.type, entry.other)) ?: return false
        failed.remove(entry.path)
        notText.remove(entry.path)
        hook(entry.copy(type = real.type, other = real.other))
        return true
    }

    private fun fail(path: String, timedOut: Boolean, reason: String, e: Throwable?): Nothing {
        failed[path] = timedOut
        errors.readError(path, reason, e)
        throw DecodeFailed(timedOut)
    }

    protected fun cachePut(entry: FileEntry, width: Int, t: Thumb<ImageBitmap>): Thumb<ImageBitmap> {
        cache.put(entry.path, Cached(t, width, entry.size, entry.mtime))
        return t
    }

    /**
     * Runs a blocking decode with a watchdog; on timeout the work is abandoned, not awaited. The
     * clock starts when the decode gets a thread: with a screen full of tiles, waiting in the
     * queue is not the file's fault.
     */
    protected suspend fun <T> watchdog(ms: Long, block: () -> T): T {
        val started = CompletableDeferred<Unit>()
        val job = decodeAsync(started, block)
        return try {
            started.await()
            withTimeout(ms * timeoutScale()) { job.await() }
        } catch (e: TimeoutCancellationException) {
            abandon(job)
            throw DecodeTimeout()
        } catch (e: kotlinx.coroutines.CancellationException) {
            drop(job, ms * timeoutScale())
            throw e
        }
    }

    /**
     * Starts [block] on a decode thread once a slot is free; [started] completes when it begins. A
     * file on a drive that stopped answering ([StuckDrives]) fails at once with [DecodeTimeout].
     */
    protected suspend fun <T> decodeAsync(started: CompletableDeferred<Unit>, block: () -> T): Deferred<T> {
        val attempt = coroutineContext[DecodeAttempt]
        attempt?.path?.let { if (StuckDrives.isStuck(it)) throw DecodeTimeout() }
        return decodes.start(started, attempt?.priority ?: HeavyWork.priority(MediaType.OTHER, 0), block)
    }

    /** A decode the caller no longer waits for (a tile scrolled away); see [DecodeSlots.drop]. */
    protected fun drop(job: Job, watchdogMs: Long) = decodes.drop(job, watchdogMs)

    /**
     * A device file's duration from its headers through partial reads (todo §13.3), for the book
     * bar and lecture folders; cached like a local file's. Not cached when it can't be read: the
     * device may answer later.
     */
    protected suspend fun deviceMeta(entry: FileEntry): MediaMeta {
        meta.get(entry.path, entry.size, entry.mtime)?.let { return it }
        val ms = watchdog(DEVICE_SCAN_MS) { BookFolder.device?.source(entry.path)?.let(MediaDuration::ms) }
            ?: return MediaMeta(0, 0, 0, 0)
        return MediaMeta(0, 0, 0, ms).also { meta.put(entry.path, entry.size, entry.mtime, it) }
    }

    protected suspend fun timeoutScale(): Int = coroutineContext[DecodeAttempt]?.scale ?: 1

    /** A timed-out decode may ignore the interrupt and keep its thread; its file waits until it ends. */
    protected suspend fun abandon(job: Job) {
        val path = coroutineContext[DecodeAttempt]?.path
        if (path != null) {
            abandoned.add(path)
            job.invokeOnCompletion { abandoned.remove(path) }
        }
        decodes.abandon(job)
        if (path != null) StuckDrives.timedOut(path, job)
    }

    // ---------------------------------------------------------------- static images

    protected suspend fun still(path: String, w: Int, h: Int): Still<ImageBitmap> = watchdog(DECODE_MS) { decodeStill(path, w, h) }

    /** [still], after the drive's read speed is sampled from the same file ([ReadSpeeds.sample]), on the decode thread. */
    private suspend fun measuredStill(entry: FileEntry, w: Int, h: Int): Still<ImageBitmap> = watchdog(DECODE_MS) {
        speeds.sample(Volumes.driveOf(entry.path), File(entry.path))
        decodeStill(entry.path, w, h)
    }

    /** Scale that covers the tile, capped so panoramas don't decode huge. */
    protected fun coverScale(srcW: Int, srcH: Int, w: Int, h: Int): Float {
        val s = max(w.toFloat() / srcW, h.toFloat() / srcH)
        val cap = 2f * max(w, h) / max(srcW, srcH)
        return min(min(s, cap), 1f)
    }

    /** A picture file decoded to about the tile ([coverScale]); throws when it can't be. */
    protected abstract fun decodeStill(path: String, w: Int, h: Int): Still<ImageBitmap>

    /** A device's own thumbnail (JPEG bytes) decoded to about the tile; throws when it can't be. */
    protected abstract fun decodeRemote(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap>

    /** A device thumbnail (JPEG, usually 160 px): the device call has its own watchdog, the decode this one. */
    private suspend fun remoteStill(entry: FileEntry, w: Int, h: Int): Still<ImageBitmap>? {
        val bytes = remote?.invoke(entry) ?: return null
        return watchdog(DECODE_MS) { decodeRemote(bytes, w, h) }
    }

    /** A picture in an archive, read whole when it is small enough; null (the icon) otherwise. */
    private suspend fun archiveStill(entry: FileEntry, w: Int, h: Int): Still<ImageBitmap>? {
        val bytes = watchdog(SCAN_MS) { Archives.read(entry.path) } ?: return null
        return watchdog(DECODE_MS) { decodeRemote(bytes, w, h) }
    }

    /** An archive, or a folder in one: a collage of its first pictures; null (the icon) when it has none. */
    private suspend fun archiveFolder(path: String, w: Int, h: Int): Thumb.Folder<ImageBitmap>? =
        listedFolder(watchdog(SCAN_MS) { Archives.folderPreview(path) }, w, h)

    // ---------------------------------------------------------------- GIF

    /** GIF block scan, cached per path + size + mtime. */
    override suspend fun gifMeta(entry: FileEntry): MediaMeta {
        meta.get(entry.path, entry.size, entry.mtime)?.let { return it }
        val info = watchdog(SCAN_MS * 4) { GifCodec.scan(File(entry.path)) }
        return MediaMeta(info.width, info.height, info.frameCount, info.durationMs).also {
            meta.put(entry.path, entry.size, entry.mtime, it)
        }
    }

    private suspend fun gif(entry: FileEntry, w: Int, h: Int, full: Boolean, firstOnly: Boolean, emit: suspend (Thumb<ImageBitmap>) -> Unit) {
        val file = File(entry.path)
        // A GIF that isn't a GIF (wrong extension): decode it as a still image.
        if (FileTypes.sniff(file).type != MediaType.ANIMATED) {
            emit(cachePut(entry, w, Thumb.Image(still(entry.path, w, h))))
            return
        }
        val first = cached(entry.path, w) as? Thumb.Strip ?: run {
            val frames = watchdog(DECODE_MS) { gifFrames(file, intArrayOf(0), w, h) }
            val f = frames.first()
            Thumb.Strip(listOf(f.first), f.second, f.third, null, gif = true, complete = false)
        }
        emit(first)
        val large = entry.size > largeGifBytes
        if (firstOnly || (large && !full)) {
            cachePut(entry, w, first)
            return
        }
        val m = gifMeta(entry)
        if (m.frameCount <= 1) {
            emit(cachePut(entry, w, Thumb.Image(Still(first.frames[0], first.srcWidth, first.srcHeight))))
            return
        }
        val targets = FRACTIONS.map { (it * m.frameCount).toInt().coerceIn(0, m.frameCount - 1) }.distinct().toIntArray()
        // Every frame up to 90 % is decompressed (~30 ms/MB on a desktop JVM), so the limit grows with size.
        val limit = if (large) LARGE_GIF_MS else DECODE_MS + entry.size / (1024 * 1024) * 250
        val frames = watchdog(limit) { gifFrames(file, targets, w, h) }
        emit(cachePut(entry, w, Thumb.Strip(frames.map { it.first }, first.srcWidth, first.srcHeight, m.durationMs, gif = true, complete = true)))
    }

    /** GIF frames [targets] composited ([GifCodec.decodeFrames]), each scaled to the tile, with the canvas size. */
    protected abstract fun gifFrames(file: File, targets: IntArray, w: Int, h: Int): List<Triple<ImageBitmap, Int, Int>>

    // ---------------------------------------------------------------- animated WebP (todo §10.2)

    /** WebP container scan, cached per path + size + mtime; a still WebP is cached as 1 frame. */
    override suspend fun apngMeta(entry: FileEntry): MediaMeta? = animMeta(entry).takeIf { it.frameCount > 1 }

    /** Frame count and duration of an animated WebP or APNG (1 frame = a still), cached in `meta.db`. */
    private suspend fun animMeta(entry: FileEntry): MediaMeta {
        meta.get(entry.path, entry.size, entry.mtime)?.let { return it }
        val m = watchdog(SCAN_MS) {
            if (isWebp(entry)) {
                WebpAnim.scan(File(entry.path))?.let { MediaMeta(it.width, it.height, it.frames.size, it.durationMs) }
            } else {
                FileSource(File(entry.path)).use { src ->
                    val head = ByteArray(minOf(4096L, src.size).toInt())
                    src.read(0, head)
                    // Almost every PNG is a still: one small read, nothing written to meta.db.
                    if (!ApngAnim.looksAnimated(head)) return@watchdog STILL
                    ApngAnim.scan(src)?.let { MediaMeta(it.width, it.height, it.frames.size, it.durationMs) }
                }
            }
        }
        if (m === STILL) return STILL
        return (m ?: MediaMeta(0, 0, 1, 0)).also { meta.put(entry.path, entry.size, entry.mtime, it) }
    }

    /**
     * Animated WebP and APNG as a strip, like a GIF: the first frame from the still decoder at
     * once, then 5 frames composited by [webpFrames] / [apngFrames]. A still one stays an image.
     */
    private suspend fun animatedStill(entry: FileEntry, w: Int, h: Int, full: Boolean, firstOnly: Boolean, emit: suspend (Thumb<ImageBitmap>) -> Unit) {
        val badge = if (isWebp(entry)) "WEBP" else "APNG"
        // First visit: the still (frame 1) goes up at once; the container scan comes after it.
        var shown: Still<ImageBitmap>? = null
        if (meta.get(entry.path, entry.size, entry.mtime) == null) {
            shown = still(entry.path, w, h)
            emit(Thumb.Image(shown))
        }
        val m = animMeta(entry)
        if (m.frameCount <= 1) {
            emit(cachePut(entry, w, Thumb.Image(shown ?: still(entry.path, w, h))))
            return
        }
        val first = cached(entry.path, w) as? Thumb.Strip ?: run {
            val s = shown ?: still(entry.path, w, h)
            Thumb.Strip(listOf(s.image), m.width, m.height, null, gif = true, complete = false, badge = badge)
        }
        emit(first)
        val large = entry.size > largeGifBytes
        if (firstOnly || (large && !full)) {
            cachePut(entry, w, first)
            return
        }
        val targets = FRACTIONS.map { (it * m.frameCount).toInt().coerceIn(0, m.frameCount - 1) }.distinct().toIntArray()
        val limit = if (large) LARGE_GIF_MS else DECODE_MS + entry.size / (1024 * 1024) * 250
        val frames = watchdog(limit) { if (isWebp(entry)) webpFrames(File(entry.path), targets, w, h) else apngFrames(File(entry.path), targets, w, h) }
        emit(cachePut(entry, w, Thumb.Strip(frames, m.width, m.height, m.durationMs, gif = true, complete = true, badge = badge)))
    }

    /**
     * Composites the [targets] frames of an animated WebP on one full-size canvas, starting at key
     * frames ([WebpAnim.plan]); each frame is rebuilt as a still WebP for the platform decoder.
     */
    protected abstract fun webpFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap>

    /** APNG: [ApngAnim.render] decides the order (key frames, blend, dispose); the platform draws it. */
    protected abstract fun apngFrames(file: File, targets: IntArray, w: Int, h: Int): List<ImageBitmap>

    // ---------------------------------------------------------------- video

    /**
     * A video's strip, first frame as early as possible: [emit] it, then the full strip (cached
     * with [cachePut]). Throws [DecodeTimeout] when it takes too long.
     */
    protected abstract suspend fun video(entry: FileEntry, w: Int, h: Int, firstOnly: Boolean, emit: suspend (Thumb<ImageBitmap>) -> Unit)

    /** One frame at 10 % of a video, for a folder collage. */
    protected abstract fun videoStill(path: String, w: Int, h: Int): Still<ImageBitmap>

    // ---------------------------------------------------------------- text (README §3.10)

    /** Text files, code and extensionless files that turn out to be text; null = keep the icon. */
    private suspend fun text(entry: FileEntry, w: Int, h: Int): Thumb.Text<ImageBitmap>? {
        if (!(entry.other.hasTextPreview || entry.other == OtherKind.UNKNOWN) || entry.path in notText) return null
        val px = textPx
        val pad = textPadPx
        val ext = FileTypes.extension(entry.name)
        // A web page shows what a reader sees, in the text font (todo §1b).
        val html = ext == "html" || ext == "htm"
        val mono = if (FileTypes.monospace(entry.name, entry.other) && !html) monoTypeface else null
        val bitmap = watchdog(DECODE_MS) {
            val text = try {
                TextDecode.read(File(entry.path), legacyCharset, TextDecode.cyrillicDetector)
            } catch (e: IOException) {
                null
            }
            if (text == null) {
                notText.add(entry.path)
                retype(entry)
                return@watchdog null
            }
            renderText(
                when {
                    ext == "csv" || ext == "tsv" -> CsvPreview.align(text)
                    html -> DocCovers.htmlText(text).ifEmpty { text }
                    else -> text
                },
                truncated = entry.size > TextDecode.READ_BYTES,
                width = w,
                height = h,
                textPx = px,
                padPx = pad,
                mono = mono,
                markdown = ext == "md" || ext == "markdown",
            )
        } ?: return null
        return Thumb.Text(bitmap, px, mono)
    }

    // ---------------------------------------------------------------- documents, books, audio, apps (todo §1.0)

    /** Other files: a cover or page for documents, books, audio and apps; the first lines of text; null = the icon. */
    private suspend fun other(entry: FileEntry, w: Int, h: Int): Thumb<ImageBitmap>? = when (entry.other) {
        OtherKind.PDF -> pdfCover(entry.path, w, h)
        OtherKind.AUDIO -> audioCover(entry.path, w, h)
        OtherKind.BOOK, OtherKind.DOCUMENT -> docCover(entry, w, h)
        OtherKind.APK -> watchdog(DECODE_MS) { bundleIcon(entry, w, h) ?: apk(entry.path, w, h) }
        OtherKind.VECTOR -> svgCover(entry, w, h)
        OtherKind.FONT -> fontSample(entry, w, h)
        else -> text(entry, w, h)
    }

    /** A font file: [FONT_SAMPLE] drawn in it as a text mask (todo §1b); null = the icon. */
    private suspend fun fontSample(entry: FileEntry, w: Int, h: Int): Thumb.Text<ImageBitmap>? {
        if (entry.size > MAX_FONT_BYTES) return null
        val px = textPx
        val pad = textPadPx
        val bitmap = watchdog(DECODE_MS) { renderFont(File(entry.path), FONT_SAMPLE, w, h, pad) } ?: return null
        return Thumb.Text(bitmap, px, null)
    }

    /** [sample] in the font of [file], as wide as the tile allows and centred, as an alpha mask; null when the font can't be read. */
    protected abstract fun renderFont(file: File, sample: String, width: Int, height: Int, padPx: Int): ImageBitmap?

    /**
     * The first lines of [text] drawn as an alpha mask the size of the tile (README §3.10), [mono]
     * in a monospace font; null when nothing can be drawn.
     */
    protected abstract fun renderText(text: String, truncated: Boolean, width: Int, height: Int, textPx: Float, padPx: Int, mono: F?, markdown: Boolean): ImageBitmap?

    /** PDF: page 1 on white, filling the tile's width from the top; the page count as the badge. Null = the icon. */
    protected abstract fun pdf(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>?

    /** The picture inside an audio file and its duration in ms (0 = unknown). */
    protected abstract fun audioArt(path: String): Pair<ByteArray?, Long>

    /** APK: the app's icon on the tile, its name as the badge. Null = the icon. */
    protected abstract fun apk(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>?

    /** An XAPK's own `icon.png`, with the app's name from its `manifest.json` (todo §1.0); null otherwise. */
    private fun bundleIcon(entry: FileEntry, w: Int, h: Int): Thumb.Cover<ImageBitmap>? {
        if (FileTypes.extension(entry.name) != "xapk") return null
        return FileSource(File(entry.path)).use { src ->
            val zip = ZipIndex.open(src) ?: return null
            val icon = zip.find("icon.png")?.let { zip.read(it) }?.let { decodeBytes(it, w / 2, h / 2) } ?: return null
            val label = zip.readText("manifest.json", 256 * 1024)?.let { Regex(""""name"\s*:\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
            Thumb.Cover(icon, label ?: "XAPK", fit = true)
        }
    }

    /** SVG / SVGZ ([gzip]) drawn into the tile; null = the icon. */
    protected abstract fun svg(file: File, gzip: Boolean, w: Int, h: Int): Thumb.Cover<ImageBitmap>?

    /** A picture from bytes (a cover inside a file), sampled down to about the tile; null when it can't be decoded. */
    protected abstract fun decodeBytes(bytes: ByteArray, w: Int, h: Int): Still<ImageBitmap>?

    /** A text preview ([renderText]'s alpha mask) as dark ink on a light page, for a folder collage. */
    protected abstract fun onPaper(mask: ImageBitmap): Still<ImageBitmap>

    private suspend fun pdfCover(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>? = watchdog(DECODE_MS) { pdf(path, w, h) }

    /** Folder → its cover image's name ("" = none), so a folder of 500 songs is listed once. */
    private val folderCovers = Lru<String, String>(64)

    /** Audio: the picture inside the file, else the folder's cover image; the duration as the badge. Null = the icon. */
    private suspend fun audioCover(path: String, w: Int, h: Int): Thumb.Cover<ImageBitmap>? = watchdog(DECODE_MS) {
        val (art, durationMs) = audioArt(path)
        val still = art?.let { decodeBytes(it, w, h) } ?: run {
            val dir = File(path).parent ?: return@run null
            val name = folderCovers.get(dir) ?: (Companions.coverFor(File(dir).list()?.toList().orEmpty()) ?: "").also { folderCovers.put(dir, it) }
            if (name.isEmpty()) null else decodeStill(File(dir, name).path, w, h)
        } ?: return@watchdog null
        Thumb.Cover(still, durationMs.takeIf { it > 0 }?.let(TextFormat::duration), fit = false)
    }

    /**
     * EPUB, CBZ, FB2, ODF and OOXML: the cover or the thumbnail the app saved inside; a DOCX
     * without one shows its text. The format as the badge.
     */
    private suspend fun docCover(entry: FileEntry, w: Int, h: Int): Thumb<ImageBitmap>? {
        val name = entry.name.lowercase()
        val badge = if (name.endsWith(".fb2.zip")) "FB2" else FileTypes.extension(entry.name)?.uppercase()
        if (name.endsWith(".fb2")) {
            val still = watchdog(DECODE_MS) {
                if (entry.size > ZipIndex.MAX_ENTRY) return@watchdog null
                DocCovers.fb2Cover(File(entry.path).readBytes())?.let { decodeBytes(it, w, h) }
            } ?: return null
            return Thumb.Cover(still, badge, fit = true)
        }
        // CBR comics are RAR or ZIP archives inside (todo §1.0); the reader tells them by their first bytes.
        if (name.endsWith(".cbr")) {
            val still = watchdog(DECODE_MS) { Archives.comicCover(entry.path)?.let { decodeBytes(it, w, h) } } ?: return null
            return Thumb.Cover(still, badge, fit = true)
        }
        if (!(name.endsWith(".epub") || name.endsWith(".cbz") || name.endsWith(".fb2.zip") || FileTypes.extension(name) in OFFICE_ZIPS)) return null
        var docxText: String? = null
        val still = watchdog(DECODE_MS) {
            FileSource(File(entry.path)).use { src ->
                val zip = ZipIndex.open(src) ?: return@watchdog null
                val bytes = if (name.endsWith(".fb2.zip")) {
                    zip.entries.firstOrNull { it.name.endsWith(".fb2", ignoreCase = true) }?.let { zip.read(it) }?.let(DocCovers::fb2Cover)
                } else {
                    DocCovers.coverEntry(entry.name, zip)?.let { zip.find(it) }?.let { zip.read(it) }
                }
                if (bytes == null && name.endsWith(".docx")) docxText = zip.readText("word/document.xml")?.let { DocCovers.docxText(it) }
                bytes?.let { decodeBytes(it, w, h) }
            }
        }
        if (still != null) return Thumb.Cover(still, badge, fit = true)
        val text = docxText?.takeIf { it.isNotBlank() } ?: return null
        val px = textPx
        val bitmap = watchdog(DECODE_MS) { renderText(text, truncated = true, width = w, height = h, textPx = px, padPx = textPadPx, mono = null, markdown = false) } ?: return null
        return Thumb.Text(bitmap, px, null)
    }

    /** SVG / SVGZ (todo §10.10): files over [MAX_SVG_BYTES] keep the icon. No external resources are fetched. */
    private suspend fun svgCover(entry: FileEntry, w: Int, h: Int): Thumb.Cover<ImageBitmap>? = watchdog(DECODE_MS) {
        val f = File(entry.path)
        if (f.length() > MAX_SVG_BYTES) return@watchdog null
        svg(f, entry.name.endsWith(".svgz", ignoreCase = true), w, h)
    }

    // ---------------------------------------------------------------- folders

    /** A device folder's collage from its files' device thumbnails; null (the icon) when none has one. */
    private suspend fun remoteFolder(path: String, w: Int, h: Int): Thumb.Folder<ImageBitmap>? = listedFolder(remoteFolder?.invoke(path), w, h)

    /** A collage from [listed] candidates and count; null (the icon) when none has a preview. */
    private suspend fun listedFolder(listed: Pair<List<FileEntry>, Int>?, w: Int, h: Int): Thumb.Folder<ImageBitmap>? {
        val (candidates, count) = listed ?: return null
        if (candidates.isEmpty()) return null
        val t = Thumb.Folder<ImageBitmap>(candidates, count, ConcurrentHashMap())
        return t.takeIf { loadFolderGroup(it, 0, w, h).isNotEmpty() }
    }

    private suspend fun folder(path: String, w: Int, h: Int): Thumb.Folder<ImageBitmap> {
        val scan = watchdog(SCAN_MS) { folderCandidates(path) }
        val t = Thumb.Folder<ImageBitmap>(scan.candidates, scan.count, ConcurrentHashMap(), scan.audio)
        loadFolderGroup(t, 0, w, h)
        return t
    }

    /** Decodes the previews of one group of 4 (scrubbing moves through the groups). */
    override suspend fun loadFolderGroup(t: Thumb.Folder<ImageBitmap>, group: Int, w: Int, h: Int): List<Still<ImageBitmap>> {
        t.groups[group]?.let { return it }
        val pw = max(1, w / 2)
        val ph = max(1, h / 2)
        val out = ArrayList<Still<ImageBitmap>>()
        for (c in t.candidates.drop(group * 4).take(4)) {
            if (failed.containsKey(c.path)) continue
            try {
                // Empty, unreadable or binary files have no picture: expected, so not logged.
                val still = previewStill(c, pw, ph)
                if (still != null) out.add(still) else failed[c.path] = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A misnamed file found by a collage first (the side panel's previews) is retyped here too.
                if (e !is DecodeTimeout && e is Exception && retype(c)) continue
                failed[c.path] = e is DecodeTimeout
                Log.w(TAG, "Folder preview failed: ${c.path}", e)
            }
        }
        t.groups[group] = out
        return out
    }

    private suspend fun previewStill(e: FileEntry, w: Int, h: Int): Still<ImageBitmap>? = if (MtpPaths.isMtp(e.path)) {
        remoteStill(e, w, h) ?: throw IllegalStateException("no device thumbnail")
    } else if (Archives.isInside(e.path)) {
        archiveStill(e, w, h)
    } else when (e.type) {
        MediaType.ANIMATED -> watchdog(DECODE_MS) {
            val f = gifFrames(File(e.path), intArrayOf(0), w, h).first()
            Still(f.first, f.second, f.third)
        }
        MediaType.VIDEO -> watchdog(DECODE_MS) { videoStill(e.path, w, h) }
        MediaType.OTHER -> otherStill(e, w, h)
        else -> still(e.path, w, h)
    }

    /** A document, book, audio file or text file as a collage picture; text as dark ink on a light page. */
    private suspend fun otherStill(e: FileEntry, w: Int, h: Int): Still<ImageBitmap>? = when (val t = other(e, w, h)) {
        is Thumb.Cover -> t.still
        is Thumb.Text -> watchdog(DECODE_MS) { onPaper(t.image) }
        else -> null
    }

    /**
     * Cheap-first preview candidates (README §4.1): no decoding, at most 2 levels deep,
     * stops after [MAX_CANDIDATES]. Mid-size stills first, then GIFs, then videos.
     */
    private class FolderScan(val candidates: List<FileEntry>, val count: Int, val audio: Int)

    private fun folderCandidates(path: String): FolderScan {
        val found = ArrayList<FileEntry>()
        var count = 0
        var audio = 0
        // Folders without media (todo §1a): documents, books, one audio file's cover, text.
        val secondary = ArrayList<FileEntry>()
        val subdirs = ArrayList<String>()
        // Level 1 is the folder itself, level 2 its subfolders.
        fun visit(dir: String, level: Int) {
            try {
                Files.newDirectoryStream(Paths.get(dir)).use { ds ->
                    for (p in ds) {
                        // The item count is only shown for folders without media, so stop early.
                        if (found.size >= MAX_CANDIDATES || Thread.currentThread().isInterrupted) return
                        val name = p.fileName.toString()
                        if (FolderScanner.isHidden(name)) continue
                        if (level == 1) count++
                        val kind = FileTypes.byExtension(name)
                        if (kind == null) {
                            if (level < 2 && File(p.toString()).isDirectory) subdirs.add(p.toString())
                            continue
                        }
                        if (level == 1 && kind.type == MediaType.OTHER && kind.other == OtherKind.AUDIO) audio++
                        if (kind.type == MediaType.OTHER && kind.other in SECONDARY && secondary.size < MAX_CANDIDATES) {
                            secondary.add(FileEntry(p.toString(), name, MediaType.OTHER, 0, 0, kind.other))
                        }
                        if (kind.type == MediaType.IMAGE || kind.type == MediaType.ANIMATED || kind.type == MediaType.VIDEO) {
                            val size = if (kind.type == MediaType.IMAGE) File(p.toString()).length() else 0L
                            found.add(FileEntry(p.toString(), name, kind.type, size, 0))
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Can't preview $dir", e)
            }
        }
        visit(path, 1)
        for (d in subdirs) {
            if (found.size >= MAX_CANDIDATES) break
            visit(d, 2)
        }
        if (found.isEmpty()) {
            // Covers first; one audio file only (an album's files share one picture), text last.
            val firstAudio = secondary.firstOrNull { it.other == OtherKind.AUDIO }
            val others = secondary.filter { it.other != OtherKind.AUDIO }.sortedBy { SECONDARY.indexOf(it.other) }
            return FolderScan(listOfNotNull(firstAudio) + others, count, audio)
        }
        val ranked = found.sortedBy { e ->
            when (e.type) {
                MediaType.IMAGE -> if (e.size in 50_000..3_000_000) 0 else 1
                MediaType.ANIMATED -> 2
                else -> 3
            }
        }
        return FolderScan(ranked, count, audio)
    }

    companion object {
        /** Previews for folders without media, in collage order (audio: one file). */
        private val SECONDARY = listOf(OtherKind.BOOK, OtherKind.PDF, OtherKind.VECTOR, OtherKind.DOCUMENT, OtherKind.AUDIO, OtherKind.FONT, OtherKind.TEXT, OtherKind.CODE)
        /** A still PNG's answer, never cached. */
        private val STILL = MediaMeta(0, 0, 1, 0)

        /** Office formats that are ZIPs with a thumbnail inside. */
        private val OFFICE_ZIPS = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "odg")
        /** SVGs larger than this are maps or exports, slow to draw: they keep the icon. */
        private const val MAX_SVG_BYTES = 8L * 1024 * 1024
        /** Large CJK fonts are about 20 MB; bigger files keep the icon. */
        private const val MAX_FONT_BYTES = 40L * 1024 * 1024
        const val FONT_SAMPLE = "Aa Bb 123"
        /** Small tiles (details rows, dense grids) are a few KB each, so the byte budget is what usually limits. */
        const val MIN_CACHE = 1000

        /** A fifth of the heap the system gives the app (Android's memory class), within 32–384 MB. */
        fun cacheBytes(): Long = (Runtime.getRuntime().maxMemory() / 5).coerceIn(32L shl 20, 384L shl 20)

        fun bytesOf(t: Thumb<ImageBitmap>): Long = when (t) {
            is Thumb.Image -> bytesOf(t.still.image)
            is Thumb.Strip -> t.frames.sumOf(::bytesOf)
            is Thumb.Text -> bytesOf(t.image)
            is Thumb.Cover -> bytesOf(t.still.image)
            is Thumb.Folder -> t.groups.values.sumOf { g -> g.sumOf { bytesOf(it.image) } }
        }

        private fun bytesOf(b: ImageBitmap): Long = b.width.toLong() * b.height * when (b.config) {
            ImageBitmapConfig.Alpha8 -> 1
            ImageBitmapConfig.Rgb565 -> 2
            ImageBitmapConfig.F16 -> 8
            else -> 4
        }
        /** A thumbnail up to 25 % smaller than its tile is still sharp enough. */
        const val UPSCALE_SLACK = 1.25f
        const val SCAN_MS = 3_000L
        /** A few partial reads, each under the device's own chunk watchdog. */
        const val DEVICE_SCAN_MS = 10_000L
        const val LARGE_GIF_MS = 60_000L
        const val MAX_CANDIDATES = 20
        /** Thumbnail work must have been idle this long before timed-out files are tried again. */
        const val IDLE_RETRY_MS = 1_500L
        /** Watchdogs grow ×2 per timeout of a file, at most ×8 (a 5 s decode gets up to 40 s). */
        const val MAX_SCALE_SHIFT = 3
        val FRACTIONS = floatArrayOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
        /** Slow files (first frame over [SLOW_FIRST_FRAME_MS]) keep only these after the first. */
        val SLOW_FRACTIONS = setOf(0.5f, 0.9f)
        const val SLOW_FIRST_FRAME_MS = 800L

        /** WebP files may be animated: their tiles take the strip path, which shows a still WebP as an image (todo §10.2). */

        private fun isWebp(entry: FileEntry) = entry.name.endsWith(".webp", ignoreCase = true)
    }
}

/**
 * Decodes running at once: half the cores, so the UI and other apps keep the rest. They run on threads
 * below normal priority: on Android that is the background level, so scrolling stays smooth; Linux's
 * JVM ignores it. A decode that timed out gives its slot back even while its thread is still stuck.
 */
internal class DecodeSlots(count: Int = max(2, Runtime.getRuntime().availableProcessors() / 2)) {
    private val permits = PriorityGate(count)
    private val held = ConcurrentHashMap<Job, Slot>()
    private val scope = CoroutineScope(
        SupervisorJob() + Executors.newCachedThreadPool(blockingThreads("thumb", Thread.NORM_PRIORITY - 1)).asCoroutineDispatcher(),
    )
    private val timers = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private inner class Slot {
        private val state = AtomicInteger() // 0 waiting for a permit, 1 holding it, 2 given back

        fun take() = state.compareAndSet(0, 1)

        fun giveBack() {
            if (state.getAndSet(2) == 1) permits.release()
        }
    }

    /** Starts [block] once a slot is free; [started] completes when it begins. */
    fun <T> start(started: CompletableDeferred<Unit>, priority: Long, block: () -> T): Deferred<T> {
        val slot = Slot()
        val job = scope.async {
            permits.acquire(priority)
            if (!slot.take()) {
                permits.release()
                throw kotlinx.coroutines.CancellationException("dropped while waiting")
            }
            try {
                started.complete(Unit)
                runInterruptible { block() }
            } finally {
                slot.giveBack()
            }
        }
        held[job] = slot
        job.invokeOnCompletion { held.remove(job) }
        return job
    }

    /** A decode that timed out: its slot is free at once, whether or not its thread ends. */
    fun abandon(job: Job) {
        held.remove(job)?.giveBack()
        job.cancel()
    }

    /**
     * Cancels a decode the caller no longer waits for. Decoders finish what they started despite the
     * interrupt, so it keeps its slot and fast scrolling can't run more decodes than there are slots; one
     * still running after [watchdogMs] is stuck and gives its slot back.
     */
    fun drop(job: Job, watchdogMs: Long) {
        job.cancel()
        val slot = held[job] ?: return
        timers.launch {
            delay(watchdogMs)
            if (!job.isCompleted) slot.giveBack()
        }
    }
}

/**
 * A small LRU map, safe across threads. It holds at most [max] entries and, past the [keep] most
 * recently used ones, at most [maxBytes] as [sizeOf] counts them. Sizes are counted at each trim: a
 * folder collage grows after it is cached.
 */
internal class Lru<K, V>(private var max: Int, private val maxBytes: Long = Long.MAX_VALUE, private val sizeOf: (V) -> Long = { 0 }) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)
    private var keep = 0

    @Synchronized fun get(key: K): V? = map[key]

    @Synchronized fun put(key: K, value: V) {
        map[key] = value
        trim()
    }

    @Synchronized fun remove(key: K): V? = map.remove(key)

    @Synchronized fun maxSize(): Int = max

    @Synchronized fun resize(size: Int) {
        max = size
        trim()
    }

    /** The [count] most recently used entries (the tiles on screen) stay whatever their size. */
    @Synchronized fun keep(count: Int) {
        keep = count
        trim()
    }

    @Synchronized fun evictAll() = map.clear()

    private fun trim() {
        val it = map.entries.iterator()
        while (map.size > max && it.hasNext()) {
            it.next()
            it.remove()
        }
        if (maxBytes == Long.MAX_VALUE) return
        var bytes = map.values.sumOf(sizeOf)
        val eldest = map.entries.iterator()
        while (bytes > maxBytes && map.size > keep && eldest.hasNext()) {
            bytes -= sizeOf(eldest.next().value)
            eldest.remove()
        }
    }
}
