package com.mediaviewer.data.docker

import com.mediaviewer.data.ssh.RemoteHost
import com.mediaviewer.data.ssh.SshConfig
import kotlinx.coroutines.flow.StateFlow

/**
 * Running Docker containers of this computer and of the SSH hosts (spec §5.2 item 9, Linux only): the home
 * screen's *Docker* section and the *Docker* block in Settings. Everything goes through the `docker` program,
 * on an SSH host as `ssh <alias> docker …`. A container is browsed as an sshfs mount whose transport is
 * `docker exec -i <container> <sftp-server>`, beside the SSH hosts' mounts ([DockerMounts]).
 */
interface DockerSource {
    /** Every host checked in this run, with what its check found. */
    val hosts: StateFlow<List<DockerHost>>

    /** `docker version`, then `docker ps` on this computer ([alias] null) or an SSH host. Blocking; the result also goes into [hosts]. */
    fun check(alias: String?): DockerHost

    /**
     * While open (the home screen is visible), one `docker events` stream per host whose daemon answered keeps its
     * containers current. Several may be open at once (one per window); the streams stop when the last one closes.
     */
    fun watch(): AutoCloseable

    /**
     * Mounts [container] of [host] (null: this computer) and returns its folder, the container's `/`. Throws
     * [java.io.IOException] with the reason.
     */
    suspend fun mount(host: String?, container: String): String
}

/** [sftpServer]: the path of the SFTP server inside, null when it has none and can't be browsed; unknown until looked for. */
data class DockerContainer(val id: String, val name: String, val image: String, val sftpServer: String? = null)

/** What a host's check found. [text] is how Settings says it. */
enum class DockerState(val text: String) {
    RUNNING("running"),
    NO_CONTAINERS("no running containers"),
    NOT_INSTALLED("Docker not installed"),
    DAEMON_DOWN("the Docker service is not running"),
    NO_PERMISSION("no permission to use Docker (the user is not in the docker group)"),
    UNREACHABLE("host unreachable"),
    NEEDS_PASSWORD("sign-in needs a password, so it is not checked in the background"),
    HOST_KEY("its host key isn't accepted yet: connect to it in the SSH section first"),
    FAILED("Docker didn't answer");

    /** The daemon answered: the host has Docker, with or without running containers. */
    val daemonAnswers: Boolean get() = this == RUNNING || this == NO_CONTAINERS
}

/** A Docker host: this computer when [alias] is null, else the SSH host of that alias. */
data class DockerHost(val alias: String?, val state: DockerState, val containers: List<DockerContainer> = emptyList())

/** The command lines (spec §5.2 item 9). */
object DockerCommands {
    /** Answers only when the daemon does: the client alone prints no server version and exits 1. */
    val VERSION = listOf("version", "--format", "{{.Server.Version}}")
    val PS = listOf("ps", "--format", "{{json .}}")
    val EVENTS = listOf("events", "--filter", "type=container", "--format", "{{.Action}}")

    fun local(args: List<String>): List<String> = listOf("docker") + args

    /**
     * `ssh <alias> docker …`, so ~/.ssh/config applies: BatchMode, so a background check never asks for a password,
     * and one connection per host, shared through a socket in [controlDir] for a minute after the last call.
     * The remote shell splits the command again, so every word is quoted for it.
     */
    fun remote(alias: String, controlDir: String, args: List<String>): List<String> = listOf(
        "ssh",
        "-o", "BatchMode=yes",
        "-o", "ConnectTimeout=5",
        "-o", "ControlMaster=auto",
        "-o", "ControlPath=$controlDir/cm-%C",
        "-o", "ControlPersist=60",
        "--", alias,
        (listOf("docker") + args).joinToString(" ") { SshConfig.shellWord(it) },
    )
}

