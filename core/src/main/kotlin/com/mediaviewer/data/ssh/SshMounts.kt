package com.mediaviewer.data.ssh

/** Where hosts are mounted, and what the mount table and `ssh-keygen` say about them (spec §5.2 item 8). */
object SshMounts {
    /** The alias whose mount folder under [root] holds [path], or null for any other path. */
    fun aliasOf(path: String?, root: String): String? {
        if (path == null || !path.startsWith("$root/")) return null
        return path.substring(root.length + 1).substringBefore('/').takeIf { it.isNotEmpty() }
    }

    /** The sshfs mount points under [root] in a `/proc/self/mounts` text; the table writes spaces as `\040`. */
    fun sshfsMounts(table: String, root: String): List<String> = table.lineSequence().mapNotNull { line ->
        val f = line.split(' ')
        if (f.size < 3 || f[2] != "fuse.sshfs") return@mapNotNull null
        unescape(f[1]).takeIf { it.startsWith("$root/") }
    }.toList()

    private fun unescape(s: String) = s.replace(Regex("""\\([0-7]{3})""")) { it.groupValues[1].toInt(8).toChar().toString() }

    /** Aliases unused for [limitMs] and not [busy]: the idle timer unmounts them. */
    fun idle(lastUse: Map<String, Long>, busy: Set<String>, now: Long, limitMs: Long): List<String> =
        lastUse.filter { (alias, t) -> alias !in busy && now - t >= limitMs }.keys.sorted()

    /** One host key as `ssh-keygen -l` prints it. */
    data class Key(val type: String, val fingerprint: String)

    /**
     * Keys from `ssh-keygen -l -F name` (`name ED25519 SHA256:…`) or `ssh-keygen -l -f -` (`256 SHA256:… host (ED25519)`).
     * Comment lines (`# Host … found`) are skipped.
     */
    fun keys(output: String): List<Key> = output.lineSequence().mapNotNull { line ->
        if (line.startsWith("#")) return@mapNotNull null
        val words = line.trim().split(Regex("\\s+"))
        val at = words.indexOfFirst { it.startsWith("SHA256:") || it.startsWith("MD5:") }
        if (at < 0) return@mapNotNull null
        val last = words.last()
        val type = if (last.startsWith("(") && last.endsWith(")")) last.trim('(', ')') else words.getOrNull(at - 1) ?: return@mapNotNull null
        Key(type.uppercase(), words[at])
    }.toList()

    private val preference = listOf("ED25519", "ECDSA", "RSA")

    /** The first of Ed25519, ECDSA and RSA among [keys]; another type only when there is none of them. */
    fun preferred(keys: List<Key>): Key? =
        preference.firstNotNullOfOrNull { t -> keys.firstOrNull { it.type == t } } ?: keys.firstOrNull()
}
