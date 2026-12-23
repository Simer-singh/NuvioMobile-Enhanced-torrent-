package com.nuvio.app.features.p2p

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P2pDiskCacheManagerTest {
    @Test
    fun enforcesTtlAndLruAndPreservesProtectedEntries() {
        val root = Files.createTempDirectory("nuvio-p2p-cache-mgr-").toFile()
        try {
            var now = 100_000L
            val manager = P2pDiskCacheManager(cacheDirectory = root, clockMs = { now })

            writeTorrentPayload(root, "expired", 100)
            writeTorrentPayload(root, "active", 200)
            writeTorrentPayload(root, "oldest", 300)
            writeTorrentPayload(root, "newest", 250)

            manager.recordAccess("expired", nowEpochMs = 10_000L)
            manager.recordAccess("active", nowEpochMs = 5_000L)
            manager.recordAccess("oldest", nowEpochMs = 80_000L)
            manager.recordAccess("newest", nowEpochMs = 95_000L)

            val result = manager.enforcePolicy(
                maxBytes = 460L,
                ttlMs = 50_000L,
                protectedKeys = setOf("active"),
                nowEpochMs = now,
            )

            assertEquals(400L, result.reclaimedBytes)
            assertEquals(450L, result.remainingBytes)
            assertEquals(200L, result.protectedBytes)
            assertFalse(File(root, "payload/expired").exists())
            assertFalse(File(root, "payload/oldest").exists())
            assertTrue(File(root, "payload/active").exists())
            assertTrue(File(root, "payload/newest").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteAllRemovesInactivePayloadFilesForDeleteOnExit() {
        val root = Files.createTempDirectory("nuvio-p2p-cache-exit-").toFile()
        try {
            val manager = P2pDiskCacheManager(cacheDirectory = root)
            writeTorrentPayload(root, "a", 120)
            writeTorrentPayload(root, "b", 80)

            val result = manager.deleteAll()

            assertEquals(200L, result.reclaimedBytes)
            assertEquals(0L, result.remainingBytes)
            assertFalse(File(root, "payload/a").exists())
            assertFalse(File(root, "payload/b").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun writeTorrentPayload(cacheRoot: File, key: String, sizeBytes: Int) {
        val dir = File(cacheRoot, "payload/$key").apply { mkdirs() }
        File(dir, "video.mkv").writeBytes(ByteArray(sizeBytes) { 1 })
    }
}
