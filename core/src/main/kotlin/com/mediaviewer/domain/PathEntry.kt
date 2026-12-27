package com.mediaviewer.domain

import java.nio.file.Path

/** The location entry (`Ctrl` + L, as in Dolphin): typed text to a path, and folder completions. */
object PathEntry {
    /** `~` is the home folder, and text not starting with `/` is under [current]; `.` and `..` are resolved. */
    fun resolve(typed: String, current: String, home: String): String {
        val t = typed.trim()
        val abs = when {
            t == "~" -> home
            t.startsWith("~/") -> home + t.substring(1)
            t.startsWith("/") -> t
            else -> "$current/$t"
        }
        val norm = Path.of(abs).normalize().toString()
        // A trailing slash means "inside this folder": kept, so completion lists its contents.
        return if (t.endsWith("/") && norm != "/") "$norm/" else norm
    }

    /** The folder to list and the start of the name being typed: `/home/u/Pi` → `/home/u`, `Pi`; `/home/u/` → `/home/u`, "". */
    fun split(resolved: String): Pair<String, String> {
        val i = resolved.lastIndexOf('/')
        if (i < 0) return "/" to resolved
        return resolved.substring(0, i).ifEmpty { "/" } to resolved.substring(i + 1)
    }

    /** Folders of [dir] whose names start with [prefix] (case ignored), as full paths; hidden ones only for a prefix starting with a dot. */
    fun suggestions(dir: String, prefix: String, folderNames: List<String>, max: Int = 8): List<String> =
        folderNames
            .filter { it.startsWith(prefix, ignoreCase = true) && (prefix.startsWith(".") || !it.startsWith(".")) && it != prefix }
            .sortedWith(compareBy<String> { !it.startsWith(prefix) }.thenComparing(NaturalOrder))
            .take(max)
            .map { if (dir == "/") "/$it" else "$dir/$it" }
}
