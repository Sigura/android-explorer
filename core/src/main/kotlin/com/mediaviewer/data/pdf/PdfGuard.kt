package com.mediaviewer.data.pdf

import com.mediaviewer.platform.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * A broken PDF can crash `PdfRenderer` in native code, which no watchdog or exception handler
 * catches (README §3.11). Each native call writes a small marker file first and deletes it
 * after; a marker left at the next start names a file that took the app down. Such files are
 * kept in a list (path, size, modified time) and are not rendered again: the viewer shows a
 * message and the tile its icon, so there is no crash loop. A changed file is tried again.
 */
object PdfGuard {
    private const val TAG = "MediaViewer"
    private val next = AtomicLong()

    @Volatile private var dir: File? = null
    private var crashed: MutableSet<String>? = null
    private var nativeCrash: Boolean? = null
    @Volatile private var pid = 0

    /**
     * Called once from `Application.onCreate` (each call is a new start for the tests); touches no
     * files. [lastExitNativeCrash]: how the last process ended, where Android says (API 30+); a
     * process that was killed or swiped away leaves markers that blame nothing. [pid] goes into
     * this process's marker names.
     */
    @Synchronized
    fun init(filesDir: File, lastExitNativeCrash: Boolean? = null, pid: Int = 0) {
        dir = File(filesDir, "pdf_guard")
        this.pid = pid
        crashed = null
        nativeCrash = lastExitNativeCrash
    }

    private fun key(f: File): String = "${f.path}\t${f.length()}\t${f.lastModified()}"

    /** The list, with markers left by the last process moved into it. Disk I/O: never on the main thread. */
    @Synchronized
    private fun list(): MutableSet<String> {
        crashed?.let { return it }
        val d = dir ?: return mutableSetOf<String>().also { crashed = it }
        val listFile = File(d, "crashed.txt")
        val set = (if (listFile.exists()) listFile.readLines() else emptyList()).filter { it.isNotBlank() }.toMutableSet()
        val markers = d.listFiles { f -> f.name.endsWith(".open") }.orEmpty()
        val open = markers.mapNotNull { m ->
            val path = try {
                m.readText()
            } catch (e: IOException) {
                ""
            }
            m.delete()
            path.takeIf { it.isNotEmpty() }
        }.distinct()
        if (open.isNotEmpty() && nativeCrash != false) {
            // One file open: it did it. Several (thumbnails render a few at once): each is only a
            // suspect, and a file is listed when it was open at a second such crash.
            val suspectFile = File(d, "suspects.txt")
            val suspects = (if (open.size > 1 && suspectFile.exists()) suspectFile.readLines() else emptyList()).filter { it.isNotBlank() }.toMutableSet()
            for (path in open) {
                val k = key(File(path))
                if (open.size == 1 || !suspects.add(k)) {
                    Log.w(TAG, "PDF crashed the app last time: $path")
                    set += k
                    suspects -= k
                }
            }
            save(listFile, set)
            if (open.size > 1) save(suspectFile, suspects)
        }
        crashed = set
        return set
    }

    private fun save(listFile: File, set: Set<String>) {
        try {
            listFile.parentFile?.mkdirs()
            listFile.writeText(set.joinToString("\n"))
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the list of crashed PDFs", e)
        }
    }

    fun isCrashed(f: File): Boolean = key(f) in list()

    /** Called by the crash handler: an uncaught Java exception says nothing about the PDFs being rendered. */
    fun clearMarkers() {
        dir?.listFiles { f -> f.name.endsWith(".open") }?.forEach { it.delete() }
    }

    /** *Try again* on the message screen. */
    @Synchronized
    fun forget(f: File) {
        val set = list()
        if (set.remove(key(f))) dir?.let { save(File(it, "crashed.txt"), set) }
    }

    /** Runs [block], a native call on [path], with its marker on disk. */
    fun <T> guard(path: String, block: () -> T): T {
        list()
        val d = dir ?: return block()
        val marker = File(d, "${next.incrementAndGet()}-$pid.open")
        try {
            d.mkdirs()
            marker.writeText(path)
        } catch (e: IOException) {
            Log.w(TAG, "Can't write the PDF marker", e)
        }
        try {
            return block()
        } finally {
            marker.delete()
        }
    }
}
