import SwiftUI

#if os(watchOS)
@main
@MainActor
struct OtoHariWatchApp: App {
    @StateObject private var store = WatchSessionStore()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            watchTabs
                .tint(WatchTheme.accent)
                .background(WatchTheme.canvas.ignoresSafeArea())
                .onAppear {
                    store.activate()
                }
                .onChange(of: scenePhase) { phase in
                    if phase == .active {
                        store.requestSync()
                    }
                }
        }
    }

    @ViewBuilder
    private var watchTabs: some View {
        let tabs = TabView {
            WatchNowPlayingView(store: store)
                .tag(0)
            WatchQueueView(store: store)
                .tag(1)
            WatchLibraryView(store: store)
                .tag(2)
        }
        if #available(watchOS 10.0, *) {
            tabs.tabViewStyle(.verticalPage)
        } else {
            tabs.tabViewStyle(.page)
        }
    }
}
#endif
