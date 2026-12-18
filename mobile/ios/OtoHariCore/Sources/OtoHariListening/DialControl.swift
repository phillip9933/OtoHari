#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct DialFace: View {
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile
    let fraction: Double
    let caption: String

    var body: some View {
        GeometryReader { area in
            let available = min(area.size.width, area.size.height)
            let d = tile.appearance.iconMode == "fill" ? available : min(CGFloat(tile.diameter), available)
            let lines = caption.components(separatedBy: " / ")
            let ticks = tile.knobStyle == "listening-room"
            let level = min(1, max(0, fraction))
            let ring: CGFloat = ticks ? 0.85 : 0.93
            let stroke = StrokeStyle(lineWidth: d * 0.0325, lineCap: .round)
            ZStack {
                Circle().fill(LinearGradient(colors: [colors.surface, colors.canvas, colors.surface],
                                             startPoint: .topLeading, endPoint: .bottomTrailing))
                    .overlay { Circle().stroke(.white.opacity(0.16), lineWidth: 1) }
                    .scaleEffect(ring - 0.09)
                Circle().trim(from: 0, to: 0.75)
                    .stroke(colors.accent.opacity(0.23), style: stroke)
                    .scaleEffect(ring).rotationEffect(.degrees(135))
                Circle().trim(from: 0, to: CGFloat(level * 0.75))
                    .stroke(colors.accent, style: stroke)
                    .scaleEffect(ring).rotationEffect(.degrees(135))
                if ticks {
                    ForEach(0...10, id: \.self) { index in
                        Circle().fill(colors.accent.opacity(Double(index) <= level * 10 ? 1 : 0.35))
                            .frame(width: d * 0.028, height: d * 0.028).offset(y: -d * 0.485)
                            .rotationEffect(.degrees(-135 + 27 * Double(index)))
                    }
                }
                Capsule().fill(colors.accent).frame(width: d * 0.035, height: d * 0.09)
                    .offset(y: -(ring - 0.175) * d / 2).rotationEffect(.degrees(-135 + level * 270))
                if !tile.knobOnly && d >= 32 {
                    VStack(spacing: 1) {
                        if d >= 80 && lines.count < 3 {
                            Text(tile.field == .volume ? "VOL" : "SEEK")
                                .font(.system(size: 10, weight: .medium)).foregroundStyle(colors.muted)
                        }
                        let size = min(21, max(8, d * (lines.count > 1 ? 0.135 : 0.18)))
                        ForEach(lines.indices, id: \.self) { index in
                            Text(lines[index]).font(.system(size: size, weight: .bold))
                                .monospacedDigit().lineLimit(1).minimumScaleFactor(0.6).foregroundStyle(colors.accent)
                        }
                    }.frame(width: d * 0.57)
                }
            }.frame(width: d, height: d)
                .position(x: area.size.width / 2, y: area.size.height / 2)
        }
    }
}

#if os(iOS)
struct PlayerGainSlider: View {
    @ObservedObject var player: LibraryPlayer
    @Environment(\.appLanguage) private var language

    var body: some View {
        let amount = String(player.volume) + "%"
        HStack {
            Slider(value: Binding(get: { Double(player.volume) },
                                  set: { player.setVolume(Int($0.rounded())) }), in: 0...100, step: 1)
                .accessibilityLabel(Text(language[.volume])).accessibilityValue(amount)
                .preserveVerticalScroll()
            Text(amount).monospacedDigit().foregroundStyle(.tint).lineLimit(1)
        }
    }
}
#endif

struct PlayerVolume: View {
    @ObservedObject var player: LibraryPlayer
    var tile: PlayerTile? = nil
    @State private var open = false

    var body: some View {
        #if os(tvOS)
        let amount = String(player.volume) + "%"
        if !player.adjustableVolume {
            Text("Use receiver volume").foregroundStyle(.secondary).font(.caption)
        } else {
            Button {
                open = true
            } label: {
                if let tile, tile.rotary == true {
                    DialFace(tile: tile, fraction: Double(player.volume) / 100, caption: amount)
                        .padding(6)
                } else {
                    Text("Player volume  ·  " + amount).monospacedDigit()
                }
            }
            .accessibilityLabel("Player volume").accessibilityValue(amount)
            .fullScreenCover(isPresented: $open) { VolumePicker(player: player) }
        }
        #else
        if player.volumePolicy.receiver {
            // AirPlay volume is writable only through system controls. Compact
            // and rotary tiles open a full-width slider rather than changing app gain.
            let compact = AudioOutput(player: player, compact: true, volumeShortcut: true)
            if tile?.rotary == true {
                compact
            } else {
                ViewThatFits(in: .horizontal) {
                    SystemVolumeSlider().frame(minWidth: 140, maxWidth: .infinity, minHeight: 44, maxHeight: 44)
                        .preserveVerticalScroll()
                    compact
                }
            }
        } else if let tile, tile.rotary == true {
            TouchDial(player: player, tile: tile)
        } else {
            PlayerGainSlider(player: player)
        }
        #endif
    }
}

