package com.mediaviewer.data.meta

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.ConcurrentHashMap

/**
 * Small SQLite cache of GIF block scans and video metadata (README §4.3 and §7.4),
 * keyed by path + size + mtime. A few dozen bytes per file; entries unused for 90 days are pruned.
 */
class MetaStore(context: Context) : SQLiteOpenHelper(context, "meta.db", null, MetaSchema.VERSION), MetaStorage {
    private val memory = ConcurrentHashMap<String, MediaMeta>()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(MetaSchema.CREATE)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL(MetaSchema.DROP)
        onCreate(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            db.execSQL(MetaSchema.PRUNE, arrayOf<Any>(MetaSchema.pruneBefore(System.currentTimeMillis())))
        }
    }

    private fun memKey(path: String, size: Long, mtime: Long) = "$path|$size|$mtime"

    override fun get(path: String, size: Long, mtime: Long): MediaMeta? {
        memory[memKey(path, size, mtime)]?.let { return it }
        return try {
            readableDatabase.rawQuery(
                MetaSchema.SELECT,
                arrayOf(path, size.toString(), mtime.toString()),
            ).use { c ->
                if (!c.moveToFirst()) return null
                MediaMeta(c.getInt(0), c.getInt(1), c.getInt(2), c.getLong(3)).also {
                    memory[memKey(path, size, mtime)] = it
                    touch(path)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    override fun put(path: String, size: Long, mtime: Long, meta: MediaMeta) {
        memory[memKey(path, size, mtime)] = meta
        try {
            writableDatabase.insertWithOnConflict(
                "meta",
                null,
                ContentValues().apply {
                    put("path", path)
                    put("size", size)
                    put("mtime", mtime)
                    put("w", meta.width)
                    put("h", meta.height)
                    put("frames", meta.frameCount)
                    put("duration", meta.durationMs)
                    put("used", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        } catch (e: Exception) {
            // The cache is an optimisation only.
        }
    }

    private fun touch(path: String) {
        try {
            writableDatabase.execSQL(MetaSchema.TOUCH, arrayOf<Any>(System.currentTimeMillis(), path))
        } catch (e: Exception) {
        }
    }
}
