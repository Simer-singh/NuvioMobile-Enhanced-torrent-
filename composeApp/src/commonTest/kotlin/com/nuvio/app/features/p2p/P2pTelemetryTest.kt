package com.nuvio.app.features.p2p

import com.nuvio.app.features.player.p2pInitialLoadingProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class P2pTelemetryTest {
    @Test
    fun torrentStatsAreVisibleByDefault() {
        assertFalse(P2pSettingsUiState().hideTorrentStats)
    }

    @Test
    fun connectingStateCarriesStartupTelemetry() {
        val state = P2pStreamingState.Connecting(
            phase = "add_magnet",
            downloadSpeed = 2_000_000L,
            peers = 12,
            seeds = 7,
        )

        assertEquals("add_magnet", state.phase)
        assertEquals(2_000_000L, state.downloadSpeed)
        assertEquals(12, state.peers)
        assertEquals(7, state.seeds)
    }

    @Test
    fun initialProgressUsesReadinessStagesWithoutCompletingDuringBuffering() {
        val target = 5_242_880L

        assertEquals(0f, p2pInitialLoadingProgress(0L, 0L, 0L))
        assertEquals(0.225f, p2pInitialLoadingProgress(0L, target, 0L))
        assertEquals(0.375f, p2pInitialLoadingProgress(0L, target, target))
        assertEquals(0.85f, p2pInitialLoadingProgress(5_000L, target, target))
        assertEquals(0.95f, p2pInitialLoadingProgress(15_000L, Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(0.225f, p2pInitialLoadingProgress(0L, 2_000_000L, 0L, byteProgressMidpoint = 2_000_000L))
    }

    @Test
    fun defaultsAreOptInAndLoopbackBound() {
        val defaults = P2pSettingsUiState()
        assertFalse(defaults.p2pEnabled)
        assertEquals("127.0.0.1", defaults.bindAddress)
        assertEquals(0, defaults.listenPort)
        assertFalse(defaults.deleteCacheOnExit)
    }

    @Test
    fun streamingStateCarriesActiveFileMetadata() {
        val state = P2pStreamingState.Streaming(
            localUrl = "http://127.0.0.1:4242/stream/ep1.mkv",
            downloadSpeed = 1_500_000L,
            uploadSpeed = 250_000L,
            peers = 18,
            seeds = 9,
            bufferProgress = 0.42f,
            totalProgress = 0.15f,
            fileIndex = 2,
            fileName = "ep1.mkv",
            fileSize = 1_000_000L,
        )
        assertEquals(2, state.fileIndex)
        assertEquals("ep1.mkv", state.fileName)
        assertEquals(1_000_000L, state.fileSize)
    }
}
