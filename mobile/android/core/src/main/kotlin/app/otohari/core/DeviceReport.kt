package app.otohari.core

import org.json.JSONObject

/** Only these aggregate fields can leave the diagnostics preview. Never encode an index or player. */
object DeviceReport {
    enum class Connection { Wifi, Ethernet, Cellular, Other, Offline, Unknown }

    fun preview(version: String?, build: Long, api: Int, network: Connection, offline: Boolean,
                songs: List<SavedTrack>?, policy: DownloadPolicy?, pending: Int?, failed: Int?,
                listens: Long?, active: Boolean): String {
        val safeVersion = version?.takeIf { it.matches(Regex("""[0-9]{1,6}(\.[0-9]{1,6}){0,3}(-(private|alpha|beta|rc)\.[0-9]{1,6})?""")) }
        return JSONObject().apply {
            put("reportVersion", 2)
            put("platform", "Android")
            put("appVersion", safeVersion ?: "unknown")
            put("versionCode", build)
            put("androidApi", api)
            put("connection", network.name.lowercase())
            put("offlineOnly", offline)
            put("storageAvailable", songs != null)
            if (songs != null) {
                var automatic = 0
                var cached = 0
                var bytes = 0L
                for (song in songs) {
                    bytes += song.bytes
                    if (song.cached) cached++ else if (song.automatic) automatic++
                }
                put("downloadedTracks", songs.size - cached - automatic)
                put("automaticTracks", automatic)
                put("cachedTracks", cached)
                put("audioMiB", bytes / 1_048_576)
                put("downloadActive", active)
                pending?.let { put("pendingDownloads", it) }
                failed?.let { put("failedInLastManualBatch", it) }
            }
            policy?.let {
                put("unmeteredOnly", it.unmetered)
                put("playbackCacheLimitMiB", it.cacheMiB)
                put("readAheadWifiTracks", it.aheadWifi.count)
                put("readAheadCellularTracks", it.aheadCellular.count)
            }
            listens?.let { put("pendingOfflineListens", it) }
        }.toString(2)
    }
}
