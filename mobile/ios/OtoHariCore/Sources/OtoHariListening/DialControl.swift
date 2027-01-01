#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

#if os(iOS)
import UIKit
#endif

struct PlayerControlColors: Equatable {
    let face, indicator: Color
}

extension PlayerTile {
    func controlColors(_ colors: ListeningColors) -> PlayerControlColors? {
        let mode = appearance.controlColorMode
        guard mode == "custom" || mode == "theme" else { return nil }
        func resolve(_ hex: String?, _ fallback: Color) -> Color {
            guard mode == "custom", let hex, hex.utf8.count == 7, hex.hasPrefix("#"),
                  let value = Int(hex.dropFirst(), radix: 16) else { return fallback }
            return ListeningColors.rgb(value)
        }
        return PlayerControlColors(face: resolve(appearance.controlFaceColor, colors.text),
                                   indicator: resolve(appearance.controlIndicatorColor, colors.canvas))
    }
}

struct DialFace: View {
    @Environment(\.classicWalnut) private var classicWalnut
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile
    let fraction: Double
    let caption: String

    var body: some View {
        if classicWalnut != nil && tile.field == .volume && tile.knobStyle == nil && tile.controlColors(colors) == nil {
            ClassicVolume(tile: tile, fraction: fraction, caption: caption)
        } else { standard }
    }

    private var standard: some View {
        GeometryReader { area in
            let available = min(area.size.width, area.size.height)
            let d = tile.appearance.iconMode == "fill" ? available : min(CGFloat(tile.diameter), available)
            let lines = caption.components(separatedBy: " / ")
            let controls = tile.controlColors(colors)
            let indicator = controls?.indicator ?? colors.accent
            let ticks = tile.knobStyle == "listening-room"
            let level = min(1, max(0, fraction))
            let ring: CGFloat = ticks ? 0.85 : 0.93
            let stroke = StrokeStyle(lineWidth: d * 0.0325, lineCap: .round)
            ZStack {
                if let controls {
                    Circle().fill(controls.face)
                } else {
                    Circle().fill(LinearGradient(colors: [colors.surface, colors.canvas, colors.surface],
                                                 startPoint: .topLeading, endPoint: .bottomTrailing))
                        .overlay { Circle().stroke(.white.opacity(0.16), lineWidth: 1) }
                        .scaleEffect(ring - 0.09)
                }
                Circle().trim(from: 0, to: 0.75)
                    .stroke(indicator.opacity(0.23), style: stroke)
                    .scaleEffect(ring).rotationEffect(.degrees(135))
                Circle().trim(from: 0, to: CGFloat(level * 0.75))
                    .stroke(indicator, style: stroke)
                    .scaleEffect(ring).rotationEffect(.degrees(135))
                if ticks {
                    ForEach(0...10, id: \.self) { index in
                        Circle().fill(indicator.opacity(Double(index) <= level * 10 ? 1 : 0.35))
                            .frame(width: d * 0.028, height: d * 0.028).offset(y: -d * 0.485)
                            .rotationEffect(.degrees(-135 + 27 * Double(index)))
                    }
                }
                Capsule().fill(indicator).frame(width: d * 0.035, height: d * 0.09)
                    .offset(y: -(ring - 0.175) * d / 2).rotationEffect(.degrees(-135 + level * 270))
                if !tile.knobOnly && d >= 32 {
                    VStack(spacing: 1) {
                        if d >= 80 && lines.count < 3 {
                            Text(tile.field == .volume ? "VOL" : "SEEK")
                                .font(.system(size: 10, weight: .medium)).foregroundStyle(controls?.indicator ?? colors.muted)
                        }
                        let size = min(21, max(8, d * (lines.count > 1 ? 0.135 : 0.18)))
                        ForEach(lines.indices, id: \.self) { index in
                            Text(lines[index]).font(.system(size: size, weight: .bold))
                                .monospacedDigit().lineLimit(1).minimumScaleFactor(0.6).foregroundStyle(indicator)
                        }
                    }.frame(width: d * 0.57)
                }
            }.frame(width: d, height: d)
                .position(x: area.size.width / 2, y: area.size.height / 2)
        }
    }
}

#if os(iOS)
// Keep the system slider's tracking, focus and accessibility. Both sides
// of the volume rail use the face color, unlike elapsed progress on a seek bar.
private struct ColoredGainSlider: UIViewRepresentable {
    @Binding var value: Double
    let colors: PlayerControlColors

    @MainActor final class Coordinator: NSObject {
        var value: Binding<Double>
        var rendered: PlayerControlColors?

        init(_ value: Binding<Double>) { self.value = value }

        @objc func changed(_ sender: UISlider) {
            value.wrappedValue = Double(sender.value.rounded())
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator($value) }

    func makeUIView(context: Context) -> UISlider {
        let slider = UISlider(frame: .zero)
        slider.maximumValue = 100
        slider.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        slider.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .valueChanged)
        return slider
    }

    func updateUIView(_ slider: UISlider, context: Context) {
        context.coordinator.value = $value
        if !slider.isTracking { slider.value = Float(value) }
        guard context.coordinator.rendered != colors else { return }
        context.coordinator.rendered = colors
        let face = UIColor(colors.face)
        slider.minimumTrackTintColor = face
        slider.maximumTrackTintColor = face
        let image = UIGraphicsImageRenderer(size: CGSize(width: 18, height: 18)).image { renderer in
            let rect = CGRect(x: 0, y: 0, width: 18, height: 18)
            renderer.cgContext.setFillColor(face.cgColor)
            renderer.cgContext.fillEllipse(in: rect)
            renderer.cgContext.setFillColor(UIColor(colors.indicator).cgColor)
            renderer.cgContext.fillEllipse(in: rect.insetBy(dx: 2, dy: 2))
        }
        slider.setThumbImage(image, for: .normal)
        slider.setThumbImage(image, for: .highlighted)
    }
}

struct PlayerGainSlider: View {
    @ObservedObject var player: LibraryPlayer
    var tile: PlayerTile? = nil
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    var body: some View {
        let amount = String(player.volume) + "%"
        let volume = Binding(get: { Double(player.volume) }, set: { player.setVolume(Int($0.rounded())) })
        HStack {
            Group {
                if let controls = tile?.controlColors(colors) {
                    ColoredGainSlider(value: volume, colors: controls).frame(height: 44)
                } else {
                    Slider(value: volume, in: 0...100, step: 1)
                }
            }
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
                } else if let tile, tile.appearance.controlColorMode != nil {
                    Rail(style: .standard, progress: Double(player.volume) / 100, buffered: 0, peaks: [], animate: false, tile: tile)
                } else {
                    Text("Player volume  ·  " + amount).monospacedDigit()
                }
            }
            .accessibilityLabel("Player volume").accessibilityValue(amount)
            .fullScreenCover(isPresented: $open) { VolumePicker(player: player, tile: tile) }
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
            PlayerGainSlider(player: player, tile: tile)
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
            TelevisionSeek(player: player, style: .standard, peaks: [], tile: tile)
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
                        // A 270-degree sweep has eighteen 15-degree detents.
                        let notch = (turn.value * 18).rounded()
                        turn.turn(x: Double(event.location.x - target / 2), y: Double(event.location.y - target / 2))
                        if (turn.value * 18).rounded() != notch { playerPulse(tile) }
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
    let tile: PlayerTile?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 42) {
            Text("Player volume").font(.title).foregroundStyle(.tint)
            Text(String(player.volume) + "%").font(.largeTitle.monospacedDigit())
            Rail(style: .standard, progress: Double(player.volume) / 100, buffered: 0, peaks: [], animate: false, tile: tile)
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
