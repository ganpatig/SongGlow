package dev.earshot.listen

import android.annotation.SuppressLint
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Test builds can listen to a computer instead of the microphone: set the system property
 * `debug.earshot.room` to a port that serves 16 kHz mono 16-bit samples in real time.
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

        override fun read(into: FloatArray, at: Int, count: Int): Int {
            val n = input.readNBytes(bytes, 0, minOf(count * 2, bytes.size)) / 2
            val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until n) into[at + i] = samples.get(i) / 32768f
            return if (n > 0) n else -1
        }

        override val silenced get() = false
        override fun close() = socket.close()
    }
}
