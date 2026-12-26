package com.mediaviewer.data.fs

import com.mediaviewer.domain.RecentSources
import com.mediaviewer.domain.RecentSources.Group
import com.mediaviewer.domain.model.FileEntry
import kotlinx.coroutines.flow.Flow

/**
 * Recent files of the device (todo §12), put in *Mine* or *From apps* by the source table ([RecentSources]).
 * The last [load] serves the source folders and their collages.
 */
interface RecentFilesSource {
    data class Item(val entry: FileEntry, val source: String)

    class Result(val groups: Map<Group, List<Item>>, val roots: List<String>) {
        fun items(group: Group): List<Item> = groups[group].orEmpty()

        /** The group's sources, in the order of their newest file, with their files. */
        fun sources(group: Group): List<Pair<String, List<Item>>> {
            val items = items(group)
            val by = items.groupBy { it.source }
            return RecentSources.sourcesInOrder(items) { it.source }.map { it to by.getValue(it) }
        }
    }

    /** Blocking: call off the main thread. */
    fun load(): Result

    /** The listing of a `recent://` folder. */
    fun scan(path: String): Flow<FolderScanner.Event>

    /** Fires when recent files change; bursts are merged. */
    fun changes(): Flow<Unit>

    /** Live updates of an open `recent://` folder. */
    fun watch(path: String): Flow<FolderListing.Change>

    /** Collage candidates and the file count of a `recent://` folder, from the last result. */
    fun preview(path: String): Pair<List<FileEntry>, Int>?

    /** The files of a source folder, from the last result. */
    fun filesOf(path: String): List<String>

    /** The real folder a source folder (`recent://mine/Camera`) stands for, from the last result; null when there is none. */
    fun realFolder(path: String): String?

    /** The name of a `recent://` folder for titles. */
    fun titleOf(path: String): String

    companion object {
        /** Changes come in bursts while a file is written. */
        const val SETTLE_MS = 1000L
    }
}
