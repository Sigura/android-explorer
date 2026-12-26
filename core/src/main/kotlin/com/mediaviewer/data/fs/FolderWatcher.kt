package com.mediaviewer.data.fs

/** Tells a [FolderListing] about changes others make to its folder (README §2, rule 8). */
fun interface FolderWatcher {
    /** Starts watching [path]; [onEvent] is called on a background thread until [Watch.stop]. */
    fun watch(path: String, onEvent: (Event) -> Unit): Watch

    fun interface Watch {
        fun stop()
    }

    sealed interface Event {
        /** The folder itself was deleted or moved away. */
        data object Gone : Event

        /** [name] was deleted or moved out. */
        data class Removed(val name: String) : Event

        /** [name] was created; [replaces]: it was written to the end or moved in, so it replaces an entry with its path. */
        data class Added(val name: String, val replaces: Boolean) : Event
    }
}
