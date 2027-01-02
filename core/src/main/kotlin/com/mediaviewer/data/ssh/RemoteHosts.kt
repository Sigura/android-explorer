package com.mediaviewer.data.ssh

import com.mediaviewer.data.fs.FolderScanner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * SSH hosts mounted as folders (spec §5.2 item 8, Linux only): the home screen's *SSH* section, and what
 * differs for a folder on one. Everything else reads a mounted host through `java.io.File` like a local folder.
 */
interface RemoteHosts {
    /** sshfs and ssh are installed; otherwise the section is left out. */
    val available: Boolean

    val hosts: StateFlow<List<RemoteHost>>

    /** The mount folder names (aliases, and Docker containers' `DockerMounts` names) mounted and answering now. */
    val connected: StateFlow<Set<String>>

    /** Reads the SSH configuration again. Blocking. */
    fun reload()

    /**
     * A TCP connect to each host's resolved address and port, all at once, [PROBE_MS] each (hosts behind
     * a proxy are left out). Blocking; the results go into [hosts].
     */
    fun probe()

    /** The keys known_hosts has for [alias] (`ssh-keygen -l -F`); empty until its key was accepted. Blocking. */
    fun hostKeys(alias: String): List<SshMounts.Key>

    /** The alias of the host whose mount folder holds [path]; null for every other path. */
    fun hostOf(path: String?): String?

    /** The folder [alias] is mounted at, mounted or not: the host's `/` while mounted (a container's or bucket's top). */
    fun folderOf(alias: String): String

    /** The remote home folder of SSH host [alias] (`/home/anton`), once a mount read it; null for containers and buckets. */
    fun homeOf(alias: String): String? = null

    fun isMounted(alias: String): Boolean

    /** *Copy SSH command*: [SshConfig.command] of the host as `ssh -G` resolved it; `ssh <alias>` until it did. */
    fun sshCommand(alias: String): String

    /** The HostName `ssh -G` resolved [alias] to; null until it did. */
    fun hostName(alias: String): String?

    /** False once a call into the mount timed out, until one answers again. */
    fun isResponding(alias: String): Boolean

    /**
     * Mounts [alias] and returns [folderOf] it. A host key not in known_hosts goes to [askHostKey] first.
     * Throws [java.io.IOException] with the reason; [HostKeyDeclined] when the key was refused, [AlreadyConnecting]
     * while an earlier call for [alias] still runs.
     */
    suspend fun mount(alias: String, askHostKey: suspend (HostKeyQuestion) -> Boolean): String

    /** Blocking. */
    fun unmount(alias: String)

    /** A folder of the host was opened or read: restarts its idle timer. */
    fun touch(path: String)

    /**
     * [path] can be changed as a file of its host: the host is mounted and answering, and [path]'s folder, read through
     * every link, is inside the host's mount ([HostPaths.staysInside]), not this computer's files a link points at.
     * False for every other path. Blocking, with the watchdog.
     */
    fun insideMount(path: String): Boolean

    /** [FolderScanner.scan] with a watchdog: a host that stops answering fails the listing instead of leaving it waiting. */
    fun scan(dir: String, showHidden: Boolean): Flow<FolderScanner.Event>
}

data class RemoteHost(
    val alias: String,
    /** `user@host:port`, or the alias until `ssh -G` resolved it. */
    val address: String,
    val mounted: Boolean,
    val responding: Boolean,
    /** Behind ProxyJump or ProxyCommand: can't be probed, so always listed. */
    val proxied: Boolean = false,
    /** The last probe's answer; null before the first one. */
    val reachable: Boolean? = null,
)

/** How a host shows on the home screen (spec §5.2 item 8). */
enum class HostRow { SHOWN, DIMMED, HIDDEN }

object HostRows {
    /**
     * Mounted, proxied, reachable and not yet probed hosts show; an unreachable one is hidden, or dimmed and
     * not tappable with *Show unavailable hosts*.
     */
    fun of(h: RemoteHost, showUnavailable: Boolean): HostRow = when {
        h.mounted || h.proxied || h.reachable != false -> HostRow.SHOWN
        showUnavailable -> HostRow.DIMMED
        else -> HostRow.HIDDEN
    }
}

const val PROBE_MS = 2_000

/** An unknown host key, shown before the first connection. */
data class HostKeyQuestion(val alias: String, val address: String, val type: String, val fingerprint: String)

class HostKeyDeclined(alias: String) : java.io.IOException("the host key of $alias wasn't accepted")

/** A second tap while the host is still connecting: the first one carries on. */
class AlreadyConnecting : java.io.IOException("already connecting")
