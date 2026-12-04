package com.vcast.tv.dlna

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A small HTTP/1.1 server for UPnP description, control (SOAP) and eventing (GENA).
 * One request per connection (`Connection: close`), which is what control points expect from
 * embedded renderers and what the OBS plugin's client sends anyway. Plain JVM code.
 */
class HttpServer(private val handler: (Request) -> Response) {
    class Request(
        val method: String,
        val path: String,
        val query: String,
        /** Header names are lower-cased. */
        val headers: Map<String, String>,
        val body: ByteArray,
        val remote: InetAddress?,
        val local: InetAddress?,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
        val bodyText: String get() = String(body, StandardCharsets.UTF_8)
    }

    class Response(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val contentType: String? = null,
        val headers: List<Pair<String, String>> = emptyList(),
    ) {
        companion object {
            fun xml(status: Int, text: String, extra: List<Pair<String, String>> = emptyList()) =
                Response(status, text.toByteArray(StandardCharsets.UTF_8), "text/xml; charset=\"utf-8\"", extra)

            fun empty(status: Int, extra: List<Pair<String, String>> = emptyList()) = Response(status, headers = extra)
        }
    }

    @Volatile private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null

    val port: Int get() = server?.localPort ?: 0

    /** Binds to [preferredPort] (or the next free ones, then any port) on all interfaces. */
    @Synchronized
    fun start(preferredPort: Int = 0, bindAddress: InetAddress? = null) {
        if (server != null) return
        var s: ServerSocket? = null
        val candidates = if (preferredPort == 0) listOf(0) else (preferredPort until preferredPort + 10).toList() + 0
        for (p in candidates) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(bindAddress, p), 16)
                s = ss
                break
            } catch (e: IOException) {
                // try the next port
            }
        }
        val ss = s ?: throw IOException("could not open an HTTP port")
        server = ss
        val executor = ThreadPoolExecutor(0, 32, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Thread(r, "vcast-http").apply { isDaemon = true }
        }
        pool = executor
        acceptThread = Thread({ acceptLoop(ss, executor) }, "vcast-http-accept").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        val ss = server ?: return
        server = null
        try {
            ss.close()
        } catch (e: IOException) {
            // ignore
        }
        acceptThread?.join(1000)
        acceptThread = null
        pool?.shutdownNow()
        pool = null
    }

    private fun acceptLoop(ss: ServerSocket, executor: ExecutorService) {
        while (!ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (e: IOException) {
                break
            }
            try {
                executor.execute { serve(client) }
            } catch (e: Exception) {
                closeQuietly(client)
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 10_000
                val input = s.getInputStream()
                val request = readRequest(input, s) ?: return
                val response = try {
                    handler(request)
                } catch (e: Exception) {
                    Response(500, "internal error".toByteArray(), "text/plain")
                }
                write(s, request.method == "HEAD", response)
            } catch (e: SocketException) {
                // client went away
            } catch (e: IOException) {
                // malformed or timed out
            }
        }
    }

    private fun readRequest(input: InputStream, s: Socket): Request? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            if (headers.size > 100) throw IOException("too many headers")
            headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
        }
        val body: ByteArray = when {
            headers["transfer-encoding"]?.lowercase(Locale.ROOT)?.contains("chunked") == true -> readChunked(input)
            headers["content-length"] != null -> {
                val n = headers["content-length"]!!.toIntOrNull() ?: throw IOException("bad length")
                if (n < 0 || n > MAX_BODY) throw IOException("body too large")
                readExact(input, n)
            }
            else -> ByteArray(0)
        }
        val target = parts[1]
        val q = target.indexOf('?')
        var path = if (q >= 0) target.substring(0, q) else target
        // Absolute-form request targets ("POST http://host:port/path HTTP/1.1").
        if (path.startsWith("http://", ignoreCase = true)) {
            val slash = path.indexOf('/', 7)
            path = if (slash >= 0) path.substring(slash) else "/"
        }
        return Request(
            parts[0].uppercase(Locale.ROOT), path, if (q >= 0) target.substring(q + 1) else "",
            headers, body, s.inetAddress, s.localAddress,
        )
    }

    private fun write(s: Socket, headOnly: Boolean, r: Response) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(r.status).append(' ').append(reason(r.status)).append("\r\n")
        if (r.contentType != null) sb.append("Content-Type: ").append(r.contentType).append("\r\n")
        sb.append("Content-Length: ").append(r.body.size).append("\r\n")
        sb.append("Server: ").append(SERVER_HEADER).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in r.headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        val out = s.getOutputStream()
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
        if (!headOnly) out.write(r.body)
        out.flush()
    }

    companion object {
        const val MAX_BODY = 1 shl 20
        const val SERVER_HEADER = "Android/1 UPnP/1.0 VcastTV/1.0"

        fun reason(status: Int) = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            412 -> "Precondition Failed"
            500 -> "Internal Server Error"
            else -> "Status"
        }

        internal fun readLine(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) break
                if (b != '\r'.code) buf.write(b)
                if (buf.size() > 8192) throw IOException("line too long")
            }
            return buf.toString("UTF-8")
        }

        internal fun readExact(input: InputStream, n: Int): ByteArray {
            val b = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = input.read(b, got, n - got)
                if (r < 0) throw IOException("truncated body")
                got += r
            }
            return b
        }

        private fun readChunked(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: throw IOException("truncated chunk")
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("bad chunk")
                if (size == 0) {
                    while (true) {
                        val trailer = readLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (out.size() + size > MAX_BODY) throw IOException("body too large")
                out.write(readExact(input, size))
                readLine(input)
            }
            return out.toByteArray()
        }

        private fun closeQuietly(s: Socket) {
            try {
                s.close()
            } catch (e: IOException) {
                // ignore
            }
        }
    }
}
