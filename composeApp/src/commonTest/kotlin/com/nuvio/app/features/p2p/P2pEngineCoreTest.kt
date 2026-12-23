package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P2pEngineCoreTest {
    private val seasonPackFiles = listOf(
        P2pTorrentFileEntry(index = 0, path = "Show/Sample.txt", size = 200L, offset = 0L),
        P2pTorrentFileEntry(index = 1, path = "Show/Show.S01E01.1080p.mkv", size = 1_500_000_000L, offset = 200L),
        P2pTorrentFileEntry(index = 2, path = "Show/Show.S01E02.1080p.mkv", size = 1_800_000_000L, offset = 1_500_000_200L),
        P2pTorrentFileEntry(index = 3, path = "Show/Extras/Featurette.mp4", size = 400_000_000L, offset = 3_300_000_200L),
    )

    @Test
    fun selectTorrentFileHonorsExplicitFileIdx() {
        val selected = selectTorrentFile(seasonPackFiles, fileIdx = 1)
        assertEquals(1, selected.index)
        assertEquals("Show.S01E01.1080p.mkv", selected.basename)
    }

    @Test
    fun selectTorrentFileFailsWithMissingFileIndexErrorWhenOutOfRange() {
        val error = assertFailsWith<P2pStreamingException> {
            selectTorrentFile(seasonPackFiles, fileIdx = 99)
        }
        assertEquals(P2pErrorKind.MISSING_FILE_INDEX, error.kind)
    }

    @Test
    fun selectTorrentFileMatchesFilenameHintAndFileMustInclude() {
        val byHint = selectTorrentFile(
            files = seasonPackFiles,
            fileIdx = null,
            filenameHint = "Show.S01E01.1080p.mkv",
        )
        assertEquals(1, byHint.index)

        val byInclude = selectTorrentFile(
            files = seasonPackFiles,
            fileIdx = null,
            fileMustInclude = listOf("S01E02"),
        )
        assertEquals(2, byInclude.index)
    }

    @Test
    fun selectTorrentFileFallsBackToLargestPlayableVideo() {
        val selected = selectTorrentFile(seasonPackFiles, fileIdx = null)
        assertEquals(2, selected.index)
    }

    @Test
    fun selectTorrentFileRejectsEmptyOrNonVideoTorrents() {
        val emptyError = assertFailsWith<P2pStreamingException> {
            selectTorrentFile(emptyList(), fileIdx = null)
        }
        assertEquals(P2pErrorKind.MISSING_FILE_INDEX, emptyError.kind)

        val textOnlyError = assertFailsWith<P2pStreamingException> {
            selectTorrentFile(
                listOf(P2pTorrentFileEntry(index = 0, path = "readme.txt", size = 128L)),
                fileIdx = null,
            )
        }
        assertEquals(P2pErrorKind.MISSING_FILE_INDEX, textOnlyError.kind)
    }

    @Test
    fun piecePrioritizerPlansSequentialReadAheadAndEndgameAtoms() {
        val pieceLength = 1024L
        val fileOffset = 2048L // starts at piece 2
        val fileLength = 100L * pieceLength // pieces 2..101
        val prioritizer = P2pPiecePrioritizer(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            readAheadBytes = 4L * pieceLength,
            endgameHeaderBytes = 2L * pieceLength,
            endgameTailBytes = 2L * pieceLength,
        )

        val initial = prioritizer.currentPlan
        assertEquals(2..2, initial.immediatePieces)
        assertEquals(listOf(3, 4, 5), initial.readAheadPieces)
        assertTrue(3 in initial.endgamePieces) // header endgame atom
        assertTrue(100 in initial.endgamePieces && 101 in initial.endgamePieces) // tail endgame atoms
    }

    @Test
    fun piecePrioritizerReprioritizesImmediatelyOnForwardAndBackwardSeek() {
        val pieceLength = 1024L
        val prioritizer = P2pPiecePrioritizer(
            fileOffset = 0L,
            fileLength = 50L * pieceLength,
            pieceLength = pieceLength,
            readAheadBytes = 3L * pieceLength,
            endgameHeaderBytes = pieceLength,
            endgameTailBytes = pieceLength,
        )

        val forward = prioritizer.onSeek(20L * pieceLength)
        assertEquals(20..20, forward.immediatePieces)
        assertEquals(listOf(21, 22), forward.readAheadPieces)
        assertEquals(20, forward.orderedPriorityList().first())
        assertTrue(0 in forward.endgamePieces && 49 in forward.endgamePieces)

        val backward = prioritizer.onSeek(5L * pieceLength)
        assertEquals(5..5, backward.immediatePieces)
        assertEquals(listOf(6, 7), backward.readAheadPieces)
        assertEquals(5, backward.orderedPriorityList().first())
    }

    @Test
    fun httpRangeHeaderParserHandlesFullBoundedOpenSuffixAndInvalidRanges() {
        assertEquals(P2pByteRangeResult.FullContent, parseHttpRangeHeader(null, 1000L))
        assertEquals(P2pByteRangeResult.FullContent, parseHttpRangeHeader("", 1000L))

        assertEquals(
            P2pByteRangeResult.Partial(100L, 199L),
            parseHttpRangeHeader("bytes=100-199", 1000L),
        )
        assertEquals(
            P2pByteRangeResult.Partial(800L, 999L),
            parseHttpRangeHeader("bytes=800-", 1000L),
        )
        assertEquals(
            P2pByteRangeResult.Partial(936L, 999L),
            parseHttpRangeHeader("bytes=-64", 1000L),
        )
        // Oversized end clamps to totalLength - 1 per RFC 9110.
        assertEquals(
            P2pByteRangeResult.Partial(500L, 999L),
            parseHttpRangeHeader("bytes=500-50000", 1000L),
        )

        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("bytes=1000-", 1000L))
        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("bytes=500-100", 1000L))
        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("bytes=0-1,2-3", 1000L))
        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("items=0-10", 1000L))
        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("bytes=-0", 1000L))
        assertEquals(P2pByteRangeResult.Unsatisfiable, parseHttpRangeHeader("bytes=0-1", 0L))
    }

    @Test
    fun cacheEvictionAppliesTtlThenLruWhileProtectingActiveEntries() {
        val now = 100_000L
        val entries = listOf(
            P2pCacheIndexEntry(key = "expired", sizeBytes = 100L, lastAccessEpochMs = now - 50_000L),
            P2pCacheIndexEntry(key = "active-old", sizeBytes = 200L, lastAccessEpochMs = now - 60_000L),
            P2pCacheIndexEntry(key = "lru-oldest", sizeBytes = 250L, lastAccessEpochMs = now - 10_000L),
            P2pCacheIndexEntry(key = "lru-mid", sizeBytes = 250L, lastAccessEpochMs = now - 5_000L),
            P2pCacheIndexEntry(key = "lru-newest", sizeBytes = 200L, lastAccessEpochMs = now - 1_000L),
        )

        val evicted = planCacheEviction(
            entries = entries,
            maxBytes = 500L,
            ttlMs = 30_000L,
            nowEpochMs = now,
            protectedKeys = setOf("active-old"),
        )

        // expired removed by TTL; active-old (200) protected; lru-oldest (250) + lru-mid (250) evicted so total (200 + 200) <= 500.
        assertEquals(listOf("expired", "lru-oldest", "lru-mid"), evicted)
    }

    @Test
    fun errorClassifierDistinguishesActionableFailureKinds() {
        assertEquals(P2pErrorKind.METADATA_TIMEOUT, classifyP2pError("Torrent metadata did not arrive in time"))
        assertEquals(P2pErrorKind.DEAD_TORRENT, classifyP2pError("Swarm unavailable: no seeds found"))
        assertEquals(P2pErrorKind.MISSING_FILE_INDEX, classifyP2pError("Requested file index 12 is out of range"))
        assertEquals(P2pErrorKind.INVALID_INFO_HASH, classifyP2pError("Invalid magnet URI"))
        assertEquals(P2pErrorKind.FIREWALL_OR_PORT_BLOCK, classifyP2pError("Address already in use"))
        assertEquals(P2pErrorKind.STORAGE_LIMIT, classifyP2pError("No space left on device (ENOSPC)"))
        assertEquals(P2pErrorKind.P2P_DISABLED, classifyP2pError("P2P streaming is not available on this platform"))

        assertTrue(P2pErrorKind.DEAD_TORRENT.shouldTriggerSourceFallback())
        assertTrue(P2pErrorKind.MISSING_FILE_INDEX.shouldTriggerSourceFallback())
        assertFalse(P2pErrorKind.STORAGE_LIMIT.shouldTriggerSourceFallback())
        assertFalse(P2pErrorKind.FIREWALL_OR_PORT_BLOCK.shouldTriggerSourceFallback())
    }

    @Test
    fun settingsValidatorsEnforceLoopbackPortsAndConnectionBounds() {
        assertTrue(isLoopbackBindAddress("127.0.0.1"))
        assertTrue(isLoopbackBindAddress("localhost"))
        assertTrue(isLoopbackBindAddress("::1"))
        assertFalse(isLoopbackBindAddress("0.0.0.0"))

        assertTrue(isValidP2pPort(0))
        assertTrue(isValidP2pPort(6881))
        assertFalse(isValidP2pPort(80))
        assertFalse(isValidP2pPort(70000))

        assertEquals(MinP2pMaxConnections, clampP2pMaxConnections(1))
        assertEquals(MaxP2pMaxConnections, clampP2pMaxConnections(9999))
        assertEquals(80, clampP2pMaxConnections(80))
    }
}
