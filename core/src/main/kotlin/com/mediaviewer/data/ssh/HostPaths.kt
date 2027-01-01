package com.mediaviewer.data.ssh

import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.docker.DockerMounts
import java.io.File

/**
 * Paths on SSH hosts and in containers as the user reads and types them (owner, 2027-01-01), instead of the mount folder
 * under /run/user: `anton:~/photos` on an SSH host (mounted at its home folder), `docker:web:/etc` in a container of this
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

    /** [path] under [folder], the mount folder of [name], as the user reads it; [path] itself when it isn't under it. */
    fun display(path: String, name: String, folder: String): String {
        if (!inside(folder, path)) return path
        val rest = path.substring(folder.trimEnd('/').length)
        // A container's and a bucket's paths start at their top, `/`; a host's at its home folder, `~`.
        val fromTop = DockerMounts.parse(name) != null || AwsMounts.parse(name) != null
        return prefix(name) + if (fromTop) rest.ifEmpty { "/" } else rest
    }

    /**
     * What the user typed, as a path of this computer: a host path ([mounts]: mount name → mount folder) becomes one
     * under its mount folder, keeping a trailing `/` (completion lists inside the folder then); anything else is returned
     * as it is. Null for a host path whose `..` would climb out of its mount, into this computer's own folders.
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
