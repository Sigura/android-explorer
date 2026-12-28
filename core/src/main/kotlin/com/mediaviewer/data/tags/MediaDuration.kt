package com.mediaviewer.data.tags

/**
 * A file's duration from its headers, without a decoder (todo §13.3): what the book bar and
 * `Book.classify` need for files on a camera or phone, where the platform's readers would need
 * the whole file. MP4 / M4B / MOV `mvhd`, MP3 Xing / Info / VBRI or bitrate × size, FLAC
 * `STREAMINFO`, Ogg Vorbis / Opus (the last page's granule), Matroska / WebM `Info/Duration`, WAV.
 * Reads a few KB at the start, and for Ogg the last 64 KB. Null when it can't tell. Pure Kotlin.
 */
object MediaDuration {
    fun ms(src: ByteSource): Long? = try {
        val head = bytes(src, 0, 16) ?: return null
        when {
            ascii(head, 4, 4) == "ftyp" || ascii(head, 4, 4) == "moov" || ascii(head, 4, 4) == "wide" || ascii(head, 4, 4) == "mdat" -> mp4(src)
            u32(head, 0) == 0x1A45DFA3L -> matroska(src)
            ascii(head, 0, 4) == "fLaC" -> flac(src, 0)
            ascii(head, 0, 4) == "OggS" -> ogg(src)
            ascii(head, 0, 4) == "RIFF" && ascii(head, 8, 4) == "WAVE" -> wav(src)
            else -> afterId3(src)
        }?.takeIf { it > 0 }
    } catch (e: java.io.IOException) {
        null
    }

    // ------------------------------------------------------------------ MP4

    private fun mp4(src: ByteSource): Long? {
        val moov = box(src, 0, src.size, "moov") ?: return null
        val mvhd = box(src, moov.first, moov.second, "mvhd") ?: return null
        val b = bytes(src, mvhd.first, 32) ?: return null
        return if (b[0].toInt() == 1) {
            val scale = u32(b, 20)
            val d = (u32(b, 24) shl 32) or u32(b, 28)
            if (scale > 0) d * 1000 / scale else null
        } else {
            val scale = u32(b, 12)
            if (scale > 0) u32(b, 16) * 1000 / scale else null
        }
    }

    /** The data range (start, end) of the first box of [type] among the boxes in [from]..[to]. */
    private fun box(src: ByteSource, from: Long, to: Long, type: String): Pair<Long, Long>? {
        var pos = from
        repeat(MAX_BOXES) {
            if (pos + 8 > to) return null
            val h = bytes(src, pos, 16) ?: return null
            var size = u32(h, 0)
            var header = 8L
            if (size == 1L) {
                size = (u32(h, 8) shl 32) or u32(h, 12)
                header = 16
            } else if (size == 0L) {
                size = to - pos
            }
            if (size < header) return null
            if (ascii(h, 4, 4) == type) return pos + header to minOf(pos + size, to)
            pos += size
        }
        return null
    }

    // ------------------------------------------------------------------ Matroska

    private fun matroska(src: ByteSource): Long? {
        var pos = 0L
        // The EBML header, then the Segment.
        val ebml = element(src, pos) ?: return null
        pos = ebml.dataStart + ebml.size
        val segment = element(src, pos)?.takeIf { it.id == 0x18538067L } ?: return null
        val segEnd = if (segment.size < 0) src.size else minOf(segment.dataStart + segment.size, src.size)
        pos = segment.dataStart
        repeat(MAX_BOXES) {
            if (pos >= segEnd) return null
            val e = element(src, pos) ?: return null
            when (e.id) {
                0x1549A966L -> return info(src, e.dataStart, e.dataStart + e.size)
                0x1F43B675L -> return null // a Cluster: Info comes before the media
            }
            if (e.size < 0) return null
            pos = e.dataStart + e.size
        }
        return null
    }

