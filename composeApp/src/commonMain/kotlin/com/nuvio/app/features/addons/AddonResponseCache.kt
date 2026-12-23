package com.nuvio.app.features.addons

import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * In-memory cache for addon HTTP responses with a short TTL.
 * Avoids redundant network requests for the same addon endpoint within a short window.
 */
@OptIn(ExperimentalTime::class)
object AddonResponseCache {
    private const val DEFAULT_TTL_SECONDS = 30
    private const val MAX_ENTRIES = 200

    private val cache = mutableMapOf<String, CacheEntry>()
    private val accessOrder = mutableListOf<String>()

    private data class CacheEntry(
        val response: String,
        val expiresAt: TimeMark,
    )

    @Synchronized
    suspend fun getOrFetch(
        url: String,
        forceRefresh: Boolean,
        fetch: suspend () -> String,
    ): String {
        val now = TimeSource.Monotonic.markNow()
        val entry = cache[url]
        if (!forceRefresh && entry != null && entry.expiresAt >= now) {
            // Move to front (most recently used)
            accessOrder.remove(url)
            accessOrder.add(0, url)
            return entry.response
        }

        val response = fetch()
        val expiresAt = now + DEFAULT_TTL_SECONDS.seconds
        cache[url] = CacheEntry(response, expiresAt)
        accessOrder.remove(url)
        accessOrder.add(0, url)
        evictIfNeeded()
        return response
    }

    @Synchronized
    private fun evictIfNeeded() {
        val now = TimeSource.Monotonic.markNow()
        // Remove expired entries
        val expiredKeys = cache.entries.filter { it.value.expiresAt < now }.map { it.key }
        expiredKeys.forEach { cache.remove(it); accessOrder.remove(it) }

        // Remove oldest entries if over capacity
        while (cache.size > MAX_ENTRIES) {
            val oldest = accessOrder.removeAt(accessOrder.lastIndex)
            cache.remove(oldest)
        }
    }

    @Synchronized
    fun clear() {
        cache.clear()
        accessOrder.clear()
    }

    @Synchronized
    fun size(): Int = cache.size
}
