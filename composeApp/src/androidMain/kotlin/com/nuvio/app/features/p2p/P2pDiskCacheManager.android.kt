package com.nuvio.app.features.p2p

import java.io.File
import java.util.Properties

/**
 * Manages bounded disk cache lifecycle for torrent payload directories:
 * tracks last-access timestamps, enforces TTL/LRU eviction via [planCacheEviction],
 * preserves protected (active) torrent keys, and supports delete-on-exit cleanup.
 */
internal class P2pDiskCacheManager(
    private val cacheDirectory: File,
    private val indexFile: File = File(cacheDirectory, ".cache_access.properties"),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val fileSizeBytes: (File) -> Long = { file ->
        file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    },
) {
    private val payloadDirectory: File
        get() = File(cacheDirectory, "payload")

    @Synchronized
    fun recordAccess(torrentKey: String, nowEpochMs: Long = clockMs()) {
        val props = loadIndex()
        props.setProperty(torrentKey, nowEpochMs.toString())
        saveIndex(props)
    }

    @Synchronized
    fun listEntries(): List<P2pCacheIndexEntry> {
        val root = payloadDirectory
        val children = root.listFiles()?.filter { it.isDirectory || it.isFile }.orEmpty()
        if (children.isEmpty()) return emptyList()
        val props = loadIndex()
        return children.map { entry ->
            val recorded = props.getProperty(entry.name)?.toLongOrNull()
            P2pCacheIndexEntry(
                key = entry.name,
                sizeBytes = if (entry.isFile) entry.length() else fileSizeBytes(entry),
                lastAccessEpochMs = recorded ?: entry.lastModified(),
            )
        }
    }

    @Synchronized
    fun enforcePolicy(
        maxBytes: Long,
        ttlMs: Long = DefaultP2pCacheTtlMs,
        protectedKeys: Set<String> = emptySet(),
        nowEpochMs: Long = clockMs(),
    ): P2pCacheClearResult {
        val entries = listEntries()
        if (entries.isEmpty()) {
            return P2pCacheClearResult(reclaimedBytes = 0L, remainingBytes = 0L, protectedBytes = 0L)
        }
        val evictKeys = planCacheEviction(
            entries = entries,
            maxBytes = maxBytes,
            ttlMs = ttlMs,
            nowEpochMs = nowEpochMs,
            protectedKeys = protectedKeys,
        ).toSet()

        val props = loadIndex()
        var reclaimed = 0L
        var remaining = 0L
        var protectedTotal = 0L
        for (entry in entries) {
            if (entry.key in evictKeys) {
                val target = File(payloadDirectory, entry.key)
                if (target.deleteRecursively()) {
                    reclaimed += entry.sizeBytes
                    props.remove(entry.key)
                } else {
                    remaining += entry.sizeBytes
                }
            } else {
                remaining += entry.sizeBytes
                if (entry.key in protectedKeys) protectedTotal += entry.sizeBytes
            }
        }
        saveIndex(props)
        return P2pCacheClearResult(
            reclaimedBytes = reclaimed,
            remainingBytes = remaining,
            protectedBytes = protectedTotal,
        )
    }

    @Synchronized
    fun deleteAll(protectedKeys: Set<String> = emptySet()): P2pCacheClearResult =
        enforcePolicy(maxBytes = 0L, ttlMs = 0L, protectedKeys = protectedKeys)

    private fun loadIndex(): Properties {
        val props = Properties()
        if (indexFile.isFile) {
            runCatching {
                indexFile.inputStream().use(props::load)
            }
        }
        return props
    }

    private fun saveIndex(props: Properties) {
        runCatching {
            indexFile.parentFile?.mkdirs()
            indexFile.outputStream().use { props.store(it, "Nuvio P2P cache access timestamps") }
        }
    }
}
