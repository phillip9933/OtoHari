import SwiftUI
#if canImport(OtoHariPlayback)
import OtoHariPlayback
#endif

/// Primary wrist Now Playing surface with transport, Favorite, 1–5 Star Rating, and Radio/DJ controls.
struct WatchNowPlayingView: View {
    @ObservedObject var store: WatchSessionStore
    @State private var showRatingSheet = false
    @State private var showMixSheet = false

    private var snapshot: WatchPlaybackSnapshot { store.snapshot }

    var body: some View {
        NavigationStack {
            Group {
                if snapshot.hasTrack {
                    TimelineView(.periodic(from: .now, by: snapshot.isPlaying ? 1.0 : 30.0)) { timeline in
                        nowPlayingBody(at: timeline.date)
                    }
                } else {
                    emptyState
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(WatchTheme.canvas.ignoresSafeArea())
            .navigationTitle("OtoHari")
            #if os(watchOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
        .sheet(isPresented: $showRatingSheet) {
            WatchRatingPickerSheet(
                title: snapshot.title,
                currentRating: snapshot.rating,
                onSelect: { stars in
                    store.setRating(stars)
                    showRatingSheet = false
                }
            )
        }
        .sheet(isPresented: $showMixSheet) {
            WatchQuickMixSheet(
                activeGuestDJ: snapshot.guestDJMode,
                onStartRadio: {
                    store.startTrackRadio()
                    showMixSheet = false
                },
                onSelectGuestDJ: { mode in
                    store.setGuestDJ(mode)
                    showMixSheet = false
                }
            )
        }
    }

    @ViewBuilder
    private func nowPlayingBody(at date: Date) -> some View {
        let elapsed = snapshot.projectedPosition(at: date)
        let progress = snapshot.progress(at: date)

        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                headerRow

                VStack(alignment: .leading, spacing: 2) {
                    Text(snapshot.title)
                        .font(.headline)
                        .foregroundStyle(WatchTheme.text)
                        .lineLimit(2)

                    Text(snapshot.artist)
                        .font(.caption)
                        .foregroundStyle(WatchTheme.muted)
                        .lineLimit(1)
                }

                VStack(spacing: 3) {
                    ProgressView(value: progress, total: 1.0)
                        .tint(WatchTheme.accent)

                    HStack {
                        Text(WatchTheme.formatClock(elapsed))
                        Spacer()
                        Text(WatchTheme.formatClock(snapshot.duration))
                    }
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(WatchTheme.muted)
                }

                transportRow

                quickActionsRow

                if let message = store.statusMessage {
                    Text(message)
                        .font(.caption2)
                        .foregroundStyle(WatchTheme.muted)
                        .lineLimit(2)
                        .frame(maxWidth: .infinity, alignment: .center)
                }
            }
            .padding(.horizontal, 6)
            .padding(.bottom, 8)
        }
    }

    private var headerRow: some View {
        HStack(spacing: 8) {
            ZStack {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(WatchTheme.raised)
                    .frame(width: 34, height: 34)
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(WatchTheme.line.opacity(0.6), lineWidth: 1)
                    )

                Image(systemName: snapshot.isPlaying ? "waveform" : "music.note")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(WatchTheme.accent)
            }

            VStack(alignment: .leading, spacing: 1) {
                if !snapshot.album.isEmpty {
                    Text(snapshot.album)
                        .font(.caption2)
                        .foregroundStyle(WatchTheme.muted)
                        .lineLimit(1)
                }

                HStack(spacing: 4) {
                    Circle()
                        .fill(store.isReachable ? WatchTheme.accent : WatchTheme.line)
                        .frame(width: 6, height: 6)

                    Text(snapshot.guestDJMode != "off"
                         ? WatchGuestDJOption.title(for: snapshot.guestDJMode)
                         : (store.isReachable ? "iPhone Connected" : "Standby"))
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(snapshot.guestDJMode != "off" ? WatchTheme.accent : WatchTheme.muted)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 0)
        }
    }

    private var transportRow: some View {
        HStack(spacing: 10) {
            Button {
                store.previousTrack()
            } label: {
                Image(systemName: "backward.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 36)
                    .background(WatchTheme.surface, in: Circle())
                    .foregroundStyle(snapshot.canPrevious ? WatchTheme.text : WatchTheme.line)
            }
            .buttonStyle(.plain)
            .disabled(!snapshot.canPrevious)
            .accessibilityLabel("Previous track")

            Button {
                store.togglePlayPause()
            } label: {
                Image(systemName: snapshot.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 18, weight: .bold))
                    .frame(width: 48, height: 42)
                    .background(WatchTheme.accent, in: Capsule())
                    .foregroundStyle(WatchTheme.onAccent)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(snapshot.isPlaying ? "Pause" : "Play")

            Button {
                store.nextTrack()
            } label: {
                Image(systemName: "forward.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 36)
                    .background(WatchTheme.surface, in: Circle())
                    .foregroundStyle(snapshot.canNext ? WatchTheme.text : WatchTheme.line)
            }
            .buttonStyle(.plain)
            .disabled(!snapshot.canNext)
            .accessibilityLabel("Next track")
        }
    }

    private var quickActionsRow: some View {
        HStack(spacing: 8) {
            Button {
                store.toggleFavorite()
            } label: {
                Image(systemName: snapshot.isFavorite ? "heart.fill" : "heart")
                    .font(.system(size: 14, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 32)
                    .background(snapshot.isFavorite ? WatchTheme.raised : WatchTheme.surface, in: Capsule())
                    .foregroundStyle(snapshot.isFavorite ? WatchTheme.accent : WatchTheme.text)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(snapshot.isFavorite ? "Remove favorite" : "Favorite track")

            Button {
                showRatingSheet = true
            } label: {
                HStack(spacing: 3) {
                    Image(systemName: snapshot.rating > 0 ? "star.fill" : "star")
                        .font(.system(size: 13, weight: .semibold))
                    if snapshot.rating > 0 {
                        Text("\(snapshot.rating)")
                            .font(.caption2.weight(.bold))
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 32)
                .background(snapshot.rating > 0 ? WatchTheme.raised : WatchTheme.surface, in: Capsule())
                .foregroundStyle(snapshot.rating > 0 ? WatchTheme.accent : WatchTheme.text)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(snapshot.rating > 0 ? "Rated \(snapshot.rating) stars" : "Rate track")

            Button {
                showMixSheet = true
            } label: {
                Image(systemName: snapshot.guestDJMode != "off" ? "sparkles" : "dot.radiowaves.left.and.right")
                    .font(.system(size: 14, weight: .semibold))
                    .frame(maxWidth: .infinity, minHeight: 32)
                    .background(snapshot.guestDJMode != "off" ? WatchTheme.raised : WatchTheme.surface, in: Capsule())
                    .foregroundStyle(snapshot.guestDJMode != "off" ? WatchTheme.accent : WatchTheme.text)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Radio and Queue Mix")
        }
    }

    private var emptyState: some View {
        VStack(spacing: 10) {
            Image(systemName: "music.note")
                .font(.title2)
                .foregroundStyle(WatchTheme.accent)

            Text("Nothing Playing")
                .font(.headline)
                .foregroundStyle(WatchTheme.text)

            Text(store.statusMessage ?? "Play music on your iPhone or start Offline Picks.")
                .font(.caption2)
                .foregroundStyle(WatchTheme.muted)
                .multilineTextAlignment(.center)

            Button {
                store.requestSync()
            } label: {
                Label("Sync", systemImage: "arrow.clockwise")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(WatchTheme.onAccent)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                    .background(WatchTheme.accent, in: Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding()
    }
}

private struct WatchRatingPickerSheet: View {
    let title: String
    let currentRating: Int
    let onSelect: (Int) -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: 6) {
                Text("Rate Track")
                    .font(.headline)
                    .foregroundStyle(WatchTheme.text)

                Text(title)
                    .font(.caption2)
                    .foregroundStyle(WatchTheme.muted)
                    .lineLimit(1)

                ForEach((1...5).reversed(), id: \.self) { stars in
                    Button {
                        onSelect(stars)
                    } label: {
                        HStack {
                            Text(String(repeating: "★", count: stars) + String(repeating: "☆", count: 5 - stars))
                                .font(.caption)
                                .foregroundStyle(currentRating == stars ? WatchTheme.onAccent : WatchTheme.accent)
                            Spacer()
                            if currentRating == stars {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(WatchTheme.onAccent)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(
                            currentRating == stars ? WatchTheme.accent : WatchTheme.surface,
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                        )
                    }
                    .buttonStyle(.plain)
                }

                if currentRating > 0 {
                    Button(role: .destructive) {
                        onSelect(0)
                    } label: {
                        Text("Clear Rating")
                            .font(.caption)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 6)
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(.horizontal, 6)
        }
        .background(WatchTheme.canvas.ignoresSafeArea())
    }
}

private struct WatchQuickMixSheet: View {
    let activeGuestDJ: String
    let onStartRadio: () -> Void
    let onSelectGuestDJ: (String) -> Void

    var body: some View {
        List {
            Section("Radio") {
                Button {
                    onStartRadio()
                } label: {
                    Label("Start Track Radio", systemImage: "dot.radiowaves.left.and.right")
                        .foregroundStyle(WatchTheme.accent)
                }
            }

            Section("Queue Mix") {
                ForEach(WatchGuestDJOption.all) { option in
                    Button {
                        onSelectGuestDJ(option.id)
                    } label: {
                        HStack {
                            Label(option.title, systemImage: option.systemImage)
                                .foregroundStyle(activeGuestDJ == option.id ? WatchTheme.accent : WatchTheme.text)
                            Spacer()
                            if activeGuestDJ == option.id {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(WatchTheme.accent)
                            }
                        }
                    }
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(WatchTheme.canvas.ignoresSafeArea())
    }
}
