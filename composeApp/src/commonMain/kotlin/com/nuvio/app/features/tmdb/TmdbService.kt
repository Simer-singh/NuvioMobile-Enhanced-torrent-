package com.nuvio.app.features.tmdb

import co.touchlab.kermit.Logger
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.features.addons.httpGetText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

object TmdbService {
    private val log = Logger.withTag("TmdbService")
    private val json = Json { ignoreUnknownKeys = true }
    private val imdbToTmdbCache = linkedMapOf<String, String>()
    private val tmdbToImdbCache = linkedMapOf<String, String>()
    private val negativeLookupCache = linkedMapOf<String, TimeMark>()
    private val inFlightImdbToTmdb = mutableMapOf<String, CompletableDeferred<String?>>()
    private val inFlightTmdbToImdb = mutableMapOf<String, CompletableDeferred<String?>>()
    private val cacheMutex = Mutex()
    private const val MaxSavedImdbIds = 2000
    private val NegativeCacheTtl = 5.minutes
    private var savedImdbIdsLoaded = false

    suspend fun ensureTmdbId(videoId: String, mediaType: String, fallbackImdbId: String? = null): String? {
        val apiKey = TmdbSettingsRepository.effectiveApiKey()

        val normalized = videoId
            .removePrefix("tmdb:")
            .removePrefix("movie:")
            .removePrefix("series:")
            .substringBefore(':')
            .substringBefore('/')
            .trim()

        if (normalized.isBlank()) return null
        if (normalized.all(Char::isDigit)) {
            InAppLogger.debug("Metadata/TMDB", "ensureTmdbId alreadyTmdb id=$normalized type=$mediaType")
            return normalized
        }
        if (normalized.startsWith("tt", ignoreCase = true)) {
            InAppLogger.debug("Metadata/TMDB", "ensureTmdbId imdb=$normalized type=$mediaType")
            return imdbToTmdb(imdbId = normalized, mediaType = mediaType, apiKey = apiKey)
        }

        val normalizedFallback = fallbackImdbId
            ?.trim()
            ?.substringBefore(':')
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }
        if (normalizedFallback != null) {
            InAppLogger.debug("Metadata/TMDB", "ensureTmdbId fallbackImdb=$normalizedFallback type=$mediaType")
            return imdbToTmdb(imdbId = normalizedFallback, mediaType = mediaType, apiKey = apiKey)
        }