object DockerParse {
    /** `docker ps --format '{{json .}}'`: one object per line. A container with links has several names; the first is its own. */
    fun ps(output: String): List<DockerContainer> = output.lineSequence().mapNotNull { line ->
        val o = FlatJson.parse(line.trim()) ?: return@mapNotNull null
        val id = o["ID"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val name = o["Names"].orEmpty().substringBefore(',').ifEmpty { id.take(12) }
        DockerContainer(id, name, o["Image"].orEmpty())
    }.sortedBy { it.name.lowercase() }.toList()

    /**
     * A line of `docker events --format '{{.Action}}'` that changes which containers run. Not the `exec_create`,
     * `exec_start` and `exec_die` events every `docker exec` makes, nor health checks, or each listing would
     * list the containers again.
     */
    fun changesRunning(action: String): Boolean = action.trim().substringBefore(':') in RUNNING_CHANGES

    private val RUNNING_CHANGES = setOf("start", "restart", "die", "stop", "kill", "destroy", "rename", "pause", "unpause", "oom")
}

object DockerReasons {
    /**
     * What a failed call means: [exit] null when it didn't end in time or couldn't start, [err] its standard error,
     * [remote] when it ran through ssh. Null when it succeeded. ssh itself exits 255.
     */
    fun of(exit: Int?, err: String, remote: Boolean): DockerState? {
        if (exit == 0) return null
        if (exit == null) return if (remote) DockerState.UNREACHABLE else DockerState.DAEMON_DOWN
        val e = err.lowercase()
        if (remote && exit == 255) return when {
            "host key verification failed" in e || "remote host identification has changed" in e -> DockerState.HOST_KEY
            "permission denied (" in e || "too many authentication failures" in e -> DockerState.NEEDS_PASSWORD
            else -> DockerState.UNREACHABLE
        }
        return when {
            exit == 127 || "command not found" in e || "docker: not found" in e -> DockerState.NOT_INSTALLED
            "permission denied" in e && ("docker daemon" in e || "docker api" in e || "docker.sock" in e) -> DockerState.NO_PERMISSION
            "cannot connect to the docker daemon" in e || "is the docker daemon running" in e ||
                "failed to connect to the docker api" in e || "error during connect" in e -> DockerState.DAEMON_DOWN
            else -> DockerState.FAILED
        }
    }
}

object DockerRules {
    /**
     * The hosts of the home screen's *Docker* section and their containers that can be browsed (an SFTP server inside):
     * hosts whose daemon answered and that have such a container,
     * this computer first, then SSH hosts in the order of [aliases] (the SSH configuration's).
     */
    fun shown(hosts: List<DockerHost>, aliases: List<String>): List<DockerHost> =
        hosts.filter { it.state == DockerState.RUNNING }
            .map { h -> h.copy(containers = h.containers.filter { it.sftpServer != null }) }
            .filter { it.containers.isNotEmpty() }
            .sortedBy { h -> h.alias?.let { a -> aliases.indexOf(a).let { if (it < 0) Int.MAX_VALUE else it } } ?: -1 }

    /** The SSH hosts checked when the home screen opens: Docker was found on them before, and the probe reached them just now. */
    fun toCheck(remembered: Set<String>, hosts: List<RemoteHost>): List<String> =
        hosts.filter { it.alias in remembered && it.reachable == true }.map { it.alias }
}

/**
 * Containers mounted with sshfs beside the SSH hosts (spec §5.2 item 9): the mount folder's name is
 * `docker+<container>` for this computer and `docker+<container>+<alias>` for an SSH host, so remembered folders
 * in a container stay valid while it keeps its name. Container names can't hold `+`.
 */
object DockerMounts {
    private const val PREFIX = "docker+"

    data class Target(val host: String?, val container: String)

    fun name(host: String?, container: String): String = PREFIX + container + (host?.let { "+$it" } ?: "")