struct SeekDial: View {
    @ObservedObject var player: LibraryPlayer
    let tile: PlayerTile

    var body: some View {
        if player.canSeek && player.duration > 0 && player.duration <= 604800 {
            #if os(tvOS)
            TelevisionSeek(player: player, style: .standard, peaks: [], rotary: tile)
            #else
            TouchDial(player: player, tile: tile).id(player.occurrence)
            #endif
        } else {
            DialFace(tile: tile, fraction: player.progress, caption: "–:––")
                .accessibilityElement().accessibilityLabel("Seeking unavailable")
        }
    }
}

#if os(iOS)
private struct TouchDial: View {
    @ObservedObject var player: LibraryPlayer
    let tile: PlayerTile
    @State private var dial: Dial?
    @GestureState private var touching = false
    private var live: Bool { tile.field == .volume }
    private var fraction: Double { live ? Double(player.volume) / 100 : player.progress }

    private func adjust(_ delta: Int, token: UUID) {
        if live { player.setVolume(min(100, max(0, player.volume + delta))) }
        else if player.occurrence == token && player.canSeek { player.seek(by: Double(delta * 5)) }
    }

    var body: some View {
        let token = player.occurrence
        let value = dial?.value ?? fraction
        let caption = live ? String(Int((value * 100).rounded())) + "%" :
            tile.timeline.stamp(position: player.duration * value, length: player.duration)
        GeometryReader { area in
            let center = CGPoint(x: area.size.width / 2, y: area.size.height / 2)
            let available = min(area.size.width, area.size.height)
            let target = tile.appearance.iconMode == "fill" ? available : min(max(48, CGFloat(tile.diameter)), available)
            DialFace(tile: tile, fraction: value, caption: caption)
                .frame(width: target, height: target)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .updating($touching) { _, state, _ in state = true }
                    .onChanged { event in
                        guard live || token == player.occurrence else { return }
                        var turn = dial ?? Dial(fraction)
                        turn.turn(x: Double(event.location.x - target / 2), y: Double(event.location.y - target / 2))
                        dial = turn
                        if live { player.setVolume(Int((turn.value * 100).rounded())) }
                    }
                    .onEnded { _ in
                        defer { dial = nil }
                        guard !live, let dial, abs(dial.start - dial.value) > 0.00001,
                              player.canSeek, token == player.occurrence, player.duration > 0 else { return }
                        player.seek(to: min(player.duration - 0.001, dial.value * player.duration), for: token)
                    })
                .onChange(of: touching) { if !$0 { dial = nil } }
                .preserveVerticalScroll()
                .position(center)
        }
        .accessibilityElement().accessibilityLabel(tile.field.title).accessibilityValue(caption.isEmpty ? player.elapsed : caption)
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: adjust(1, token: token)
            case .decrement: adjust(-1, token: token)
            @unknown default: break
            }
        }
    }
}
#else
private struct VolumePicker: View {
    @ObservedObject var player: LibraryPlayer
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 42) {
            Text("Player volume").font(.title).foregroundStyle(.tint)
            Text(String(player.volume) + "%").font(.largeTitle.monospacedDigit())
            Rail(style: .standard, progress: Double(player.volume) / 100, buffered: 0, peaks: [], animate: false)
            Text("← / →  1%        ↓ / ↑  5%").foregroundStyle(.secondary)
            Button("Done") { dismiss() }
                .onMoveCommand { direction in
                    let delta: Int
                    switch direction {
                    case .left: delta = -1
                    case .right: delta = 1
                    case .up: delta = 5
                    case .down: delta = -5
                    default: return
                    }
                    player.setVolume(min(100, max(0, player.volume + delta)))
                }
        }
        .frame(maxWidth: 960)
        .onExitCommand { dismiss() }
        .onPlayPauseCommand { player.playPausePressed() }
    }
}
#endif
#endif
