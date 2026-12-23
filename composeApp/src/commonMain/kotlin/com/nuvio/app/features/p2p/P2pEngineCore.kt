package com.nuvio.app.features.p2p

/**
 * Structured error categories surfaced by Nuvio's P2P torrent engine so the player UI
 * and fallback logic can distinguish recoverable/user-actionable failures from generic errors.
 */
enum class P2pErrorKind {
    DEAD_TORRENT,
    METADATA_TIMEOUT,
    MISSING_FILE_INDEX,
    INVALID_INFO_HASH,
    FIREWALL_OR_PORT_BLOCK,
    STORAGE_LIMIT,
    P2P_DISABLED,
    UNKNOWN,
}

/**
 * Classifies a raw native/socket/IO torrent error message into a [P2pErrorKind].
 */
fun classifyP2pError(message: String?): P2pErrorKind {
    val text = message?.trim()?.lowercase().orEmpty()
    if (text.isEmpty()) return P2pErrorKind.UNKNOWN
    return when {
        "did not arrive in time" in text ||
            "metadata timeout" in text ||
            "timed out waiting for metadata" in text ||
            "metadata did not arrive" in text -> P2pErrorKind.METADATA_TIMEOUT

        "no seeds" in text ||
            "no peers" in text ||
            "0 seeds" in text ||
            "dead torrent" in text ||
            "swarm unavailable" in text ||
            "unhealthy swarm" in text -> P2pErrorKind.DEAD_TORRENT

        "file index" in text ||
            "fileidx" in text ||
            "no playable video file" in text ||
            "missing file" in text ||
            "file not found in torrent" in text ||
            "out of range" in text -> P2pErrorKind.MISSING_FILE_INDEX

        "info hash" in text ||
            "infohash" in text ||
            "invalid magnet" in text ||
            "invalid torrent" in text -> P2pErrorKind.INVALID_INFO_HASH

        "address already in use" in text ||
            "bind failed" in text ||
            "failed to bind" in text ||
            "eaddrinuse" in text ||
            "eacces" in text ||
            "permission denied" in text ||
            "firewall" in text ||
            "port" in text && ("blocked" in text || "bind" in text || "unavailable" in text) ->
            P2pErrorKind.FIREWALL_OR_PORT_BLOCK

        "no space left" in text ||
            "enospc" in text ||
            "disk full" in text ||
            "storage limit" in text ||
            "cache budget" in text ||
            "disk cache" in text && ("exceed" in text || "full" in text || "limit" in text) ->
            P2pErrorKind.STORAGE_LIMIT

        "not enabled" in text ||
            "p2p is disabled" in text ||
            "not available on this platform" in text -> P2pErrorKind.P2P_DISABLED

        else -> P2pErrorKind.UNKNOWN
    }
}

/** Whether a failure represents an unrecoverable stream error where trying the next source makes sense. */
fun P2pErrorKind.shouldTriggerSourceFallback(): Boolean = when (this) {
    P2pErrorKind.DEAD_TORRENT,
    P2pErrorKind.METADATA_TIMEOUT,
    P2pErrorKind.MISSING_FILE_INDEX,
    P2pErrorKind.INVALID_INFO_HASH -> true
    P2pErrorKind.FIREWALL_OR_PORT_BLOCK,
    P2pErrorKind.STORAGE_LIMIT,
    P2pErrorKind.P2P_DISABLED,
    P2pErrorKind.UNKNOWN -> false
}

/**
 * Metadata entry for a single file inside a single-file or multi-file torrent (e.g. season pack).
 */
data class P2pTorrentFileEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val offset: Long = 0L,
) {
    val basename: String
        get() = path.substringAfterLast('/').substringAfterLast('\\')
}

private val PlayableVideoExtensions = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mpg", "mpeg", "wmv", "ogv",
)

fun isPlayableVideoFilename(path: String): Boolean {
    val ext = path.substringAfterLast('/', path)
        .substringAfterLast('\\')
        .substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
    return ext in PlayableVideoExtensions
}

fun guessVideoMimeType(path: String): String {
    val ext = path.substringAfterLast('/', path)
        .substringAfterLast('\\')
        .substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
    return when (ext) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "ts", "m2ts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        "wmv" -> "video/x-ms-wmv"
        "ogv" -> "video/ogg"
        else -> "application/octet-stream"
    }
}

