package com.mediaviewer.desktop

import com.mediaviewer.data.docker.ContainerFiles
import com.mediaviewer.data.docker.DockerCommands
import com.mediaviewer.data.docker.DockerHost
import com.mediaviewer.data.docker.DockerMounts
import com.mediaviewer.data.docker.DockerParse
import com.mediaviewer.data.docker.DockerReasons
import com.mediaviewer.data.docker.DockerSource
import com.mediaviewer.data.docker.DockerState
import com.mediaviewer.data.sftp.SftpServer
import com.mediaviewer.platform.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

private const val TAG = "DockerHosts"

/** Shell sessions per browsed container ([ShellSessions]). */
private const val SHELLS = 3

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

    /** Starts [cmd] with its pipes for the caller; null when it can't be started. */
    fun spawn(cmd: List<String>): Process? = null
}

object ProcessDockerRunner : DockerRunner {
    override fun run(cmd: List<String>, timeoutMs: Long): SshRunner.Result? = ProcessSshRunner.run(cmd, timeoutMs)

    override fun has(program: String): Boolean = ProcessSshRunner.has(program)

    override fun watch(cmd: List<String>, onLine: (String) -> Unit, onEnd: () -> Unit): AutoCloseable? =
        ProcessSshRunner.stream(cmd, onLine, onEnd = { onEnd() }, mergeErrors = false)

    override fun spawn(cmd: List<String>): Process? = ProcessSshRunner.start(cmd)
}

/**
 * Docker hosts (spec §5.2 item 9): this computer through `docker`, an SSH host through `ssh <alias> docker`
 * ([DockerCommands.remote]). Every call has a timeout. While [watch] is open, each host whose daemon answered
 * has a `docker events` stream; an event that changes what runs lists its containers again, and a stream that
 * ends checks its host again. Containers are mounted by [mounts], the SSH hosts' sshfs mounts, in passive mode: an
 * [SftpServer] here answers sshfs from a [ShellSession] in the container. A container that stops is unmounted.
 */
