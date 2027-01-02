import SwiftUI
import UIKit
import OtoHariCore
import OtoHariListening
import OtoHariPlayback
#if os(iOS) && canImport(CarPlay)
import CarPlay
#endif
#if os(iOS) && canImport(WatchConnectivity)
import WatchConnectivity
#endif
#if os(iOS) && canImport(AppIntents)
import AppIntents
#endif

@main
@MainActor
struct OtoHariNative: App {
    @UIApplicationDelegateAdaptor(PhoneDelegate.self) private var delegate
    #if DN_PLAYER_WIDGET
    init() {
        let widget = NativeWidget()
        WidgetActions.shared.install(widget)
        if #available(iOS 17.0, *) {
            PlaybackCardIntent.dispatch = { change, token in
                await WidgetActions.shared.control { player in
                    await widget.apply(change, access: token, player: player)
                }
                await LiveActivityManager.shared.finishPendingUpdates()
            }
        }
    }
    #endif

    var body: some Scene {
        WindowGroup {
            ListeningRoot()
                #if DN_PLAYER_WIDGET
                .onOpenURL { url in
                    guard NativeWidget.recognizes(url) else { return }
                    WidgetActions.shared.receive(url)
                }
                #endif
        }
    }
}

#if os(iOS) && canImport(CarPlay)
@MainActor
final class CarPlaySceneDelegate: CarQueueScene {
    private let quickActions = CarPlayNowPlayingCoordinator()
    private var sceneTokens: [NSObjectProtocol] = []

    override init() {
        super.init()
        let center = NotificationCenter.default
        for name in [UIScene.willConnectNotification, UIScene.didActivateNotification] {
            let token = center.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                let scene = note.object as? CPTemplateApplicationScene
                Task { @MainActor [weak self, weak scene] in
                    guard let self, let scene, scene.delegate === self else { return }
                    self.quickActions.connect(controller: scene.interfaceController)
                }
            }
            sceneTokens.append(token)
        }
        let disconnect = center.addObserver(forName: UIScene.didDisconnectNotification, object: nil, queue: .main) { [weak self] note in
            let scene = note.object as? CPTemplateApplicationScene
            Task { @MainActor [weak self, weak scene] in
                guard let self, let scene, scene.delegate === self else { return }
                self.quickActions.disconnect()
            }
        }
        sceneTokens.append(disconnect)
    }

    deinit {
        for token in sceneTokens { NotificationCenter.default.removeObserver(token) }
    }
}
#endif

@MainActor
class PhoneSceneDelegate: UIResponder, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        completionHandler(PlaylistActions.shared.receive(shortcutItem))
    }
}

// iOS can reconnect a 1.8 window by its saved configuration name without
// asking for a new scene. Only that UIKit configuration needs a host here.
// New WindowGroup scenes and CarPlay keep their own delegates and windows.
@MainActor
final class RestoredPhoneSceneDelegate: PhoneSceneDelegate {
    var window: UIWindow?

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession,
               options: UIScene.ConnectionOptions) {
        guard session.role == .windowApplication, let scene = scene as? UIWindowScene,
              !scene.windows.contains(where: { $0.windowLevel == .normal && $0.rootViewController != nil })
        else { return }
        if let shortcut = options.shortcutItem { PlaylistActions.shared.receive(shortcut) }
        let restored = UIWindow(windowScene: scene)
        restored.rootViewController = UIHostingController(rootView: ListeningRoot())
        window = restored
        restored.makeKeyAndVisible()
        openWidgets(options.urlContexts)
    }

    func scene(_ scene: UIScene, openURLContexts contexts: Set<UIOpenURLContext>) {
        openWidgets(contexts)
    }

    private func openWidgets(_ contexts: Set<UIOpenURLContext>) {
        #if DN_PLAYER_WIDGET
        for context in contexts where NativeWidget.recognizes(context.url) {
            WidgetActions.shared.receive(context.url)
        }
        #endif
    }
}

@MainActor
final class PhoneDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        PhoneDownloadRefresh.register()
        PhoneRequestAlerts.shared.register()
        #if os(iOS) && canImport(WatchConnectivity)
        PhoneWatchSessionBridge.shared.start()
        #endif
        return true
    }

    func application(_ application: UIApplication, configurationForConnecting session: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        guard session.role == .windowApplication else { return session.configuration }
        if let item = options.shortcutItem { PlaylistActions.shared.receive(item) }
        let configuration = UISceneConfiguration(name: nil, sessionRole: session.role)
        configuration.delegateClass = PhoneSceneDelegate.self
        return configuration
    }
}

