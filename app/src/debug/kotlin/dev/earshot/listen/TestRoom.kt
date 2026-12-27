package dev.earshot.listen

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Test builds can listen to a computer instead of the microphone: set the system property
 * `debug.earshot.room` to a port that serves 16 kHz mono 16-bit samples in real time. The real microphone
 * is opened along with it, so that Android treats the app as it would on a phone: it shows its microphone icon,
 * and silences an app that may not listen now.
 */
internal object TestRoom {
    fun open(): Microphone? {
        val port = property("debug.earshot.room").toIntOrNull() ?: return null
        return try { Line(Socket("127.0.0.1", port)) } catch (_: IOException) { null }
    }

    @SuppressLint("PrivateApi")
    private fun property(name: String): String =
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String }.getOrDefault("")

    private class Line(private val socket: Socket) : Microphone() {
        private val input: InputStream = socket.getInputStream()
        private val bytes = ByteArray(RATE * 2)

        @SuppressLint("MissingPermission")
        private val real = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE * 4)
            .also { if (it.state == AudioRecord.STATE_INITIALIZED) it.startRecording() }

        override fun read(into: FloatArray, at: Int, count: Int): Int {
            val n = try { input.readNBytes(bytes, 0, minOf(count * 2, bytes.size)) / 2 } catch (_: IOException) { -1 }
            val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until n) into[at + i] = samples.get(i) / 32768f
            return if (n > 0) n else -1
        }

        override val silenced get() = real.state != AudioRecord.STATE_INITIALIZED || real.activeRecordingConfiguration?.isClientSilenced != false
        override fun hangUp() = socket.close()
        override fun shut() { socket.close(); real.release() }
    }
}
