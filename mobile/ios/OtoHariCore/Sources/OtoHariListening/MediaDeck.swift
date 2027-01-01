#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

extension Visualizer {
    static let spinCDKey = "otohari.player.spin-cd"
}

private struct DiscPrint: View {
    let title: String
    let artist: String
    let diameter: CGFloat

    var body: some View {
        let d = diameter
        let ink = ListeningColors.rgb(0x232632)
        let silver = [0xb7bdcf, 0xf9f6e9, 0xd8ebe8, 0xf2e8ee, 0xadb7cb].map(ListeningColors.rgb)
        ZStack {
            LinearGradient(colors: silver, startPoint: .topLeading, endPoint: .bottomTrailing)
            ForEach([CGFloat(0.32), 0.348, 0.902, 0.928], id: \.self) { ratio in
                Circle().stroke(ink.opacity(0.55), lineWidth: d * 0.002)
                    .frame(width: d * ratio, height: d * ratio)
            }
            Text("S T E R E O").font(.system(size: d * 0.042, weight: .bold)).offset(y: -d * 0.244)
            VStack(spacing: 0) {
                Text(title).font(.system(size: d * 0.06, weight: .bold))
                Text(artist).font(.system(size: d * 0.042))
            }.lineLimit(1).frame(width: d * 0.6).offset(y: d * 0.248)
        }.foregroundStyle(ink).frame(width: d, height: d)
    }
}

/// Keep the hardware, label and glass clear of the listener's finish.
private struct DeckPaint: View {
    let asset: String
    let color: Color
    let lightPrint: Bool

    var body: some View {
        let top = lightPrint ? Color.black : Color.white
        color.overlay {
            LinearGradient(stops: [
                .init(color: top.opacity(0.48), location: 0),
                .init(color: top.opacity(0.43), location: 0.11),
                .init(color: .clear, location: 0.24),
                .init(color: .black.opacity(0.28), location: 0.68),
                .init(color: .white.opacity(0.12), location: 0.82),
                .init(color: .black.opacity(0.32), location: 1)
            ], startPoint: .top, endPoint: .bottom)
        }.mask(hardwareLayer(asset).resizable())
    }
}

private struct DeckKeys: EnvironmentKey {
    static let defaultValue = true
}

extension EnvironmentValues {
    var showsDeckKeys: Bool {
        get { self[DeckKeys.self] }
        set { self[DeckKeys.self] = newValue }
    }
}

// The cassette and CD plates have key wells baked in starting at y=825/1000.
// Crop before rotation, keeping the reels and disc aligned when a layout supplies its own transport.
private struct DeckPlate: Shape {
    let showKeys: Bool
    func path(in rect: CGRect) -> Path {
        guard !showKeys else { return Path(rect) }
        let visible = CGRect(origin: rect.origin, size: CGSize(width: rect.width, height: rect.height * 0.82))
        return Path(roundedRect: visible, cornerRadius: rect.width * 0.055)
    }
}

struct EmbeddedTransport: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

private struct DeckArtworkKey: EnvironmentKey {
    static let defaultValue: PlayerTile? = nil
}
extension EnvironmentValues {
    var deckArtwork: PlayerTile? {
        get { self[DeckArtworkKey.self] }
        set { self[DeckArtworkKey.self] = newValue }
    }
}

@MainActor
struct MediaDeck: ViewModifier {
    @Environment(\.previewTrack) private var sample
    @Environment(\.showsDeckKeys) private var showKeys
    let player: LibraryPlayer?
    let mode: Visualizer
    let interactive: Bool
    let animate: Bool
    let layout: GridArtwork?
    var primary = false
    @AppStorage(Visualizer.spinCDKey) private var spinCD = true
    @State private var motion = DeckMotion()

