package com.mediaviewer.data.fs

/**
 * Live updates by listing a folder again, for file systems inotify sees nothing on (sshfs, spec §5.2 item 8):
 * two listings compared as [FolderWatcher] events.
 */
object FolderPoll {
    /** What a listing keeps of each name: enough to see a file written to or replaced. */
    data class Stamp(val size: Long, val mtime: Long, val folder: Boolean)

    fun diff(before: Map<String, Stamp>, after: Map<String, Stamp>): List<FolderWatcher.Event> {
        val out = ArrayList<FolderWatcher.Event>()
        for (name in before.keys.sorted()) if (name !in after) out.add(FolderWatcher.Event.Removed(name))
        for (name in after.keys.sorted()) {
            val old = before[name]
            when {
                old == null -> out.add(FolderWatcher.Event.Added(name, replaces = false))
                old != after[name] -> out.add(FolderWatcher.Event.Added(name, replaces = true))
            }
        }
        return out
    }
}
