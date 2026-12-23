package com.nuvio.app.features.p2p

import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class P2pLoopbackHttpServerTest {
    private fun samplePayload(size: Int = 2048): ByteArray = ByteArray(size) { index ->
        ((index * 31) and 0xff).toByte()
    }

    private fun memorySource(name: String, data: ByteArray): P2pStreamContentSource =
        object : P2pStreamContentSource {
            override val fileName: String = name
            override val totalLength: Long = data.size.toLong()
            override fun readAt(offset: Long, buffer: ByteArray, length: Int): Int {
                val start = offset.toInt()
                if (start >= data.size) return -1
                val count = minOf(length, data.size - start)
                System.arraycopy(data, start, buffer, 0, count)
                return count
            }
        }

    @Test
    fun servesFullContentAndRangeRequestsAndReprioritizesOnSeek() {
        val data = samplePayload(2048)
        val prioritizer = P2pPiecePrioritizer(
            fileOffset = 0L,
            fileLength = data.size.toLong(),
            pieceLength = 256L,
            readAheadBytes = 512L,
            endgameHeaderBytes = 256L,
            endgameTailBytes = 256L,
        )
        val requestedRanges = mutableListOf<Pair<Long, Long>>()

        P2pLoopbackHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            piecePrioritizer = prioritizer,
            onRangeRequested = { start, end -> synchronized(requestedRanges) { requestedRanges += start to end } },
        ).use { server ->
            val streamUrl = server.attachSource(memorySource("sample.mp4", data))!!
            assertTrue(streamUrl.startsWith("http://127.0.0.1:${server.boundPort}/stream/sample.mp4"))

            // 1. Full GET -> 200 OK
            open(streamUrl).also { conn ->
                assertEquals(200, conn.responseCode)
                assertEquals("bytes", conn.getHeaderField("Accept-Ranges"))
                assertEquals("video/mp4", conn.getHeaderField("Content-Type"))
                assertEquals(data.size.toLong(), conn.contentLengthLong)
                assertContentEquals(data, conn.inputStream.readBytes())
                conn.disconnect()
            }

            // 2. Bounded forward seek -> 206 Partial Content
            open(streamUrl, range = "bytes=1024-1279").also { conn ->
                assertEquals(206, conn.responseCode)
                assertEquals("bytes 1024-1279/${data.size}", conn.getHeaderField("Content-Range"))
                assertEquals(256L, conn.contentLengthLong)
                assertContentEquals(data.copyOfRange(1024, 1280), conn.inputStream.readBytes())
                conn.disconnect()
            }
            assertEquals(4..4, prioritizer.currentPlan.immediatePieces)
            assertEquals(listOf(5), prioritizer.currentPlan.readAheadPieces)

            // 3. Backward seek -> 206 Partial Content + prioritizer moved back
            open(streamUrl, range = "bytes=256-319").also { conn ->
                assertEquals(206, conn.responseCode)
                assertEquals("bytes 256-319/${data.size}", conn.getHeaderField("Content-Range"))
                assertContentEquals(data.copyOfRange(256, 320), conn.inputStream.readBytes())
                conn.disconnect()
            }
            assertEquals(1..1, prioritizer.currentPlan.immediatePieces)

            // 4. Open-ended range
            open(streamUrl, range = "bytes=1900-").also { conn ->
                assertEquals(206, conn.responseCode)
                assertEquals("bytes 1900-2047/${data.size}", conn.getHeaderField("Content-Range"))
                assertContentEquals(data.copyOfRange(1900, data.size), conn.inputStream.readBytes())
                conn.disconnect()
            }

            // 5. Suffix range
            open(streamUrl, range = "bytes=-64").also { conn ->
                assertEquals(206, conn.responseCode)
                assertEquals("bytes 1984-2047/${data.size}", conn.getHeaderField("Content-Range"))
                assertContentEquals(data.copyOfRange(1984, data.size), conn.inputStream.readBytes())
                conn.disconnect()
            }

            // 6. HEAD request returns headers without body
            open(streamUrl, method = "HEAD").also { conn ->
                assertEquals(200, conn.responseCode)
                assertEquals(data.size.toLong(), conn.contentLengthLong)
                assertEquals(0, conn.inputStream.readBytes().size)
                conn.disconnect()
            }

            // 7. Unsatisfiable range -> 416
            open(streamUrl, range = "bytes=99999-").also { conn ->
                assertEquals(416, conn.responseCode)
                assertEquals("bytes */${data.size}", conn.getHeaderField("Content-Range"))
                conn.disconnect()
            }
        }

        assertEquals(
            listOf(
                0L to 2047L,
                1024L to 1279L,
                256L to 319L,
                1900L to 2047L,
                1984L to 2047L,
                0L to 2047L,
            ),
            requestedRanges,
        )
    }

    @Test
    fun rejectsInvalidPortAndDuplicateBindWithFirewallOrPortBlockError() {
        val invalidPort = assertFailsWith<P2pStreamingException> {
            P2pLoopbackHttpServer(port = 80)
        }
        assertEquals(P2pErrorKind.FIREWALL_OR_PORT_BLOCK, invalidPort.kind)

        P2pLoopbackHttpServer(bindAddress = "127.0.0.1", port = 0).use { first ->
            val duplicate = assertFailsWith<P2pStreamingException> {
                P2pLoopbackHttpServer(bindAddress = "127.0.0.1", port = first.boundPort)
            }
            assertEquals(P2pErrorKind.FIREWALL_OR_PORT_BLOCK, duplicate.kind)
        }
    }

    private fun open(
        url: String,
        method: String = "GET",
        range: String? = null,
    ): HttpURLConnection {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        if (range != null) {
            connection.setRequestProperty("Range", range)
        }
        return connection
    }
}
