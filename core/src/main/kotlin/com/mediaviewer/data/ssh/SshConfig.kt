package com.mediaviewer.data.ssh

import java.io.File
import java.io.IOException
import java.nio.file.FileSystems

/** A host of `~/.ssh/config` as `ssh -G <alias>` resolves it. */
data class SshHost(
    val alias: String,
    val hostName: String,
    val user: String?,
    val port: Int,
    val hostKeyAlias: String?,
    /** Reached through ProxyJump or ProxyCommand: no direct TCP connection or key scan is possible. */
    val proxied: Boolean,
    val proxyJump: String? = null,
    val proxyCommand: String? = null,
    /** UserKnownHostsFile, then GlobalKnownHostsFile: the files ssh looks in for the host key. */
    val knownHostsFiles: List<String> = USER_KNOWN_HOSTS + GLOBAL_KNOWN_HOSTS,
    /** False when the configuration says StrictHostKeyChecking no or off: ssh connects without checking the key. */
    val checksHostKey: Boolean = true,
) {
    /** `user@host:port`, with the port only when it isn't 22, for the home screen. */
    val address: String get() = (user?.let { "$it@" } ?: "") + hostName + (if (port != 22) ":$port" else "")

    companion object {
        /** OpenSSH's defaults, which `ssh -G` prints when the configuration sets nothing. */
        val USER_KNOWN_HOSTS = listOf("known_hosts", "known_hosts2").map { System.getProperty("user.home") + "/.ssh/" + it }
        val GLOBAL_KNOWN_HOSTS = listOf("/etc/ssh/ssh_known_hosts", "/etc/ssh/ssh_known_hosts2")
    }
}

/** Reads the host list of an OpenSSH client configuration; never writes it (spec §5.2 item 8). */
object SshConfig {
    private const val MAX_DEPTH = 16

    /**
     * The aliases of the `Host` lines of [config] and the files it includes, in order and without repeats.
     * Patterns with `*` or `?` and negated ones (`!name`) are left out: they name no host to connect to.
     * Relative `Include` paths are relative to [sshDir], as ssh reads them for the user's own config.
     */
    fun aliases(config: File, sshDir: File = config.absoluteFile.parentFile): List<String> {
        val out = LinkedHashSet<String>()
        read(config, sshDir, out, 0)
        return out.toList()
    }

    private fun read(file: File, sshDir: File, out: MutableSet<String>, depth: Int) {
        if (depth > MAX_DEPTH) return
        val text = try {
            file.readText()
        } catch (e: IOException) {
            return
        }
        for (line in text.lineSequence()) {
            val (key, args) = split(line) ?: continue
            when (key) {
                "host" -> args.filter(::isAlias).forEach { out.add(it) }
                "include" -> args.flatMap { expand(it, sshDir) }.forEach { read(it, sshDir, out, depth + 1) }
            }
        }
    }

    private fun isAlias(p: String) = p.isNotEmpty() && !p.startsWith("!") && p.none { it == '*' || it == '?' }

    /** A config line as its lowercase keyword and its arguments; `Key=value` and quoted arguments too. Null for blank lines and comments. */
    fun split(line: String): Pair<String, List<String>>? {
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) return null
        val m = Regex("""^(\S+?)(?:\s*=\s*|\s+)(.*)$""").find(t) ?: return t.lowercase() to emptyList()
        return m.groupValues[1].lowercase() to words(m.groupValues[2])
    }

    private fun words(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        for (c in s) {
            when {
                c == '"' -> quoted = !quoted
                c.isWhitespace() && !quoted -> if (cur.isNotEmpty()) out.add(cur.toString()).also { cur.clear() }
                c == '#' && !quoted && cur.isEmpty() -> break
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    /** An `Include` argument as files, sorted as glob(3) sorts them; wildcards only in the file name. */
    private fun expand(arg: String, sshDir: File): List<File> {
        val home = System.getProperty("user.home")
        val path = when {
            arg.startsWith("~/") -> home + arg.substring(1)
            arg.startsWith("/") -> arg
            else -> File(sshDir, arg).path
        }
        val f = File(path)
        if (f.name.none { it == '*' || it == '?' || it == '[' }) return listOf(f)
        val matcher = FileSystems.getDefault().getPathMatcher("glob:" + f.name)
        return f.parentFile?.listFiles().orEmpty().filter { it.isFile && matcher.matches(it.toPath().fileName) }.sortedBy { it.name }
    }

    /** `ssh -G <alias>` output (lowercase keyword, a space, the value) as an [SshHost]. */
    fun resolved(alias: String, output: String): SshHost {
        val values = HashMap<String, String>()
        for (line in output.lineSequence()) {
            val key = line.substringBefore(' ').lowercase()
            if (key.isNotEmpty() && key !in values) values[key] = line.substringAfter(' ', "").trim()
        }
        fun value(k: String) = values[k]?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }
        // ssh -G prints the files with ~ expanded, or `none` for no file (OpenSSH 9.6, checked).
        fun files(k: String, default: List<String>) =
            values[k]?.let { v -> if (v.equals("none", ignoreCase = true)) emptyList() else v.split(' ').filter { it.isNotEmpty() } } ?: default
        return SshHost(
            alias = alias,
            hostName = value("hostname") ?: alias,
            user = value("user"),
            port = value("port")?.toIntOrNull() ?: 22,
            hostKeyAlias = value("hostkeyalias"),
            proxied = value("proxyjump") != null || value("proxycommand") != null,
            proxyJump = value("proxyjump"),
            proxyCommand = value("proxycommand"),
            knownHostsFiles = files("userknownhostsfile", SshHost.USER_KNOWN_HOSTS) + files("globalknownhostsfile", SshHost.GLOBAL_KNOWN_HOSTS),
            // ssh -G prints no and off as `false`.
            checksHostKey = values["stricthostkeychecking"]?.lowercase() !in setOf("false", "no", "off"),
        )
    }

    /**
     * An ssh command for [host] that works without this computer's SSH configuration, for *Copy SSH command*:
     * `ssh -p 2222 -J bastion sigura@192.168.1.10`, with the port off 22, the jump host or proxy command and
     * HostKeyAlias when set. Identity files are left out: `ssh -G` lists the default ones too, and they are
     * paths on this computer.
     */
    fun command(host: SshHost): String {
        val args = mutableListOf("ssh")
        if (host.port != 22) args += listOf("-p", host.port.toString())
        host.proxyJump?.let { args += listOf("-J", it) }
        host.proxyCommand?.let { args += listOf("-o", "ProxyCommand=$it") }
        host.hostKeyAlias?.let { args += listOf("-o", "HostKeyAlias=$it") }
        args += (host.user?.let { "$it@" } ?: "") + host.hostName
        return args.joinToString(" ", transform = ::shellWord)
    }

    /** [s] as one shell word: as it is when the shell reads nothing in it, else in single quotes. */
    fun shellWord(s: String): String =
        if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it in "._-@%+=:,/" }) s else "'" + s.replace("'", "'\\''") + "'"

    /** The name [host]'s key is filed under in known_hosts: HostKeyAlias as it is, else the host name, as `[name]:port` off port 22. */
    fun knownHostsName(host: SshHost): String = host.hostKeyAlias ?: if (host.port == 22) host.hostName else "[${host.hostName}]:${host.port}"
}
