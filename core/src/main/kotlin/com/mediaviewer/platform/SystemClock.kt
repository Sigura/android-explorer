package com.mediaviewer.platform

/** Monotonic clocks in milliseconds; only differences between two readings of the same clock mean anything. */
interface Clock {
    /** Time since boot, not counting deep sleep. */
    fun uptimeMillis(): Long

    /** Time since boot, counting deep sleep. */
    fun elapsedRealtime(): Long
}

/** The app's clock calls; the Android app sets [clock] at start, JVM tests use the JVM's monotonic clock. */
object SystemClock {
    @Volatile var clock: Clock = object : Clock {
        override fun uptimeMillis(): Long = System.nanoTime() / 1_000_000
        override fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000
    }

    fun uptimeMillis(): Long = clock.uptimeMillis()

    fun elapsedRealtime(): Long = clock.elapsedRealtime()
}
