import SwiftUI
#if canImport(OtoHariPlayback)
import OtoHariPlayback
#endif

/// Up Next queue list supporting tap-to-jump playback from the wrist.
struct WatchQueueView: View {
    @ObservedObject var store: WatchSessionStore

    private var queue: [WatchQueueItem] { store.snapshot.queue }

    var body: some View {
        NavigationStack {
            Group {
                if queue.isEmpty {
                    emptyQueue
                } else {
                    List {
                        Section {
                            ForEach(queue) { item in
                                Button {
                                    store.jumpToQueueIndex(item.index)
                                } label: {
                                    HStack(spacing: 8) {
                                        if item.isCurrent {
                                            Image(systemName: store.snapshot.isPlaying ? "speaker.wave.2.fill" : "play.fill")
                                                .font(.caption)
                                                .foregroundStyle(WatchTheme.accent)
                                                .frame(width: 18)
                                        } else {
                                            Text("\(item.index + 1)")
                                                .font(.caption2.monospacedDigit())
                                                .foregroundStyle(WatchTheme.muted)
                                                .frame(width: 18)
                                        }

                                        VStack(alignment: .leading, spacing: 1) {
                                            Text(item.title)
                                                .font(.caption.weight(item.isCurrent ? .semibold : .regular))
                                                .foregroundStyle(item.isCurrent ? WatchTheme.accent : WatchTheme.text)
                                                .lineLimit(1)

                                            Text(item.artist)
                                                .font(.caption2)
                                                .foregroundStyle(WatchTheme.muted)
                                                .lineLimit(1)
                                        }
                                        Spacer(minLength: 0)
                                    }
                                    .padding(.vertical, 2)
                                }
                                .listRowBackground(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .fill(item.isCurrent ? WatchTheme.raised : WatchTheme.surface)
                                )
                                .accessibilityLabel(item.isCurrent ? "Current track: \(item.title)" : "Jump to \(item.title) by \(item.artist)")
                            }
                        } header: {
                            Text("Up Next")
                                .foregroundStyle(WatchTheme.muted)
                        } footer: {
                            if queue.count >= WatchPlaybackSnapshot.maxQueueItems {
                                Text("Showing up to \(WatchPlaybackSnapshot.maxQueueItems) upcoming tracks.")
                                    .foregroundStyle(WatchTheme.muted)
                            }
                        }
                    }
                    .scrollContentBackground(.hidden)
                }
            }
            .background(WatchTheme.canvas.ignoresSafeArea())
            .navigationTitle("Queue")
            #if os(watchOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    private var emptyQueue: some View {
        VStack(spacing: 10) {
            Image(systemName: "list.bullet")
                .font(.title3)
                .foregroundStyle(WatchTheme.accent)

            Text("Queue Empty")
                .font(.headline)
                .foregroundStyle(WatchTheme.text)

            Text("Start a mix on iPhone or tap Sync.")
                .font(.caption2)
                .foregroundStyle(WatchTheme.muted)
                .multilineTextAlignment(.center)

            Button {
                store.requestSync()
            } label: {
                Label("Sync Queue", systemImage: "arrow.clockwise")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(WatchTheme.onAccent)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(WatchTheme.accent, in: Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
