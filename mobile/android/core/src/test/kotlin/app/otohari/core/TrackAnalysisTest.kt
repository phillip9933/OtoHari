package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrackAnalysisTest {
    @Test fun gainLookupSharesOptionalPreviewAndMetricsWithSignalPath() = runBlocking {
        val row = JSONObject().put("track_gain_db", 3.5).put("dr_score", 11)
            .put("waveform_peaks", JSONArray(List(80) { 255 })).put("waveform_rms", JSONArray(List(80) { 0 }))
            .put("lra_lu", 6).put("true_peak_dbtp", -0.5).put("effective_bit_depth", 16)
            .put("flac_md5_status", "pass")
        var calls = 0
        val session = DroppedNeedle("https://host/dn", "tv", { _, _ ->
            calls++
            Reply(200, row.toString().toByteArray())
        }, { 0 }, {}).Session("demo", "TV")
        assertEquals(3.5, session.loudness("one").trackGain!!, 0.0)
        val data = session.audioAnalysis("one")
        assertEquals(1, calls)
        assertEquals(List(80) { 0.5f }, data.waveform)
        val summary = data.summary(AppLanguage.en)
        for (item in listOf("DR 11", "LRA 6", "-0.5 dBTP", "Effective bit depth 16", "checksum verified"))
            assertTrue(summary.contains(item))
    }

    @Test fun oldServersAndMalformedEnvelopesKeepTheLocalFallback() {
        val legacy = TrackAnalysis(JSONObject().put("album_gain_db", 1))
        assertTrue(legacy.waveform.isEmpty())
        assertTrue(legacy.summary(AppLanguage.en).isEmpty())
        assertEquals(1.0, legacy.loudness.albumGain!!, 0.0)
        for (invalid in listOf(-1, 256, 0.5, "2", false, JSONObject.NULL)) {
            val row = JSONObject().put("waveform_peaks", JSONArray(List(79) { 123 }).put(invalid))
                .put("waveform_rms", JSONArray(List(79) { 100 })).put("flac_md5_status", "unknown")
                .put("effective_bit_depth", true).put("true_peak_dbtp", "bad")
            assertTrue(TrackAnalysis(row).waveform.isEmpty())
            assertTrue(TrackAnalysis(row).summary(AppLanguage.en).isEmpty())
            row.put("waveform_rms", JSONArray(List(80) { 255 }))
            assertEquals(List(80) { 1f }, TrackAnalysis(row).waveform)
        }
    }
}
