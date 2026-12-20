#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct StoragePanel<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    @ViewBuilder let content: () -> Content
    var body: some View {
        VStack(alignment: .leading, spacing: 10, content: content)
            .padding(15).frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 13))
    }
}

struct DeviceStorage: View {
    @ObservedObject var store: SavedMusic
    @ObservedObject private var ambient = AmbientMediaStore.shared
    let open: () -> Void
    @State private var confirm = false

    private func row(_ title: String, _ bytes: Int64) -> some View {
        HStack {
            Text(title).foregroundStyle(.secondary)
            Spacer()
            Text(bytes == 0 ? "0 B" : ByteCountFormatter.string(fromByteCount: bytes, countStyle: .binary))
        }.frame(minHeight: 30)
    }

    var body: some View {
        let totals = store.songs.reduce(into: [Int64](repeating: 0, count: 3)) {
            $0[$1.cached ? 2 : ($1.automatic ? 1 : 0)] += $1.bytes
        }
        Text("On this device").font(.headline).foregroundStyle(.tint)
        if store.ready {
            StoragePanel {
                row("Saved downloads", totals[0])
                Divider()
                row("Automatic downloads", totals[1])
                Divider()
                row("Playback cache", totals[2])
                Divider()
                row("Fireplace videos", ambient.downloadedBytes)
            }
            ViewThatFits(in: .horizontal) {
                HStack { actions }
                VStack(alignment: .leading) { actions }
            }.alert("Clear cached songs?", isPresented: $confirm) {
                Button("Cancel", role: .cancel) {}
                Button("Clear", role: .destructive) { store.clearPlaybackCache() }.disabled(store.busy)
            } message: {
                Text("Saved and automatic downloads and songs in use or waiting to sync edits stay on this device.")
            }
            if let message = store.message { Text(message).foregroundStyle(.secondary) }
        } else { ProgressView("Checking storage…") }
    }

    @ViewBuilder private var actions: some View {
        Button("Open offline music", action: open).listeningSecondary()
        Button("Clear playback cache") { confirm = true }.disabled(store.busy || !store.songs.contains(where: \.cached))
        if ambient.downloadedBytes > 0 {
            Button("Remove fireplace videos", role: .destructive) {
                for scene in AmbientScene.allCases { ambient.remove(scene) }
            }
        }
    }
}
#endif