/**
 * Selects the target file from a torrent's file list.
 *
 * Resolution order:
 * 1. Explicit [fileIdx] — fails with [P2pErrorKind.MISSING_FILE_INDEX] if absent or out of range.
 * 2. Exact/basename match against [filenameHint].
 * 3. Substring match against [fileMustInclude] tokens (preferring playable video files, largest match).
 * 4. Largest playable video file in the torrent.
 */
fun selectTorrentFile(
    files: List<P2pTorrentFileEntry>,
    fileIdx: Int?,
    filenameHint: String? = null,
    fileMustInclude: List<String> = emptyList(),
): P2pTorrentFileEntry {
    if (files.isEmpty()) {
        throw P2pStreamingException(
            message = "Torrent metadata contains no files",
            kind = P2pErrorKind.MISSING_FILE_INDEX,
        )
    }

    if (fileIdx != null) {
        return files.firstOrNull { it.index == fileIdx }
            ?: throw P2pStreamingException(
                message = "Requested file index $fileIdx is missing from torrent (${files.size} files available)",
                kind = P2pErrorKind.MISSING_FILE_INDEX,
            )
    }

    val normalizedHint = filenameHint?.trim()?.takeIf(String::isNotEmpty)
    if (normalizedHint != null) {
        val hintBasename = normalizedHint.substringAfterLast('/').substringAfterLast('\\')
        files.firstOrNull { it.path.equals(normalizedHint, ignoreCase = true) }?.let { return it }
        files.firstOrNull { it.basename.equals(hintBasename, ignoreCase = true) }?.let { return it }
        files.filter { it.path.contains(hintBasename, ignoreCase = true) }
            .maxByOrNull { it.size }
            ?.let { return it }
    }

    val requiredTokens = fileMustInclude.map(String::trim).filter(String::isNotEmpty)
    if (requiredTokens.isNotEmpty()) {
        val matching = files.filter { file ->
            requiredTokens.all { token -> file.path.contains(token, ignoreCase = true) }
        }
        val videoMatch = matching.filter { isPlayableVideoFilename(it.path) }.maxByOrNull { it.size }
        if (videoMatch != null) return videoMatch
        matching.maxByOrNull { it.size }?.let { return it }
    }

    return files.filter { isPlayableVideoFilename(it.path) && it.size > 0L }
        .maxByOrNull { it.size }
        ?: throw P2pStreamingException(
            message = "No playable video file found in torrent",
            kind = P2pErrorKind.MISSING_FILE_INDEX,
        )
}

/**
 * Prioritized piece plan for sequential video streaming with header/tail endgame atoms.
 */
data class P2pPiecePlan(
    val immediatePieces: IntRange,
    val readAheadPieces: List<Int>,
    val endgamePieces: List<Int>,
    val requestOffset: Long,
    val requestEndInclusive: Long,
) {
    /** Ordered, deduplicated piece priority list (highest priority first). */
    fun orderedPriorityList(): List<Int> = buildList {
        val seen = HashSet<Int>()
        for (piece in immediatePieces) {
            if (seen.add(piece)) add(piece)
        }
        for (piece in endgamePieces) {
            if (seen.add(piece)) add(piece)
        }
        for (piece in readAheadPieces) {
            if (seen.add(piece)) add(piece)
        }
    }
}

/**
 * Computes sequential piece priorities from the active playback byte offset,
 * promoting a configurable read-ahead window and header/tail container atoms (moov/cues)
 * in endgame mode. Updates immediately on seek requests.
 */
