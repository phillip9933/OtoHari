package app.otohari.core

import java.text.Normalizer

/** Index only static setting names. Account details and library data never enter the search. */
enum class SettingsTopic(private val terms: String, private vararg val labels: InterfaceLabel) {
    Language("app language system device locale english français español deutsch italiano 日本語 言語", InterfaceLabel.Language, InterfaceLabel.System),
    Offline("offline mode downloaded songs airplane data only オフラインモード ダウンロード", InterfaceLabel.Offline),
    Volume("player speaker volume audio output 音量 ボリューム スピーカー 出力", InterfaceLabel.Volume, InterfaceLabel.Speaker),
    Profile("dn account profile popular track flames album standouts username display name email photo avatar プロフィール 写真 アカウント", InterfaceLabel.Profile),
    Devices("dn account devices services player handoff linked players move queue continue here remote control sessions sign out revoke connected tv television pair scan qr code sign in approve approval テレビ ペアリング スキャン コード 承認 アカウント デバイス 連携 サービス", InterfaceLabel.Devices),
    Listening("dn account listening preferences now playing visibility privacy scrobbling scrobble last.fm lastfm listenbrainz navidrome personal mix refresh discovery listening source auto request your year アカウント プライバシー 再生履歴 公開", InterfaceLabel.Listening),
    Discover("dn account discover history recommendations weekly picks アカウント おすすめ 履歴", InterfaceLabel.DiscoverHistory),
    Screen("keep screen on awake display auto lock now playing standby 画面 常時点灯 自動ロック", InterfaceLabel.Screen),
    Cache("media cache device storage artwork cover lyrics storage clear メディア キャッシュ 画像 歌詞 ストレージ", InterfaceLabel.Cache),
    Theme("themes app icon launcher home screen community アイコン appearance colors colours palette artwork background glass frosted dark light share import テーマ 配色 背景", InterfaceLabel.Theme),
    ButtonStyle("button style and transitions panel glass blur motion quick gentle solid ボタン スタイル", InterfaceLabel.ButtonStyle),
    Start("start screen launch default automatic home library now playing discover pin reorder tabs bottom dock 起動画面 ホーム ライブラリ",
        InterfaceLabel.Start, InterfaceLabel.NavigationStart, InterfaceLabel.Docked, InterfaceLabel.Floating),
    Layout("now playing layout playback bar seek position waveform progress timeline 再生位置 シーク 波形 player style grid portrait landscape tablet wide cassette record vinyl turntable cd rotary knob buttons artwork editor 再生中 レイアウト 配置 プレーヤー カセット レコード 縦長 横長 タブレット", InterfaceLabel.Layout, InterfaceLabel.Timeline, InterfaceLabel.BuiltInBar),
    Mini("mini-player miniplayer cover art track progress second line next previous buttons ミニプレーヤー カバー", InterfaceLabel.Mini),
    Car("android auto carplay car vehicle drive driving tabs grid buttons queue radio shuffle repeat favorite 車 カー オーディオ"),
    Speed("playback preferences speed rate tempo 再生速度", InterfaceLabel.Speed, InterfaceLabel.PlaybackOptions),
    PlayQueue("play queue autoplay similar songs when the queue ends 自動再生", InterfaceLabel.PlayQueue),
    Fades("track fades smart fade crossfade cross-fade overlap transitions in out 曲 クロスフェード スマートフェード", InterfaceLabel.Fades),
    Gain("sound replaygain replay gain normalize normalization normalisation loudness balance track album volume 音量 正規化 音量調整", InterfaceLabel.Gain),
    Equalizer("sound output eq equalizer equaliser parametric headphones autoeq filters preamp separate music preset bands bass treble イコライザー プリセット", InterfaceLabel.Equalizer, InterfaceLabel.Preset),
    History("record offline listens history pending plays sync オフライン 再生履歴 同期", InterfaceLabel.History),
    Quality("streaming quality conversion transcoding transcode original files mp3 opus bitrate wi-fi wifi ethernet networks cellular mobile data buffering buffer read ahead 5g ストリーミング 音質 変換 モバイルデータ", InterfaceLabel.Quality, InterfaceLabel.Wifi, InterfaceLabel.Networks, InterfaceLabel.Mobile, InterfaceLabel.CellularBuffer,
        InterfaceLabel.TranscodeAudio, InterfaceLabel.DirectPlayback, InterfaceLabel.AudioBitrate);

    companion object {
        private val separator = Regex("[^\\p{L}\\p{N}]+")
        private val index = entries.associateWith { topic ->
            val titles = topic.labels.flatMap { label -> AppLanguage.entries.map(label::text) }
            normalize(topic.terms + " " + titles.joinToString(" "))
        }

        private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase().replace(separator, " ").trim()

        fun matching(query: String, downloads: Boolean, online: Boolean,
                     cache: Boolean, listener: Boolean, history: Boolean, speakerPicker: Boolean): Set<SettingsTopic> {
            val words = normalize(query).split(' ').filter(String::isNotEmpty).distinct()
            return entries.filterTo(linkedSetOf()) { topic ->
                val available = when (topic) {
                    Offline -> downloads
                    Profile, Devices, Listening, Discover -> online
                    Cache -> cache
                    Theme, ButtonStyle, Start, Layout, Mini, Car -> listener
                    History -> history
                    Language, Volume, Screen, Speed, PlayQueue, Fades, Gain, Equalizer, Quality -> true
                }
                val text = if (topic == Volume && speakerPicker)
                    index.getValue(topic) + " cast chromecast sonos"
                else index.getValue(topic)
                available && words.all { it in text }
            }
        }
    }
}
