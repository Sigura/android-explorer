package com.mediaviewer.data

import com.mediaviewer.data.tags.ArraySource
import com.mediaviewer.data.tags.MediaDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Durations from file headers (todo §13.3), on small files built here. */
class MediaDurationTest {
    private fun be32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())
    private fun ms(b: ByteArray) = MediaDuration.ms(ArraySource(b))

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val body = content.fold(ByteArray(0)) { a, b -> a + b }
        return be32(8L + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    }

    @Test fun mp4MvhdAfterTheMediaData() {
        val v0 = ByteArray(4) + be32(0) + be32(0) + be32(600) + be32(600L * 3725) + ByteArray(80)
        val file = box("ftyp", "M4B ".toByteArray()) + box("mdat", ByteArray(5000)) + box("moov", box("mvhd", v0))
        assertEquals(3_725_000L, ms(file))
        // Version 1: 64-bit times and duration.
        val v1 = byteArrayOf(1, 0, 0, 0) + ByteArray(16) + be32(1000) + be32(1) + be32(0) + ByteArray(80)
        assertEquals((1L shl 32), ms(box("ftyp", "isom".toByteArray()) + box("moov", box("mvhd", v1))))
    }

    /** MPEG-1 Layer III, 128 kbit/s, 44.1 kHz, stereo: 417-byte frames. */
    private val cbrHeader = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)

    @Test fun mp3ConstantBitrateAfterId3() {
        val id3 = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0x02, 0x00) + ByteArray(256) // syncsafe 256
        val frames = ByteArrayOutputStream()
        repeat(100) { frames.write(cbrHeader + ByteArray(413)) }
        val audio = frames.toByteArray()
        // 41,700 bytes at 128 kbit/s: 2,606 ms.
        assertEquals(audio.size * 8L / 128, ms(id3 + audio))
        // An ID3v1 tag at the end isn't audio.
        assertEquals(audio.size * 8L / 128, ms(id3 + audio + "TAG".toByteArray() + ByteArray(125)))
    }

    @Test fun mp3XingFrameCount() {
        // Xing after 32 bytes of side information (MPEG-1 stereo): 1,000 frames of 1,152 samples at 44.1 kHz.
        val first = cbrHeader + ByteArray(32) + "Xing".toByteArray() + be32(1) + be32(1000) + ByteArray(413 - 32 - 12)
        assertEquals(1000L * 1152 * 1000 / 44_100, ms(first + ByteArray(2000)))
    }

    @Test fun flacStreamInfo() {
        // 44.1 kHz, 2 channels, 16 bits, 441,000 samples = 10 s.
        val rate = 44_100L
        val samples = 441_000L
        val info = ByteArray(34)
        info[10] = (rate shr 12).toByte()
        info[11] = (rate shr 4).toByte()
        info[12] = (((rate and 0xF) shl 4) or (1L shl 1) or 0).toByte() // channels-1 = 1, bps high bit 0
        info[13] = ((15L shl 4) or (samples shr 32)).toByte() // bps-1 = 15
        be32(samples and 0xFFFFFFFFL).copyInto(info, 14)
        val file = "fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + info + ByteArray(100)
        assertEquals(10_000L, ms(file))
    }

    private fun oggPage(granule: Long, packet: ByteArray): ByteArray =
        "OggS".toByteArray() + byteArrayOf(0, 0) + le32(granule and 0xFFFFFFFFL) + le32(granule ushr 32) +
            ByteArray(12) + byteArrayOf(1, packet.size.toByte()) + packet

    @Test fun oggLastGranule() {
        val vorbis = byteArrayOf(1) + "vorbis".toByteArray() + le32(0) + byteArrayOf(2) + le32(48_000) + ByteArray(13)
        assertEquals(90_000L, ms(oggPage(0, vorbis) + ByteArray(3000) + oggPage(48_000L * 90, ByteArray(20))))
        // Opus: always 48 kHz, minus the pre-skip.
        val opus = "OpusHead".toByteArray() + byteArrayOf(1, 2) + le16(312) + le32(44_100) + ByteArray(3)
        assertEquals(60_000L, ms(oggPage(0, opus) + oggPage(48_000L * 60 + 312, ByteArray(20))))
    }

    private fun ebml(id: Long, idLen: Int, data: ByteArray): ByteArray {
        val idBytes = (idLen - 1 downTo 0).map { (id shr (8 * it)).toByte() }.toByteArray()
        // 8-byte size: 0x01 then 7 bytes.
        val size = byteArrayOf(1) + (6 downTo 0).map { (data.size.toLong() shr (8 * it)).toByte() }.toByteArray()
        return idBytes + size + data
    }

    @Test fun matroskaInfoDuration() {
        val header = ebml(0x1A45DFA3, 4, ebml(0x4282, 2, "webm".toByteArray()))
        val scale = ebml(0x2AD7B1, 3, byteArrayOf(0x0F, 0x42, 0x40)) // 1,000,000 ns
        val duration = ebml(0x4489, 2, be32(java.lang.Float.floatToIntBits(5_400_000f).toLong()))
        val seekHead = ebml(0x114D9B74, 4, ByteArray(20))
        val segment = ebml(0x18538067, 4, seekHead + ebml(0x1549A966, 4, scale + duration) + ebml(0x1F43B675, 4, ByteArray(50)))
        assertEquals(5_400_000L, ms(header + segment))
    }

    @Test fun wavDataSize() {
        // 16 kHz mono 16-bit: 32,000 bytes a second; 64,000 bytes of data = 2 s.
        val fmt = "fmt ".toByteArray() + le32(16) + le16(1) + le16(1) + le32(16_000) + le32(32_000) + le16(2) + le16(16)
        val data = "data".toByteArray() + le32(64_000) + ByteArray(64_000)
        val body = "WAVE".toByteArray() + fmt + data
        assertEquals(2_000L, ms("RIFF".toByteArray() + le32(body.size.toLong()) + body))
    }

    @Test fun unknownOrBroken() {
        assertNull(ms("just some text, not media at all".toByteArray()))
        assertNull(ms(ByteArray(0)))
        assertNull(ms(box("ftyp", "isom".toByteArray()) + box("mdat", ByteArray(100))))
        assertNull(ms("fLaC".toByteArray() + ByteArray(10)))
    }
}
