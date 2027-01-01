import SwiftUI

#if os(watchOS)
@main
@MainActor
struct OtoHariWatchApp: App {
    @StateObject private var store = WatchSessionStore()
    @State private var selection = 0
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
                    store.showLibrary(phase == .active && selection == 2)
                    if phase == .active {
                        store.requestSync()
                    }
                }
                .onChange(of: selection) { tab in
                    store.showLibrary(scenePhase == .active && tab == 2)
                }
                .onChange(of: store.playedSelection) { _ in selection = 0 }
        }
    }

    @ViewBuilder
    private var watchTabs: some View {
        let tabs = TabView(selection: $selection) {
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
