package dev.earshot.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Packs a [Fingerprint] into the compact binary form the lookup service reads, and back.
 * Ten seconds of music comes to roughly 2 KB. The layout was documented by SongRec (GPL-3.0).
 */
object SignatureCodec {
    private const val MAGIC_1 = 0xcafe2580.toInt()
    private const val MAGIC_2 = 0x94119c00.toInt()
    private const val RATE_16K = 3 shl 27
    private const val MODE = (15 shl 19) + 0x40000
    private const val CONTENT = 0x40000000
    private const val BAND_ID = 0x60030040
    private const val HEADER = 48
    private const val EXTRA_SAMPLES = (Fingerprinter.SAMPLE_RATE * 0.24f).toInt()

    fun encode(print: Fingerprint): ByteArray {
        val body = ByteArrayOutputStream(4096)
        for ((band, peaks) in print.bands.withIndex()) {
            if (peaks.isEmpty()) continue
            val packed = packPeaks(peaks)
            body.int(BAND_ID + band)
            body.int(packed.size)
            body.write(packed)
            repeat((4 - packed.size % 4) % 4) { body.write(0) }
        }

        val total = HEADER + 8 + body.size()
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(MAGIC_1)
        out.putInt(0) // checksum, filled in below
        out.putInt(total - HEADER)
        out.putInt(MAGIC_2)
        repeat(3) { out.putInt(0) }
        out.putInt(RATE_16K)
        repeat(2) { out.putInt(0) }
        out.putInt(print.samples + EXTRA_SAMPLES)
        out.putInt(MODE)
        out.putInt(CONTENT)
        out.putInt(total - HEADER)
        out.put(body.toByteArray())

        val bytes = out.array()
        val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }
        out.putInt(4, crc.value.toInt())
        return bytes
    }

    fun decode(bytes: ByteArray): Fingerprint {
        require(bytes.size > HEADER + 8) { "too short" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buf.getInt(0) == MAGIC_1 && buf.getInt(12) == MAGIC_2) { "not a signature" }
        require(buf.getInt(8) == bytes.size - HEADER) { "wrong size" }
        val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }
        require(buf.getInt(4) == crc.value.toInt()) { "wrong checksum" }

        val samples = buf.getInt(40) - EXTRA_SAMPLES
        val bands = Array(4) { ArrayList<Peak>() }
        buf.position(HEADER + 8)
        while (buf.remaining() >= 8) {
            val band = buf.getInt() - BAND_ID
            val size = buf.getInt()
            require(band in 0..3 && size in 0..buf.remaining()) { "bad band" }
            val end = buf.position() + size
            var frame = 0
            while (buf.position() < end) {
                val step = buf.get().toInt() and 0xff
                if (step == 0xff) {
                    frame = buf.getInt()
                } else {
                    frame += step
                    val magnitude = buf.getShort().toInt() and 0xffff
                    val bin = buf.getShort().toInt() and 0xffff
                    bands[band].add(Peak(frame, magnitude, bin))
                }
            }
            buf.position(minOf(bytes.size, end + (4 - size % 4) % 4))
        }
        return Fingerprint(samples, Array(4) { bands[it] })
    }

    private fun packPeaks(peaks: List<Peak>): ByteArray {
        val out = ByteArrayOutputStream(peaks.size * 5 + 16)
        var frame = 0
        for (p in peaks) {
            if (p.frame - frame >= 255) {
                out.write(0xff)
                out.int(p.frame)
                frame = p.frame
            }
            out.write(p.frame - frame)
            out.short(p.magnitude)
            out.short(p.bin)
            frame = p.frame
        }
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.int(v: Int) {
        write(v); write(v ushr 8); write(v ushr 16); write(v ushr 24)
    }

    private fun ByteArrayOutputStream.short(v: Int) {
        write(v); write(v ushr 8)
    }
}
