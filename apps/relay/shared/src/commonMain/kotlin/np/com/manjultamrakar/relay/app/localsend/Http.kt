package np.com.manjultamrakar.relay.app.localsend

import kotlinx.coroutines.delay
import np.com.manjultamrakar.relay.app.net.Connection
import np.com.manjultamrakar.relay.app.net.EOFException
import np.com.manjultamrakar.relay.app.net.IOException
import np.com.manjultamrakar.relay.app.net.Input
import np.com.manjultamrakar.relay.app.net.Output
import np.com.manjultamrakar.relay.app.net.SocketTimeoutException
import np.com.manjultamrakar.relay.app.net.percentDecoded
import np.com.manjultamrakar.relay.app.net.percentEncoded
import kotlin.time.Duration

internal class BadMessage(why: String) : IOException(why)

internal class Request(val method: String, val path: String, val query: Map<String, String>, val body: Body)

internal class Response(val status: Int, val body: Body)

internal abstract class Body {
    var finished = false
        protected set

    abstract fun read(into: ByteArray, offset: Int = 0, length: Int = into.size - offset): Int

    fun all(limit: Int): ByteArray {
        var all = ByteArray(minOf(8192, limit + 1))
        var size = 0
        while (true) {
            if (size == all.size) all = all.copyOf(minOf(all.size * 2, limit + 1))
            val n = read(all, size)
            if (n < 0) return all.copyOf(size)
            size += n
            if (size > limit) throw BadMessage("too large")
        }
    }
}

internal class HttpConnection(private val connection: Connection) {
    private val input = Input(connection, BUFFER)
    private val output = Output(connection, BUFFER)

    fun request(): Request? {
        val head = head() ?: return null
        val parts = head.first.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw BadMessage("request line")
        val target = parts[1]
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
        if (head.second["expect"].equals("100-continue", ignoreCase = true)) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".encodeToByteArray())
            output.flush()
        }
        return Request(parts[0], target.substringBefore('?'), query, body(head.second, untilClosed = false))
    }

    fun respond(status: Int, json: String? = null, keep: Boolean) {
        val bytes = json?.encodeToByteArray() ?: ByteArray(0)
        val type = if (json != null) "Content-Type: application/json\r\n" else ""
        val length = if (status == 204) "" else "Content-Length: ${bytes.size}\r\n"
        output.write("HTTP/1.1 $status ${reasons[status] ?: "Status"}\r\n$type${length}Connection: ${if (keep) "keep-alive" else "close"}\r\n\r\n".encodeToByteArray())
        output.write(bytes)
        output.flush()
    }

    fun start(path: String, query: Map<String, String?>, host: String, length: Long, type: String) {
        val q = query.filterValues { it != null }.entries.joinToString("&") { (k, v) -> "$k=${percentEncoded(v!!)}" }
        output.write("POST $path${if (q.isEmpty()) "" else "?$q"} HTTP/1.1\r\nHost: $host\r\nContent-Type: $type\r\nContent-Length: $length\r\n\r\n".encodeToByteArray())
    }

    fun write(bytes: ByteArray, length: Int = bytes.size) = output.write(bytes, 0, length)

    fun response(): Response {
        output.flush()
        while (true) {
            val head = head() ?: throw EOFException()
            val status = head.first.split(' ').getOrNull(1)?.toIntOrNull() ?: throw BadMessage("status line")
            if (status in 100..199) continue
            return Response(status, if (status == 204) Sized(0) else body(head.second, untilClosed = true))
        }
    }

    fun post(path: String, query: Map<String, String?>, host: String, json: String): Response {
        val bytes = json.encodeToByteArray()
        start(path, query, host, bytes.size.toLong(), "application/json")
        write(bytes)
        return response()
    }

    suspend fun hungUp(within: Duration): Boolean {
        val before = connection.timeoutMillis
        connection.timeoutMillis = within.inWholeMilliseconds.toInt()
        return try {
            val b = input.read()
            if (b >= 0) {
                input.unread()
                delay(within)
            }
            b < 0
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: IOException) {
            true
        } finally {
            connection.timeoutMillis = before
        }
    }

    private fun head(): Pair<String, Map<String, String>>? {
        val left = intArrayOf(MAX_HEAD)
        val first = line(left) ?: return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = line(left) ?: throw EOFException()
            if (l.isEmpty()) return first to headers
            if (':' !in l) throw BadMessage("header")
            headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim()
        }
    }

    private fun line(left: IntArray): String? {
        val s = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (s.isEmpty()) null else throw EOFException()
            if (--left[0] < 0) throw BadMessage("head too large")
            if (b == '\n'.code) return s.removeSuffix("\r").toString()
            s.append(b.toChar())
        }
    }

    private fun body(headers: Map<String, String>, untilClosed: Boolean): Body {
        val coding = headers["transfer-encoding"]
        val length = headers["content-length"]
        return when {
            coding != null && length != null -> throw BadMessage("two lengths")
            coding != null -> if (coding.equals("chunked", ignoreCase = true)) Chunked() else throw BadMessage("transfer encoding")
            length != null -> Sized(length.toLongOrNull()?.takeIf { it >= 0 } ?: throw BadMessage("length"))
            untilClosed -> Rest(input)
            else -> Sized(0)
        }
    }

    private inner class Sized(private var left: Long) : Body() {
        init {
            finished = left == 0L
        }

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (left == 0L) return -1
            val n = input.read(into, offset, minOf(length.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            finished = left == 0L
            return n
        }
    }

    private inner class Chunked : Body() {
        private var left = 0L
        private var first = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (finished) return -1
            if (left == 0L) {
                if (!first) line(intArrayOf(2))
                first = false
                left = (line(intArrayOf(256)) ?: throw EOFException()).substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw BadMessage("chunk")
                if (left == 0L) {
                    val trailer = intArrayOf(MAX_HEAD)
                    while (true) if ((line(trailer) ?: throw EOFException()).isEmpty()) break
                    finished = true
                    return -1
                }
            }
            val n = input.read(into, offset, minOf(length.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            return n
        }
    }

    private class Rest(private val input: Input) : Body() {
        override fun read(into: ByteArray, offset: Int, length: Int): Int = input.read(into, offset, length)
    }

    private companion object {
        const val BUFFER = 64 * 1024
        const val MAX_HEAD = 16 * 1024
        val reasons = mapOf(200 to "OK", 204 to "No Content", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 409 to "Conflict", 422 to "Unprocessable Entity", 500 to "Internal Server Error")

        fun decode(s: String): String = try {
            percentDecoded(s)
        } catch (_: IllegalArgumentException) {
            throw BadMessage("query")
        }
    }
}
