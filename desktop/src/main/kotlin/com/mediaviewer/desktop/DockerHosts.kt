package com.mediaviewer.desktop

import com.mediaviewer.data.docker.DockerCommands
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerParse
import com.mediaviewer.data.docker.DockerReasons
import com.mediaviewer.data.docker.DockerSource
import com.mediaviewer.data.docker.DockerState
import com.mediaviewer.platform.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val TAG = "DockerHosts"

/** The programs Docker browsing runs: docker, and ssh for the SSH hosts. Tests put a fake in its place. */
interface DockerRunner {
    /** As [SshRunner.run]: null when it can't be started or didn't end within [timeoutMs] (it is killed then). */
    fun run(cmd: List<String>, timeoutMs: Long): SshRunner.Result?

    /** [program] is on PATH. */
    fun has(program: String): Boolean

    /**
     * Starts [cmd] and calls [onLine] for each line of its standard output; [onEnd] once when it ends, closed or not.
     * Null when it can't be started.
     */
    fun watch(cmd: List<String>, onLine: (String) -> Unit, onEnd: () -> Unit): AutoCloseable?
}

object ProcessDockerRunner : DockerRunner {
    override fun run(cmd: List<String>, timeoutMs: Long): SshRunner.Result? = ProcessSshRunner.run(cmd, timeoutMs)

    override fun has(program: String): Boolean = ProcessSshRunner.has(program)

    override fun watch(cmd: List<String>, onLine: (String) -> Unit, onEnd: () -> Unit): AutoCloseable? {
        val p = try {
            ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't run ${cmd.first()}", e)
            return null
        }
        thread(isDaemon = true, name = "watch ${cmd.first()}") {
            try {
                p.inputStream.bufferedReader().forEachLine(onLine)
            } catch (e: IOException) {
                // Closed.
            }
            onEnd()
        }
        return AutoCloseable { p.destroy() }
    }
}

/**
 * Docker hosts (spec §5.2 item 9): this computer through `docker`, an SSH host through `ssh <alias> docker`
 * ([DockerCommands.remote]). Every call has a timeout. While [watch] is open, each host whose daemon answered
 * has a `docker events` stream; an event that changes what runs lists its containers again, and a stream that
 * ends checks its host again.
 */
class DockerHosts(
    private val runner: DockerRunner = ProcessDockerRunner,
    /** Where ssh keeps its shared connections: beside the sshfs mounts, private to the user. */
    private val controlDir: File = SshHosts.defaultRoot(),
    private val timeouts: Timeouts = Timeouts(),
) : DockerSource {
    /** In ms; tests shorten them. */
    data class Timeouts(
        /** A call on this computer. */
        val local: Long = 10_000L,
        /** A call through ssh, which may have to connect first (ConnectTimeout is 5 s). */
        val remote: Long = 20_000L,
        /** Events come in bursts (a compose project starting): the containers are listed once they stop for this long. */
        val settle: Long = 500L,
        /** A stream that ended is started again after this long, when its host still answers. */
        val restart: Long = 5_000L,
    )

    /** Each checked host by key: "" for this computer, else the alias. */
    private val checked = ConcurrentHashMap<String, DockerHost>()
    private val _hosts = MutableStateFlow<List<DockerHost>>(emptyList())
    override val hosts: StateFlow<List<DockerHost>> = _hosts.asStateFlow()

    private val scheduler = Executors.newScheduledThreadPool(2, com.mediaviewer.data.blockingThreads("docker"))

    private fun key(alias: String?) = alias ?: ""

    private fun command(alias: String?, args: List<String>): List<String> =
        if (alias == null) DockerCommands.local(args) else DockerCommands.remote(alias, controlDir.path, args)

    private fun call(alias: String?, args: List<String>): SshRunner.Result? {
        if (alias != null && !controlDir.isDirectory) controlDir.mkdirs()
        return runner.run(command(alias, args), if (alias == null) timeouts.local else timeouts.remote)
    }

    override fun check(alias: String?): DockerHost {
        val host = find(alias)
        if (host.state != checked[key(alias)]?.state) Log.d(TAG, "${alias ?: "This computer"}: ${host.state.text}")
        put(host)
        return host
    }

    private fun find(alias: String?): DockerHost {
        if (!runner.has(if (alias == null) "docker" else "ssh")) return DockerHost(alias, if (alias == null) DockerState.NOT_INSTALLED else DockerState.UNREACHABLE)
        val version = call(alias, DockerCommands.VERSION)
        DockerReasons.of(version?.exit, version?.err.orEmpty(), alias != null)?.let { return DockerHost(alias, it) }
        return list(alias)
    }

    /** `docker ps`; a failure says why. */
    private fun list(alias: String?): DockerHost {
        val ps = call(alias, DockerCommands.PS)
        DockerReasons.of(ps?.exit, ps?.err.orEmpty(), alias != null)?.let { return DockerHost(alias, it) }
        val containers = DockerParse.ps(ps!!.out)
        return DockerHost(alias, if (containers.isEmpty()) DockerState.NO_CONTAINERS else DockerState.RUNNING, containers)
    }

    private fun put(host: DockerHost) {
        checked[key(host.alias)] = host
        // This computer first, then the hosts as they were first checked; the home screen orders them by the SSH configuration.
        _hosts.value = checked.values.sortedWith(compareBy<DockerHost> { it.alias != null }.thenBy { it.alias })
        syncStreams()
    }

    private var watchers = 0
    private val streams = HashMap<String, Stream>()

    override fun watch(): AutoCloseable {
        synchronized(this) { watchers++ }
        syncStreams()
        var open = true
        return AutoCloseable {
            synchronized(this) {
                if (!open) return@AutoCloseable
                open = false
                watchers--
            }
            syncStreams()
        }
    }

    /** One stream per host whose daemon answered while anything watches; none otherwise. */
    @Synchronized
    private fun syncStreams() {
        val want = if (watchers > 0) checked.filterValues { it.state.daemonAnswers }.keys else emptySet()
        for (k in streams.keys - want) streams.remove(k)?.close()
        for (k in want - streams.keys) streams[k] = Stream(k.ifEmpty { null })
    }

    private inner class Stream(val alias: String?) {
        @Volatile private var closed = false
        private var pending: ScheduledFuture<*>? = null
        private val handle = runner.watch(command(alias, DockerCommands.EVENTS), ::line) { if (!closed) ended() }

        private fun line(action: String) {
            if (!DockerParse.changesRunning(action)) return
            synchronized(this) {
                pending?.cancel(false)
                pending = scheduler.schedule(::relist, timeouts.settle, TimeUnit.MILLISECONDS)
            }
        }

        private fun relist() {
            if (closed) return
            val host = list(alias)
            // A failed listing is checked from the start, so Settings says why.
            if (host.state.daemonAnswers) put(host) else check(alias)
        }

        /** The stream ended by itself: the daemon stopped, the connection dropped, or the host went away. */
        private fun ended() {
            synchronized(this@DockerHosts) { if (streams[key(alias)] === this) streams.remove(key(alias)) }
            scheduler.schedule({ check(alias) }, timeouts.restart, TimeUnit.MILLISECONDS)
        }

        fun close() {
            closed = true
            synchronized(this) { pending?.cancel(false) }
            handle?.close()
        }
    }
}
