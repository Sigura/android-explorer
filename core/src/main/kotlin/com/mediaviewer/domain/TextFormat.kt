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

    /**
     * The status line under the folder (todo §14): `3 folders, 12 files (45.2 MB)`; with a selection,
     * `2 of 15 selected: 2 files (3.1 MB)`; with a filter, `… of 40 shown`. Folder sizes aren't counted.
     */
    fun folderStatus(shown: List<FileEntry>, selection: Set<String>, listed: Int): String {
        fun counts(list: List<FileEntry>): String {
            val folders = list.count { it.isFolder }
            val files = list.size - folders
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
