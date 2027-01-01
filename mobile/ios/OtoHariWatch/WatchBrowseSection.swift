#if os(watchOS)
import SwiftUI

/// Host sends on reachability only. Each button captures the displayed ticket, never a newer snapshot.
struct WatchBrowseSection: View {
    let browse: CompanionBrowse
    let send: (Data) -> Void
    var body: some View {
        if !browse.items.isEmpty {
            Section("From iPhone") {
                ForEach(browse.items.indices, id: \.self) { index in
                    let row = browse.items[index]
                    let label = row.kind == .album ? "Album" : row.kind == .playlist ? "Playlist" : "Smart playlist"
                    Button {
                        if let bytes = browse.command(at: index) { send(bytes) }
                    } label: {
                        Label {
                            VStack(alignment: .leading) {
                                Text(row.title).font(.caption.weight(.semibold)).lineLimit(2)
                                Text(label).font(.caption2).foregroundStyle(WatchTheme.muted)
                            }
                        } icon: {
                            Image(systemName: row.kind == .album ? "opticaldisc" : row.kind == .smart ? "sparkles" : "music.note.list")
                                .foregroundStyle(WatchTheme.accent)
                        }
                    }.accessibilityHint("Play on iPhone")
                    .listRowBackground(RoundedRectangle(cornerRadius: 10).fill(WatchTheme.surface))
                }
            }
        }
    }
}
#endif