    private var progress: Double {
        guard let player else { return 0.38 }
        return player.duration > 0 ? player.position / player.duration : 0
    }
    private var moving: Bool { animate && player?.rendering == true && player?.failed == false && (mode.cassette || (layout?.spin ?? spinCD)) }
    private var portable: Bool { mode.cassette && (layout?.vertical ?? (mode == .portable)) }
    private var plate: some View {
        let asset = mode.rawValue.replacingOccurrences(of: ".", with: "_")
        let image = FinishImage(asset)
        return image.overlay {
            let light = mode == .portable || mode == .portableCD
            let housing = asset + "_housing"
            if let hex = layout?.deckColor, let value = Int(hex.dropFirst(), radix: 16) {
                DeckPaint(asset: housing, color: ListeningColors.rgb(value), lightPrint: light)
            } else if let tint = layout?.tint {
                DeckPaint(asset: housing, color: ListeningColors.rgb(tint), lightPrint: light).opacity(0.4)
            } else if layout?.finish == "theme" {
                DeckPaint(asset: housing, color: .accentColor, lightPrint: light).opacity(0.4)
            }
            if mode.cassette, let hex = layout?.tapeColor, let value = Int(hex.dropFirst(), radix: 16) {
                DeckPaint(asset: "tape_shell", color: ListeningColors.rgb(value), lightPrint: false)
            }
        }.clipShape(DeckPlate(showKeys: showKeys))
            .shadow(color: .black.opacity(showKeys ? 0 : 0.32), radius: 6, y: 3)
    }

    func body(content: Content) -> some View {
        Group {
            if mode.cassette {
                label(content)
                    .scaleEffect(0.12, anchor: UnitPoint(x: 0.122 / 0.88, y: 0.176 / 0.88))
                    .background { plate }
                    .overlay { tapeWindow }
                    .rotationEffect(.degrees(portable ? -90 : 0))
            } else {
                label(content).clipShape(Circle())
                    .rotationEffect(.degrees(motion.first))
                    .scaleEffect(0.71, anchor: UnitPoint(x: 0.5, y: 0.088 / 0.29))
                    .overlay { plate }
            }
        }
        .accessibilityHidden(true)
        .overlay {
            GeometryReader { geometry in
                let side = min(geometry.size.width, geometry.size.height)
                DeckTransport(player: player, vertical: portable, cd: mode.disc,
                              enabled: interactive && side >= 208, side: side, primary: primary && showKeys, showKeys: showKeys)
                    .frame(width: side, height: side)
                    .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
            }
        }
        .task(id: moving ? mode : .none) {
            guard moving else { return }
            var last = ProcessInfo.processInfo.systemUptime
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 33_333_333) } catch { return }
                let now = ProcessInfo.processInfo.systemUptime
                motion = motion.advance(now - last, tape: mode.cassette ? TapeWind(progress) : nil)
                last = now
            }
        }
    }

    @ViewBuilder private func label(_ content: Content) -> some View {
        if layout?.trackLabel == true {
            content.hidden().overlay {
                GeometryReader { geometry in
                    let d = min(geometry.size.width, geometry.size.height)
                    if mode.cassette {
                        Text("A").font(.system(size: d * 0.68, weight: .black))
                            .foregroundStyle(ListeningColors.rgb(0xfff4d7))
                            .frame(width: d, height: d).background(ListeningColors.rgb(0x221f1e))
                    } else {
                        DiscPrint(title: player?.current?.title ?? sample.track.title,
                                  artist: player?.current?.artistName ?? sample.track.artist, diameter: d)
                    }
                }
            }
        } else { content }
    }

    private var tapeWindow: some View {
        GeometryReader { geometry in
            let side = min(geometry.size.width, geometry.size.height)
            VStack(alignment: .leading, spacing: side * 0.014) {
                Text(player?.current?.title ?? sample.track.title).font(.system(size: side * 0.046, weight: .bold))
                Text(player?.current?.artistName ?? sample.track.artist).font(.system(size: side * 0.038))
            }
            .lineLimit(1).foregroundStyle(Color(red: 0.14, green: 0.12, blue: 0.1))
            .frame(width: side * 0.508, alignment: .leading)
            .position(x: side * 0.521, y: side * 0.233)
            Canvas { context, size in
                let scale = min(size.width, size.height) / 1000
                context.scaleBy(x: scale, y: scale)
                let wind = TapeWind(progress)
                let hub = context.resolve(hardwareLayer("tape_hub"))
                let pack = context.resolve(hardwareLayer("tape_wind"))
                let fixedContext = context
                func reel(_ x: CGFloat, _ radius: Double, _ angle: Double) {
                    var reel = fixedContext
                    reel.translateBy(x: x, y: 459)
                    let r = CGFloat(radius)
                    // The light falling on the tape pack stays still as its radius changes.
                    reel.draw(pack, in: CGRect(x: -r, y: -r, width: r * 2, height: r * 2))
                    reel.rotate(by: .degrees(angle))
                    reel.draw(hub, in: CGRect(x: -65, y: -65, width: 130, height: 130))
                }
                reel(293, wind.supply, motion.first)
                reel(707, wind.takeup, motion.second)
            }
        }
    }
}

