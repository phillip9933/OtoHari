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
final class PhoneSceneDelegate: UIResponder, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        completionHandler(PlaylistActions.shared.receive(shortcutItem))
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
