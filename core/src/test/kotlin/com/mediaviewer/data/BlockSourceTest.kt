package com.mediaviewer.data

import com.mediaviewer.data.tags.BlockSource
import com.mediaviewer.data.tags.MediaDuration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/** Device files read in blocks (todo §13.3): few partial reads, reused, errors passed on. */
class BlockSourceTest {
    private val file = ByteArray(10_000) { (it * 7).toByte() }
    private fun source(blockSize: Int = 1000, maxBlocks: Int = 4) =
        BlockSource(file.size.toLong(), blockSize, maxBlocks) { offset, size -> file.copyOfRange(offset.toInt(), offset.toInt() + size) }

    @Test fun readsAcrossBlocksAndReusesThem() {
        val s = source()
        val buf = ByteArray(1500)
        assertEquals(1500, s.read(900, buf))
        assertArrayEquals(file.copyOfRange(900, 2400), buf)
        assertEquals(3, s.requests)
        // Inside blocks already read: no new partial read.
        assertEquals(100, s.read(1000, buf, 0, 100))
        assertEquals(3, s.requests)
        // At the end: fewer bytes, then none.
        assertEquals(50, s.read(9950, buf, 0, 100))
        assertEquals(0, s.read(10_000, buf, 0, 100))
    }

    @Test fun oldBlocksAreDropped() {
        val s = source(maxBlocks = 2)
        val buf = ByteArray(10)
        for (pos in listOf(0L, 1000L, 2000L, 0L)) s.read(pos, buf)
        assertEquals(4, s.requests)
    }

    @Test(expected = IOException::class)
    fun aFailedReadThrows() {
        BlockSource(1000, 100) { _, _ -> ByteArray(0) }.read(0, ByteArray(10))
    }

    @Test fun durationOfABigFileTakesTwoReads() {
        // An MP4 of 50 MB with its moov at the end: the head and the tail, nothing in between.
        val size = 50L * 1024 * 1024
        val moov = byteArrayOf(0, 0, 0, (8 + 8 + 32).toByte()) + "moov".toByteArray() + byteArrayOf(0, 0, 0, (8 + 32).toByte()) + "mvhd".toByteArray() +
            ByteArray(12) + byteArrayOf(0, 0, 0x03, 0xE8.toByte(), 0, 0, 0x27, 0x10) + ByteArray(12)
        val ftyp = byteArrayOf(0, 0, 0, 16) + "ftypisom".toByteArray() + ByteArray(4)
        val mdatSize = size - ftyp.size - moov.size
        val mdat = byteArrayOf((mdatSize ushr 24).toByte(), (mdatSize ushr 16).toByte(), (mdatSize ushr 8).toByte(), mdatSize.toByte()) + "mdat".toByteArray()
        val s = BlockSource(size) { offset, n ->
            ByteArray(n) { i ->
                val p = offset + i
                when {
                    p < ftyp.size -> ftyp[p.toInt()]
                    p < ftyp.size + mdat.size -> mdat[(p - ftyp.size).toInt()]
                    p >= size - moov.size -> moov[(p - (size - moov.size)).toInt()]
                    else -> 0
                }
            }
        }
        assertEquals(10_000L, MediaDuration.ms(s))
        assertEquals(2, s.requests)
    }
}