class DockerHosts(
    private val runner: DockerRunner = ProcessDockerRunner,
    /** Where ssh keeps its shared connections: beside the sshfs mounts, private to the user. */
    private val controlDir: File = SshHosts.defaultRoot(),
    private val timeouts: Timeouts = Timeouts(),
    /** Null where sshfs isn't installed: containers are listed but can't be opened. */
    private val mounts: SshHosts? = null,
    /** Files being written into a container wait here until they are closed. */
    private val uploads: File = File(DesktopPaths.cache, "docker"),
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

    /**
     * Null for this computer while no context is on it: plain `docker` would reach the other host's container of the
     * same name, even from a folder of this computer's that was open before `docker context use`.
     */
    private fun command(alias: String?, args: List<String>): List<String>? =
        if (alias == null) localFlags()?.let { DockerCommands.local(args, it) } else DockerCommands.remote(alias, controlDir.path, args)

    /**
     * `--context <name>` for this computer's own daemon (owner, 2027-01-02): after `docker context use anton` plain
     * `docker` lists anton's containers, which then showed twice, once as this computer's. Empty for a docker without
     * contexts; null when every context leads to another host.
     */
    @Volatile private var localFlags: List<String>? = null
    @Volatile private var localKnown = false

    private fun localFlags(): List<String>? {
        if (!localKnown) {
            localFlags = findLocalContext()
            localKnown = true
        }
        return localFlags
    }

    /** The current context when its daemon is here, else `default` when that one's is. */
    private fun findLocalContext(): List<String>? {
        var inspected = false
        for (name in listOf(null, "default")) {
            val r = runner.run(DockerCommands.local(DockerCommands.inspectContext(name)), timeouts.local) ?: continue
            if (r.exit != 0) continue
            inspected = true
            DockerParse.localContext(r.out)?.let { return listOf("--context", it) }
        }
        // A docker too old for contexts talks to the daemon here (or DOCKER_HOST's), as before.
        return if (inspected) null else emptyList()
    }

    private fun call(alias: String?, args: List<String>): SshRunner.Result? {
        if (alias != null && !controlDir.isDirectory) controlDir.mkdirs()
        return runner.run(command(alias, args) ?: return null, if (alias == null) timeouts.local else timeouts.remote)
    }

    override fun check(alias: String?): DockerHost {
        val host = find(alias)
        if (host.state != checked[key(alias)]?.state) Log.d(TAG, "${alias ?: "This computer"}: ${host.state.text}")
        put(host)
        return host
    }

    private fun find(alias: String?): DockerHost {
        if (!runner.has(if (alias == null) "docker" else "ssh")) return DockerHost(alias, if (alias == null) DockerState.NOT_INSTALLED else DockerState.UNREACHABLE)
        if (alias == null) {
            // Found again at every check: `docker context use` changes it while the app runs.
            localKnown = false
            if (localFlags() == null) return DockerHost(null, DockerState.NOT_LOCAL)
        }
        val version = call(alias, DockerCommands.VERSION)
        DockerReasons.of(version?.exit, version?.err.orEmpty(), alias != null)?.let { return DockerHost(alias, it) }
        return list(alias)
    }

    /** `docker ps`; a failure says why. */
    private fun list(alias: String?): DockerHost {
        val ps = call(alias, DockerCommands.PS)
        DockerReasons.of(ps?.exit, ps?.err.orEmpty(), alias != null)?.let { return DockerHost(alias, it) }
        val containers = DockerParse.ps(ps!!.out).map { it.copy(browsable = hasTools(alias, it.id)) }
        return DockerHost(alias, if (containers.isEmpty()) DockerState.NO_CONTAINERS else DockerState.RUNNING, containers)
    }

    /** Whether each container has the file tools, by host key and container id or name. */
    private val tools = ConcurrentHashMap<String, Boolean>()

    /** One `docker exec` per container, the first time it is listed; a check that timed out is tried again next time. */
    private fun hasTools(alias: String?, container: String): Boolean {
        val k = key(alias) + "/" + container
        tools[k]?.let { return it }
        val r = call(alias, listOf("exec", container, "sh", "-c", ContainerFiles.FIND_TOOLS)) ?: return false
        return (r.exit == 0).also { tools[k] = it }
    }

    private fun put(host: DockerHost) {
        checked[key(host.alias)] = host
        // This computer first, then the hosts as they were first checked; the home screen orders them by the SSH configuration.
        _hosts.value = checked.values.sortedWith(compareBy<DockerHost> { it.alias != null }.thenBy { it.alias })
        syncStreams()
        unmountStopped(host)
    }

    /**
     * A container that no longer runs is unmounted, so its folder closes as an unplugged drive's does. Not when its
     * host just didn't answer: the mount's own watchdog says *not responding* then.
     */
    private fun unmountStopped(host: DockerHost) {
        val m = mounts ?: return
        if (!host.state.daemonAnswers && host.state != DockerState.DAEMON_DOWN) return
        val running = host.containers.mapTo(HashSet()) { it.name }
        for (name in m.ownMounts()) {
            val t = DockerMounts.parse(name) ?: continue
            if (t.host != host.alias || t.container in running) continue
            scheduler.execute {
                try {
                    m.unmount(name)
                } catch (e: IOException) {
                    Log.w(TAG, "Can't unmount $name", e)
                }
            }
        }
    }

    override suspend fun mount(host: String?, container: String): String {
        if (host == null && localFlags() == null) throw IOException(DockerState.NOT_LOCAL.text)
        val m = mounts ?: throw IOException("browsing a container needs sshfs (the sshfs package)")
        val listed = checked[key(host)]?.containers?.firstOrNull { it.name == container }?.browsable == true
        // A remembered folder opened before its host was checked in this run.
        if (!listed && !runInterruptible(Dispatchers.IO) { hasTools(host, container) }) {
            throw IOException("$container isn't running or has no file tools inside")
        }
        if (host != null && !controlDir.isDirectory) controlDir.mkdirs()
        if (!uploads.isDirectory && !uploads.mkdirs()) throw IOException("can't create ${uploads.path}")
        val shell = ShellSessions(SHELLS) {
            ShellSession(
                open = { command(host, listOf("exec", "-i", container, "sh"))?.let(runner::spawn) },
                once = { script -> command(host, listOf("exec", "-i", container, "sh", "-c", script))?.let(runner::spawn) },
                timeoutMs = if (host == null) timeouts.local else timeouts.remote,
            )
        }
        return m.mountServed(
            DockerMounts.name(host, container),
            serve = { input, output -> SftpServer(ContainerFiles(shell), uploads).serve(input, output) },
            onEnd = shell::close,
        )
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
        private val handle = command(alias, DockerCommands.EVENTS)?.let { runner.watch(it, ::line) { if (!closed) ended() } }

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
