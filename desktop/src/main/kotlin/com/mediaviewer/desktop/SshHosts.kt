package com.mediaviewer.desktop

import com.mediaviewer.data.fs.FolderPages
import com.mediaviewer.data.fs.FolderPoll
import com.mediaviewer.data.fs.FolderScanner
import com.mediaviewer.data.fs.FolderWatcher
import com.mediaviewer.data.fs.PagedListing
import com.mediaviewer.data.fs.Volume
import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.docker.DockerMounts
import com.mediaviewer.data.ssh.AlreadyConnecting
import com.mediaviewer.data.ssh.HostKeyDeclined
import com.mediaviewer.data.ssh.HostKeyQuestion
import com.mediaviewer.data.ssh.HostPaths
import com.mediaviewer.data.ssh.PROBE_MS
import com.mediaviewer.data.ssh.RemoteHost
import com.mediaviewer.data.ssh.RemoteHosts
import com.mediaviewer.data.ssh.SshConfig
import com.mediaviewer.data.ssh.SshHost
import com.mediaviewer.data.ssh.SshMounts
import com.mediaviewer.platform.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

private const val TAG = "SshHosts"

/** The programs SSH browsing runs: ssh, sshfs, ssh-keygen, ssh-keyscan and fusermount3. Tests put a fake in its place. */
interface SshRunner {
    class Result(val exit: Int, val out: String, val err: String)

    /**
     * Runs [cmd] with [env] added and [input] on its standard input. Null when the program can't be started
     * or didn't end within [timeoutMs] (it is killed then). Interruptible: an interrupt kills it too.
     */
    fun run(cmd: List<String>, timeoutMs: Long, env: Map<String, String> = emptyMap(), input: String? = null): Result?

    /** [program] is on PATH. */
    fun has(program: String): Boolean

    /** Starts [cmd] and calls [onLine] for each line it prints, until closed; null when it can't be started. */
    fun watch(cmd: List<String>, onLine: (String) -> Unit): AutoCloseable?

    /** Starts [cmd] with its pipes for the caller; null when it can't be started. */
    fun start(cmd: List<String>): Process? = null
}

object ProcessSshRunner : SshRunner {
    override fun run(cmd: List<String>, timeoutMs: Long, env: Map<String, String>, input: String?): SshRunner.Result? {
        val p = try {
            ProcessBuilder(cmd).apply { environment().putAll(env) }.start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't run ${cmd.first()}", e)
            return null
        }
        // Read as it comes: sshfs leaves ssh running with our stderr, so the stream never ends after a mount.
        val out = StringBuffer()
        val err = StringBuffer()
        drain(p.inputStream, out)
        drain(p.errorStream, err)
        try {
            p.outputStream.use { o -> input?.let { o.write(it.toByteArray()) } }
        } catch (e: IOException) {
            // It ended before reading its input; its exit code tells why.
        }
        try {
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly()
                return null
            }
        } catch (e: InterruptedException) {
            p.destroyForcibly()
            throw e
        }
        // What the pipes still hold.
        Thread.sleep(50)
        return SshRunner.Result(p.exitValue(), out.toString(), err.toString())
    }

    private fun drain(stream: InputStream, into: StringBuffer) = thread(isDaemon = true, name = "ssh-output") {
        try {
            stream.bufferedReader().use { r ->
                val buf = CharArray(1024)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    into.append(buf, 0, n)
                }
            }
        } catch (e: IOException) {
            // The process was killed.
        }
    }

    override fun has(program: String): Boolean =
        System.getenv("PATH").orEmpty().split(':').any { it.isNotEmpty() && File(it, program).canExecute() }

    override fun watch(cmd: List<String>, onLine: (String) -> Unit): AutoCloseable? = stream(cmd, onLine)

    /**
     * Starts [cmd] with [env] added: [onLine] gets each line of its standard output, and of its standard error with
     * [mergeErrors] (else that is discarded); [onEnd] its exit code once it ends, closed or not. [closeInput] closes its
     * standard input at once. Closing the handle kills it. Null when it can't be started.
     */
    fun stream(
        cmd: List<String>,
        onLine: (String) -> Unit,
        onEnd: (Int) -> Unit = {},
        mergeErrors: Boolean = true,
        env: Map<String, String> = emptyMap(),
        closeInput: Boolean = false,
    ): AutoCloseable? {
        val p = try {
            ProcessBuilder(cmd).apply {
                environment().putAll(env)
                if (mergeErrors) redirectErrorStream(true) else redirectError(ProcessBuilder.Redirect.DISCARD)
            }.start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't run ${cmd.first()}", e)
            return null
        }
        if (closeInput) p.outputStream.close()
        thread(isDaemon = true, name = "watch ${cmd.first()}") {
            try {
                p.inputStream.bufferedReader().forEachLine(onLine)
            } catch (e: IOException) {
                // Closed.
            }
            onEnd(p.waitFor())
        }
        return AutoCloseable { p.destroy() }
    }

    override fun start(cmd: List<String>): Process? = try {
        ProcessBuilder(cmd).start()
    } catch (e: IOException) {
        Log.w(TAG, "Can't run ${cmd.first()}", e)
        null
    }
}

