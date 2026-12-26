package com.mediaviewer.platform

import com.mediaviewer.domain.model.FileEntry

/** Hands files to other apps: open (or open with a chooser), share and print. */
interface OtherApps {
    /** False when no app can open [e]; [positionMs] is where a player starts. */
    suspend fun open(e: FileEntry, chooser: Boolean = false, positionMs: Long = 0): Boolean

    /** Several files to one app at once; false when no app takes them. */
    suspend fun openAll(entries: List<FileEntry>): Boolean
    fun share(entries: List<FileEntry>)

    /** Prints [e]; [text] reads a text file (the editor's charset rules), or gives the editor's unsaved text. */
    fun print(e: FileEntry, text: () -> String?)
}
