package com.mediaviewer.data.ssh

import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.docker.DockerMounts
import java.io.File

/**
 * Paths on SSH hosts and in containers as the user reads and types them (owner, 2027-01-01), instead of the mount folder
 * under /run/user: `anton:~/photos` in an SSH host's home folder and `anton:/mnt/disk` elsewhere on it (mounted at its `/`,
 * owner, 2027-01-02), `docker:web:/etc` in a container of this
 * computer and `nas:docker:web:/etc` in one of an SSH host (mounted at the container's `/`), `s3://photos/2026` in
 * an AWS bucket (mounted at its top).
 */
object HostPaths {
    /** How paths under the mount named [name] (an alias, or a `DockerMounts` name) begin. */
    fun prefix(name: String): String =
        DockerMounts.parse(name)?.let { t -> (t.host?.let { "$it:" } ?: "") + "docker:" + t.container + ":" }
            ?: AwsMounts.parse(name)?.let { AwsMounts.label(it.bucket) }
            ?: "$name:~"

    /** The mount named [name] in the user's words: `anton`, `docker:web`, `nas:docker:web`. */
    fun label(name: String): String = prefix(name).removeSuffix(":~").removeSuffix(":")

    /**
     * [path] under [folder], the mount folder of [name], as the user reads it; [path] itself when it isn't under it.
     * On an SSH host, a path in its [home] folder reads from `~`, any other from `/`.
     */
    fun display(path: String, name: String, folder: String, home: String? = null): String {
        if (!inside(folder, path)) return path
        val rest = path.substring(folder.trimEnd('/').length)
        if (isHost(name)) {
            if (home != null && home != "/" && (rest == home || rest.startsWith("$home/"))) return prefix(name) + rest.removePrefix(home)
            return "$name:" + rest.ifEmpty { "/" }
        }
        return prefix(name) + rest.ifEmpty { "/" }
    }

    /** An SSH host's mount, not a container's or a bucket's. */
    private fun isHost(name: String): Boolean = DockerMounts.parse(name) == null && AwsMounts.parse(name) == null

    /**
     * What the user typed, as a path of this computer: a host path ([mounts]: mount name → mount folder) becomes one
     * under its mount folder, keeping a trailing `/` (completion lists inside the folder then); anything else is returned
     * as it is. Null for a host path whose `..` would climb out of its mount, into this computer's own folders, and for
     * `~` on a host whose home folder isn't known yet ([homes]: mount name → its home folder there).
     */
    fun local(text: String, mounts: Map<String, String>, homes: Map<String, String> = emptyMap()): String? {
        // Each way a mount's paths begin, with the folders that beginning stands for: a host's `~` is its home folder.
        // Null: a host's home folder that no mount has read yet, so `~` can't be placed.
        val starts: List<Triple<String, String, List<String>?>> = mounts.keys.flatMap { name ->
            if (!isHost(name)) listOf(Triple(name, prefix(name), emptyList()))
            else listOf(
                Triple(name, prefix(name), homes[name]?.split('/')?.filter(String::isNotEmpty)),
                Triple(name, "$name:", emptyList()),
            )
        }
        for ((name, p, base) in starts.sortedByDescending { it.second.length }) {
            val folder = mounts.getValue(name)
            if (!text.startsWith(p)) continue
            val rest = text.substring(p.length)
            if (rest.isNotEmpty() && !rest.startsWith("/")) continue
            if (base == null) return null
            val parts = ArrayList(base)
            for (part in rest.split('/')) when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts.add(part)
            }
            val path = (listOf(folder.trimEnd('/')) + parts).joinToString("/")
            return if (rest.endsWith("/")) "$path/" else path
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
        inside(File(folder).canonicalPath, File(path).canonicalPath)
}
