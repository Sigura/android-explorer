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

    /** Reads the SSH configuration again. Blocking. */
    fun reload()

    /** The alias of the host whose mount folder holds [path]; null for every other path. */
    fun hostOf(path: String?): String?

    /** The folder [alias] is mounted at, mounted or not: its remote home folder while mounted. */
    fun folderOf(alias: String): String

    fun isMounted(alias: String): Boolean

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

    /** [FolderScanner.scan] with a watchdog: a host that stops answering fails the listing instead of leaving it waiting. */
    fun scan(dir: String, showHidden: Boolean): Flow<FolderScanner.Event>
}

data class RemoteHost(
    val alias: String,
    /** `user@host:port`, or the alias until `ssh -G` resolved it. */
    val address: String,
    val mounted: Boolean,
    val responding: Boolean,
)

/** An unknown host key, shown before the first connection. */
data class HostKeyQuestion(val alias: String, val address: String, val type: String, val fingerprint: String)

class HostKeyDeclined(alias: String) : java.io.IOException("the host key of $alias wasn't accepted")

/** A second tap while the host is still connecting: the first one carries on. */
class AlreadyConnecting : java.io.IOException("already connecting")
