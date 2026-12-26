package com.mediaviewer.data.fs

import android.os.Build
import android.os.FileObserver
import com.mediaviewer.platform.Log
import java.io.File

/** [FolderWatcher] on [FileObserver]. */
object AndroidFolderWatcher : FolderWatcher {
    @Suppress("DEPRECATION")
    override fun watch(path: String, onEvent: (FolderWatcher.Event) -> Unit): FolderWatcher.Watch {
        val mask = FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or
            FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
        val dir = File(path)
        val handle = { event: Int, name: String? -> eventOf(event, name)?.let(onEvent) }
        val obs = if (Build.VERSION.SDK_INT >= 29) {
            object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, name: String?) {
                    handle(event, name)
                }
            }
        } else {
            object : FileObserver(path, mask) {
                override fun onEvent(event: Int, name: String?) {
                    handle(event, name)
                }
            }
        }
        try {
            obs.startWatching()
        } catch (e: Exception) {
            Log.w(TAG, "Can't watch $path", e)
        }
        return FolderWatcher.Watch { obs.stopWatching() }
    }

    private fun eventOf(event: Int, name: String?): FolderWatcher.Event? {
        val ev = event and FileObserver.ALL_EVENTS
        if (ev and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0) return FolderWatcher.Event.Gone
        if (name == null) return null
        return when {
            ev and (FileObserver.DELETE or FileObserver.MOVED_FROM) != 0 -> FolderWatcher.Event.Removed(name)
            ev and (FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE) != 0 ->
                FolderWatcher.Event.Added(name, replaces = ev and (FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO) != 0)
            else -> null
        }
    }
}