    private fun info(src: ByteSource, from: Long, to: Long): Long? {
        var scale = 1_000_000L
        var duration: Double? = null
        var pos = from
        while (pos < to) {
            val e = element(src, pos) ?: break
            if (e.size < 0 || e.size > 8) {
                pos = e.dataStart + maxOf(e.size, 0)
                if (e.size < 0) break
                continue
            }
            val b = bytes(src, e.dataStart, e.size.toInt()) ?: break
            when (e.id) {
                0x2AD7B1L -> scale = b.fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xFF) }
                0x4489L -> duration = when (b.size) {
                    4 -> java.lang.Float.intBitsToFloat(u32(b, 0).toInt()).toDouble()
                    8 -> java.lang.Double.longBitsToDouble((u32(b, 0) shl 32) or u32(b, 4))
                    else -> null
                }
            }
            pos = e.dataStart + e.size
        }
        return duration?.let { (it * scale / 1_000_000).toLong() }
    }

    private class Element(val id: Long, val size: Long, val dataStart: Long)

    /** An EBML element at [pos]; size -1 = unknown (to the end of its parent). */
    private fun element(src: ByteSource, pos: Long): Element? {
        val b = bytes(src, pos, 12) ?: bytes(src, pos, (src.size - pos).toInt().coerceIn(0, 12)) ?: return null
        if (b.isEmpty()) return null
        val idLen = vintLength(b[0]) ?: return null
        if (idLen > 4 || idLen >= b.size) return null
        val id = (0 until idLen).fold(0L) { acc, i -> (acc shl 8) or (b[i].toLong() and 0xFF) }
        val sizeLen = vintLength(b[idLen]) ?: return null
        if (idLen + sizeLen > b.size) return null
        var size = (b[idLen].toLong() and 0xFF) and (0xFFL shr sizeLen)
        var allOnes = size == (0xFFL shr sizeLen)
        for (i in 1 until sizeLen) {
            val x = b[idLen + i].toLong() and 0xFF
            size = (size shl 8) or x
            if (x != 0xFFL) allOnes = false
        }
        return Element(id, if (allOnes) -1 else size, pos + idLen + sizeLen)
    }

    private fun vintLength(first: Byte): Int? {
        val v = first.toInt() and 0xFF
        for (n in 1..8) if (v and (0x80 shr (n - 1)) != 0) return n
        return null
    }

    // ------------------------------------------------------------------ FLAC, Ogg, WAV

    private fun flac(src: ByteSource, at: Long): Long? {
        // "fLaC", then the STREAMINFO block's 4-byte header and its 34 bytes.
        val b = bytes(src, at + 8, 18) ?: return null
        val rate = ((b[10].toLong() and 0xFF) shl 12) or ((b[11].toLong() and 0xFF) shl 4) or ((b[12].toLong() and 0xF0) shr 4)
        val samples = ((b[13].toLong() and 0x0F) shl 32) or u32(b, 14)
        return if (rate > 0 && samples > 0) samples * 1000 / rate else null
    }

    private fun ogg(src: ByteSource): Long? {
        // The first page holds the identification header: its codec and sample rate.
        val first = bytes(src, 0, 27) ?: return null
        val segments = first[26].toInt() and 0xFF
        val packet = bytes(src, 27L + segments, 20) ?: return null
        val (rate, preSkip) = when {
            ascii(packet, 1, 6) == "vorbis" -> le32(packet, 12) to 0L
            ascii(packet, 0, 8) == "OpusHead" -> 48_000L to (((packet[11].toLong() and 0xFF) shl 8) or (packet[10].toLong() and 0xFF))
            else -> return null
        }
        if (rate <= 0) return null
        val tail = minOf(OGG_TAIL.toLong(), src.size).toInt()
        val b = bytes(src, src.size - tail, tail) ?: return null
        for (i in b.size - 27 downTo 0) {
            if (b[i] == 'O'.code.toByte() && ascii(b, i, 4) == "OggS") {
                val granule = (le32(b, i + 10) shl 32) or le32(b, i + 6)
                return if (granule > preSkip) (granule - preSkip) * 1000 / rate else null
            }
        }
        return null
    }

    private fun wav(src: ByteSource): Long? {
        var pos = 12L
        var byteRate = 0L
        repeat(MAX_BOXES) {
            val h = bytes(src, pos, 8) ?: return null
            val size = le32(h, 4)
            when (ascii(h, 0, 4)) {
                "fmt " -> byteRate = bytes(src, pos + 8, 12)?.let { le32(it, 8) } ?: return null
                "data" -> return if (byteRate > 0) minOf(size, src.size - pos - 8) * 1000 / byteRate else null
            }
            pos += 8 + size + (size and 1)
        }
        return null
    }

    // ------------------------------------------------------------------ MP3

    private fun afterId3(src: ByteSource): Long? {
        var start = 0L
        val h = bytes(src, 0, 10) ?: return null
        if (ascii(h, 0, 3) == "ID3") {
            val size = ((h[6].toLong() and 0x7F) shl 21) or ((h[7].toLong() and 0x7F) shl 14) or ((h[8].toLong() and 0x7F) shl 7) or (h[9].toLong() and 0x7F)
            start = 10 + size + if (h[5].toInt() and 0x10 != 0) 10 else 0
        }
        val next = bytes(src, start, 4) ?: return null
        if (ascii(next, 0, 4) == "fLaC") return flac(src, start)
        return mp3(src, start)
    }

    private class Mp3Frame(val mpeg1: Boolean, val layer: Int, val bitrateKbps: Int, val rate: Int, val mono: Boolean) {
        val samples: Int get() = when {
            layer == 1 -> 384
            layer == 2 || mpeg1 -> 1152
            else -> 576
        }
    }

    private fun mp3(src: ByteSource, from: Long): Long? {
        val window = bytes(src, from, minOf(MP3_SYNC.toLong(), src.size - from).toInt()) ?: return null
        var at = -1
        var frame: Mp3Frame? = null
        for (i in 0 until window.size - 4) {
            frame = header(window, i) ?: continue
            at = i
            break
        }
        val f = frame ?: return null
        val pos = from + at
        // A Xing / Info or VBRI header in the first frame counts the frames of a VBR file.
        val side = if (f.mpeg1) (if (f.mono) 17 else 32) else (if (f.mono) 9 else 17)
        val first = bytes(src, pos, minOf(4 + 32 + 26L, src.size - pos).toInt()) ?: return null
        val xing = 4 + side
        if (first.size >= xing + 12 && (ascii(first, xing, 4) == "Xing" || ascii(first, xing, 4) == "Info")) {
            if (u32(first, xing + 4) and 1L != 0L) {
                val frames = u32(first, xing + 8)
                if (frames > 0) return frames * f.samples * 1000 / f.rate
            }
        }
        if (first.size >= 36 + 18 && ascii(first, 36, 4) == "VBRI") {
            val frames = u32(first, 36 + 14)
            if (frames > 0) return frames * f.samples * 1000 / f.rate
        }
        if (f.bitrateKbps <= 0) return null
        var end = src.size
        bytes(src, src.size - 128, 3)?.let { if (ascii(it, 0, 3) == "TAG") end -= 128 }
        return (end - pos) * 8 / f.bitrateKbps
    }

    private fun header(b: ByteArray, i: Int): Mp3Frame? {
        if (b[i].toInt() and 0xFF != 0xFF || b[i + 1].toInt() and 0xE0 != 0xE0) return null
        val version = (b[i + 1].toInt() shr 3) and 3 // 0 = 2.5, 2 = 2, 3 = 1
        val layerBits = (b[i + 1].toInt() shr 1) and 3
        if (version == 1 || layerBits == 0) return null
        val layer = 4 - layerBits
        val bitrateIndex = (b[i + 2].toInt() shr 4) and 0xF
        val rateIndex = (b[i + 2].toInt() shr 2) and 3
        if (bitrateIndex == 0xF || rateIndex == 3) return null
        val mpeg1 = version == 3
        val bitrate = when {
            mpeg1 -> MPEG1_KBPS[layer - 1][bitrateIndex]
            layer == 1 -> MPEG2_L1_KBPS[bitrateIndex]
            else -> MPEG2_L23_KBPS[bitrateIndex]
        }
        val rate = intArrayOf(44_100, 48_000, 32_000)[rateIndex] / when (version) {
            3 -> 1
            2 -> 2
            else -> 4
        }
        val mono = (b[i + 3].toInt() shr 6) and 3 == 3
        return Mp3Frame(mpeg1, layer, bitrate, rate, mono)
    }

    // ------------------------------------------------------------------ bytes

    private fun bytes(src: ByteSource, pos: Long, len: Int): ByteArray? {
        if (pos < 0 || len < 0 || pos + len > src.size) return null
        val b = ByteArray(len)
        return if (src.read(pos, b) == len) b else null
    }

    private fun ascii(b: ByteArray, o: Int, n: Int) = if (o + n > b.size) "" else String(b, o, n, Charsets.ISO_8859_1)
    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    private fun le32(b: ByteArray, o: Int): Long =
        ((b[o + 3].toLong() and 0xFF) shl 24) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 1].toLong() and 0xFF) shl 8) or (b[o].toLong() and 0xFF)

    private const val MAX_BOXES = 10_000
    private const val OGG_TAIL = 64 * 1024
    private const val MP3_SYNC = 64 * 1024

    private val MPEG1_KBPS = arrayOf(
        intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448),
        intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384),
        intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320),
    )
    private val MPEG2_L1_KBPS = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    private val MPEG2_L23_KBPS = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
}