#if os(iOS) && canImport(AppIntents)
@available(iOS 16.0, *)
enum OtoHariIntentPlaybackActionAppEnum: String, AppEnum {
    case toggle
    case play
    case pause

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Playback Action" }
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] {
        [
            .toggle: "Play or Pause",
            .play: "Play",
            .pause: "Pause"
        ]
    }

    var commandAction: OtoHariIntentPlaybackAction {
        switch self {
        case .toggle: return .toggle
        case .play: return .play
        case .pause: return .pause
        }
    }
}

@available(iOS 16.0, *)
enum OtoHariIntentMediaKindAppEnum: String, AppEnum {
    case any
    case artist
    case album
    case playlist

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Music Category" }
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] {
        [
            .any: "Any",
            .artist: "Artist",
            .album: "Album",
            .playlist: "Playlist"
        ]
    }

    var mediaKind: OtoHariIntentMediaKind {
        switch self {
        case .any: return .any
        case .artist: return .artist
        case .album: return .album
        case .playlist: return .playlist
        }
    }
}

@available(iOS 16.0, *)
enum OtoHariIntentMixModeAppEnum: String, AppEnum {
    case trackRadio
    case twofer
    case stretch
    case deepCuts
    case artistMix
    case offlineLocal
    case off

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Radio or Queue Mix" }
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] {
        [
            .trackRadio: "Track Radio",
            .twofer: "Artist Pairs",
            .stretch: "Similar Sounds",
            .deepCuts: "Overlooked Tracks",
            .artistMix: "Related Artists",
            .offlineLocal: "Offline Picks",
            .off: "Off"
        ]
    }

    var mixMode: OtoHariIntentMixMode {
        switch self {
        case .trackRadio: return .trackRadio
        case .twofer: return .twofer
        case .stretch: return .stretch
        case .deepCuts: return .deepCuts
        case .artistMix: return .artistMix
        case .offlineLocal: return .offlineLocal
        case .off: return .off
        }
    }
}

@available(iOS 16.0, *)
enum OtoHariIntentSleepModeAppEnum: String, AppEnum {
    case minutes
    case endOfSong
    case off

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Sleep Timer Mode" }
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] {
        [
            .minutes: "After Minutes",
            .endOfSong: "End of Current Song",
            .off: "Turn Off"
        ]
    }

    var sleepMode: OtoHariIntentSleepMode {
        switch self {
        case .minutes: return .minutes
        case .endOfSong: return .endOfSong
        case .off: return .off
        }
    }
}

