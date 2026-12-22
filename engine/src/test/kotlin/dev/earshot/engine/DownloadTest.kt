package dev.earshot.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class DownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val body = Random(1).nextBytes(700_000)
    private lateinit var server: HttpServer
    private lateinit var target: File
    private val ranges = CopyOnWriteArrayList<String?>()
    private val base get() = "http://127.0.0.1:${server.address.port}"
    /** Only this server counts as known, and only for paths that do not say otherwise. */
    private val download = Download { a -> a.takeIf { it.startsWith("$base/") && "forbidden" !in it } }
    private val part get() = File(target.path + ".part")
    private val sum by lazy { File(folder.root, "sum").run { writeBytes(body); Download.sum(this) } }

    @Before fun start() {
        target = File(folder.root, "US-20261222.pack")
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        on("/whole") { it.send(200, body) }
        on("/pack") { x ->
            val from = x.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            if (from > 0) x.responseHeaders.add("Content-Range", "bytes $from-${body.size - 1}/${body.size}")
            x.send(if (from > 0) 206 else 200, body.copyOfRange(from, body.size))
        }
        // Promises everything and hangs up half way.
        on("/broken") { x ->
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.write(body, 0, 300_000)
            x.responseBody.flush()
            x.close()
        }
        on("/other-part") { x -> x.responseHeaders.add("Content-Range", "bytes 5-9/10"); x.send(206, ByteArray(5)) }
        on("/moved") { it.pass("$base/pack") }
        on("/moved-here") { it.pass("/pack") }
        on("/moved-away") { it.pass("$base/forbidden") }
        on("/moved-nowhere") { it.pass("ht!tp://\\") }
        on("/circle") { it.pass("$base/circle") }
        on("/forbidden") { it.send(200, body) }
        on("/gone") { it.send(404, ByteArray(3)) }
        on("/endless") { it.send(200, body + body) }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun on(path: String, answer: (HttpExchange) -> Unit) { server.createContext(path) { x -> ranges += x.requestHeaders.getFirst("Range"); runCatching { answer(x) }; x.close() } }
    private fun HttpExchange.send(code: Int, bytes: ByteArray) { sendResponseHeaders(code, bytes.size.toLong()); responseBody.write(bytes) }
    private fun HttpExchange.pass(to: String) { responseHeaders.add("Location", to); sendResponseHeaders(302, -1) }
    private fun fetch(path: String, stopped: () -> Boolean = { false }, sha: String = sum) = download.file("$base$path", target, body.size.toLong(), sha, stopped)

    @Test fun `brings a file`() {
        for (path in listOf("/pack", "/moved", "/moved-here")) {
            assertTrue(fetch(path))
            assertArrayEquals(body, target.readBytes())
            assertFalse(part.exists())
        }
    }

    @Test fun `goes on where it broke off`() {
        assertThrows(IOException::class.java) { fetch("/broken") }
        assertFalse(target.exists())
        val had = part.length()
        assertTrue("$had", had in 1..300_000)
        assertTrue(fetch("/moved"))
        assertEquals("bytes=$had-", ranges.last())
        assertArrayEquals(body, target.readBytes())
    }

    @Test fun `starts over when the server can only send everything`() {
        part.writeBytes(body.copyOf(1000))
        assertTrue(fetch("/whole"))
        assertArrayEquals(body, target.readBytes())
    }

    @Test fun `a wrong part is not taken`() {
        part.writeBytes(body.copyOf(1000))
        assertThrows(IOException::class.java) { fetch("/other-part") }
        assertFalse(part.exists()); assertFalse(target.exists())
    }

    @Test fun `stops when told to and keeps what is there`() {
        var asked = 0
        assertFalse(fetch("/pack", stopped = { ++asked > 3 }))
        assertFalse(target.exists())
        assertTrue(part.length() in 1 until body.size.toLong())
        assertTrue(fetch("/pack"))
        assertArrayEquals(body, target.readBytes())
    }

    @Test fun `only what was announced is accepted`() {
        assertThrows(Download.Damaged::class.java) { fetch("/pack", sha = "0".repeat(64)) }
        assertThrows(Download.Damaged::class.java) { fetch("/endless") }
        // Somebody else's beginning: found out at the end, and thrown away.
        part.writeBytes(ByteArray(5000))
        assertThrows(Download.Damaged::class.java) { fetch("/pack") }
        assertFalse(part.exists()); assertFalse(target.exists())
        assertTrue(fetch("/pack"))
    }

    @Test fun `is not led astray`() {
        for (path in listOf("/moved-away", "/moved-nowhere", "/circle", "/gone", "/forbidden")) assertThrows(path, IOException::class.java) { fetch(path) }
        assertFalse(target.exists())
        assertThrows(IOException::class.java) { Download().text("$base/whole", 1_000_000) }
    }

    @Test fun `small texts have a limit`() {
        assertEquals(body.toString(Charsets.UTF_8), download.text("$base/moved", 1_000_000))
        assertThrows(IOException::class.java) { download.text("$base/pack", 1000) }
    }
}
