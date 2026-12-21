package app.otohari.listening

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.PlaybackPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EarlierPlaybackTest {
    @Test fun earlierStorageEscapesLegacyJavascriptSeparators() {
        val owner = "user\u2028line\u2029</script>"
        for (source in listOf(earlierPinScript("https://example.org", owner),
                earlierHomeScript("https://example.org", owner), earlierSectionsScript("https://example.org", owner, false),
                earlierSectionsScript("https://example.org", owner, true),
                earlierInterfaceScript("https://example.org", owner))) {
            check(source.none { it == '\u2028' || it == '\u2029' })
            check("\\u2028" in source && "\\u2029" in source && "\\u003c" in source)
        }
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun store(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test fun disabledSmartFadeKeepsTheEarlierMaximumWithoutEnablingIt() {
        store("dn_track_fades").edit().putBoolean("smart", false).putInt("smartMaxMs", 12000).apply()
        val settings = PlaybackPreferences(context)
        assertEquals(0, settings.smartFade.value)
        assertEquals(12000, settings.preferredSmartFade)
    }

    @Test fun deviceSettingsPreserveMuteAndExistingNativeChoices() {
        store("dn_track_fades").edit().putFloat("playbackVolume", 0f).putInt("milliseconds", 500)
            .putInt("fadeOutMs", 4000).putBoolean("smart", true).putInt("smartMaxMs", 10000).apply()
        store("dn_playback_sound").edit().putString("replayGain", "album").putFloat("speed", 1.25f).apply()
        store("playback").edit().putInt("fadeOut", 0).apply()
        val settings = PlaybackPreferences(context)
        assertEquals(0, settings.volume.value)
        assertEquals(1.25f, settings.speed.value)
        assertEquals(ReplayGain.Album, settings.equalizer.value.effective.gain)
        assertEquals(TrackFades(500, 0), settings.fades.value.defaults)
        assertEquals(10000, settings.smartFade.value)
        store("dn_track_fades").edit().putFloat("playbackVolume", 1f).apply()
        assertEquals(0, PlaybackPreferences(context).volume.value)
        assertEquals(4000, store("dn_track_fades").getInt("fadeOutMs", -1))
    }

    @Test fun corruptSoundDoesNotEnableAutomaticFadesOrChangeNativeVolume() {
        store("dn_track_fades").edit().putFloat("playbackVolume", Float.NaN).putString("smart", "true")
            .putInt("fadeInMs", -1).putInt("fadeOutMs", 8000).apply()
        store("dn_playback_sound").edit().putFloat("speed", 12f).putString("replayGain", "bogus").apply()
        val settings = PlaybackPreferences(context)
        assertEquals(100, settings.volume.value)
        assertEquals(1f, settings.speed.value)
        assertEquals(ReplayGain.Off, settings.equalizer.value.effective.gain)
        assertEquals(TrackFades(0, 8000), settings.fades.value.defaults)
        assertEquals(0, settings.smartFade.value)
    }

    @Test fun onlyTheVerifiedListenerReceivesStreamingAutoplayAndTransitionRules() {
        val server = JourneyServer()
        val base = "https://music.example/dn"
        val identity = "$base\nlistener"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val old = store("dn_song_fades_$digest")
        old.edit().putInt("1", 0).putInt("2", 1 + 500 * 10000 + 4000).putInt("3", -1).putInt("4", 25).apply()
        store("dn-autoplay").edit().putBoolean(JSONArray(listOf(base, "listener")).toString(), true).apply()
        store("dn.streaming.v2").edit().putString(identity,
            """{"wifi":{"format":"mp3","rate":320},"cellular":{"format":"opus","rate":96}}""").apply()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val key = runBlocking { account.homeKey() }
        store("playback").edit().putString("$key.cellular", "Original-192").apply()
        fun verify(owner: String, check: (LibraryPlayer) -> Unit) {
            val player = LibraryPlayer(context, account, rememberQueue = false)
            try {
                player.connectQueue(owner)
                check(player)
            } finally { player.release() }
        }
        verify(key) { player ->
            val prefs = player.preferences
            assertEquals(StreamQuality(Codec.MP3, 320), prefs.values.value.wifi)
            assertEquals(StreamQuality(), prefs.values.value.cellular)
            assertTrue(prefs.autoplay.value)
            assertEquals(mapOf("1" to TrackFades(), "2" to TrackFades(500, 4000)), prefs.fades.value.songs)
            player.setFades("2", null)
            player.setAutoplay(false)
        }
        verify(key) {
            assertFalse(it.preferences.autoplay.value)
            assertNull(it.preferences.fades.value.songs["2"])
        }
        assertEquals(5004001, old.getInt("2", -1))
        server.listener = "another"
        val other = runBlocking { account.homeKey() }
        assertNull(account.earlierPlaybackOwner(key))
        verify(other) {
            assertEquals(StreamProfiles(), it.preferences.values.value)
            assertTrue(it.preferences.fades.value.songs.isEmpty())
            assertFalse(it.preferences.autoplay.value)
        }
    }
}
