import SwiftUI
#if canImport(OtoHariPlayback)
import OtoHariPlayback
#endif

/// Quick mixes, Offline Picks, Track Radio, and WatchConnectivity status view.
struct WatchLibraryView: View {
    @ObservedObject var store: WatchSessionStore

    private var activeDJ: String { store.snapshot.guestDJMode }

    var body: some View {
        NavigationStack {
            List {
                if let page = store.library {
                    WatchBrowseSection(browse: page, send: store.playSelection)
                }
                if store.isReachable {
                    if let message = store.libraryMessage {
                        Text(message).font(.caption2).foregroundStyle(WatchTheme.muted)
                    }
                    if !store.libraryBusy {
                        Button(action: store.refreshLibrary) {
                            Label("Refresh library", systemImage: "arrow.clockwise")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(WatchTheme.accent)
                        }
                    }
                } else {
                    Label("Connect iPhone to browse", systemImage: "iphone.slash")
                        .font(.caption2).foregroundStyle(WatchTheme.muted)
                }
                Section("Quick Launch") {
                    Button {
                        store.setGuestDJ("offlineLocal")
                    } label: {
                        HStack {
                            Label {
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("Offline Picks")
                                        .font(.caption.weight(.semibold))
                                    Text("Cached & downloaded tracks")
                                        .font(.caption2)
                                        .foregroundStyle(WatchTheme.muted)
                                }
                            } icon: {
                                Image(systemName: "internaldrive")
                                    .foregroundStyle(WatchTheme.accent)
                            }
                            Spacer()
                            if activeDJ == "offlineLocal" {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(WatchTheme.accent)
                            }
                        }
                    }
                    .listRowBackground(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(activeDJ == "offlineLocal" ? WatchTheme.raised : WatchTheme.surface)
                    )

                    Button {
                        store.startTrackRadio()
                    } label: {
                        Label {
                            VStack(alignment: .leading, spacing: 1) {
                                Text("Track Radio")
                                    .font(.caption.weight(.semibold))
                                Text(store.snapshot.hasTrack ? "Seeded from current track" : "Requires active track")
                                    .font(.caption2)
                                    .foregroundStyle(WatchTheme.muted)
                            }
                        } icon: {
                            Image(systemName: "dot.radiowaves.left.and.right")
                                .foregroundStyle(WatchTheme.accent)
                        }
                    }
                    .disabled(!store.snapshot.hasTrack)
                    .listRowBackground(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(WatchTheme.surface)
                    )
                }

                Section("Queue Mix") {
                    ForEach(WatchGuestDJOption.all) { option in
                        Button {
                            store.setGuestDJ(option.id)
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: option.systemImage)
                                    .foregroundStyle(activeDJ == option.id ? WatchTheme.accent : WatchTheme.muted)
                                    .frame(width: 18)

                                VStack(alignment: .leading, spacing: 1) {
                                    Text(option.title)
                                        .font(.caption.weight(activeDJ == option.id ? .semibold : .regular))
                                        .foregroundStyle(activeDJ == option.id ? WatchTheme.accent : WatchTheme.text)
                                    Text(option.subtitle)
                                        .font(.caption2)
                                        .foregroundStyle(WatchTheme.muted)
                                        .lineLimit(1)
                                }
                                Spacer(minLength: 0)
                                if activeDJ == option.id {
                                    Image(systemName: "checkmark.circle.fill")
                                        .foregroundStyle(WatchTheme.accent)
                                }
                            }
                        }
                        .listRowBackground(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(activeDJ == option.id ? WatchTheme.raised : WatchTheme.surface)
                        )
                    }
                }

                Section("iPhone Bridge") {
                    HStack {
                        Label("Status", systemImage: "iphone")
                            .font(.caption)
                            .foregroundStyle(WatchTheme.text)
                        Spacer()
                        Text(store.isReachable ? "Connected" : (store.isActivated ? "Standby" : "Offline"))
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(store.isReachable ? WatchTheme.accent : WatchTheme.muted)
                    }

                    Button {
                        store.requestSync()
                    } label: {
                        Label("Sync Now", systemImage: "arrow.clockwise")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(WatchTheme.accent)
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(WatchTheme.canvas.ignoresSafeArea())
            .navigationTitle("Library")
            #if os(watchOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }
}
