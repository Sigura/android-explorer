package com.mediaviewer.desktop

import com.mediaviewer.data.fs.TAG
import com.mediaviewer.platform.Log
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.system.exitProcess

/**
 * Uncaught exceptions on Linux (spec §4.1): the report is written to the state folder and the app
 * quits; the next start shows it before the window, with the crash screen's way out.
 */
object DesktopCrash {
    private val pending get() = File(DesktopPaths.state, "crash_pending.txt")
    private val last get() = File(DesktopPaths.state, "last_crash.txt")

    fun install() {
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                Log.e(TAG, "Uncaught exception in ${thread.name}", e)
                DesktopPaths.state.mkdirs()
                pending.writeText(report(thread, e))
            } finally {
                Runtime.getRuntime().halt(10)
            }
        }
    }

    /** The report of a crash not shown yet; marks it as seen. */
    fun takePending(): String? {
        if (!pending.isFile) return null
        return try {
            last.delete()
            if (!pending.renameTo(last)) pending.copyTo(last, overwrite = true).also { pending.delete() }
            last.readText()
        } catch (e: IOException) {
            Log.w(TAG, "Can't read the crash report", e)
            null
        }
    }

    /** The metadata cache, MTP mirror and anything else in the cache folder. */
    fun clearCache() {
        DesktopPaths.cache.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** Back to default settings; favourites, recent folders and the slideshow session go too. */
    fun resetSettings() {
        File(DesktopPaths.config, "settings.preferences_pb").delete()
    }

    fun quit(): Nothing = exitProcess(0)

    private fun report(thread: Thread, e: Throwable): String = buildString {
        val version = System.getProperty("jpackage.app-version") ?: "development build"
        // Only the .deb's launcher sets these (deb/finish-deb.sh), not runDistributable's.
        val commit = System.getProperty("mediaviewer.commit")?.let { "-$it" }.orEmpty()
        val variant = System.getProperty("mediaviewer.variant")?.let { "$it, " }.orEmpty()
        appendLine("Media Viewer $version$commit (${variant}Linux)")
        appendLine("${System.getProperty("os.name")} ${System.getProperty("os.version")}, Java ${System.getProperty("java.version")}, ${System.getenv("XDG_CURRENT_DESKTOP") ?: "no desktop"} on ${System.getenv("XDG_SESSION_TYPE") ?: "unknown session"}")
        appendLine("Time: ${DateFormat.getDateTimeInstance().format(Date())}")
        appendLine("Thread: ${thread.name}")
        appendLine()
        append(e.stackTraceToString())
    }
}
