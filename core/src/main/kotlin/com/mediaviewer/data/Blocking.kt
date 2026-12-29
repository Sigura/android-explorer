package com.mediaviewer.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Threads for calls that may hang, made on demand and dropped after a minute idle. A call stuck on a
 * dead drive keeps its thread forever, so these never come from `Dispatchers.IO`: its 64 threads
 * would run out and every disk read in the app would wait.
 */
fun blockingThreads(name: String, priority: Int = Thread.NORM_PRIORITY): ThreadFactory {
    val n = AtomicInteger()
    return ThreadFactory { r -> Thread(r, "$name-${n.incrementAndGet()}").apply { isDaemon = true; this.priority = priority } }
}

private val abandonScope = CoroutineScope(SupervisorJob() + Executors.newCachedThreadPool(blockingThreads("abandonable")).asCoroutineDispatcher())

/**
 * Runs a blocking call that may hang (a stuck USB drive) with a watchdog (README §2.1).
 * On timeout or cancellation the caller continues at once; the call is abandoned and its result
 * dropped. Returns null on timeout or error.
 */
suspend fun <T : Any> abandonable(timeoutMs: Long, block: () -> T?): T? {
    val job = abandonScope.async { runCatching { runInterruptible { block() } }.getOrNull() }
    return try {
        withTimeoutOrNull(timeoutMs) { job.await() }.also { if (it == null) job.cancel() }
    } catch (e: kotlinx.coroutines.CancellationException) {
        job.cancel()
        throw e
    }
}

/**
 * Drives that stopped answering (README §2.1): once [LIMIT] timed-out calls on one are still stuck,
 * further calls there fail at once instead of piling up threads, until one of the stuck calls ends.
 */
object StuckDrives {
    const val LIMIT = 2

    /** Mount points of the volumes, longest match first; set when the volume list changes. */
    @Volatile var roots: List<String> = emptyList()

    private val stuck = ConcurrentHashMap<String, AtomicInteger>()

    /** The volume [path] is on; before the volume list is known, its first two folders (`/storage/XXXX-XXXX`, `/media/user`). */
    fun driveOf(path: String): String =
        roots.filter { path == it || path.startsWith("$it/") }.maxByOrNull { it.length }
            ?: path.split('/').take(3).joinToString("/")

    fun isStuck(path: String): Boolean = (stuck[driveOf(path)]?.get() ?: 0) >= LIMIT

    /** [job] on [path] timed out; it counts against its drive while it keeps running. */
    fun timedOut(path: String, job: Job) {
        if (job.isCompleted) return
        val count = stuck.computeIfAbsent(driveOf(path)) { AtomicInteger() }
        count.incrementAndGet()
        job.invokeOnCompletion { count.decrementAndGet() }
    }
}