class P2pPiecePrioritizer(
    val fileOffset: Long,
    val fileLength: Long,
    val pieceLength: Long,
    val readAheadBytes: Long = DEFAULT_READ_AHEAD_BYTES,
    val endgameHeaderBytes: Long = DEFAULT_ENDGAME_HEADER_BYTES,
    val endgameTailBytes: Long = DEFAULT_ENDGAME_TAIL_BYTES,
) {
    init {
        require(fileOffset >= 0L) { "fileOffset must be >= 0" }
        require(fileLength > 0L) { "fileLength must be > 0" }
        require(pieceLength > 0L) { "pieceLength must be > 0" }
        require(readAheadBytes >= 0L) { "readAheadBytes must be >= 0" }
        require(endgameHeaderBytes >= 0L) { "endgameHeaderBytes must be >= 0" }
        require(endgameTailBytes >= 0L) { "endgameTailBytes must be >= 0" }
    }

    private val firstFilePiece: Int = (fileOffset / pieceLength).toInt()
    private val lastFilePiece: Int = ((fileOffset + fileLength - 1L) / pieceLength).toInt()

    var currentPlan: P2pPiecePlan = planForRange(startOffset = 0L, length = 1L)
        private set

    fun onSeek(byteOffset: Long): P2pPiecePlan = planForRange(startOffset = byteOffset, length = 1L)

    fun planForRange(startOffset: Long, length: Long): P2pPiecePlan {
        val clampedStart = startOffset.coerceIn(0L, fileLength - 1L)
        val safeLen = length.coerceAtLeast(1L)
        val clampedEnd = (clampedStart + safeLen - 1L).coerceIn(clampedStart, fileLength - 1L)

        val immediateStart = byteToPiece(clampedStart)
        val immediateEnd = byteToPiece(clampedEnd)
        val immediateRange = immediateStart..immediateEnd

        val readAheadEndByte = (clampedStart + readAheadBytes - 1L).coerceIn(clampedStart, fileLength - 1L)
        val readAheadLastPiece = maxOf(immediateEnd, byteToPiece(readAheadEndByte))
        val readAhead = if (immediateEnd < readAheadLastPiece) {
            ((immediateEnd + 1)..readAheadLastPiece).toList()
        } else {
            emptyList()
        }

        val endgame = buildList {
            if (endgameHeaderBytes > 0L) {
                val headerEnd = (endgameHeaderBytes - 1L).coerceAtMost(fileLength - 1L)
                for (piece in firstFilePiece..byteToPiece(headerEnd)) {
                    if (piece !in immediateRange) add(piece)
                }
            }
            if (endgameTailBytes > 0L) {
                val tailStart = (fileLength - endgameTailBytes).coerceAtLeast(0L)
                for (piece in byteToPiece(tailStart)..lastFilePiece) {
                    if (piece !in immediateRange && piece !in this) add(piece)
                }
            }
        }

        return P2pPiecePlan(
            immediatePieces = immediateRange,
            readAheadPieces = readAhead,
            endgamePieces = endgame,
            requestOffset = clampedStart,
            requestEndInclusive = clampedEnd,
        ).also { currentPlan = it }
    }

    private fun byteToPiece(fileRelativeByte: Long): Int =
        ((fileOffset + fileRelativeByte) / pieceLength).toInt().coerceIn(firstFilePiece, lastFilePiece)

    companion object {
        const val DEFAULT_READ_AHEAD_BYTES: Long = 16L * 1024L * 1024L
        const val DEFAULT_ENDGAME_HEADER_BYTES: Long = 2L * 1024L * 1024L
        const val DEFAULT_ENDGAME_TAIL_BYTES: Long = 2L * 1024L * 1024L
    }
}

/**
 * Result of parsing an HTTP `Range` request header against a known media length.
 */
sealed class P2pByteRangeResult {
    data object FullContent : P2pByteRangeResult()

    data class Partial(
        val startInclusive: Long,
        val endInclusive: Long,
    ) : P2pByteRangeResult() {
        val contentLength: Long get() = endInclusive - startInclusive + 1L
    }

    data object Unsatisfiable : P2pByteRangeResult()
}

/**
 * Parses single-range RFC 9110 HTTP `Range: bytes=...` headers.
 */
