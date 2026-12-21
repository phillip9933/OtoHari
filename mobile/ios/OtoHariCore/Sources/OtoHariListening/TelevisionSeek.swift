#if os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TelevisionSeek: View {
    @ObservedObject var player: LibraryPlayer
    let style: SeekStyle
    let peaks: [Float]
    var partial: Bool = false
    var tile: PlayerTile? = nil
    @FocusState private var focused: Bool
    @State private var preview: SeekPreview?

    var body: some View {
        Button {
            preview = SeekPreview(id: player.occurrence, start: player.position, length: player.duration)
        } label: {
            if let rotary = tile, rotary.rotary == true {
                DialFace(tile: rotary, fraction: player.progress,
                         caption: rotary.timeline.stamp(position: player.position, length: player.duration))
                    .padding(6)
            } else {
                HStack(spacing: 16) {
                    Text("Seek").font(.caption)
                    Rail(style: style, progress: player.progress, buffered: player.bufferedProgress, peaks: peaks,
                         animate: player.playing && preview == nil, partial: partial, overrideTint: focused ? .black : nil, tile: tile)
                }
            }
        }
        .buttonStyle(.automatic)
        .accessibilityLabel("Seek")
        .focused($focused)
        .accessibilityValue(player.elapsed)
        .fullScreenCover(item: $preview) { value in
            PositionPicker(player: player, preview: value, style: style, peaks: peaks, tile: tile)
        }
    }
}

private struct PositionPicker: View {
    @ObservedObject var player: LibraryPlayer
    let preview: SeekPreview
    let tile: PlayerTile?
    let style: SeekStyle
    let peaks: [Float]
    @State private var target: Double
    @Environment(\.dismiss) private var dismiss

    init(player: LibraryPlayer, preview: SeekPreview, style: SeekStyle, peaks: [Float], tile: PlayerTile?) {
        self.tile = tile
        self.peaks = peaks
        self.style = style
        self.player = player
        self.preview = preview
        _target = State(initialValue: preview.initial)
    }

    private func clock(_ time: Double) -> String {
        String(format: "%d:%02d", Int(time) / 60, Int(time) % 60)
    }

    var body: some View {
        VStack(spacing: 42) {
            Text(player.current?.title ?? "Choose a position").font(.title).lineLimit(1).foregroundStyle(.tint)
            Text(clock(target) + " / " + clock(preview.length)).monospacedDigit()
            Rail(style: style, progress: target / preview.length, buffered: player.bufferedProgress, peaks: peaks, animate: false, tile: tile)
            Text("← / →  5 seconds        ↓ / ↑  30 seconds").foregroundStyle(.secondary)
            Button("Select to seek") {
                if let value = preview.commit(target, current: player.occurrence, length: player.duration) {
                    player.seek(to: value, for: preview.id)
                }
                dismiss()
            }
            .onMoveCommand { direction in
                switch direction {
                case .left: target = preview.move(target, forward: false, large: false)
                case .right: target = preview.move(target, forward: true, large: false)
                case .up: target = preview.move(target, forward: true, large: true)
                case .down: target = preview.move(target, forward: false, large: true)
                default: break
                }
            }
            Text("Back to cancel").font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: 960)
        .onChange(of: player.occurrence) { _ in dismiss() }
        .onChange(of: player.canSeek) { allowed in if !allowed { dismiss() } }
        .onExitCommand { dismiss() }
        .onPlayPauseCommand { player.playPausePressed() }
    }
}
#endif
