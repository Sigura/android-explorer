package com.mediaviewer.data.fs

import com.mediaviewer.platform.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The file operations running in the app (todo §14.18): one list for every window, shown in the
 * information panel, or as one bar in the status line when the panel is hidden.
 */
object FileOperations {
    enum class Kind { COPY, MOVE, DELETE, ARCHIVE, UNPACK }

    enum class State { RUNNING, PAUSED }

    data class Op(
        val id: Long,
        val kind: Kind,
        val title: String,
        val state: State = State.RUNNING,
        /** Waiting for another operation that writes to the same drive ([Handle.onDrive]). */
        val queued: Boolean = false,
        /** The file being worked on. */
        val item: String? = null,
        val index: Int = 0,
        val count: Int = 0,
        val bytesDone: Long = 0,
        /** Null while unknown: progress then counts files. */
        val bytesTotal: Long? = null,
        /** Time spent running so far, pauses left out, as of [sinceMs]. */
        val activeMs: Long = 0,
        val sinceMs: Long = 0,
        /** Speeds measured so far, bytes a second, by the progress they were measured at: at most one per percent. */
        val samples: List<Sample> = emptyList(),
        /** Where the speed being measured started: running time and bytes. */
        val windowMs: Long = 0,
        val windowBytes: Long = 0,
        /** The drive it writes to ([Volumes.driveOf]), once [Handle.onDrive] runs it. */
        val drive: String? = null,
        /** Its drive is hot: writes are capped ([ThermalControl]). */
        val throttle: Throttle? = null,
        /** The user turned [throttle] off for it. */
        val fullSpeed: Boolean = false,
    ) {
        /** The cap its writes keep to now, bytes a second. */
        val cap: Long?
            get() = throttle?.cap?.takeUnless { fullSpeed }

        /** 0..1, or null when nothing is known yet. */
        val fraction: Float?
            get() = when {
                bytesTotal != null && bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
                count > 0 -> (index.toFloat() / count).coerceIn(0f, 1f)
                else -> null
            }

        /** Bytes a second: the last measured, else the average once there was a second to measure. */
        val speed: Long?
            get() = samples.lastOrNull()?.speed ?: if (activeMs >= 1000 && bytesDone > 0) bytesDone * 1000 / activeMs else null

        /** Time left: the bytes left at the current speed, else at the pace so far, once a little of it is done. */
        val leftMs: Long?
            get() {
                val v = samples.lastOrNull()?.speed
                if (bytesTotal != null && v != null && v > 0) return (bytesTotal - bytesDone).coerceAtLeast(0) * 1000 / v
                val f = fraction ?: return null
                if (f < 0.01f || activeMs < 1000) return null
                return (activeMs * (1 - f) / f).toLong()
            }
    }

    data class Sample(val fraction: Float, val speed: Long)

    /** How long one speed measurement runs. */
    const val SAMPLE_MS = 500L

    /** How often drive temperatures are read while an operation writes. */
    const val HEAT_POLL_MS = 5000L

    private val _ops = MutableStateFlow<List<Op>>(emptyList())
    val ops: StateFlow<List<Op>> = _ops.asStateFlow()

    private val _succeeded = MutableSharedFlow<Op>(extraBufferCapacity = 8)

    /** Operations that ended well, as they leave [ops]: the bars show a ✓ for a moment. */
    val succeeded: SharedFlow<Op> = _succeeded.asSharedFlow()

    private val stops = HashMap<Long, () -> Unit>()
    /** One operation at a time writes to a drive: two copies to one USB stick or disk only slow each other down. */
    private val drives = ConcurrentHashMap<String, Mutex>()
    private var ids = 0L

    @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Drive temperatures; null: writes are never slowed down. */
    @Volatile var thermal: ThermalSource? = null
    private var heatWatch: Job? = null

    /** Operations run here, not in a window's scope: closing the window they started in doesn't stop them. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The operation a coroutine works for: [FileOps] waits at its pause points and counts the bytes it
     * writes through it.
     */
    class Context(val handle: Handle) : AbstractCoroutineContextElement(Context) {
        companion object Key : CoroutineContext.Key<Context>
    }

    /** Waits while the operation this coroutine works for is paused; nothing outside one. */
    suspend fun pausePoint() {
        coroutineContext[Context]?.handle?.awaitRunning()
    }

    /** [n] more bytes written for the operation this coroutine works for. */
    suspend fun wrote(n: Long) {
        coroutineContext[Context]?.handle?.addBytes(n)
    }

    /** The operation this coroutine works for, if any. */
    suspend fun current(): Handle? = coroutineContext[Context]?.handle

    /** A new operation in the list; [onStop] is what its ✕ does. [Handle.finish] takes it out. */
    fun start(kind: Kind, title: String, count: Int = 0, bytesTotal: Long? = null, onStop: () -> Unit): Handle {
        val id = synchronized(stops) { (++ids).also { stops[it] = onStop } }
        _ops.update { it + Op(id, kind, title, count = count, bytesTotal = bytesTotal, sinceMs = clock()) }
        return Handle(id)
    }

    fun pause(id: Long) = change(id) { if (it.state == State.RUNNING) it.copy(state = State.PAUSED, activeMs = it.activeMs + clock() - it.sinceMs) else it }

    fun resume(id: Long) = change(id) { if (it.state == State.PAUSED) it.copy(state = State.RUNNING, sinceMs = clock()) else it }

    fun stop(id: Long) {
        val s = synchronized(stops) { stops[id] } ?: return
        resume(id)
        s()
    }

