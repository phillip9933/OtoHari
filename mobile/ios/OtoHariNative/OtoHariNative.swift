import SwiftUI
import UIKit
import OtoHariListening

@main
@MainActor
struct OtoHariNative: App {
    @UIApplicationDelegateAdaptor(PhoneDelegate.self) private var delegate
    #if DN_PLAYER_WIDGET
    init() { WidgetActions.shared.install(NativeWidget()) }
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

#if canImport(CarPlay)
@MainActor
final class CarPlaySceneDelegate: CarQueueScene {}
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

    // A window restored from 1.8 has no SwiftUI WindowGroup managing its phase.
    // Bridge this window's lifecycle only. Another window or CarPlay may be active.
    private final class Activity: ObservableObject {
        @Published var phase: ScenePhase = .inactive
    }

    private struct RestoredRoot: View {
        @ObservedObject var activity: Activity

        var body: some View {
            ListeningRoot().environment(\.scenePhase, activity.phase)
        }
    }

    private let activity = Activity()

    func sceneDidBecomeActive(_ scene: UIScene) { activity.phase = .active }
    func sceneWillResignActive(_ scene: UIScene) { activity.phase = .inactive }
    func sceneDidEnterBackground(_ scene: UIScene) { activity.phase = .background }
    func sceneWillEnterForeground(_ scene: UIScene) { activity.phase = .inactive }

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession,
               options: UIScene.ConnectionOptions) {
        guard session.role == .windowApplication, let scene = scene as? UIWindowScene,
              !scene.windows.contains(where: { $0.windowLevel == .normal && $0.rootViewController != nil })
        else { return }
        if let shortcut = options.shortcutItem { PlaylistActions.shared.receive(shortcut) }
        let restored = UIWindow(windowScene: scene)
        switch scene.activationState {
        case .foregroundActive: activity.phase = .active
        case .background: activity.phase = .background
        default: activity.phase = .inactive
        }
        restored.rootViewController = UIHostingController(rootView: RestoredRoot(activity: activity))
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
