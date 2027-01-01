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
     * Comment lines (`# Host … found: line 3`) are skipped, and so is the key under one that ends in `CA` or `REVOKED`
     * (OpenSSH 9.6, checked): a certificate authority's key signs host keys and isn't the host's own. Repeats are dropped.
     */
    fun keys(output: String): List<Key> {
        val out = ArrayList<Key>()
        var authority = false
        for (line in output.lineSequence()) {
            if (line.startsWith("#")) {
                authority = line.trimEnd().let { it.endsWith(" CA") || it.endsWith(" REVOKED") }
                continue
            }
            if (!authority) key(line)?.let(out::add)
        }
        return out.distinct()
    }

    private fun key(line: String): Key? {
        val words = line.trim().split(Regex("\\s+"))
        val at = words.indexOfFirst { it.startsWith("SHA256:") || it.startsWith("MD5:") }
        if (at < 0) return null
        val last = words.last()
        val type = if (last.startsWith("(") && last.endsWith(")")) last.trim('(', ')') else words.getOrNull(at - 1) ?: return null
        return Key(type.uppercase(), words[at])
    }

    private val preference = listOf("ED25519", "ECDSA", "RSA")

    /** The first of Ed25519, ECDSA and RSA among [keys]; another type only when there is none of them. */
    fun preferred(keys: List<Key>): Key? =
        preference.firstNotNullOfOrNull { t -> keys.firstOrNull { it.type == t } } ?: keys.firstOrNull()

    /** The fingerprint a host's colour comes from: the [saved] one while known_hosts still has it, else the [preferred] key's. */
    fun chooseKey(saved: String?, keys: List<Key>): String? =
        saved?.takeIf { s -> keys.any { it.fingerprint == s } } ?: preferred(keys)?.fingerprint
}

/** A colour per SSH host (spec §5.2 item 8): one of [HUES] hues, from its host key fingerprint. */
object HostColors {
    const val HUES = 10

    /** The hue a fingerprint asks for; String.hashCode is the same on every run and platform. */
    fun hueOf(fingerprint: String): Int = Math.floorMod(fingerprint.hashCode(), HUES)

    /**
     * A hue for each alias of [fingerprints]: the one chosen in Settings ([overrides]) first, then the one the host
     * was given before ([saved]), so adding a host to the configuration never moves another's colour. A host without
     * either takes its fingerprint's hue, or the next free one when another host has it, in the order of
     * [fingerprints] (once all are taken, hues repeat). Null, neutral grey, for a host whose key isn't known yet.
     */
    fun assign(fingerprints: Map<String, String?>, overrides: Map<String, Int>, saved: Map<String, Int> = emptyMap()): Map<String, Int?> {
        val out = LinkedHashMap<String, Int?>()
        val taken = HashSet<Int>()
        for (given in listOf(overrides, saved)) for ((alias, fp) in fingerprints) {
            if (alias in out) continue
            val chosen = given[alias]?.takeIf { fp != null && it in 0 until HUES } ?: continue
            out[alias] = chosen
            taken.add(chosen)
        }
        for ((alias, fp) in fingerprints) {
            if (alias in out) continue
            if (fp == null) {
                out[alias] = null
                continue
            }
            val want = hueOf(fp)
            val hue = (0 until HUES).map { (want + it) % HUES }.firstOrNull { it !in taken } ?: want
            out[alias] = hue
            taken.add(hue)
        }
        return fingerprints.keys.associateWith { out[it] }
    }

    /** The [saved] hues still valid: a host whose colour fingerprint was replaced ([oldKeys] to [newKeys]) gives its hue up. */
    fun stillValid(saved: Map<String, Int>, oldKeys: Map<String, String>, newKeys: Map<String, String>): Map<String, Int> =
        saved.filterKeys { a -> oldKeys[a] == null || newKeys[a] == null || oldKeys[a] == newKeys[a] }

    /** The hues to save: [kept], and each host's from [hues] the first time it gets one by itself (not from Settings, [overrides]). */
    fun remember(hues: Map<String, Int?>, overrides: Map<String, Int>, kept: Map<String, Int>): Map<String, Int> =
        kept + hues.mapNotNull { (a, hue) -> hue?.takeIf { a !in kept && a !in overrides }?.let { a to it } }
}

/**
 * Paths on SSH hosts and in containers as the user reads and types them (owner, 2027-01-01), instead of the mount folder
 * under /run/user: `anton:~/photos` on an SSH host (mounted at its home folder), `docker:web:/etc` in a container of this
 * computer and `nas:docker:web:/etc` in one of an SSH host (mounted at the container's `/`).
 */
object HostPaths {
    /** How paths under the mount named [name] (an alias, or a `DockerMounts` name) begin. */
    fun prefix(name: String): String =
        com.mediaviewer.data.docker.DockerMounts.parse(name)?.let { t -> (t.host?.let { "$it:" } ?: "") + "docker:" + t.container + ":" } ?: "$name:~"

    /** [path] under [folder], the mount folder of [name], as the user reads it; [path] itself when it isn't under it. */
    fun display(path: String, name: String, folder: String): String {
        if (!inside(folder, path)) return path
        val rest = path.substring(folder.trimEnd('/').length)
        val container = com.mediaviewer.data.docker.DockerMounts.parse(name) != null
        return prefix(name) + if (container) rest.ifEmpty { "/" } else rest
    }

    /**
     * What the user typed, as a path of this computer: a host path ([mounts]: mount name → mount folder) becomes one
     * under its mount folder; anything else is returned as it is. Null for a host path whose `..` would climb out of
     * its mount, into this computer's own folders.
     */
    fun local(text: String, mounts: Map<String, String>): String? {
        for ((name, folder) in mounts.entries.sortedByDescending { prefix(it.key).length }) {
            val p = prefix(name)
            if (!text.startsWith(p)) continue
            val rest = text.substring(p.length)
            if (rest.isNotEmpty() && !rest.startsWith("/")) continue
            val parts = ArrayList<String>()
            for (part in rest.split('/')) when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts.add(part)
            }
            return (listOf(folder.trimEnd('/')) + parts).joinToString("/")
        }
        return text
    }

    /** [path] is [folder] or below it (both as strings: give canonical paths to see through links). */
    fun inside(folder: String, path: String): Boolean {
        val f = folder.trimEnd('/')
        return path == f || path.startsWith("$f/")
    }

    /**
     * Whether [path], read through every link on the way, is still inside the mount folder [folder]. A link on a host
     * whose target is absolute, or climbs with `..`, points at this computer's files once mounted: a folder reached
     * through one is never listed or changed as if it were the host's. Reads the disk (canonical paths); [path] need not exist.
     */
    fun staysInside(folder: String, path: String): Boolean =
        inside(java.io.File(folder).canonicalPath, java.io.File(path).canonicalPath)
}