@available(iOS 16.0, *)
struct PlayPauseOtoHariIntent: AppIntent {
    static var title: LocalizedStringResource = "Play or Pause OtoHari"
    static var description = IntentDescription("Toggle, resume, or pause playback in OtoHari.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Action", default: .toggle)
    var action: OtoHariIntentPlaybackActionAppEnum

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.playPause(action.commandAction))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct NextTrackOtoHariIntent: AppIntent {
    static var title: LocalizedStringResource = "Next Track in OtoHari"
    static var description = IntentDescription("Skip to the next song in your OtoHari queue.")
    static var openAppWhenRun: Bool = false

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.nextTrack)
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct PreviousTrackOtoHariIntent: AppIntent {
    static var title: LocalizedStringResource = "Previous Track in OtoHari"
    static var description = IntentDescription("Go back to the previous song in your OtoHari queue.")
    static var openAppWhenRun: Bool = false

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.previousTrack)
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct PlayMusicOtoHariIntent: AppIntent {
    static var title: LocalizedStringResource = "Play Music in OtoHari"
    static var description = IntentDescription("Play an artist, album, or playlist by name in OtoHari.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Artist, Album, or Playlist")
    var query: String

    @Parameter(title: "Category", default: .any)
    var kind: OtoHariIntentMediaKindAppEnum

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.playMusic(query: query, kind: kind.mediaKind))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct StartRadioOrGuestDJIntent: AppIntent {
    static var title: LocalizedStringResource = "Start Radio or Queue Mix"
    static var description = IntentDescription("Start Track Radio or choose how Queue Mix adds songs in OtoHari.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Mode", default: .trackRadio)
    var mode: OtoHariIntentMixModeAppEnum

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.startRadioOrGuestDJ(mode: mode.mixMode))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct FavoriteCurrentTrackIntent: AppIntent {
    static var title: LocalizedStringResource = "Favorite Current Track"
    static var description = IntentDescription("Favorite or toggle favorite status for the currently playing track.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Favorite")
    var enabled: Bool?

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.favoriteCurrentTrack(enabled: enabled))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct RateCurrentTrackIntent: AppIntent {
    static var title: LocalizedStringResource = "Rate Current Track"
    static var description = IntentDescription("Rate the currently playing track from 1 to 5 stars.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Stars", default: 5, inclusiveRange: (1, 5))
    var stars: Int

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.rateCurrentTrack(stars: stars))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
enum OtoHariMusicPresetAppEnum: String, AppEnum {
    case off = "Off"
    case flat = "Flat"
    case rock = "Rock"
    case pop = "Pop"
    case jazz = "Jazz"
    case classical = "Classical"
    case bassBoost = "Bass Boost"
    case trebleBoost = "Treble Boost"
    case vocal = "Vocal"
    case electronic = "Electronic"
    case acoustic = "Acoustic"

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Music Preset" }
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] {
        [
            .off: "Off", .flat: "Flat", .rock: "Rock", .pop: "Pop", .jazz: "Jazz",
            .classical: "Classical", .bassBoost: "Bass Boost", .trebleBoost: "Treble Boost",
            .vocal: "Vocal", .electronic: "Electronic", .acoustic: "Acoustic"
        ]
    }
}

@available(iOS 16.0, *)
struct SetMusicPresetIntent: AppIntent {
    static var title: LocalizedStringResource = "Set Music EQ"
    static var description = IntentDescription("Choose a music preset for the current listener. Off keeps your output EQ and other audio settings.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Music Preset")
    var preset: OtoHariMusicPresetAppEnum

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.setMusicPreset(name: preset.rawValue))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct SetSleepTimerIntent: AppIntent {
    static var title: LocalizedStringResource = "Set OtoHari Sleep Timer"
    static var description = IntentDescription("Set a sleep timer in minutes, for the end of the song, or turn it off.")
    static var openAppWhenRun: Bool = false

    @Parameter(title: "Mode", default: .minutes)
    var mode: OtoHariIntentSleepModeAppEnum

    @Parameter(title: "Minutes", default: 15, inclusiveRange: (1, 240))
    var minutes: Int?

    func perform() async throws -> some IntentResult & ProvidesDialog {
        let outcome = await OtoHariIntentBridge.shared.execute(.setSleepTimer(mode: mode.sleepMode, minutes: minutes))
        return .result(dialog: IntentDialog(stringLiteral: outcome.message))
    }
}

@available(iOS 16.0, *)
struct OtoHariAppShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: PlayPauseOtoHariIntent(),
            phrases: [
                "Play or pause \(.applicationName)",
                "Toggle playback in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: NextTrackOtoHariIntent(),
            phrases: [
                "Next track in \(.applicationName)",
                "Skip song in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: PreviousTrackOtoHariIntent(),
            phrases: [
                "Previous track in \(.applicationName)",
                "Go back a song in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: PlayMusicOtoHariIntent(),
            phrases: [
                "Play music in \(.applicationName)",
                "Play \(\.$kind) in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: StartRadioOrGuestDJIntent(),
            phrases: [
                "Start \(\.$mode) in \(.applicationName)",
                "Start radio in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: FavoriteCurrentTrackIntent(),
            phrases: [
                "Favorite this song in \(.applicationName)",
                "Like current track in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: RateCurrentTrackIntent(),
            phrases: [
                "Rate this song in \(.applicationName)"
            ]
        )
        AppShortcut(
            intent: SetMusicPresetIntent(),
            phrases: [
                "Set music EQ in \(.applicationName)",
                "Set \(.applicationName) music EQ to \(\.$preset)"
            ]
        )
        AppShortcut(
            intent: SetSleepTimerIntent(),
            phrases: [
                "Set sleep timer in \(.applicationName)",
                "Set \(\.$mode) sleep timer in \(.applicationName)"
            ]
        )
    }
}
#endif
