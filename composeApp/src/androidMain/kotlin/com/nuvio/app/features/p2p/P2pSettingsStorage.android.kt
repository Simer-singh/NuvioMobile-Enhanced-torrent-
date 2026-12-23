package com.nuvio.app.features.p2p

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object P2pSettingsStorage {
    private const val preferencesName = "torrent_settings"
    private const val p2pEnabledKey = "p2p_enabled"
    private const val enableUploadKey = "enable_upload"
    private const val hideTorrentStatsKey = "hide_torrent_stats"
    private const val torrentProfileKey = "torrent_profile"
    private const val cacheSizeKey = "cache_size"
    private const val maxConnectionsKey = "max_connections"
    private const val listenPortKey = "listen_port"
    private const val bindAddressKey = "bind_address"
    private const val dhtEnabledKey = "dht_enabled"
    private const val pexEnabledKey = "pex_enabled"
    private const val lsdEnabledKey = "lsd_enabled"
    private const val deleteCacheOnExitKey = "delete_cache_on_exit"
    private const val prebufferMegabytesKey = "prebuffer_megabytes"
    private const val readAheadMegabytesKey = "read_ahead_megabytes"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadP2pEnabled(): Boolean? =
        loadBoolean(p2pEnabledKey)

    actual fun saveP2pEnabled(enabled: Boolean) {
        saveBoolean(p2pEnabledKey, enabled)
    }

    actual fun loadEnableUpload(): Boolean? =
        loadBoolean(enableUploadKey)

    actual fun saveEnableUpload(enabled: Boolean) {
        saveBoolean(enableUploadKey, enabled)
    }

    actual fun loadHideTorrentStats(): Boolean? =
        loadBoolean(hideTorrentStatsKey)

    actual fun saveHideTorrentStats(enabled: Boolean) {
        saveBoolean(hideTorrentStatsKey, enabled)
    }

    actual fun loadTorrentProfile(): String? = loadString(torrentProfileKey)

    actual fun saveTorrentProfile(profile: String) {
        saveString(torrentProfileKey, profile)
    }

    actual fun loadCacheSize(): String? = loadString(cacheSizeKey)

    actual fun saveCacheSize(size: String) {
        saveString(cacheSizeKey, size)
    }

    actual fun loadMaxConnections(): Int? = loadInt(maxConnectionsKey)

    actual fun saveMaxConnections(count: Int) {
        saveInt(maxConnectionsKey, count)
    }

    actual fun loadListenPort(): Int? = loadInt(listenPortKey)

    actual fun saveListenPort(port: Int) {
        saveInt(listenPortKey, port)
    }

    actual fun loadBindAddress(): String? = loadString(bindAddressKey)

    actual fun saveBindAddress(address: String) {
        saveString(bindAddressKey, address)
    }

    actual fun loadDhtEnabled(): Boolean? = loadBoolean(dhtEnabledKey)

    actual fun saveDhtEnabled(enabled: Boolean) {
        saveBoolean(dhtEnabledKey, enabled)
    }

    actual fun loadPexEnabled(): Boolean? = loadBoolean(pexEnabledKey)

    actual fun savePexEnabled(enabled: Boolean) {
        saveBoolean(pexEnabledKey, enabled)
    }

    actual fun loadLsdEnabled(): Boolean? = loadBoolean(lsdEnabledKey)

    actual fun saveLsdEnabled(enabled: Boolean) {
        saveBoolean(lsdEnabledKey, enabled)
    }

    actual fun loadDeleteCacheOnExit(): Boolean? = loadBoolean(deleteCacheOnExitKey)

    actual fun saveDeleteCacheOnExit(enabled: Boolean) {
        saveBoolean(deleteCacheOnExitKey, enabled)
    }

    actual fun loadPrebufferMegabytes(): Int? = loadInt(prebufferMegabytesKey)

    actual fun savePrebufferMegabytes(megabytes: Int) {
        saveInt(prebufferMegabytesKey, megabytes)
    }

    actual fun loadReadAheadMegabytes(): Int? = loadInt(readAheadMegabytesKey)

    actual fun saveReadAheadMegabytes(megabytes: Int) {
        saveInt(readAheadMegabytesKey, megabytes)
    }

    private fun loadBoolean(keyBase: String): Boolean? =
        preferences?.let { sharedPreferences ->
            val key = ProfileScopedKey.of(keyBase)
            if (sharedPreferences.contains(key)) {
                sharedPreferences.getBoolean(key, false)
            } else {
                null
            }
        }

    private fun saveBoolean(keyBase: String, value: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(keyBase), value)
            ?.apply()
    }

    private fun loadInt(keyBase: String): Int? =
        preferences?.let { sharedPreferences ->
            val key = ProfileScopedKey.of(keyBase)
            if (sharedPreferences.contains(key)) {
                sharedPreferences.getInt(key, 0)
            } else {
                null
            }
        }

    private fun saveInt(keyBase: String, value: Int) {
        preferences
            ?.edit()
            ?.putInt(ProfileScopedKey.of(keyBase), value)
            ?.apply()
    }

    private fun loadString(keyBase: String): String? =
        preferences?.getString(ProfileScopedKey.of(keyBase), null)

    private fun saveString(keyBase: String, value: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(keyBase), value)
            ?.apply()
    }
}
