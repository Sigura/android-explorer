package com.mediaviewer.domain

import com.mediaviewer.domain.model.FileEntry

enum class SortBy { NAME, DATE, SIZE, TYPE }

data class SortSpec(
    val by: SortBy = SortBy.DATE,
    val descending: Boolean = true,
    val foldersFirst: Boolean = true,
    /** Favourite files: first after the folders (README §2, "Folder view"). */
    val favourites: Set<String> = emptySet(),
    /** The folder's own order of its favourite files, set by dragging them; empty = sorted like the rest. */
    val favouriteOrder: List<String> = emptyList(),
)

/** A folder's own order, picked in its top bar (README §2, "Folder view"); `foldersFirst` stays global. */
data class FolderSort(val by: SortBy, val descending: Boolean)

object Sorting {
    /**
     * The order a folder is shown in: its own choice if it has one; a folder without images (audio,
     * documents, lectures, subfolders) by name, A–Z; otherwise the sort from settings.
     */
    fun effective(global: SortSpec, own: FolderSort?, hasImages: Boolean): SortSpec = when {
        own != null -> global.copy(by = own.by, descending = own.descending)
        !hasImages -> global.copy(by = SortBy.NAME, descending = false)
        else -> global
    }

    /**
     * Folder view order (README §4): folders, then favourite files, then media, then other files, each
     * group sorted by [spec]. With `foldersFirst = false`, favourites come first and folders are mixed
     * with the media group.
     */
    fun comparator(spec: SortSpec): Comparator<FileEntry> {
        val byName = Comparator<FileEntry> { a, b -> NaturalOrder.compare(a.name, b.name) }
        val key: Comparator<FileEntry> = when (spec.by) {
            SortBy.NAME -> byName
            SortBy.DATE -> compareBy<FileEntry> { it.mtime }.then(byName)
            SortBy.SIZE -> compareBy<FileEntry> { it.size }.then(byName)
            SortBy.TYPE -> compareBy<FileEntry> { extension(it.name) }.then(byName)
        }
        val directed = if (spec.descending) key.reversed() else key
        val group = compareBy<FileEntry> {
            when {
                spec.foldersFirst && it.isFolder -> 0
                !it.isFolder && it.path in spec.favourites -> 1
                spec.foldersFirst -> 1 + it.group
                else -> 2 + minOf(it.group, 1)
            }
        }
        if (spec.favouriteOrder.isEmpty()) return group.then(directed)
        val manual = spec.favouriteOrder.withIndex().associate { it.value to it.index }
        // Favourites not placed by hand yet (starred later) follow the placed ones.
        val placed = compareBy<FileEntry> { if (!it.isFolder && it.path in spec.favourites) manual[it.path] ?: Int.MAX_VALUE else 0 }
        return group.then(placed).then(directed)
    }

    /**
     * [shown] (the favourites in the order on screen) with [moving] taken out and put back, in their
     * order, so that [before] of the others precede them.
     */
    fun moveFavourites(shown: List<String>, moving: Collection<String>, before: Int): List<String> {
        val rest = shown.filter { it !in moving }
        val at = before.coerceIn(0, rest.size)
        return rest.subList(0, at) + shown.filter { it in moving } + rest.subList(at, rest.size)
    }

    /**
     * Where [moving] go among [shown] when stepped by [step] places, for *Place earlier* (-1) and *Place
     * later* (+1): earlier = before the other favourite in front of the first of them, later = after the
     * one following the last of them. Scattered ones gather there as a block.
     */
    fun stepFavourites(shown: List<String>, moving: Collection<String>, step: Int): List<String> {
        val rest = shown.filter { it !in moving }
        val first = shown.indexOfFirst { it in moving }
        if (first < 0) return shown
        val last = shown.indexOfLast { it in moving }
        val before = if (step < 0) shown.subList(0, first).count { it !in moving } + step
        else shown.subList(0, last).count { it !in moving } + step
        return moveFavourites(shown, moving, before.coerceIn(0, rest.size))
    }

    private fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0) "" else name.substring(dot + 1).lowercase()
    }
}
