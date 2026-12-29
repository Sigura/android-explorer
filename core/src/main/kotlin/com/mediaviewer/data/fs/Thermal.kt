package com.mediaviewer.data.fs

/**
 * How hot a drive is. On Linux [value], [warn], [limit] and [cool] are °C from its sensor; on Android
 * they are the device's thermal status (MODERATE = 2, SEVERE = 3), finer with the thermal headroom.
 */
data class Heat(
    /** What was measured, for the details: `sda`, `nvme0n1`, `Phone`. */
    val sensor: String,
    val value: Float,
    /** Writes are slowed down from here on. */
    val warn: Float,
    /** Where it must not go: above it the cap keeps going down. */
    val limit: Float,
    /** Below this, the cap goes up again. */
    val cool: Float,
    val celsius: Boolean = true,
    /** How hot in words, where [value] isn't °C: `moderate`. */
    val status: String? = null,
)

/** Drive temperatures from the platform: hwmon on Linux, the thermal status on Android. */
interface ThermalSource {
    /** The heat of the drive [root] (a volume root, [Volumes.driveOf]) is on; null when there's no sensor. Blocking; throws IOException when the sensor can't be read. */
    fun read(root: String): Heat?
}

/** An operation slowed down because its drive is hot: [cap] bytes a second instead of about [normal]. */
data class Throttle(val heat: Heat, val cap: Long, val normal: Long)

/**
 * Write-speed caps for hot drives, as ABS brakes: from [Heat.warn] on, writes are capped below the
 * speed they ran at; while the drive keeps warming (or is past [Heat.limit]) the cap goes down a step
 * each poll; once it's below [Heat.cool] for [RAISE_MS], up a step, until it's back at full speed.
 * Between [Heat.cool] and rising, the cap holds, so it doesn't flap.
 */
class ThermalControl(private val clock: () -> Long) {
    private class State(var cap: Long, val normal: Long, var last: Float, var changedMs: Long)

    private val drives = HashMap<String, State>()

    /** One poll of [drive]: its [heat] (null: no sensor) and the speed it writes at now → its cap, or null for full speed. */
    fun step(drive: String, heat: Heat?, speed: Long?): Throttle? {
        val now = clock()
        val s = drives[drive]
        if (heat == null) {
            drives.remove(drive)
            return null
        }
        if (s == null) {
            if (heat.value < heat.warn) return null
            val normal = speed?.takeIf { it > 0 } ?: DEFAULT_SPEED
            val state = State((normal * LOWER).toLong().coerceAtLeast(MIN_CAP), normal, heat.value, now)
            drives[drive] = state
            return Throttle(heat, state.cap, normal)
        }
        val rising = heat.value - s.last >= (heat.limit - heat.cool) * RISE
        when {
            heat.value >= heat.limit || rising -> {
                s.cap = (s.cap * LOWER).toLong().coerceAtLeast(MIN_CAP)
                s.changedMs = now
                s.last = heat.value
            }
            heat.value <= heat.cool && now - s.changedMs >= RAISE_MS -> {
                s.cap = (s.cap * RAISE).toLong()
                s.changedMs = now
                s.last = heat.value
                if (s.cap >= s.normal) {
                    drives.remove(drive)
                    return null
                }
            }
            // Falling: the next rise is measured from here, so a slow climb back still counts.
            heat.value < s.last -> s.last = heat.value
        }
        return Throttle(heat, s.cap, s.normal)
    }

    /** Forgets drives nothing writes to any more. */
    fun keep(drives: Set<String>) {
        this.drives.keys.retainAll(drives)
    }

    companion object {
        const val LOWER = 0.6
        const val RAISE = 1.5
        /** A rise by this share of [Heat.limit] − [Heat.cool] counts as still warming: 1 °C for a 10 °C gap. */
        const val RISE = 0.1f
        const val RAISE_MS = 10_000L
        const val MIN_CAP = 1L shl 20
        /** The speed to slow down from when none was measured yet. */
        const val DEFAULT_SPEED = 50L shl 20
    }
}

/**
 * Bytes-a-second limit for one writer: [take] blocks the writing thread until [n] more bytes fit the
 * rate. Up to a second of unused rate carries over, so short stalls don't cost speed.
 */
class TokenBucket(private val nanos: () -> Long = System::nanoTime, private val sleep: (Long) -> Unit = Thread::sleep) {
    private var tokens = 0.0
    private var at = 0L
    private var rate = 0L

    @Synchronized
    fun take(n: Long, perSecond: Long) {
        val now = nanos()
        if (rate != perSecond) {
            rate = perSecond
            tokens = 0.0
        } else {
            tokens = (tokens + (now - at) / 1e9 * perSecond).coerceAtMost(perSecond.toDouble())
        }
        at = now
        tokens -= n
        if (tokens < 0) sleep((-tokens * 1000 / perSecond).toLong())
    }
}
