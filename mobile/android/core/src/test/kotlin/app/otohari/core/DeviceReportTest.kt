package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DeviceReportTest {
    @Test fun allowlistIncludesOnlyAggregateState() {
        val song = Track("17", "PRIVATE title", "PRIVATE artist", "PRIVATE album", "private", 120.0)
        val saved = SavedTrack(song, File("PRIVATE/listener.flac"), 2_147_483_648L)
        val text = DeviceReport.preview("2.0.0-private.4", 37, 35, DeviceReport.Connection.Wifi, true,
            listOf(saved, saved.copy(cached = true), saved.copy(automatic = true)), DownloadPolicy(), 7, 2, 5L, false)
        val report = JSONObject(text)
        assertEquals("2.0.0-private.4", report.getString("appVersion"))
        assertFalse(text.contains("PRIVATE"))
        assertEquals("wifi", report.getString("connection"))
        assertTrue(report.getBoolean("offlineOnly"))
        assertEquals(6144, report.getInt("audioMiB"))
        for (key in listOf("downloadedTracks", "cachedTracks", "automaticTracks")) assertEquals(1, report.getInt(key))
        assertEquals(7, report.getInt("pendingDownloads"))
        assertEquals(2, report.getInt("failedInLastManualBatch"))
        assertEquals(5, report.getInt("pendingOfflineListens"))
        assertEquals(setOf("reportVersion", "platform", "appVersion", "versionCode", "androidApi", "connection",
            "storageAvailable", "offlineOnly", "audioMiB", "downloadedTracks", "cachedTracks", "automaticTracks",
            "pendingDownloads", "failedInLastManualBatch", "pendingOfflineListens", "downloadActive", "unmeteredOnly",
            "playbackCacheLimitMiB", "readAheadWifiTracks", "readAheadCellularTracks"), report.keys().asSequence().toSet())
    }

    @Test fun noInventedStorageOrFreeTextWhenSignedInTemporarily() {
        val report = JSONObject(DeviceReport.preview("1.8.0\\nhttps://example.test", 0, 26,
            DeviceReport.Connection.Unknown, false, null, null, null, null, null, false))
        assertEquals("unknown", report.getString("appVersion"))
        assertFalse(report.getBoolean("storageAvailable"))
        assertFalse(report.has("downloadedTracks"))
        assertFalse(report.has("pendingOfflineListens"))
    }
}
