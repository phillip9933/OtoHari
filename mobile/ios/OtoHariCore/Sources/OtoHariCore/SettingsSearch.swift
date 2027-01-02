import Foundation

/// Only static setting names are indexed. Never search account details or library data.
public enum SettingsTopic: CaseIterable, Sendable {
    case language, offline, volume, profile, devices, listening, discover, screen, cache
    case theme, buttonStyle, start, layout, mini, lockScreen, car, speed, playQueue, fades, gain, equalizer, history, quality

    private var labels: [InterfaceLabel] {
        switch self {
        case .language: return [.language, .system, .deviceLanguage]
        case .offline: return [.offline]
        case .volume: return [.volume, .speaker]
        case .profile: return [.profile]
        case .devices: return [.devices]
        case .listening: return [.listening]
        case .discover: return [.discoverHistory]
        case .screen: return [.screen]
        case .cache: return [.cache]
        case .buttonStyle: return [.buttonStyle]
        case .theme: return [.theme]
        case .start:
            #if os(tvOS)
            return [.start]
            #else
            return [.start, .navigationStart, .navigationBar, .docked, .floating, .restoreNavigation]
            #endif
        case .layout: return [.layout, .timeline, .builtInBar]
        case .mini: return [.mini, .miniCover, .miniSecondary, .miniProgress, .miniBefore, .miniAfter, .restoreMini]
        case .lockScreen: return [.lockScreen, .companionCard]
        case .car: return []
        case .speed: return [.speed, .playbackOptions]
        case .playQueue: return [.playQueue]
        case .fades: return [.fades]
        case .gain: return [.gain]
        case .equalizer: return [.equalizer, .preset]
        case .history: return [.history]
        case .quality: return [.quality, .wifi, .networks, .mobile, .cellularBuffer, .transcodeAudio, .directPlayback, .audioBitrate]
        }
    }

    private var terms: String {
        switch self {
        case .language: return "app language system device locale english français español deutsch italiano 日本語 言語"
        case .offline: return "offline mode downloaded songs airplane data only オフラインモード ダウンロード"
        case .volume: return "player speaker volume cast audio output airplay bluetooth sonos 音量 ボリューム 出力 スピーカー"
        case .profile: return "dn account profile popular track flames album standouts username display name email photo avatar プロフィール 写真 アカウント"
        case .devices: return "dn account devices services sessions player handoff remote control transfer queue continue here sign out revoke connected tv television pair scan qr code sign in approve approval テレビ ペアリング スキャン コード 承認 アカウント デバイス 連携 サービス"
        case .listening: return "dn account listening preferences now playing visibility privacy scrobbling scrobble last.fm lastfm listenbrainz navidrome personal mix refresh discovery listening source auto request your year アカウント プライバシー 再生履歴 公開"
        case .discover: return "dn account discover history recommendations weekly picks アカウント おすすめ 履歴"
        case .screen: return "keep screen on awake display auto lock now playing standby 画面 常時点灯 自動ロック"
        case .cache: return "media cache device storage artwork cover lyrics storage clear メディア キャッシュ 画像 歌詞 ストレージ"
        case .buttonStyle: return "button style and transitions panel glass blur motion quick gentle solid ボタン スタイル"
        case .theme: return "themes app icon launcher home screen community アイコン appearance colors colours palette artwork background glass frosted dark light share import テーマ 配色 背景"
        case .start: return "start screen launch default automatic home library now playing discover 起動画面 ホーム ライブラリ"
        case .layout: return "now playing layout playback bar seek position waveform progress timeline 再生位置 シーク 波形 player style grid portrait landscape tablet wide cassette record vinyl turntable cd rotary knob buttons artwork editor 再生中 レイアウト 配置 プレーヤー カセット レコード 縦長 横長 タブレット"
        case .mini: return "mini-player miniplayer cover art track progress second line next previous buttons ミニプレーヤー カバー"
        case .lockScreen: return "lock screen lockscreen live activity live activities dynamic island companion compact player controls favorite ratings shuffle repeat ライブアクティビティ"
        case .car: return "carplay android auto car vehicle drive driving tabs grid buttons queue radio shuffle repeat favorite 車 カー オーディオ"
        case .speed: return "playback preferences speed rate tempo 再生速度"
        case .playQueue: return "play queue autoplay similar songs when the queue ends 自動再生"
        case .fades: return "track fades smart fade crossfade cross-fade overlap transitions in out 曲 クロスフェード スマートフェード"
        case .gain: return "sound replaygain replay gain normalize normalization normalisation loudness balance track album volume 音量 正規化 音量調整"
        case .equalizer: return "sound output eq equalizer equaliser separate music preset bands bass treble parametric headphones autoeq filters correction graphic curve イコライザー プリセット"
        case .history: return "record offline listens history pending plays sync オフライン 再生履歴 同期"
        case .quality: return "streaming quality conversion transcoding transcode original files mp3 opus bitrate wi-fi wifi ethernet networks cellular mobile data buffering buffer read ahead 5g ストリーミング 音質 変換 モバイルデータ"
        }
    }

    private static func words(_ text: String) -> [Substring] {
        text.precomposedStringWithCompatibilityMapping.lowercased()
            .split { !$0.isLetter && !$0.isNumber }
    }

    private static let index = Dictionary(uniqueKeysWithValues: allCases.map { topic in
        let titles = topic.labels.flatMap { label in AppLanguage.allCases.map(label.text) }
        return (topic, words(topic.terms + " " + titles.joined(separator: " ")).joined(separator: " "))
    })

    public static func matching(_ query: String, downloads: Bool, online: Bool,
                                cache: Bool, listener: Bool, history: Bool) -> Set<SettingsTopic> {
        let tokens = Set(words(query))
        return Set(allCases.filter { topic in
            let available: Bool
            switch topic {
            case .offline: available = downloads
            case .profile, .devices, .listening, .discover: available = online
            case .cache: available = cache
            case .theme, .buttonStyle, .start, .layout, .mini, .lockScreen, .car: available = listener
            case .history: available = history
            case .language, .volume, .screen, .speed, .playQueue, .fades, .gain, .equalizer, .quality: available = true
            }
            guard available, let text = index[topic] else { return false }
            return tokens.allSatisfy { text.contains($0) }
        })
    }
}
