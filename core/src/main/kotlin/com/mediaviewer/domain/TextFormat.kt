package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry

/** Lengths and sizes as every screen writes them. */
object TextFormat {
    /** `4:05`, `1:02:05`; part of a second is cut off, as players count. */
    fun duration(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        val h = t / 3600
        val m = t / 60 % 60
        val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** `512 B`, `12 KB`, `3.4 MB`, `1.2 GB`, in powers of 1024. */
    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.0f KB".format(bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
        else -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    }

    /** Time left of an operation: `12 s left`, `4 min left`, `1 h 20 min left`, rounded up. */
    fun left(ms: Long): String {
        val s = (ms + 999) / 1000
        val m = (s + 59) / 60
        return when {
            s < 60 -> "$s s left"
            m < 60 -> "$m min left"
            else -> "${m / 60} h ${m % 60} min left"
        }
    }

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS

    /** Ages under this are written as words by [ago]; older dates in full. */
    const val AGO_MAX_MS = 7 * DAY_MS

    /**
     * How long before [now] [mtime] was, as the details view's Modified shows it (owner, 2026-12-28):
     * `12 s ago`, `5 min ago`, `3 h ago`, `1 day ago`, `4 days ago`. Null from a week on, and for a time
     * more than a minute ahead of [now] (another computer's clock): those show the date.
     */
    fun ago(mtime: Long, now: Long): String? {
        val a = now - mtime
        return when {
            a < -MINUTE_MS -> null
            a < MINUTE_MS -> "${(a / 1000).coerceAtLeast(0)} s ago"
            a < HOUR_MS -> "${a / MINUTE_MS} min ago"
            a < DAY_MS -> "${a / HOUR_MS} h ago"
            a < 2 * DAY_MS -> "1 day ago"
            a < AGO_MAX_MS -> "${a / DAY_MS} days ago"
            else -> null
        }
    }

    /** Milliseconds from [now] until [ago] changes for any of [mtimes]; null when none will. */
    fun nextAgoChange(mtimes: List<Long>, now: Long): Long? {
        var next = Long.MAX_VALUE
        for (m in mtimes) {
            val a = now - m
            val wait = when {
                a < -MINUTE_MS -> -MINUTE_MS - a
                a < 0 -> 1000 - a
                a < MINUTE_MS -> 1000 - a % 1000
                a < HOUR_MS -> MINUTE_MS - a % MINUTE_MS
                a < DAY_MS -> HOUR_MS - a % HOUR_MS
                a < AGO_MAX_MS -> DAY_MS - a % DAY_MS
                else -> continue
            }
            if (wait < next) next = wait
        }
        return next.takeIf { it != Long.MAX_VALUE }
    }

    /**
     * The status line under the folder (todo §14): `3 folders, 12 files (45.2 MB)`; with a selection,
     * `2 of 15 selected: 2 files (3.1 MB)`; with a filter, `… of 40 shown`. Folder sizes aren't counted,
     * except in the disk usage view: there [counted] gives each entry's bytes, folders too, and the size
     * covers everything, `3 folders, 12 files: 45.2 GB`, with `counting…` while [counting].
     */
    fun folderStatus(shown: List<FileEntry>, selection: Set<String>, listed: Int, counted: ((FileEntry) -> Long)? = null, counting: (FileEntry) -> Boolean = { false }): String {
        fun counts(list: List<FileEntry>): String {
            val folders = list.count { it.isFolder }
            val files = list.size - folders
            if (counted != null) {
                val what = listOfNotNull(
                    if (folders > 0) "$folders ${if (folders == 1) "folder" else "folders"}" else null,
                    if (files > 0) "$files ${if (files == 1) "file" else "files"}" else null,
                ).joinToString(", ")
                if (what.isEmpty()) return ""
                return "$what: ${size(list.sumOf(counted))}${if (list.any(counting)) ", counting…" else ""}"
            }
            val parts = listOfNotNull(
                if (folders > 0) "$folders ${if (folders == 1) "folder" else "folders"}" else null,
                if (files > 0) "$files ${if (files == 1) "file" else "files"} (${size(list.filter { !it.isFolder }.sumOf { it.size })})" else null,
            )
            return parts.joinToString(", ")
        }
        val selected = shown.filter { it.path in selection }
        if (selected.isNotEmpty()) return "${selected.size} of ${shown.size} selected: ${counts(selected)}"
        val all = counts(shown).ifEmpty { "Nothing here" }
        return if (listed > shown.size) "$all, ${shown.size} of $listed shown" else all
    }
}
