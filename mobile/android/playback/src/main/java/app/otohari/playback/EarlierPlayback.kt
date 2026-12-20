package app.otohari.playback

import android.content.Context
import android.content.SharedPreferences
import app.otohari.core.Codec
import app.otohari.core.EarlierPlaybackOwner
import app.otohari.core.ReplayGain
import app.otohari.core.StreamQuality
import app.otohari.core.TrackFades
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Read the phone player's stores only in the same sandbox. Presence wins even for false, mute and empty rules. */
internal class EarlierPlayback(private val context: Context) {
    private fun old(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun equalizer(owner: EarlierPlaybackOwner?, output: AudioOutput?) =
        EarlierEqualizer.read(old("dn_playback_equalizer"), owner, output)

    fun device(target: SharedPreferences) {
        if (target.contains("earlierSound.v1")) return
        val sound = old("dn_playback_sound").all
        val fades = old("dn_track_fades").all
        val edit = target.edit()
        val speed = sound["speed"] as? Float
        if (!target.contains("speed") && speed != null && speed in PlaybackPreferences.allowedSpeeds)
            edit.putFloat("speed", speed)
        val gain = ReplayGain.entries.firstOrNull { it.name.lowercase() == sound["replayGain"] }
        if (gain != null && !target.contains("gain")) edit.putString("gain", gain.name)
        val volume = fades["playbackVolume"] as? Float
        if (!target.contains("volumePercent") && volume != null && volume in 0f..1f)
            edit.putInt("volumePercent", (volume * 100).roundToInt())
        for (key in listOf("fadeIn", "fadeOut")) {
            val ms = (fades[key + "Ms"] ?: fades["milliseconds"]) as? Int ?: continue
            if (!target.contains(key) && ms in TrackFades.durations) edit.putInt(key, ms)
        }
        val smart = fades["smart"] as? Boolean
        if (smart != null && !target.contains("smartFadeMs")) {
            val limit = SmartFadePlan.limit(fades["smartMaxMs"] as? Int ?: 8000)
            if (!target.contains("smartFadeLimitMs")) edit.putInt("smartFadeLimitMs", limit)
            edit.putInt("smartFadeMs", if (smart) limit else 0)
        }
        edit.putBoolean("earlierSound.v1", true).apply()
    }

    fun listener(target: SharedPreferences, owner: EarlierPlaybackOwner) {
        val key = owner.key
        if (target.contains("$key.earlierSound.v1")) return
        val edit = target.edit()
        val autoplay = JSONArray(listOf(owner.server, owner.user)).toString()
        if (!target.contains("$key.autoplay")) {
            val value = old("dn-autoplay").all[autoplay] as? Boolean
            if (value != null) edit.putBoolean("$key.autoplay", value)
        }
        val streamKey = owner.server.trimEnd('/') + "\n" + owner.user
        val raw = old("dn.streaming.v2").all[streamKey] as? String
        if (raw != null && raw.length <= 1024) {
            val pair = runCatching { JSONObject(raw) }.getOrNull()
            for (path in listOf("wifi", "cellular")) {
                if (target.contains("$key.$path")) continue
                val row = pair?.optJSONObject(path) ?: continue
                val codec = Codec.entries.firstOrNull { it.name.lowercase() == row.opt("format") } ?: continue
                val rate = row.opt("rate") as? Int ?: continue
                if (rate in StreamQuality.rates) edit.putString("$key.$path", StreamQuality(codec, rate).key)
            }
        }
        // Native rules are one snapshot. Missing IDs can be intentional resets to the defaults.
        if (!target.contains("$key.trackFades")) {
            val digest = MessageDigest.getInstance("SHA-256").digest((owner.server + "\n" + owner.user).toByteArray())
                .joinToString("") { "%02x".format(it) }
            val rules = JSONObject()
            for ((id, value) in old("dn_song_fades_$digest").all) {
                if (id.isBlank() || id.length > 256 || value !is Int || value < 0) continue
                // The old player uses zero for Off and 1 + input * 10000 + output for a custom pair.
                if (value == 0) {
                    rules.put(id, JSONArray().put(-1))
                    continue
                }
                val pair = value - 1
                val input = pair / 10000
                val output = pair % 10000
                if (input in TrackFades.durations && output in TrackFades.durations)
                    rules.put(id, JSONArray().put(input).put(output))
            }
            if (rules.length() > 0) edit.putString("$key.trackFades", rules.toString())
        }
        edit.putBoolean("$key.earlierSound.v1", true).apply()
    }
}
