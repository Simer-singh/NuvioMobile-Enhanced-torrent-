package com.nuvio.app.features.p2p

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstraction for reading random-access byte slices of a torrent file while serving
 * HTTP `Range` / `206 Partial Content` responses to ExoPlayer or mpv.
 */
interface P2pStreamContentSource : Closeable {
    val fileName: String
    val totalLength: Long
    val mimeType: String
        get() = guessVideoMimeType(fileName)

    /** Reads up to [length] bytes starting at [offset] into [buffer] and returns the byte count (or -1 on EOF). */
    fun readAt(offset: Long, buffer: ByteArray, length: Int): Int

    override fun close() = Unit
}

/**
 * Local loopback HTTP/1.1 streaming server with full single-range `206 Partial Content` support.
 *
 * Binds strictly to [bindAddress] (default `127.0.0.1`) on [port] (default `0` ephemeral)
 * and notifies [piecePrioritizer] whenever a client requests or seeks to a byte offset.
 */
class P2pLoopbackHttpServer(
    private val bindAddress: String = DefaultP2pBindAddress,
    port: Int = DefaultP2pListenPort,
    private val piecePrioritizer: P2pPiecePrioritizer? = null,
    private val onRangeRequested: ((startInclusive: Long, endInclusive: Long) -> Unit)? = null,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val activeSource = AtomicReference<P2pStreamContentSource?>(null)
    private val serverSocket: ServerSocket
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "nuvio-p2p-http").apply { isDaemon = true }
    }
    private val acceptThread: Thread

    init {
        if (!isValidP2pPort(port)) {
            throw P2pStreamingException(
                message = "Invalid torrent streaming port $port (must be 0 or 1024..65535)",
                kind = P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
            )
        }
        val address = try {
            InetAddress.getByName(bindAddress.trim().ifEmpty { DefaultP2pBindAddress })
        } catch (error: Exception) {
            throw P2pStreamingException(
                message = "Failed to resolve bind address '$bindAddress': ${error.message}",
                kind = P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
            )
        }
        serverSocket = try {
            ServerSocket(port, 32, address)
        } catch (error: BindException) {
            throw P2pStreamingException(
                message = "Port $port on $bindAddress is already in use or blocked: ${error.message}",
                kind = P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
            )
        } catch (error: SecurityException) {
            throw P2pStreamingException(
                message = "Permission denied binding to $bindAddress:$port: ${error.message}",
                kind = P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
            )
        } catch (error: IOException) {
            throw P2pStreamingException(
                message = "Failed to bind loopback streaming server on $bindAddress:$port: ${error.message}",
                kind = P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
            )
        }

        acceptThread = Thread(::acceptLoop, "nuvio-p2p-http-accept").apply {
            isDaemon = true
            start()
        }
    }

    val boundPort: Int
        get() = serverSocket.localPort

    val baseUrl: String
        get() {
            val host = if (':' in bindAddress && !bindAddress.startsWith("[")) "[$bindAddress]" else bindAddress
            return "http://$host:$boundPort"
        }

    fun attachSource(source: P2pStreamContentSource?): String? {
        activeSource.set(source)
        return source?.let { "$baseUrl/stream/${encodeUrlSegment(it.fileName)}" }
    }

    val isClosed: Boolean
        get() = closed.get()

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                if (closed.get()) break else continue
            }
            if (closed.get()) {
                runCatching { client.close() }
                break
            }
            executor.execute {
                client.use(::handleClient)
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val input = socket.getInputStream()
            val output = BufferedOutputStream(socket.getOutputStream())
            val request = readHttpRequest(input) ?: return

            if (request.method != "GET" && request.method != "HEAD") {
                writeSimpleResponse(output, 405, "Method Not Allowed", "Allow: GET, HEAD\r\n")
                return
            }

            val source = activeSource.get()
            if (source == null) {
                writeSimpleResponse(output, 404, "Not Found")
                return
            }

            val totalLength = source.totalLength
            val rangeResult = parseHttpRangeHeader(request.headers["range"], totalLength)
            when (rangeResult) {
                P2pByteRangeResult.Unsatisfiable -> {
                    writeSimpleResponse(
                        output = output,
                        statusCode = 416,
                        reason = "Range Not Satisfiable",
                        extraHeaders = "Content-Range: bytes */$totalLength\r\nAccept-Ranges: bytes\r\n",
                    )
                }

                P2pByteRangeResult.FullContent -> {
                    if (totalLength > 0L) {
                        piecePrioritizer?.planForRange(startOffset = 0L, length = totalLength)
                        onRangeRequested?.invoke(0L, totalLength - 1L)
                    }
                    writeHeaders(
                        output = output,
                        statusCode = 200,
                        reason = "OK",
                        contentType = source.mimeType,
                        contentLength = totalLength,
                        contentRange = null,
                    )
                    if (request.method == "GET" && totalLength > 0L) {
                        streamSlice(source, output, startOffset = 0L, bytesToSend = totalLength)
                    }
                    output.flush()
                }

                is P2pByteRangeResult.Partial -> {
                    piecePrioritizer?.planForRange(
                        startOffset = rangeResult.startInclusive,
                        length = rangeResult.contentLength,
                    )
                    onRangeRequested?.invoke(rangeResult.startInclusive, rangeResult.endInclusive)
                    writeHeaders(
                        output = output,
                        statusCode = 206,
                        reason = "Partial Content",
                        contentType = source.mimeType,
                        contentLength = rangeResult.contentLength,
                        contentRange = "bytes ${rangeResult.startInclusive}-${rangeResult.endInclusive}/$totalLength",
                    )
                    if (request.method == "GET") {
                        streamSlice(
                            source = source,
                            output = output,
                            startOffset = rangeResult.startInclusive,
                            bytesToSend = rangeResult.contentLength,
                        )
                    }
                    output.flush()
                }
            }
        } catch (_: IOException) {
            // Client closed connection during seek/stop — normal for video players.
        }
    }

    private fun streamSlice(
        source: P2pStreamContentSource,
        output: BufferedOutputStream,
        startOffset: Long,
        bytesToSend: Long,
    ) {
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var offset = startOffset
        var remaining = bytesToSend
        while (remaining > 0L && !closed.get()) {
            val chunkSize = minOf(buffer.size.toLong(), remaining).toInt()
            val read = source.readAt(offset, buffer, chunkSize)
            if (read <= 0) break
            output.write(buffer, 0, read)
            offset += read
            remaining -= read
        }
    }

    private fun writeHeaders(
        output: BufferedOutputStream,
        statusCode: Int,
        reason: String,
        contentType: String,
        contentLength: Long,
        contentRange: String?,
    ) {
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: ").append(contentLength).append("\r\n")
            if (contentRange != null) {
                append("Content-Range: ").append(contentRange).append("\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
    }

    private fun writeSimpleResponse(
        output: BufferedOutputStream,
        statusCode: Int,
        reason: String,
        extraHeaders: String = "",
    ) {
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append(extraHeaders)
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val requestLine = readAsciiLine(input)?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (headerCount < MAX_HEADER_COUNT) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            headerCount += 1
        }
        return HttpRequest(method = parts[0].uppercase(), path = parts[1], headers = headers)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val builder = StringBuilder(64)
        var readAny = false
        while (builder.length < MAX_LINE_LENGTH) {
            val value = input.read()
            if (value == -1) {
                return if (readAny) builder.toString() else null
            }
            readAny = true
            if (value == '\n'.code) {
                if (builder.isNotEmpty() && builder.last() == '\r') {
                    builder.setLength(builder.length - 1)
                }
                return builder.toString()
            }
            builder.append(value.toChar())
        }
        return builder.toString()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        activeSource.getAndSet(null)?.let { source -> runCatching { source.close() } }
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    )

    private fun encodeUrlSegment(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val v = byte.toInt() and 0xff
            if ((v in 'a'.code..'z'.code) ||
                (v in 'A'.code..'Z'.code) ||
                (v in '0'.code..'9'.code) ||
                v == '-'.code || v == '.'.code || v == '_'.code || v == '~'.code) {
                append(v.toChar())
            } else {
                append('%')
                append("0123456789ABCDEF"[v ushr 4])
                append("0123456789ABCDEF"[v and 0x0f])
            }
        }
    }

    private companion object {
        const val STREAM_BUFFER_SIZE = 64 * 1024
        const val MAX_LINE_LENGTH = 8 * 1024
        const val MAX_HEADER_COUNT = 128
    }
}
