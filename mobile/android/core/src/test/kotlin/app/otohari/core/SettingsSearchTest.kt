package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class SettingsSearchTest {
    private fun matches(query: String, full: Boolean = true) =
        SettingsTopic.matching(query, downloads = full, online = full,
            cache = full, listener = full, history = full, speakerPicker = full)

    @Test fun tvPairingSearchRequiresAnOnlineSession() {
        for (query in listOf("TV", "QR", "Scan TV QR code", "pair TV", "テレビ 承認")) {
            assertEquals(setOf(SettingsTopic.Devices), matches(query))
            assertTrue(matches(query, false).isEmpty())
        }
    }

    @Test fun labelsAndAliases() {
        assertEquals(setOf(SettingsTopic.Theme), matches("app icon"))
        assertEquals(SettingsTopic.entries.toList(), matches("  ").toList())
        assertEquals(setOf(SettingsTopic.Fades), matches(" FADE   smart "))
        assertEquals(setOf(SettingsTopic.Quality), matches("Ｗｉ－Ｆｉ 音質"))
        assertEquals(setOf(SettingsTopic.Quality), matches("5g buffer"))
        assertEquals(setOf(SettingsTopic.Quality), matches("曲全体を先読み"))
        assertEquals(setOf(SettingsTopic.Listening), matches("last.fm"))
        assertEquals(setOf(SettingsTopic.PlayQueue), matches("autoplay"))
        assertEquals(setOf(SettingsTopic.Gain), matches("Replay Gain"))
        assertEquals(setOf(SettingsTopic.Mini), matches("ミニプレーヤー"))
        assertEquals(setOf(SettingsTopic.Volume), matches("sonos"))
        assertTrue(matches("speed cassette").isEmpty())
        assertTrue(matches("sleep timer").isEmpty())
        assertEquals(setOf(SettingsTopic.Layout), matches("playback bar"))
        assertEquals(setOf(SettingsTopic.Speed), matches("playback preferences"))
        assertFalse(SettingsTopic.Offline in matches("playback cache"))
    }

    @Test fun resolvesSupportedDeviceLanguageAndFindsTranslatedTitles() {
        assertEquals(AppLanguage.ja, AppLanguage.resolve(listOf("nl", "JA-jp", "de")))
        assertEquals(AppLanguage.fr, AppLanguage.resolve(listOf("fr_CA")))
        assertEquals(AppLanguage.en, AppLanguage.resolve(listOf("unknown")))
        for (language in AppLanguage.entries) {
            assertTrue(SettingsTopic.Language in matches(language[InterfaceLabel.Language], false))
            assertTrue(SettingsTopic.Speed in matches(language[InterfaceLabel.Speed]))
        }
    }

    @Test fun unavailableSettingsStayHidden() {
        assertEquals(listOf(SettingsTopic.Language, SettingsTopic.Volume, SettingsTopic.Screen, SettingsTopic.Speed, SettingsTopic.PlayQueue, SettingsTopic.Fades,
            SettingsTopic.Gain, SettingsTopic.Equalizer, SettingsTopic.Quality), matches("", false).toList())
        assertEquals(setOf(SettingsTopic.Volume), matches("audio output", false))
        for (word in listOf("profile", "キャッシュ", "timer", "history", "レイアウト", "downloads", "sonos"))
            assertTrue(word, matches(word, false).isEmpty())
    }
}
