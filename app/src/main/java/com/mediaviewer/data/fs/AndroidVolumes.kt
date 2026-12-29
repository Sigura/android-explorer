package com.mediaviewer.data.fs

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

/** Storage roots shown on the root screen (README §4 "Root"): internal, SD cards, USB drives. */
class AndroidVolumes(private val context: Context) : VolumeSource {
    override fun list(): List<Volume> {
        val sm = context.getSystemService(StorageManager::class.java)
        val result = LinkedHashMap<String, Volume>()
        if (Build.VERSION.SDK_INT >= 30) {
            for (v in sm.storageVolumes) {
                val dir = v.directory ?: continue
                if (!dir.canRead()) continue
                result[dir.path] = volume(dir, v.getDescription(context), v.isRemovable)
            }
        } else {
            val primary = Environment.getExternalStorageDirectory()
            result[primary.path] = volume(primary, "Internal storage", false)
            // App-specific dirs exist on every mounted volume: strip "/Android/data/<pkg>/files".
            for (d in context.getExternalFilesDirs(null)) {
                val root = d?.path?.substringBefore("/Android/data/")?.let(::File) ?: continue
                if (root.path in result || !root.canRead()) continue
                val desc = sm.getStorageVolume(root)?.getDescription(context) ?: root.name
                result[root.path] = volume(root, desc, true)
            }
        }
        return result.values.toList()
    }

    private fun volume(dir: File, label: String, removable: Boolean): Volume {
        val (free, total) = try {
            val st = StatFs(dir.path)
            st.availableBytes to st.totalBytes
        } catch (e: Exception) {
            0L to 0L
        }
        return Volume(dir.path, label, removable, free, total)
    }
}

/**
 * The device's thermal status (API 29+), for every drive: apps can't read a phone's storage
 * temperature. MODERATE slows writes down, SEVERE is the limit, below LIGHT they speed up again. On
 * API 30+ the thermal headroom (1.0 = SEVERE) makes it finer, so warming is noticed between statuses.
 */
class AndroidThermal(context: Context) : ThermalSource {
    private val power = context.getSystemService(PowerManager::class.java)

    override fun read(root: String): Heat? {
        if (Build.VERSION.SDK_INT < 29) return null
        val status = power.currentThermalStatus
        val headroom = if (Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(10) else Float.NaN
        // Headroom 0.85 counted as MODERATE is a guess: Android only fixes 1.0 = SEVERE.
        val fine = if (headroom.isNaN()) 0f else 2 + (headroom - 0.85f) / 0.15f
        val value = maxOf(status.toFloat(), fine)
        return Heat("Device", value, warn = 2f, limit = 3f, cool = 1f, celsius = false, status = statusName(maxOf(status, value.toInt().coerceIn(0, 6))))
    }

    private fun statusName(s: Int) = listOf("cool", "light", "moderate", "severe", "critical", "emergency", "shutdown")[s]
}

/** Folders read at once for the disk usage view: half the cores, 2 to 4, on the phone's own storage; 1 on an SD card or USB drive. */
object AndroidReaders : DriveReaders {
    override fun of(drive: String): Int =
        if (drive.startsWith("/storage/emulated/") || drive.startsWith("/data/")) (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4) else 1
}
