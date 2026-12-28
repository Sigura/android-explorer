package com.mediaviewer.data.tags

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.nio.charset.Charset

/** [TrackExtrasReader] with Android's media retriever and bitmap decoder. */
object TrackExtrasLoader {
    private val reader = TrackExtrasReader(AndroidTrackPictures)

    suspend fun load(path: String, durationMs: Long, legacyCharset: Charset): TrackExtras<Bitmap> = reader.load(path, durationMs, legacyCharset)

    suspend fun cover(path: String, px: Int): Bitmap? = reader.cover(path, px)
}

private object AndroidTrackPictures : TrackPictures<Bitmap> {
    override fun tags(file: File, px: Int, frame: Boolean): TrackTags<Bitmap> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            val title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val cover = when {
                px <= 0 -> null
                frame -> {
                    val us = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 100
                    if (Build.VERSION.SDK_INT >= 27) {
                        r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, px, px)
                    } else {
                        r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }
                else -> r.embeddedPicture?.let { decodeSampled(it, px) }
            }
            return TrackTags(title, cover)
        } finally {
            r.release()
        }
    }

    override fun decode(file: File, px: Int): Bitmap? {
        val f = file
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight, px) })
    }

    override fun decode(bytes: ByteArray, px: Int): Bitmap? = decodeSampled(bytes, px)

    private fun decodeSampled(bytes: ByteArray, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight, px) })
    }

    private fun sample(w: Int, h: Int, px: Int): Int {
        var s = 1
        while (w / (s * 2) >= px && h / (s * 2) >= px) s *= 2
        return s
    }
}
