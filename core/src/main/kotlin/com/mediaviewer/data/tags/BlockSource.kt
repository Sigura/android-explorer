package com.mediaviewer.data.tags

import java.io.IOException

/**
 * A file read through partial reads of [blockSize] bytes, the last [maxBlocks] kept (todo §13.3):
 * how the tag, chapter and duration readers read a file on a camera or phone. They jump between a
 * few places (the head, an `moov` at the end, the last Ogg page) and read small pieces, so whole
 * blocks are fetched and reused. [readBlock] is one blocking partial read: up to `size` bytes at
 * `offset`, fewer only at the end; it throws [IOException] when the device fails.
 */
class BlockSource(
    override val size: Long,
    private val blockSize: Int = BLOCK,
    private val maxBlocks: Int = MAX_BLOCKS,
    private val readBlock: (offset: Long, size: Int) -> ByteArray,
) : ByteSource {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > maxBlocks
    }

    /** Partial reads made so far. */
    var requests = 0
        private set

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos < 0 || pos >= size) return 0
        var done = 0
        val want = minOf(len.toLong(), size - pos).toInt()
        while (done < want) {
            val at = pos + done
            val index = at / blockSize
            val block = block(index)
            val from = (at - index * blockSize).toInt()
            if (from >= block.size) break
            val n = minOf(want - done, block.size - from)
            System.arraycopy(block, from, buf, off + done, n)
            done += n
        }
        return done
    }

    private fun block(index: Long): ByteArray = synchronized(blocks) { blocks[index] } ?: run {
        val offset = index * blockSize
        requests++
        val data = readBlock(offset, minOf(blockSize.toLong(), size - offset).toInt())
        if (data.isEmpty()) throw IOException("read error at $offset")
        synchronized(blocks) { blocks[index] = data }
        data
    }

    companion object {
        const val BLOCK = 64 * 1024
        const val MAX_BLOCKS = 32
    }
}