    /** The container a mount folder's name stands for; null for an SSH host's. */
    fun parse(name: String): Target? {
        if (!name.startsWith(PREFIX)) return null
        val rest = name.removePrefix(PREFIX)
        val container = rest.substringBefore('+').takeIf { it.isNotEmpty() } ?: return null
        return Target(rest.substringAfter('+', "").takeIf { it.isNotEmpty() }, container)
    }

    /** How the location bar and the home screen name a mount: `nas · web`, `web` on this computer, an SSH host by its alias. */
    fun label(name: String): String = parse(name)?.let { t -> t.host?.let { "$it · ${t.container}" } ?: t.container } ?: name

    /** Where distributions put the OpenSSH SFTP server: Debian and Ubuntu, Alpine and Arch, Fedora and RHEL, then others. */
    val SFTP_SERVERS = listOf(
        "/usr/lib/openssh/sftp-server", "/usr/lib/ssh/sftp-server", "/usr/libexec/openssh/sftp-server",
        "/usr/libexec/sftp-server", "/usr/lib/sftp-server", "/usr/sbin/sftp-server",
    )

    /** `docker exec <id> sh -c <this>` prints the first [SFTP_SERVERS] path that exists, or exits 1. */
    val FIND_SFTP = "for p in ${SFTP_SERVERS.joinToString(" ")}; do [ -x \"\$p\" ] && { echo \"\$p\"; exit 0; }; done; exit 1"

    /** The SFTP server a container's lookup printed; null when it found none. */
    fun sftpServer(exit: Int?, out: String): String? =
        out.lineSequence().map { it.trim() }.firstOrNull { it in SFTP_SERVERS }?.takeIf { exit == 0 }

    /**
     * The script sshfs runs instead of ssh ([command]: `docker exec -i <container> <sftp-server>`, through ssh for a host).
     * sshfs passes ssh options, a host and `-s sftp`, which it ignores.
     */
    fun transport(command: List<String>): String = "#!/bin/sh\nexec " + command.joinToString(" ") { SshConfig.shellWord(it) } + "\n"
}

/**
 * The flat JSON objects `docker ps --format '{{json .}}'` prints: string keys, and string, number, boolean or null
 * values, all returned as strings. A nested object or array is skipped. Null for a line that isn't one.
 */
object FlatJson {
    fun parse(s: String): Map<String, String>? = try {
        Reader(s).obj()
    } catch (e: IllegalArgumentException) {
        null
    }

    private class Reader(val s: String) {
        var i = 0

        fun obj(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            expect('{')
            if (peek() == '}') {
                i++
                return out.also { end() }
            }
            while (true) {
                val key = string()
                expect(':')
                value()?.let { out[key] = it }
                when (next()) {
                    ',' -> continue
                    '}' -> return out.also { end() }
                    else -> fail()
                }
            }
        }

        private fun end() {
            if (peek() != null) fail()
        }

        private fun value(): String? = when (peek()) {
            '"' -> string()
            '{', '[' -> null.also { skipNested() }
            else -> {
                val start = i
                while (i < s.length && s[i] !in ",}] \t") i++
                val word = s.substring(start, i)
                if (word.isEmpty()) fail()
                word.takeIf { it != "null" }
            }
        }

        private fun skipNested() {
            var depth = 0
            while (i < s.length) {
                when (s[i]) {
                    '"' -> {
                        string()
                        continue
                    }
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth == 0) {
                        i++
                        return
                    }
                }
                i++
            }
            fail()
        }

        private fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (i >= s.length) fail()
                        when (val e = s[i++]) {
                            'n' -> b.append('\n')
                            't' -> b.append('\t')
                            'r' -> b.append('\r')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                                i += 4
                            }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
            fail()
        }

        private fun peek(): Char? {
            while (i < s.length && s[i].isWhitespace()) i++
            return s.getOrNull(i)
        }

        private fun next(): Char? = peek().also { i++ }

        private fun expect(c: Char) {
            if (next() != c) fail()
        }

        private fun fail(): Nothing = throw IllegalArgumentException("not a JSON object at $i")
    }
}
