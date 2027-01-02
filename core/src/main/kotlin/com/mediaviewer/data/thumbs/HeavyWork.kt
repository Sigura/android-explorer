package com.mediaviewer.data.thumbs

import com.mediaviewer.domain.model.MediaType
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Work that reads a lot of a file or a folder tree; each can be left to [HeavyMode.AUTO], or turned on or off in Settings. */
enum class Heavy(val key: String, val title: String) {
    VIDEO_THUMBS("video_thumbs", "Video thumbnails"),
    COLLAGES("collages", "Folder collages"),
    BIG_PREVIEWS("big_previews", "Previews of big files"),
    LIVE_VIDEO("live_video", "Selected videos play in their tile"),
    DISK_USAGE("disk_usage", "Disk usage"),
}

enum class HeavyMode { AUTO, ON, OFF }

/**
 * How fast each drive or SSH host reads, learnt from the pictures read there for thumbnails ([sample]):
 * bytes per millisecond (≈ kB/s), a moving average so one slow file doesn't decide.
 */
class ReadSpeeds {
    private val speeds = ConcurrentHashMap<String, Double>()

    /** [bytes] read from [source] in [ms]. Small reads are left out: their time is mostly latency and decoding. */
    fun add(source: String, bytes: Long, ms: Long) {
        if (bytes < HeavyWork.MIN_SAMPLE_BYTES) return
        val sample = bytes.toDouble() / ms.coerceAtLeast(1)
        speeds.merge(source, sample) { old, new -> old * (1 - WEIGHT) + new * WEIGHT }
    }

    /** Null until something of [source] was read. */
    fun of(source: String): Double? = speeds[source]

    /**
     * Reads the first [SAMPLE_BYTES] of [file] and counts it for [source]: a plain read, so the time is the
     * drive's or the network's, not the decoder's (a small PNG of huge dimensions decodes slowly anywhere).
     * The decoder then finds those bytes in the page cache. Blocking.
     */
    fun sample(source: String, file: File) {
        if (file.length() < HeavyWork.MIN_SAMPLE_BYTES) return
        val t0 = System.nanoTime()
        var read = 0L
        try {
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (read < SAMPLE_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    read += n
                }
            }
        } catch (e: IOException) {
            // The decoder will report it.
            return
        }
        add(source, read, (System.nanoTime() - t0) / 1_000_000)
    }

    private companion object {
        const val WEIGHT = 0.3
        const val SAMPLE_BYTES = 1024 * 1024L
    }
}

/** The rules of [HeavyMode.AUTO] and the order thumbnails are decoded in, the same on every platform and drive. */
object HeavyWork {
    /** Reads smaller than this don't count towards a speed. */
    const val MIN_SAMPLE_BYTES = 256 * 1024L

    /** 2 MB/s: below it, video frames and collages wait for Settings to turn them on. */
    const val FAST_BYTES_PER_MS = 2_000.0

    /** A preview may take this long to read at the measured speed. */
    const val BUDGET_MS = 2_000L

    /** Files up to this size always get their preview. */
    const val SMALL_BYTES = 1024 * 1024L

    /**
     * Whether [heavy] runs on a file of [size] bytes on a source reading at [speed]. Not measured yet (null): yes on
     * this computer's drives, no on a [remote] one (an SSH host, a container, a bucket) beyond small previews.
     */
    fun allows(heavy: Heavy, mode: HeavyMode, speed: Double?, size: Long = 0, remote: Boolean = false): Boolean = when (mode) {
        HeavyMode.ON -> true
        HeavyMode.OFF -> false
        HeavyMode.AUTO -> when {
            speed == null -> !remote || (heavy == Heavy.BIG_PREVIEWS && size <= SMALL_BYTES)
            heavy == Heavy.BIG_PREVIEWS -> size <= SMALL_BYTES || size / speed <= BUDGET_MS
            else -> speed >= FAST_BYTES_PER_MS
        }
    }

    /**
     * The order of decodes waiting for a thread, lowest first: pictures, then folders, then video frames,
     * then everything else (covers, documents, text); smaller files first within each. The screen fills
     * with what it shows most, and a big file never holds up small ones.
     */
    fun priority(type: MediaType, size: Long): Long {
        val rank = when (type) {
            MediaType.IMAGE, MediaType.ANIMATED -> 0L
            MediaType.FOLDER -> 1L
            MediaType.VIDEO -> 2L
            else -> 3L
        }
        return (rank shl SIZE_BITS) + size.coerceIn(0, (1L shl SIZE_BITS) - 1)
    }

    private const val SIZE_BITS = 48

    /** Settings as saved: `video_thumbs=OFF`; unknown entries are dropped, AUTO isn't saved. */
    fun parse(saved: Set<String>): Map<Heavy, HeavyMode> = saved.mapNotNull { s ->
        val heavy = Heavy.entries.firstOrNull { it.key == s.substringBefore('=') } ?: return@mapNotNull null
        val mode = HeavyMode.entries.firstOrNull { it.name == s.substringAfter('=', "") } ?: return@mapNotNull null
        heavy to mode
    }.toMap()

    fun save(modes: Map<Heavy, HeavyMode>): Set<String> =
        modes.filterValues { it != HeavyMode.AUTO }.map { (h, m) -> "${h.key}=${m.name}" }.toSet()
}
