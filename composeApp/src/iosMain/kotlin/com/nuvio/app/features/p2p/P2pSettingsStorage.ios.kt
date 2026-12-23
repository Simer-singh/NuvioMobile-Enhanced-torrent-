package com.nuvio.app.features.p2p

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object P2pSettingsStorage {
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

    private fun loadBoolean(keyBase: String): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(keyBase)
        return if (defaults.objectForKey(key) != null) defaults.boolForKey(key) else null
    }

    private fun saveBoolean(keyBase: String, value: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(value, forKey = ProfileScopedKey.of(keyBase))
    }

    private fun loadInt(keyBase: String): Int? {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(keyBase)
        return if (defaults.objectForKey(key) != null) defaults.integerForKey(key).toInt() else null
    }

    private fun saveInt(keyBase: String, value: Int) {
        NSUserDefaults.standardUserDefaults.setInteger(value.toLong(), forKey = ProfileScopedKey.of(keyBase))
    }

    private fun loadString(keyBase: String): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(keyBase))

    private fun saveString(keyBase: String, value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = ProfileScopedKey.of(keyBase))
    }
}