    /** Lets [id] write at full speed however hot its drive is, or ([on] false) slows it down again. */
    fun fullSpeed(id: Long, on: Boolean) = change(id) { it.copy(fullSpeed = on) }

    /** Sets [id]'s cap; the temperature watch does, every [HEAT_POLL_MS]. */
    fun throttle(id: Long, t: Throttle?) = change(id) { it.copy(throttle = t) }

    /** Reads the temperatures of the drives being written to every [HEAT_POLL_MS], while there are any. */
    private fun watchHeat() = synchronized(stops) {
        val source = thermal ?: return
        if (heatWatch != null) return
        heatWatch = scope.launch {
            val control = ThermalControl(clock)
            while (true) {
                val writing = synchronized(stops) {
                    ops.value.filter { it.drive != null && it.state == State.RUNNING && !it.queued }.groupBy { it.drive!! }
                        .also { if (it.isEmpty()) heatWatch = null }
                }
                if (writing.isEmpty()) break
                control.keep(writing.keys)
                val caps = writing.mapValues { (drive, list) ->
                    val heat = try {
                        source.read(drive)
                    } catch (e: java.io.IOException) {
                        Log.w("FileOperations", "Can't read the temperature of $drive", e)
                        null
                    }
                    control.step(drive, heat, list.mapNotNull { it.throttle?.normal ?: it.speed }.maxOrNull())
                }
                _ops.update { list -> list.map { op -> if (op.drive in caps) op.copy(throttle = caps[op.drive]) else op } }
                delay(HEAT_POLL_MS)
            }
        }
    }

    private fun change(id: Long, f: (Op) -> Op) = _ops.update { list -> list.map { if (it.id == id) f(it) else it } }

    class Handle internal constructor(val id: Long) {
        /** The drive lock held while running [onDrive]; let go while paused, so the next operation can go on. */
        @Volatile private var drive: Mutex? = null

        /**
         * Runs [block] once no other operation writes to [path]'s drive; until then the operation shows as
         * queued. A null [path] runs it at once.
         */
        suspend fun <T> onDrive(path: String?, block: suspend () -> T): T {
            if (path == null) return block()
            val lock = drives.computeIfAbsent(Volumes.driveOf(path)) { Mutex() }
            take(lock)
            drive = lock
            change(id) { it.copy(drive = Volumes.driveOf(path)) }
            watchHeat()
            try {
                return block()
            } finally {
                drive?.let {
                    drive = null
                    it.unlock()
                }
            }
        }

        private suspend fun take(lock: Mutex) {
            if (!lock.tryLock()) {
                change(id) { it.copy(queued = true) }
                try {
                    lock.lock()
                } finally {
                    change(id) { it.copy(queued = false, sinceMs = clock()) }
                }
            } else {
                change(id) { it.copy(sinceMs = clock()) }
            }
        }

        fun progress(index: Int, count: Int, item: String?, bytesDone: Long? = null) = change(id) {
            val now = clock()
            val active = if (it.state == State.RUNNING) it.activeMs + now - it.sinceMs else it.activeMs
            it.copy(index = index, count = count, item = item, bytesDone = bytesDone ?: it.bytesDone, activeMs = active, sinceMs = now)
        }

        fun addBytes(n: Long) = change(id) {
            val now = clock()
            val active = if (it.state == State.RUNNING) it.activeMs + now - it.sinceMs else it.activeMs
            val next = it.copy(bytesDone = it.bytesDone + n, activeMs = active, sinceMs = now)
            if (active - it.windowMs < SAMPLE_MS) return@change next
            val sample = Sample(next.fraction ?: 0f, (next.bytesDone - it.windowBytes) * 1000 / (active - it.windowMs))
            // One sample per percent of progress: a long copy keeps 100 at most.
            val last = it.samples.lastOrNull()
            val samples = if (last != null && (last.fraction * 100).toInt() == (sample.fraction * 100).toInt()) it.samples.dropLast(1) + sample else it.samples + sample
            next.copy(samples = samples, windowMs = active, windowBytes = next.bytesDone)
        }

        private val bucket = TokenBucket()

        /** Blocks the writer of [n] bytes as long as the cap of a hot drive asks ([Op.cap]); nothing at full speed. */
        fun pace(n: Long) {
            val cap = ops.value.firstOrNull { it.id == id }?.cap ?: return
            bucket.take(n, cap)
        }

        fun total(bytes: Long?) = change(id) { it.copy(bytesTotal = bytes) }

        /** Waits while the operation is paused; workers call it between files. */
        /**
         * [awaitRunning] for work that doesn't suspend (archive rewrites, unpacking): blocks this thread while
         * paused. Tied to [job], so Stop still ends the wait.
         */
        fun holdWhilePaused(job: Job?) {
            if (ops.value.none { it.id == id && it.state == State.PAUSED }) return
            runBlocking(job ?: EmptyCoroutineContext) { awaitRunning() }
        }

        suspend fun awaitRunning() {
            if (ops.value.none { it.id == id && it.state == State.PAUSED }) return
            val lock = drive
            if (lock != null) {
                drive = null
                lock.unlock()
            }
            ops.first { list -> list.none { it.id == id && it.state == State.PAUSED } }
            if (lock != null) {
                take(lock)
                drive = lock
            }
        }

        /** Takes the operation out of the list; [ok] when it did all it had to, without errors or a stop. */
        fun finish(ok: Boolean = false) {
            synchronized(stops) { stops.remove(id) }
            val op = _ops.value.firstOrNull { it.id == id }
            _ops.update { list -> list.filter { it.id != id } }
            if (ok && op != null) _succeeded.tryEmit(op)
        }
    }
}