/**
 * SSH hosts browsed as folders (spec §5.2 item 8): the Host entries of the SSH client configuration,
 * each mounted with the system's sshfs at `[root]/<alias>` (its `/`, so every folder there can be opened; it opens
 * at the remote home folder, [homeOf]) and read through
 * `java.io.File`. Keys and the agent sign in silently; passwords and passphrases go to the desktop's
 * askpass program, so the app keeps no secrets. A host unused for [Timeouts.idle] is unmounted, and
 * every mount made here is unmounted when the app quits. Mounts left by a crashed run are cleaned up
 * by [cleanStale].
 *
 * Every call into a mount has a watchdog ([Timeouts.probe]): a host whose folder stops answering is
 * *not responding*, its listings fail at once, and the window never waits on it. sshfs itself
 * reconnects, and ServerAliveInterval × ServerAliveCountMax notices a dead connection.
 *
 * Docker containers are mounted here too ([mountServed], spec §5.2 item 9), under the names [DockerMounts] gives, so
 * they share the watchdog, the polls, the idle unmount and the clean-up; they aren't in [hosts].
 */
class SshHosts(
    private val runner: SshRunner = ProcessSshRunner,
    private val root: File = defaultRoot(),
    private val config: File = File(System.getProperty("user.home"), ".ssh/config"),
    private val mountTable: () -> String = { File("/proc/self/mounts").readText() },
    private val timeouts: Timeouts = Timeouts(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val env: (String) -> String? = System::getenv,
    /** A TCP connect within the timeout (ms); true when it was accepted. */
    private val connect: (host: String, port: Int, timeoutMs: Int) -> Boolean = ::tcpConnect,
    /** An open folder's listing for its poll; tests make it slow. */
    private val listFolder: (File) -> Array<File>? = { it.listFiles() },
) : RemoteHosts {
    /** In ms; tests shorten them. */
    data class Timeouts(
        /** A mount, long enough to type a password into askpass. */
        val mount: Long = 120_000L,
        /** ssh -G, ssh-keygen, ssh-keyscan, fusermount3. */
        val command: Long = 10_000L,
        /** One call into a mount: listing the folder that is open, or its root. */
        val probe: Long = 5_000L,
        /** How often the watchdog probes each mount and the idle timer looks. */
        val tick: Long = 5_000L,
        /** How often an open folder on a host is listed again (inotify sees nothing on sshfs). */
        val poll: Long = 3_000L,
        /** Unused this long, a host is unmounted. */
        val idle: Long = 10 * 60_000L,
        /** A network change is probed once the changes stop for this long (a Wi-Fi switch comes as a burst). */
        val settle: Long = 1_500L,
    )

    override val available: Boolean by lazy { runner.has("sshfs") && runner.has("ssh") }

    private val resolved = ConcurrentHashMap<String, SshHost>()
    private var aliases: List<String> = emptyList()

    /** Mounts this process made, with their last use. */
    private val lastUse = ConcurrentHashMap<String, Long>()
    private val notResponding: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val mounting: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _hosts = MutableStateFlow<List<RemoteHost>>(emptyList())
    override val hosts: StateFlow<List<RemoteHost>> = _hosts.asStateFlow()

    private val _connected = MutableStateFlow<Set<String>>(emptySet())
    override val connected: StateFlow<Set<String>> = _connected.asStateFlow()

    private val calls = Executors.newCachedThreadPool(com.mediaviewer.data.blockingThreads("ssh-call"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var ticker: Thread? = null

    override fun reload() {
        if (!available) return
        watchNetwork()
        aliases = SshConfig.aliases(config)
        for (a in aliases) {
            if (resolved.containsKey(a)) continue
            val r = runner.run(listOf("ssh", "-G", a), timeouts.command) ?: continue
            if (r.exit == 0) resolved[a] = SshConfig.resolved(a, r.out) else Log.w(TAG, "ssh -G $a: ${r.err.trim()}")
        }
        publish()
    }

    private fun publish() {
        val mounted = mountedNow()
        _connected.value = mounted.filterTo(HashSet()) { it !in notResponding }
        _hosts.value = aliases.map { a ->
            val h = resolved[a]
            RemoteHost(a, h?.address ?: a, mounted = a in mounted, responding = a !in notResponding, proxied = h?.proxied == true, reachable = reach[a])
        }
    }

    /** The last probe's answer per alias. */
    private val reach = ConcurrentHashMap<String, Boolean>()

    override fun probe() {
        if (!available) return
        val targets = aliases.mapNotNull { resolved[it] }.filter { !it.proxied }
        val answers = targets.map { h -> h.alias to calls.submit<Boolean> { connect(h.hostName, h.port, PROBE_MS) } }
        for ((alias, f) in answers) {
            reach[alias] = try {
                f.get(PROBE_MS + 1_000L, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                f.cancel(true)
                false
            } catch (e: ExecutionException) {
                false
            }
        }
        publish()
    }

    override fun hostKeys(alias: String): List<SshMounts.Key> {
        val host = resolved[alias] ?: return emptyList()
        return SshMounts.keys(keygen(host))
    }

    private var network: AutoCloseable? = null
    private val settler = Executors.newSingleThreadScheduledExecutor(com.mediaviewer.data.blockingThreads("ssh-network"))
    private var pending: java.util.concurrent.ScheduledFuture<*>? = null

    /**
     * Probes again when the network changes: `ip monitor` prints a line for each address or route change, so
     * nothing polls. Without `ip`, hosts are probed only when the home screen opens.
     */
    @Synchronized
    private fun watchNetwork() {
        if (network != null) return
        network = runner.watch(listOf("ip", "monitor", "address", "route")) { networkChanged() } ?: AutoCloseable {}
    }

    @Synchronized
    private fun networkChanged() {
        pending?.cancel(false)
        pending = settler.schedule(Runnable { probe() }, timeouts.settle, TimeUnit.MILLISECONDS)
    }

    /** Aliases whose folder is an sshfs mount now, made here or not. */
    private fun mountedNow(): Set<String> = try {
        SshMounts.sshfsMounts(mountTable(), root.path).mapNotNullTo(HashSet()) { SshMounts.aliasOf(it, root.path) }
    } catch (e: IOException) {
        emptySet()
    }

    override fun sshCommand(alias: String): String =
        resolved[alias]?.let(SshConfig::command) ?: "ssh " + SshConfig.shellWord(alias)

    override fun hostName(alias: String): String? = resolved[alias]?.hostName

    override fun hostOf(path: String?): String? = SshMounts.aliasOf(path, root.path)

    override fun folderOf(alias: String): String = File(root, alias).path

    override fun homeOf(alias: String): String? = homes[alias]

    /** Remote home folders of the hosts mounted in this run. */
    private val homes = ConcurrentHashMap<String, String>()

    /**
     * [alias]'s home folder, read through its mount: the user `ssh -G` resolved, in the host's /etc/passwd; else
     * /home/<user> (or /root) when it is there; else `/`.
     */
    private fun readHome(alias: String): String {
        val dir = File(folderOf(alias))
        val user = resolved[alias]?.user ?: env("USER") ?: return "/"
        val fromPasswd = guarded(alias) {
            File(dir, "etc/passwd").takeIf { it.isFile }?.useLines { lines ->
                lines.map { it.split(':') }.firstOrNull { it.size >= 6 && it[0] == user }?.get(5)
            }
        }
        val guess = if (user == "root") "/root" else "/home/$user"
        val home = fromPasswd?.takeIf { it.startsWith("/") }
            ?: guess.takeIf { guarded(alias) { File(dir, it.removePrefix("/")).isDirectory } == true }
            ?: "/"
        return home.trimEnd('/').ifEmpty { "/" }
    }

    override fun isMounted(alias: String): Boolean = alias in mountedNow()

    override fun isResponding(alias: String): Boolean = alias !in notResponding

    override fun touch(path: String) {
        val alias = hostOf(path) ?: return
        if (lastUse.containsKey(alias)) lastUse[alias] = clock()
    }

    /** The mounted hosts and containers, as volumes: the location bar shows the alias (`nas · web` for a container), and Up stops at the mount. */
    fun volumes(): List<Volume> = ownMounts().sorted().map { a ->
        Volume(folderOf(a), DockerMounts.label(a), removable = false, freeBytes = 0, totalBytes = 0, remoteHost = true)
    }

    /** What this process mounted and is still mounted. */
    fun ownMounts(): List<String> {
        val mounted = mountedNow()
        return lastUse.keys.filter { it in mounted }
    }

    /** Mounts [alias]'s `/` and returns its home folder there, where it opens. */
    override suspend fun mount(alias: String, askHostKey: suspend (HostKeyQuestion) -> Boolean): String {
        val dir = mountHost(alias, askHostKey)
        val home = homes[alias] ?: runInterruptible(Dispatchers.IO) { readHome(alias) }.also { homes[alias] = it }
        return if (home == "/") dir else dir + home
    }

    private suspend fun mountHost(alias: String, askHostKey: suspend (HostKeyQuestion) -> Boolean): String = mountAt(alias) { dir ->
        val host = resolved[alias] ?: runInterruptible(Dispatchers.IO) { resolve(alias) }
        // Null: the configuration turns the check off (StrictHostKeyChecking no), and the app doesn't override it.
        var strict: String? = "yes".takeIf { host.checksHostKey }
        var expected: String? = null
        if (strict != null && !runInterruptible(Dispatchers.IO) { isKnown(host) }) {
            if (host.proxied) {
                // No key scan through a proxy: ssh shows the fingerprint itself, through askpass.
                strict = "ask"
            } else {
                val key = runInterruptible(Dispatchers.IO) { scanKey(host) }
                if (!askHostKey(HostKeyQuestion(alias, host.address, key.type, key.fingerprint))) throw HostKeyDeclined(alias)
                strict = "accept-new"
                expected = key.fingerprint
            }
        }
        runInterruptible(Dispatchers.IO) {
            if (isMounted(alias)) fusermount(dir, lazy = true)
            val options = listOfNotNull(
                "reconnect", "ServerAliveInterval=15", "ServerAliveCountMax=3", "ConnectTimeout=10",
                strict?.let { "StrictHostKeyChecking=$it" }, "idmap=user",
                // The host's `/` is mounted: an absolute link points inside the mount, not at this computer's files.
                "transform_symlinks",
            )
            sshfs("$alias:/", dir, options, askpassEnv())
            // A key that is in none of the files (UserKnownHostsFile /dev/null) can't be compared: the host stays grey.
            val now = SshMounts.keys(keygen(host))
            if (expected != null && now.isNotEmpty() && now.none { it.fingerprint == expected }) {
                fusermount(dir, lazy = true)
                throw IOException("its host key changed while connecting; try again and compare the fingerprint")
            }
        }
    }

    /**
     * Mounts a Docker container's `/` under [name] ([DockerMounts.name]) with `sshfs -o passive`, which speaks SFTP over
     * its own input and output: [serve] answers it on a thread of its own until sshfs ends (at the unmount), then
     * [onEnd] runs. Files show as the user's own (`uid`, `gid`). [checkModes]: the kernel checks the modes [serve] gives
     * (`default_permissions`), so a write to a read-only file is refused at once, not after a copy. Throws [IOException] with the reason.
     */
    suspend fun mountServed(
        name: String, serve: (InputStream, java.io.OutputStream) -> Unit, onEnd: () -> Unit, checkModes: Boolean = false, pages: FolderPages? = null,
    ): String = mountAt(name) { dir ->
        runInterruptible(Dispatchers.IO) {
            if (isMounted(name)) fusermount(dir, lazy = true)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("can't create ${dir.path}")
            // transform_symlinks: an absolute link points inside the container's mount, not at this computer's files.
            val options = "passive,transform_symlinks,uid=${uid()},gid=${gid()}" + if (checkModes) ",default_permissions" else ""
            val p = runner.start(listOf("sshfs", "$name:/", dir.path, "-f", "-o", options))
            if (p == null) {
                onEnd()
                throw IOException("can't run sshfs")
            }
            val err = StringBuffer()
            thread(isDaemon = true, name = "sshfs-errors $name") {
                try {
                    p.errorStream.bufferedReader().forEachLine { err.append(it).append('\n') }
                } catch (e: IOException) {
                    // Ended.
                }
            }
            if (pages != null) pagers[name] = pages
            thread(isDaemon = true, name = "sftp $name") {
                try {
                    serve(p.inputStream, p.outputStream)
                } catch (e: IOException) {
                    Log.d(TAG, "$name: ${e.message}")
                } finally {
                    if (pages != null) pagers.remove(name, pages)
                    p.destroy()
                    onEnd()
                }
            }
            // sshfs mounts once the first requests are answered; it stays running until the unmount.
            val end = System.currentTimeMillis() + timeouts.command
            while (!isMounted(name)) {
                if (!p.isAlive) throw IOException(lastLine(err.toString()) ?: "sshfs ended without mounting it")
                if (System.currentTimeMillis() > end) {
                    p.destroy()
                    throw IOException("not responding")
                }
                Thread.sleep(50)
            }
        }
    }

    /** Runs [connect] to mount [name] at its folder, unless it is mounted and answers; one connection per name at a time. */
    private suspend fun mountAt(name: String, connect: suspend (File) -> Unit): String {
        val dir = File(root, name)
        if (isMounted(name) && name !in notResponding) {
            lastUse[name] = clock()
            return dir.path
        }
        if (!mounting.add(name)) throw AlreadyConnecting()
        try {
            connect(dir)
            notResponding.remove(name)
            lastUse[name] = clock()
            startTicker()
            publish()
            return dir.path
        } finally {
            mounting.remove(name)
            // A failed or stopped mount leaves no empty folder that would open as the host's (rmdir fails on a mount point).
            if (!isMounted(name)) dir.delete()
        }
    }

    private fun resolve(alias: String): SshHost {
        val r = runner.run(listOf("ssh", "-G", alias), timeouts.command) ?: throw IOException("ssh didn't answer")
        if (r.exit != 0) throw IOException(lastLine(r.err) ?: "ssh -G failed")
        return SshConfig.resolved(alias, r.out).also { resolved[alias] = it }
    }

    /**
     * `ssh-keygen [-l] -F <name> -f <file>` over each of the files ssh looks in for [host]'s key ([SshHost.knownHostsFiles]),
     * not only ~/.ssh/known_hosts: the output of those that have the name (exit 0). A certificate authority's line
     * counts, as ssh trusts the host's certificate.
     */
    private fun findKey(host: SshHost, fingerprints: Boolean): List<String> = host.knownHostsFiles.mapNotNull { file ->
        val cmd = listOf("ssh-keygen") + (if (fingerprints) listOf("-l") else emptyList()) + listOf("-F", SshConfig.knownHostsName(host), "-f", file)
        runner.run(cmd, timeouts.command)?.takeIf { it.exit == 0 }?.out
    }

    private fun keygen(host: SshHost): String = findKey(host, fingerprints = true).joinToString("")

    private fun isKnown(host: SshHost): Boolean = findKey(host, fingerprints = false).isNotEmpty()

    private fun scanKey(host: SshHost): SshMounts.Key {
        val scan = runner.run(listOf("ssh-keyscan", "-T", "5", "-p", host.port.toString(), host.hostName), timeouts.command)
            ?: throw IOException("${host.hostName} didn't answer")
        if (scan.out.isBlank()) throw IOException("${host.hostName} didn't show its host key")
        val fp = runner.run(listOf("ssh-keygen", "-l", "-f", "-"), timeouts.command, input = scan.out)?.out.orEmpty()
        return SshMounts.preferred(SshMounts.keys(fp)) ?: throw IOException("the host key of ${host.hostName} couldn't be read")
    }

    private fun sshfs(source: String, dir: File, options: List<String>, env: Map<String, String>) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("can't create ${dir.path}")
        val r = runner.run(listOf("sshfs", source, dir.path, "-o", options.joinToString(",")), timeouts.mount, env)
        if (r == null) {
            fusermount(dir, lazy = true)
            throw IOException("not responding")
        }
        if (r.exit != 0) throw IOException(lastLine(r.err) ?: "sshfs failed")
        if (!isMounted(dir.name)) throw IOException("sshfs ended without mounting it")
    }

    /**
     * The desktop's askpass program for passwords and passphrases (and, behind a proxy, the host key):
     * `SSH_ASKPASS` when set, else ksshaskpass (KDE) or another one installed.
     */
    private fun askpassEnv(): Map<String, String> {
        val askpass = env("SSH_ASKPASS")?.takeIf { it.isNotEmpty() }
            ?: listOf("/usr/bin/ksshaskpass", "/usr/lib/ssh/ssh-askpass", "/usr/bin/ssh-askpass", "/usr/lib/openssh/gnome-ssh-askpass", "/usr/libexec/openssh/ssh-askpass")
                .firstOrNull { File(it).canExecute() }
            ?: return emptyMap()
        return mapOf("SSH_ASKPASS" to askpass, "SSH_ASKPASS_REQUIRE" to "prefer")
    }

    private fun fusermount(dir: File, lazy: Boolean): Boolean {
        val r = runner.run(listOf("fusermount3", "-u") + (if (lazy) listOf("-z") else emptyList()) + dir.path, timeouts.command)
        return r?.exit == 0
    }

    override fun unmount(alias: String) {
        val dir = File(root, alias)
        // A busy or hung mount goes lazily: detached now, gone once nothing uses it.
        if (isMounted(alias) && !fusermount(dir, lazy = false) && !fusermount(dir, lazy = true)) {
            throw IOException("fusermount3 couldn't unmount ${dir.path}")
        }
        lastUse.remove(alias)
        notResponding.remove(alias)
        dir.delete()
        publish()
    }

    /** Every mount made by this process, when the app quits. */
    fun unmountAll() {
        for (alias in lastUse.keys.toList()) {
            try {
                unmount(alias)
            } catch (e: IOException) {
                Log.w(TAG, "Can't unmount $alias", e)
            }
        }
    }

    /**
     * At start: sshfs mounts under [root] left by a run that crashed are unmounted and their folders removed.
     * Skipped while another copy of the app holds the lock, as the mounts are that copy's.
     */
    fun cleanStale() {
        if (!available || lock() == null) return
        for (mp in SshMounts.sshfsMounts(mountTable(), root.path)) {
            Log.d(TAG, "Unmounting $mp, left by an earlier run")
            fusermount(File(mp), lazy = true)
        }
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { it.delete() }
    }

    private var staleLock: FileLock? = null

    private fun lock(): FileLock? {
        staleLock?.let { return it }
        if (!root.isDirectory && !root.mkdirs()) return null
        return try {
            FileChannel.open(File(root, ".lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock().also { staleLock = it }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Runs [block] on a call thread with the probe watchdog. A timeout marks the host not responding and
     * returns null; the stuck thread is left behind, as a hung FUSE call can't be interrupted.
     */
    fun <T> guarded(alias: String, block: () -> T): T? {
        if (alias in notResponding) return null
        val f: Future<T> = calls.submit<T> { block() }
        return try {
            f.get(timeouts.probe, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            f.cancel(true)
            if (notResponding.add(alias)) {
                Log.w(TAG, "$alias is not responding")
                publish()
            }
            null
        } catch (e: ExecutionException) {
            null
        } catch (e: InterruptedException) {
            // A folder's poll stopped while waiting.
            f.cancel(true)
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun served(alias: String) = DockerMounts.parse(alias) != null || AwsMounts.parse(alias) != null

    /** Mounts whose folders are listed page by page from the source ([PagedListing]): buckets. */
    private val pagers = ConcurrentHashMap<String, FolderPages>()

    /** [dir]'s path inside [alias]'s mount: `/` for its top. */
    private fun inside(alias: String, dir: String) = dir.removePrefix(folderOf(alias)).ifEmpty { "/" }

    override fun scan(dir: String, showHidden: Boolean): Flow<FolderScanner.Event> {
        val alias = hostOf(dir) ?: return FolderScanner.scan(dir, showHidden)
        pagers[alias]?.let { pages ->
            // Its poll waits while it lists, as for a folder listed through sshfs.
            return PagedListing.scan(dir, inside(alias, dir), pages, showHidden)
                .onStart { scanning.merge(dir, 1, Int::plus) }
                .onCompletion {
                    scanning.computeIfPresent(dir) { _, n -> (n - 1).takeIf { it > 0 } }
                    polls.filter { it.path == dir }.forEach { it.wake() }
                }
        }
        return channelFlow {
            val inside = if (alias in notResponding) null else staysInMount(alias, dir)
            if (inside == null) {
                send(FolderScanner.Event.Failed("$alias is not responding"))
                return@channelFlow
            }
            // A link on the host to an absolute path, once mounted, points at this computer's folders: never listed as the host's.
            if (!inside) {
                escaped.add(dir)
                send(FolderScanner.Event.Failed("a link to this computer's own files, outside ${DockerMounts.label(alias)}: not opened"))
                return@channelFlow
            }
            // A link changed on the host since: the folder is the host's again, and its poll lists it.
            escaped.remove(dir)
            scanning.merge(dir, 1, Int::plus)
            try {
                // In a scope of its own: a listing stuck in the kernel can't be cancelled, and the flow mustn't wait for it.
                val producer = scope.launch {
                    try {
                        FolderScanner.scan(dir, showHidden, served(alias)).collect { send(it) }
                    } catch (e: ClosedSendChannelException) {
                        // The listing was closed.
                    }
                }
                while (producer.isActive) {
                    if (alias in notResponding) {
                        producer.cancel()
                        send(FolderScanner.Event.Failed("$alias is not responding"))
                        return@channelFlow
                    }
                    delay(200)
                }
            } finally {
                scanning.computeIfPresent(dir) { _, n -> (n - 1).takeIf { it > 0 } }
                // The folder's poll takes its first listing now.
                polls.filter { it.path == dir }.forEach { it.wake() }
            }
        }
    }

    /** Folders [scan] refused as links out of their mount: their polls list nothing. */
    private val escaped: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun insideMount(path: String): Boolean {
        val alias = hostOf(path) ?: return false
        if (!isMounted(alias) || alias in notResponding) return false
        val parent = File(path).parent ?: return false
        return staysInMount(alias, parent) == true
    }

    /** [HostPaths.staysInside] for [alias]'s mount; null when the host doesn't answer in time. */
    private fun staysInMount(alias: String, path: String): Boolean? = guarded(alias) { HostPaths.staysInside(folderOf(alias), path) }

    /** Folders [scan] is listing, with how many listings: their polls wait, so a slow link lists each folder once at a time. */
    private val scanning = ConcurrentHashMap<String, Int>()

    private val polls = CopyOnWriteArraySet<Poll>()

    /** Live updates for folders on a host: listed again every [Timeouts.poll] and when the window gets the focus. */
    val watcher = FolderWatcher { path, onEvent ->
        val alias = hostOf(path)
        if (alias == null) NioFolderWatcher.watch(path, onEvent) else Poll(alias, path, onEvent).also { polls.add(it) }
    }

    /** The window got the focus: every open folder on a host is listed again now. */
    fun pollNow() = polls.forEach { it.wake() }

    /** Whether each app window is on screen (not minimised), by window; a closed one is forgotten ([windowShown] with null). */
    private val windowsShown = ConcurrentHashMap<Any, Boolean>()

    fun windowShown(window: Any, shown: Boolean?) {
        val wasHidden = allWindowsHidden()
        if (shown == null) windowsShown.remove(window) else windowsShown[window] = shown
        // Back on screen: the folders skipped while hidden are listed now, not at the next interval.
        if (wasHidden && !allWindowsHidden()) pollNow()
    }

    private fun allWindowsHidden() = windowsShown.isNotEmpty() && windowsShown.values.none { it }

    /**
     * An open folder on a host, listed each [Timeouts.poll] once the folder's own [scan] has finished. A listing that
     * runs past [Timeouts.probe] (tens of thousands of files on a slow link) is left running and its answer taken at a
     * later round; it never marks the host not responding, which only the watchdog's [probe] of the mount's root decides.
     */
    private inner class Poll(val alias: String, val path: String, val onEvent: (FolderWatcher.Event) -> Unit) : FolderWatcher.Watch {
        private val wakes = LinkedBlockingQueue<Unit>()
        @Volatile private var stopped = false

        private val worker = thread(isDaemon = true, name = "poll $path") {
            var before: Map<String, FolderPoll.Stamp>? = null
            var listing: Future<Map<String, FolderPoll.Stamp>?>? = null
            while (!stopped) {
                try {
                    wakes.poll(timeouts.poll, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    break
                }
                wakes.clear()
                if (stopped) break
                if (alias in notResponding || scanning.containsKey(path) || escaped.contains(path)) continue
                touch(path)
                // Every window minimised: no one sees the folder; the focus coming back polls at once (pollNow).
                if (allWindowsHidden()) continue
                val dir = File(path)
                if (within { dir.isDirectory } == false) {
                    onEvent(FolderWatcher.Event.Gone)
                    break
                }
                val f = listing ?: calls.submit<Map<String, FolderPoll.Stamp>?> { stamps() }.also { listing = it }
                val after = try {
                    f.get(timeouts.probe, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    continue
                } catch (e: ExecutionException) {
                    null
                } catch (e: InterruptedException) {
                    break
                }
                listing = null
                if (after == null) continue
                before?.let { FolderPoll.diff(it, after).forEach(onEvent) }
                before = after
            }
            listing?.cancel(true)
        }

        /** A bucket folder of more than one page isn't polled: each round would list all of it again. */
        @Volatile private var tooBig = false

        private fun stamps(): Map<String, FolderPoll.Stamp>? {
            val pages = pagers[alias] ?: return listFolder(File(path))?.associate { it.name to FolderPoll.Stamp(it.length(), it.lastModified(), it.isDirectory) }
            if (tooBig) return null
            val page = pages.page(inside(alias, path), null)
            if (page.next != null) {
                tooBig = true
                return null
            }
            return page.entries.associate { it.name to FolderPoll.Stamp(it.attrs.size, it.attrs.mtime * 1000, it.attrs.isDirectory) }
        }

        /** [block] on a call thread for up to [Timeouts.probe]; null when it takes longer, and the host isn't marked. */
        private fun <T> within(block: () -> T): T? {
            val f = calls.submit<T> { block() }
            return try {
                f.get(timeouts.probe, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                f.cancel(true)
                null
            } catch (e: ExecutionException) {
                null
            } catch (e: InterruptedException) {
                // The poll stopped while waiting.
                f.cancel(true)
                Thread.currentThread().interrupt()
                null
            }
        }

        fun wake() {
            wakes.offer(Unit)
        }

        override fun stop() {
            stopped = true
            polls.remove(this)
            worker.interrupt()
        }
    }

    /** The watchdog and the idle timer: one thread, from the first mount on. */
    @Synchronized
    private fun startTicker() {
        if (ticker != null) return
        ticker = thread(isDaemon = true, name = "ssh-watchdog") {
            while (true) {
                try {
                    Thread.sleep(timeouts.tick)
                } catch (e: InterruptedException) {
                    return@thread
                }
                if (lastUse.isNotEmpty()) tick()
            }
        }
    }

    /** One round of the watchdog and the idle timer; tests call it directly. */
    fun tick() {
        val mounted = mountedNow()
        for (alias in lastUse.keys.toList()) {
            if (alias !in mounted) {
                // Unmounted from outside the app.
                lastUse.remove(alias)
                notResponding.remove(alias)
                continue
            }
            probe(alias)
        }
        for (alias in SshMounts.idle(lastUse, mounting + polls.map { it.alias }, clock(), timeouts.idle)) {
            Log.d(TAG, "Unmounting $alias, unused for ${timeouts.idle / 60_000} min")
            try {
                unmount(alias)
            } catch (e: IOException) {
                Log.w(TAG, "Can't unmount $alias", e)
            }
        }
        publish()
    }

    private val probes = ConcurrentHashMap<String, Future<Boolean>>()

    /** Lists [alias]'s root under the watchdog; an answer makes it responding again. A probe still stuck keeps it not responding. */
    private fun probe(alias: String) {
        probes[alias]?.let { if (!it.isDone) return }
        val f = calls.submit<Boolean> { File(root, alias).list() != null }
        probes[alias] = f
        val ok = try {
            f.get(timeouts.probe, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            false
        } catch (e: ExecutionException) {
            false
        }
        if (ok) {
            notResponding.remove(alias)
        } else if (notResponding.add(alias)) {
            Log.w(TAG, "$alias is not responding")
        }
    }

    private fun lastLine(s: String) = s.lineSequence().lastOrNull { it.isNotBlank() }?.trim()?.take(200)

    companion object {
        /** `$XDG_RUNTIME_DIR/media-viewer/ssh`: private to the user, and emptied by the system at logout. */
        fun defaultRoot(): File {
            val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.startsWith("/") } ?: "/run/user/${uid()}"
            return File(runtime, "media-viewer/ssh")
        }

        /** A TCP connect to [host]:[port] within [timeoutMs]; false when refused, unreachable or too slow. */
        fun tcpConnect(host: String, port: Int, timeoutMs: Int): Boolean = try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), timeoutMs) }
            true
        } catch (e: IOException) {
            false
        }

        private fun uid(): String = idOf("Uid:")

        private fun gid(): String = idOf("Gid:")

        private fun idOf(field: String): String = try {
            File("/proc/self/status").readLines().first { it.startsWith(field) }.split(Regex("\\s+"))[1]
        } catch (e: IOException) {
            "0"
        }
    }
}