@MainActor
private struct DeckTransport: View {
    @Environment(\.deckArtwork) private var artwork
    @Environment(\.appLanguage) private var language
    let player: LibraryPlayer?
    let vertical: Bool
    let cd: Bool
    let enabled: Bool
    let side: CGFloat
    let primary: Bool
    let showKeys: Bool
    @FocusState private var focused: Int?

    private var toggle: (String, String) {
        guard let player else { return (language[.play], "play.fill") }
        if player.radioStatus == .finding { return (language[.stopAutoplay], "stop.fill") }
        if player.failed { return (language[.retry], "arrow.clockwise") }
        return player.playing ? (language[.pause], "pause.fill") : (language[.play], "play.fill")
    }

    var body: some View {
        ZStack {
            #if os(iOS)
            if cd && enabled {
                Button(action: { player?.toggle() }) {
                    Color.clear.frame(width: side * 0.54, height: side * 0.54).contentShape(Circle())
                }.buttonStyle(.plain).accessibilityLabel(Text(toggle.0 + " · CD")).offset(y: side * -0.026)
            }
            #endif
            if showKeys {
                key(0, language[.previous], "backward.end.fill") { player?.previous() }
                key(1, toggle.0, toggle.1) { player?.toggle() }
                key(2, language[.next], "forward.end.fill") { player?.next() }
                    .disabled(!television && player?.canAdvanceFromControls == false)
                    .opacity(!television && player?.canAdvanceFromControls == false ? 0.45 : 1)
            }
        }.frame(width: side, height: side)
            .preference(key: EmbeddedTransport.self, value: enabled && primary)
            .task(id: enabled && primary) {
                guard television, enabled, primary else { return }
                await Task.yield()
                if !Task.isCancelled { focused = 1 }
            }
    }

    private func key(_ index: Int, _ name: String, _ symbol: String, action: @escaping () -> Void) -> some View {
        let offset = side * CGFloat(index - 1) * 0.23
        let width = side * 0.21, height = max(44, side * 0.15)
        let icon = Image(systemName: symbol).font(.system(size: side * 0.057, weight: .bold))
            .foregroundStyle(index == 1 ? Color.black : Color.white)
            .frame(width: vertical ? height : width, height: vertical ? width : height)
            .contentShape(Rectangle())
        return Group {
            if enabled {
                Button { playerPulse(artwork, style: .deck); action() } label: { icon }.buttonStyle(.plain)
                    .focused($focused, equals: index)
                    .overlay {
                        if focused == index { RoundedRectangle(cornerRadius: 12).stroke(.yellow, lineWidth: 4) }
                    }.accessibilityLabel(Text(name))
            } else { icon.accessibilityHidden(true) }
        }
        .offset(x: vertical ? side * 0.393 : offset, y: vertical ? offset : side * 0.393)
    }
}
#endif
