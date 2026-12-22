package dev.earshot.engine

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Fetches files of many megabytes. What has arrived is kept when the connection breaks, and the next try goes on from
 * there. Every address is looked at before it is opened, also those a server passes us on to.
 *
 * @param vet returns the address if it may be opened
 */
class Download(private val vet: (String) -> String? = Vetted::download) {
    /** Thrown when a file arrived in full and is not what it should be. Trying again from the start may help. */
    class Damaged : IOException("not the file that was announced")

    /** A small text. */
    fun text(address: String, most: Int): String = connect(address, 0).run {
        try { inputStream.use { Vetted.read(it, most) }.toString(Charsets.UTF_8) } finally { disconnect() }
    }

    /**
     * Fetches a file of exactly [size] bytes into [target], through a file next to it that ends in `.part`.
     *
     * @param stopped asked all the time. What is there by then is kept for later
     * @param onBytes told how much of it is there
     * @return false if it was stopped
     */
    fun file(address: String, target: File, size: Long, sha256: String, stopped: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}): Boolean {
        val part = File(target.path + PART)
        if (part.length() > size) part.delete()
        if (part.length() < size && !fetch(address, part, size, stopped, onBytes)) return false
        if (sum(part) != sha256) { part.delete(); throw Damaged() }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    private fun fetch(address: String, part: File, size: Long, stopped: () -> Boolean, onBytes: (Long) -> Unit): Boolean {
        var have = part.length()
        val connection = connect(address, have)
        try {
            // A server may ignore the wish to go on in the middle, and then sends everything.
            if (have > 0 && !(connection.responseCode == HttpURLConnection.HTTP_PARTIAL && connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes $have-"))) {
                if (connection.responseCode == HttpURLConnection.HTTP_PARTIAL) { part.delete(); throw IOException("another part than asked for") }
                have = 0
            }
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                onBytes(have)
                connection.inputStream.use { from ->
                    val piece = ByteArray(1 shl 16)
                    while (true) {
                        if (stopped()) return false
                        val n = from.read(piece)
                        if (n < 0) break
                        if (have + n > size) { out.setLength(0); throw Damaged() }
                        out.write(piece, 0, n)
                        have += n
                        onBytes(have)
                    }
                }
            }
            if (have < size) throw IOException("ended after $have of $size bytes")
            return true
        } finally {
            connection.disconnect()
        }
    }

    private fun connect(address: String, from: Long): HttpURLConnection {
        var at = address
        repeat(MOST_HOPS) {
            val url = URL(vet(at) ?: throw IOException("an address that is not allowed"))
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = TIMEOUT
            c.readTimeout = TIMEOUT
            // Left alone, Android would tell every server which phone this is.
            c.setRequestProperty("User-Agent", "okhttp/4.12.0")
            c.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            when (val code = c.responseCode) {
                200, 206 -> return c
                301, 302, 303, 307, 308 -> {
                    val next = c.getHeaderField("Location")
                    c.disconnect()
                    at = try { URI(at).resolve(next ?: "").toString() } catch (_: URISyntaxException) { "" } catch (_: IllegalArgumentException) { "" }
                }
                else -> { c.disconnect(); throw IOException("the server answered $code") }
            }
        }
        throw IOException("passed on too often")
    }

    companion object {
        const val PART = ".part"
        private const val MOST_HOPS = 4
        private const val TIMEOUT = 20_000

        fun sum(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { from ->
                val piece = ByteArray(1 shl 16)
                while (true) {
                    val n = from.read(piece)
                    if (n < 0) break
                    digest.update(piece, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
