package dev.earshot.packs

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * AcoustID's public tables: one file of JSON lines per day and table, since 2011.
 * https://acoustid.org/database, Creative Commons Attribution-ShareAlike 3.0.
 */
object Tables {
    private const val HOME = "https://data.acoustid.org"
    private const val AGENT = "song-pack-builder"

    class Day(val date: String, val sizes: Map<String, Long>) {
        fun url(table: String) = "$HOME/${date.take(4)}/${date.take(7)}/$date-$table-update.jsonl.gz"
        override fun toString() = date
    }

    fun open(url: String): InputStream {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 30_000
        c.readTimeout = 120_000
        c.setRequestProperty("User-Agent", AGENT)
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $url")
        return BufferedInputStream(c.inputStream, 1 shl 18)
    }

    /** Runs [body] again from the start if the connection breaks. */
    fun <T> patiently(what: String, body: () -> T): T {
        var pause = 5_000L
        repeat(5) {
            try { return body() } catch (e: IOException) {
                System.err.println("$what: ${e.message}, trying again in ${pause / 1000} s")
                Thread.sleep(pause)
                pause *= 2
            }
        }
        return body()
    }

    private fun names(url: String): List<Line> = patiently(url) {
        open("$url/index.json").use { s -> Regex("""\{[^}]*\}""").findAll(s.readBytes().decodeToString()).map { Line.of(it.value) }.toList() }
    }

    /** Every day of [years] with the sizes of its files. */
    fun days(years: Iterable<Int>): List<Day> = years.flatMap { y ->
        names("$HOME/$y").map { it.text("name")!!.trim('/') }.filter { it.matches(Regex("""\d{4}-\d\d""")) }.flatMap { m ->
            names("$HOME/$y/$m").filter { it.text("name")!!.endsWith("-update.jsonl.gz") }
                .groupBy { it.text("name")!!.take(10) }
                .map { (d, files) -> Day(d, files.associate { it.text("name")!!.removePrefix("$d-").removeSuffix("-update.jsonl.gz") to (it.number("size") ?: 0) }) }
        }
    }.sortedBy { it.date }

    /**
     * Calls [each] with every line of the [table] of [days]. At most [threads] files at a time, from as many threads.
     * [start] makes something to collect into for one file, and [end] receives it once that file is complete.
     */
    fun <T> read(days: List<Day>, table: String, threads: Int, start: () -> T, each: (Line, T) -> Unit, end: (T) -> Unit) {
        val pool = Executors.newFixedThreadPool(threads)
        val begun = System.nanoTime()
        try {
            val jobs = days.filter { (it.sizes[table] ?: 0) > 0 }.map { day ->
                pool.submit(Callable {
                    val got = patiently("$day $table") {
                        val into = start()
                        GZIPInputStream(open(day.url(table)), 1 shl 17).use { forEachLine(it) { line -> each(line, into) } }
                        into
                    }
                    synchronized(this) { end(got) }
                })
            }
            for (j in jobs) j.get()
            println("$table: ${jobs.size} files, ${days.sumOf { it.sizes[table] ?: 0 } / 1_000_000} MB in ${(System.nanoTime() - begun) / 1_000_000_000} s")
        } finally { pool.shutdownNow() }
    }

    fun forEachLine(input: InputStream, each: (Line) -> Unit) {
        var buffer = ByteArray(1 shl 20)
        var from = 0
        var until = 0
        val line = Line()
        while (true) {
            var nl = from
            while (nl < until && buffer[nl] != '\n'.code.toByte()) nl++
            if (nl < until) {
                if (nl > from) { line.set(buffer, from, nl); each(line) }
                from = nl + 1
                continue
            }
            if (from > 0) { buffer.copyInto(buffer, 0, from, until); until -= from; from = 0 }
            if (until == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
            val n = input.read(buffer, until, buffer.size - until)
            if (n < 0) { if (until > 0) { line.set(buffer, 0, until); each(line) }; return }
            until += n
        }
    }
}

/** One flat JSON object, read in place. Values are only decoded when asked for. */
class Line {
    private var b = ByteArray(0)
    private var from = 0
    private var until = 0

    fun set(bytes: ByteArray, from: Int, until: Int) { b = bytes; this.from = from; this.until = until }

    /** Where the value of [key] starts, or -1. Keys inside of texts are never mistaken for real ones. */
    private fun find(key: String): Int {
        var i = from
        while (i < until && b[i] != '{'.code.toByte()) i++
        i++
        while (i < until) {
            while (i < until && b[i] != '"'.code.toByte()) i++
            val start = i + 1
            i = endOfText(i)
            var same = i - start == key.length
            if (same) for (k in key.indices) if (b[start + k] != key[k].code.toByte()) { same = false; break }
            i++
            while (i < until && (b[i] == ':'.code.toByte() || b[i] == ' '.code.toByte())) i++
            if (same) return i
            // Skip the value.
            when {
                i >= until -> return -1
                b[i] == '"'.code.toByte() -> i = endOfText(i) + 1
                b[i] == '['.code.toByte() -> while (i < until && b[i] != ']'.code.toByte()) i++
                else -> while (i < until && b[i] != ','.code.toByte() && b[i] != '}'.code.toByte()) i++
            }
        }
        return -1
    }

    /** The closing quote of the text whose opening quote is at [open]. */
    private fun endOfText(open: Int): Int {
        var i = open + 1
        while (i < until && b[i] != '"'.code.toByte()) i += if (b[i] == '\\'.code.toByte()) 2 else 1
        return i.coerceAtMost(until)
    }

    fun number(key: String): Long? {
        var i = find(key)
        if (i < 0 || i >= until) return null
        val minus = b[i] == '-'.code.toByte()
        if (minus) i++
        if (b[i] !in '0'.code..'9'.code) return null
        var v = 0L
        while (i < until && b[i] in '0'.code..'9'.code) v = v * 10 + (b[i++] - '0'.code)
        return if (minus) -v else v
    }

    fun text(key: String): String? {
        val i = find(key)
        if (i < 0 || i >= until || b[i] != '"'.code.toByte()) return null
        val end = endOfText(i)
        val raw = String(b, i + 1, end - i - 1, Charsets.UTF_8)
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var k = 0
        while (k < raw.length) {
            val c = raw[k++]
            if (c != '\\' || k >= raw.length) { out.append(c); continue }
            when (val e = raw[k++]) {
                'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r'); 'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                'u' -> { out.append(raw.substring(k, (k + 4).coerceAtMost(raw.length)).toIntOrNull(16)?.toChar() ?: '?'); k += 4 }
                else -> out.append(e)
            }
        }
        return out.toString()
    }

    /** A list of 32-bit numbers, signed or not. */
    fun numbers(key: String): IntArray? {
        var i = find(key)
        if (i < 0 || i >= until || b[i] != '['.code.toByte()) return null
        var out = IntArray(1024)
        var n = 0
        i++
        while (i < until && b[i] != ']'.code.toByte()) {
            val minus = b[i] == '-'.code.toByte()
            if (minus) i++
            if (b[i] in '0'.code..'9'.code) {
                var v = 0L
                while (i < until && b[i] in '0'.code..'9'.code) v = v * 10 + (b[i++] - '0'.code)
                if (n == out.size) out = out.copyOf(n * 2)
                out[n++] = (if (minus) -v else v).toInt()
            } else i++
        }
        return out.copyOf(n)
    }

    companion object {
        fun of(json: String) = Line().apply { val b = json.toByteArray(); set(b, 0, b.size) }
    }
}