        return null
    }

    suspend fun tmdbToImdb(tmdbId: Int, mediaType: String): String? {
        val apiKey = TmdbSettingsRepository.effectiveApiKey()
        val normalizedType = normalizeMediaType(mediaType)
        val cacheKey = "$tmdbId:$normalizedType"
        val deferred: CompletableDeferred<String?>
        val isOwner: Boolean
        cacheMutex.withLock {
            loadSavedImdbIds()
            tmdbToImdbCache[cacheKey]?.let {
                InAppLogger.debug("Metadata/TMDB", "cache hit tmdbToImdb key=$cacheKey")
                return it
            }
            negativeLookupCache["t:$cacheKey"]?.let { marked ->
                if (marked.elapsedNow() < NegativeCacheTtl) return null
                negativeLookupCache.remove("t:$cacheKey")
            }
            val existing = inFlightTmdbToImdb[cacheKey]
            if (existing != null) {
                deferred = existing
                isOwner = false
            } else {
                deferred = CompletableDeferred()
                inFlightTmdbToImdb[cacheKey] = deferred
                isOwner = true
            }
        }
        if (!isOwner) return deferred.await()

        var snapshotToSave: String? = null
        val imdbId = try {
            val endpoint = when (normalizedType) {
                "tv" -> "tv/$tmdbId/external_ids"
                else -> "movie/$tmdbId/external_ids"
            }
            val body = fetch<TmdbExternalIdsResponse>(endpoint = endpoint, apiKey = apiKey)
            body?.imdbId?.trim()?.takeIf(String::isNotBlank)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            cacheMutex.withLock { inFlightTmdbToImdb.remove(cacheKey, deferred) }
            deferred.cancel(cancellation)
            throw cancellation
        } catch (_: Throwable) {
            null
        }

        cacheMutex.withLock {
            inFlightTmdbToImdb.remove(cacheKey, deferred)
            if (imdbId != null) {
                tmdbToImdbCache[cacheKey] = imdbId
                imdbToTmdbCache["$imdbId:$normalizedType"] = tmdbId.toString()
                trimCacheLocked(imdbToTmdbCache)
                trimCacheLocked(tmdbToImdbCache)
                snapshotToSave = buildSavedImdbIdsSnapshotLocked()
            } else {
                negativeLookupCache["t:$cacheKey"] = TimeSource.Monotonic.markNow()
                trimNegativeCacheLocked()
            }
        }
        snapshotToSave?.let(TmdbSettingsStorage::saveImdbIdCache)
        deferred.complete(imdbId)
        if (imdbId != null) {
            InAppLogger.info("Metadata/TMDB", "tmdbToImdb tmdbId=$tmdbId type=$normalizedType imdb=$imdbId")
        }
        return imdbId
    }

    /** Called with [cacheMutex] held: fills both caches with the ids saved on earlier launches. */
    private fun loadSavedImdbIds() {
        if (savedImdbIdsLoaded) return
        savedImdbIdsLoaded = true
        TmdbSettingsStorage.loadImdbIdCache()?.lineSequence()?.forEach { line ->
            val key = line.substringBefore('=', "")
            val imdbId = line.substringAfter('=', "")
            if (key.isNotEmpty() && imdbId.startsWith("tt") && key !in tmdbToImdbCache) {
                tmdbToImdbCache[key] = imdbId
                val mediaType = key.substringAfter(':', "")
                val tmdbId = key.substringBefore(':', "")
                if (mediaType.isNotEmpty() && tmdbId.isNotEmpty()) {
                    imdbToTmdbCache.putIfAbsent("$imdbId:$mediaType", tmdbId)
                }
            }
        }
    }

    /** Called with [cacheMutex] held: builds the snapshot string to persist outside the lock. */
    private fun buildSavedImdbIdsSnapshotLocked(): String =
        tmdbToImdbCache.entries
            .toList()
            .takeLast(MaxSavedImdbIds)
            .joinToString("\n") { "${it.key}=${it.value}" }

    private fun trimCacheLocked(cache: LinkedHashMap<String, String>) {
        while (cache.size > MaxSavedImdbIds) {
            val iterator = cache.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    private fun trimNegativeCacheLocked() {
        while (negativeLookupCache.size > 512) {
            val iterator = negativeLookupCache.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    private suspend fun imdbToTmdb(imdbId: String, mediaType: String, apiKey: String): String? {
        val normalizedType = normalizeMediaType(mediaType)
        val cacheKey = "$imdbId:$normalizedType"
        val deferred: CompletableDeferred<String?>
        val isOwner: Boolean
        cacheMutex.withLock {
            loadSavedImdbIds()
            imdbToTmdbCache[cacheKey]?.let {
                InAppLogger.debug("Metadata/TMDB", "cache hit imdbToTmdb key=$cacheKey")
                return it
            }
            negativeLookupCache["i:$cacheKey"]?.let { marked ->
                if (marked.elapsedNow() < NegativeCacheTtl) return null
                negativeLookupCache.remove("i:$cacheKey")
            }
            val existing = inFlightImdbToTmdb[cacheKey]
            if (existing != null) {
                deferred = existing
                isOwner = false
            } else {
                deferred = CompletableDeferred()
                inFlightImdbToTmdb[cacheKey] = deferred
                isOwner = true
            }
        }
        if (!isOwner) return deferred.await()

        val resultId = try {
            val body = fetch<TmdbFindResponse>(
                endpoint = "find/$imdbId",
                apiKey = apiKey,
                query = mapOf("external_source" to "imdb_id"),
            )
            when (normalizedType) {
                "movie" -> body?.movieResults?.firstOrNull()?.id
                "tv" -> body?.tvResults?.firstOrNull()?.id
                else -> body?.movieResults?.firstOrNull()?.id ?: body?.tvResults?.firstOrNull()?.id
            }?.takeIf { it > 0 }?.toString()
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            cacheMutex.withLock { inFlightImdbToTmdb.remove(cacheKey, deferred) }
            deferred.cancel(cancellation)
            throw cancellation
        } catch (_: Throwable) {
            null
        }

        cacheMutex.withLock {
            inFlightImdbToTmdb.remove(cacheKey, deferred)
            if (resultId != null) {
                imdbToTmdbCache[cacheKey] = resultId
                tmdbToImdbCache["$resultId:$normalizedType"] = imdbId
                trimCacheLocked(imdbToTmdbCache)
                trimCacheLocked(tmdbToImdbCache)
            } else {
                negativeLookupCache["i:$cacheKey"] = TimeSource.Monotonic.markNow()
                trimNegativeCacheLocked()
            }
        }
        deferred.complete(resultId)

        if (resultId != null) {
            InAppLogger.info("Metadata/TMDB", "imdbToTmdb imdb=$imdbId type=$normalizedType tmdb=$resultId")
        } else {
            log.d { "No TMDB ID found for $imdbId ($normalizedType)" }
            InAppLogger.debug("Metadata/TMDB", "no mapping imdb=$imdbId type=$normalizedType")
        }

        return resultId
    }

    private suspend inline fun <reified T> fetch(
        endpoint: String,
        apiKey: String,
        query: Map<String, String> = emptyMap(),
    ): T? {
        val url = buildTmdbUrl(endpoint = endpoint, apiKey = apiKey, query = query)
        InAppLogger.info("Metadata/TMDB", "GET endpoint=$endpoint url=${InAppLogger.redactUrl(url)}")
        return runCatching {
            val payload = httpGetText(url)
            InAppLogger.info("Metadata/TMDB", "GET endpoint=$endpoint ok chars=${payload.length}")
            json.decodeFromString<T>(payload)
        }.onFailure { error ->
            log.w { "TMDB request failed for $endpoint: ${error.message}" }
            InAppLogger.warn("Metadata/TMDB", "GET endpoint=$endpoint failed: ${InAppLogger.throwableSummary(error)}")
        }.getOrNull()
    }

    internal fun normalizeMediaType(mediaType: String): String =
        when (mediaType.trim().lowercase()) {
            "movie", "film" -> "movie"
            "tv", "series", "show", "tvshow" -> "tv"
            else -> mediaType.trim().lowercase()
        }
}

internal fun buildTmdbUrl(
    endpoint: String,
    apiKey: String,
    query: Map<String, String> = emptyMap(),
): String {
    val params = linkedMapOf("api_key" to apiKey)
    query.forEach { (key, value) ->
        if (value.isNotBlank()) {
            params[key] = value
        }
    }
    return buildString {
        append("https://api.themoviedb.org/3/")
        append(endpoint.removePrefix("/"))
        if (params.isNotEmpty()) {
            append("?")
            append(params.entries.joinToString("&") { (key, value) -> "$key=$value" })
        }
    }
}

@Serializable
private data class TmdbFindResponse(
    @SerialName("movie_results") val movieResults: List<TmdbExternalResult> = emptyList(),
    @SerialName("tv_results") val tvResults: List<TmdbExternalResult> = emptyList(),
)

@Serializable
private data class TmdbExternalResult(
    val id: Int,
)

@Serializable
private data class TmdbExternalIdsResponse(
    @SerialName("imdb_id") val imdbId: String? = null,
)
