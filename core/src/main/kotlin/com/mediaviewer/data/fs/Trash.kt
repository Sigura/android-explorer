package com.mediaviewer.data.fs

import com.mediaviewer.platform.Log
import java.io.File

/** Where deleted files go until Undo is no longer offered: the app's own [Trash], or the desktop's trash on Linux. */
interface TrashBin {
    /** True when deleted files stay in a trash the user can open elsewhere (Files, Dolphin): purging then keeps them. */
    val isSystemTrash: Boolean

    /** Returns null (and logs) if the file couldn't be moved. */
    fun moveToTrash(path: String): Trash.Ticket?

    fun restore(t: Trash.Ticket): Boolean

    /** Undo is no longer offered for [t]. */
    fun purge(t: Trash.Ticket)
}

/** A file in the system trash, as the Trash place lists it. [deletedAt] is in ms, 0 when not known. */
data class TrashedFile(val name: String, val original: String, val deletedAt: Long, val trashed: String, val size: Long, val isDirectory: Boolean)

/** The system trash opened as a folder of the folder view (owner, 2027-01-01). */
object TrashPaths {
    const val PATH = "trash://"

    fun isTrash(path: String?): Boolean = path == PATH
}

/** The system trash as a place to open: what is in it, put back, delete for good. Linux only. */
interface TrashPlace {
    /** Every trashed file of this user, on every mounted drive, newest first. Blocks on disk. */
    fun list(): List<TrashedFile>

    /** Moves [f] back where it was; null when done, else why not. */
    fun restore(f: TrashedFile): String?

    /** Deletes [f] for good; false (and logs) when not everything could be deleted. */
    fun delete(f: TrashedFile): Boolean
}

/**
 * Delete with undo (README §6, item 3). A deleted file is renamed into a hidden
 * `.mediaviewer-trash/` folder next to it, which is on the same volume, so the move is instant
 * even for huge files. It is removed for good when the undo snackbar closes.
 * Pending entries are kept in a small file and purged on the next start if the app was killed.
 */
class Trash(filesDir: File) : TrashBin {
    data class Ticket(val original: String, val trashed: String)

    private val pendingFile = File(filesDir, "pending_trash.txt")
    private val pending = LinkedHashMap<String, Ticket>()

    override val isSystemTrash: Boolean = false

    init {
        purgeLeftovers()
    }

    @Synchronized
    override fun moveToTrash(path: String): Ticket? {
        val src = File(path)
        val dir = File(src.parentFile, TRASH_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return directDelete(src)
        var dst = File(dir, src.name)
        var n = 1
        while (dst.exists()) dst = File(dir, "${n++}_${src.name}")
        if (!src.renameTo(dst)) return directDelete(src)
        FileChanges.changed(path)
        val t = Ticket(path, dst.path)
        pending[t.trashed] = t
        save()
        return t
    }

    @Synchronized
    override fun restore(t: Ticket): Boolean {
        pending.remove(t.trashed)
        save()
        if (t.trashed.isEmpty()) return false // deleted directly, nothing to restore
        val ok = File(t.trashed).renameTo(File(t.original))
        if (ok) FileChanges.changed(t.original)
        cleanupDir(File(t.trashed).parentFile)
        return ok
    }

    @Synchronized
    override fun purge(t: Ticket) {
        pending.remove(t.trashed)
        save()
        if (t.trashed.isEmpty()) return
        val f = File(t.trashed)
        if (!FileOps.deleteTree(f)) Log.w(TAG, "Couldn't purge ${t.trashed}")
        cleanupDir(f.parentFile)
    }

    /** The app is closing: what still waits for its Undo to close goes now. */
    @Synchronized
    fun purgePending() {
        pending.values.toList().forEach(::purge)
    }

    private fun directDelete(src: File): Ticket? =
        if (FileOps.deleteTree(src)) Ticket(src.path, "").also { FileChanges.changed(src.path) } else null

    private fun cleanupDir(dir: File?) {
        if (dir != null && dir.name == TRASH_DIR && dir.list()?.isEmpty() == true) dir.delete()
    }

    private fun save() {
        try {
            pendingFile.writeText(pending.keys.joinToString("\n"))
        } catch (e: Exception) {
            Log.w(TAG, "Can't save trash list", e)
        }
    }

    private fun purgeLeftovers() {
        val left = try {
            if (pendingFile.exists()) pendingFile.readLines() else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        for (p in left) if (p.isNotBlank()) {
            val f = File(p)
            FileOps.deleteTree(f)
            cleanupDir(f.parentFile)
        }
        pendingFile.delete()
    }

    companion object {
        const val TRASH_DIR = ".mediaviewer-trash"
    }
}
