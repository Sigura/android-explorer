package com.mediaviewer.data.thumbs

import kotlinx.coroutines.CompletableDeferred
import java.util.PriorityQueue

/**
 * A semaphore whose waiters go in [priority] order (lowest first, then in arrival order), for decode
 * threads ([HeavyWork.priority]). A waiter cancelled after it was let in passes its permit on.
 */
class PriorityGate(private var permits: Int) {
    private class Waiter(val priority: Long, val seq: Long) {
        val turn = CompletableDeferred<Unit>()
    }

    private val lock = Any()
    private val queue = PriorityQueue<Waiter>(compareBy<Waiter>({ it.priority }, { it.seq }))
    private var seq = 0L

    suspend fun acquire(priority: Long) {
        val w = synchronized(lock) {
            if (permits > 0 && queue.isEmpty()) {
                permits--
                return
            }
            Waiter(priority, seq++).also { queue.add(it) }
        }
        try {
            w.turn.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            synchronized(lock) {
                // Still waiting: it just leaves the queue. Let in meanwhile: its permit goes to the next one.
                if (!queue.remove(w)) passOn()
            }
            throw e
        }
    }

    fun release() = synchronized(lock) { passOn() }

    private fun passOn() {
        val next = queue.poll()
        if (next == null) permits++ else next.turn.complete(Unit)
    }
}