fun parseHttpRangeHeader(header: String?, totalLength: Long): P2pByteRangeResult {
    if (totalLength < 0L) return P2pByteRangeResult.Unsatisfiable
    val raw = header?.trim()?.takeIf(String::isNotEmpty) ?: return P2pByteRangeResult.FullContent
    if (totalLength == 0L) return P2pByteRangeResult.Unsatisfiable
    if (!raw.startsWith("bytes=", ignoreCase = true)) return P2pByteRangeResult.Unsatisfiable

    val spec = raw.substring("bytes=".length).trim()
    // Reject multi-range specs and empty specs; video players expect single-range 206 responses.
    if (spec.isEmpty() || ',' in spec) return P2pByteRangeResult.Unsatisfiable
    val dash = spec.indexOf('-')
    if (dash < 0) return P2pByteRangeResult.Unsatisfiable

    val startText = spec.substring(0, dash).trim()
    val endText = spec.substring(dash + 1).trim()
    if (startText.isEmpty() && endText.isEmpty()) return P2pByteRangeResult.Unsatisfiable

    return if (startText.isEmpty()) {
        // Suffix range: bytes=-N
        val suffixLength = endText.toLongOrNull() ?: return P2pByteRangeResult.Unsatisfiable
        if (suffixLength <= 0L) return P2pByteRangeResult.Unsatisfiable
        val start = (totalLength - suffixLength).coerceAtLeast(0L)
        P2pByteRangeResult.Partial(startInclusive = start, endInclusive = totalLength - 1L)
    } else {
        val start = startText.toLongOrNull() ?: return P2pByteRangeResult.Unsatisfiable
        if (start < 0L || start >= totalLength) return P2pByteRangeResult.Unsatisfiable
        val end = if (endText.isEmpty()) {
            totalLength - 1L
        } else {
            val parsedEnd = endText.toLongOrNull() ?: return P2pByteRangeResult.Unsatisfiable
            if (parsedEnd < start) return P2pByteRangeResult.Unsatisfiable
            parsedEnd.coerceAtMost(totalLength - 1L)
        }
        P2pByteRangeResult.Partial(startInclusive = start, endInclusive = end)
    }
}

/**
 * Cache index metadata used for bounded disk cache eviction (TTL first, then LRU).
 */
data class P2pCacheIndexEntry(
    val key: String,
    val sizeBytes: Long,
    val lastAccessEpochMs: Long,
)

/**
 * Computes which cache keys should be evicted to satisfy [ttlMs] and [maxBytes],
 * skipping any keys present in [protectedKeys] (e.g. currently streaming or downloading torrents).
 */
fun planCacheEviction(
    entries: List<P2pCacheIndexEntry>,
    maxBytes: Long,
    ttlMs: Long,
    nowEpochMs: Long,
    protectedKeys: Set<String> = emptySet(),
): List<String> {
    val safeMax = maxBytes.coerceAtLeast(0L)
    val toEvict = ArrayList<String>()
    val remaining = ArrayList<P2pCacheIndexEntry>(entries.size)

    // Pass 1: Evict non-protected entries past TTL.
    for (entry in entries) {
        val expired = ttlMs > 0L && (nowEpochMs - entry.lastAccessEpochMs) >= ttlMs
        if (expired && entry.key !in protectedKeys) {
            toEvict.add(entry.key)
        } else {
            remaining.add(entry)
        }
    }

    // Pass 2: Enforce bounded cache budget via LRU among non-protected entries.
    var totalBytes = remaining.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    if (totalBytes > safeMax) {
        val evictCandidates = remaining
            .filter { it.key !in protectedKeys }
            .sortedWith(compareBy<P2pCacheIndexEntry> { it.lastAccessEpochMs }.thenBy { it.key })
        for (candidate in evictCandidates) {
            if (totalBytes <= safeMax) break
            toEvict.add(candidate.key)
            totalBytes -= candidate.sizeBytes.coerceAtLeast(0L)
        }
    }
    return toEvict
}

/** Returns true when [address] resolves to a standard loopback literal. */
fun isLoopbackBindAddress(address: String): Boolean =
    when (address.trim().lowercase()) {
        "127.0.0.1", "localhost", "::1", "[::1]" -> true
        else -> false
    }

/** Validates a configured torrent listen port (`0` selects an ephemeral OS port). */
fun isValidP2pPort(port: Int): Boolean = port == 0 || port in 1024..65535

/** Clamps configured max concurrent peer connections into a safe range. */
fun clampP2pMaxConnections(count: Int): Int = count.coerceIn(MinP2pMaxConnections, MaxP2pMaxConnections)

internal const val MinP2pMaxConnections = 10
internal const val MaxP2pMaxConnections = 500
internal const val DefaultP2pMaxConnections = 55
internal const val DefaultP2pBindAddress = "127.0.0.1"
internal const val DefaultP2pListenPort = 0
internal const val DefaultP2pPrebufferMegabytes = 5
internal const val DefaultP2pReadAheadMegabytes = 16
internal const val DefaultP2pCacheTtlMs = 7L * 24L * 60L * 60L * 1000L
