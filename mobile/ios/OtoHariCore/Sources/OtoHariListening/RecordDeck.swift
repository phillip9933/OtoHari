#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

extension RecordSpeed {
    static let preference = "otohari.player.record-speed"
}

/// Reuse the existing artwork view and its playback cache, including offline artwork.
struct CoverDisplay: ViewModifier {
    @ObservedObject var player: LibraryPlayer
    var expanded = true
    var interactive = true
    var visible = true
    var artwork: PlayerTile?
    var primary = false
    @AppStorage(Visualizer.preference) private var selected = Visualizer.none
    private var layout: GridArtwork? { selected.playbackMode == .none ? artwork?.artwork : nil }
    private var mode: Visualizer { layout?.mode(artwork?.playerFinish) ?? selected.playbackMode }
    @AppStorage(RecordSpeed.preference) private var speedKey = RecordSpeed.normal.key
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced

    @ViewBuilder func body(content: Content) -> some View {
        if expanded && (mode.cassette || mode.disc) {
            content.modifier(MediaDeck(player: player, mode: mode, interactive: interactive,
                                       animate: visible && phase == .active && !reduced, layout: layout, primary: primary))
        } else if expanded && mode.turntable {
            let progress = player.duration > 0 ? player.position / player.duration : 0
            let playing = player.rendering && !player.failed
            let label = content.clipShape(Circle())
                .modifier(PaperLabel(speed: (layout ?? GridArtwork()).effectiveSpeed(.restore(speedKey)),
                                     moving: visible && playing && !reduced && phase == .active))
            Group {
                if let layout, layout.classicWalnut {
                    ClassicTurntable(layout: layout, progress: progress, playing: playing) { label }
                } else {
                    label.modifier(VinylPrint(layout: layout))
                        .background { DeckSurface(mode: mode, playing: playing, layout: layout) }
                        .overlay { Pickup(progress: progress, layout: layout) }
                }
            }.accessibilityLabel(Text(mode.title))
        } else {
            content.overlay { if expanded && visible { PlayerVisual(player: player) } }
        }
    }
}

struct ArtworkSample: View {
    let tile: PlayerTile

    var body: some View {
        let mode = tile.artwork.mode(tile.playerFinish)
        let cover = LinearGradient(colors: [.indigo, .black, .teal], startPoint: .topLeading, endPoint: .bottomTrailing)
            .aspectRatio(1, contentMode: .fit).overlay { Image(systemName: "music.note").font(.title) }
        if tile.artwork.classicWalnut {
            ClassicTurntable(layout: tile.artwork, progress: 0.38, playing: false) { EvergreenSample() }
        } else if mode.turntable {
            cover.clipShape(Circle()).modifier(VinylPrint(layout: tile.artwork))
                .background { DeckSurface(mode: mode, playing: false, layout: tile.artwork) }.overlay { Pickup(progress: 0.38, layout: tile.artwork) }
        } else if mode.disc || mode.cassette {
            FinishImage("skin_sample").aspectRatio(1, contentMode: .fit)
                .modifier(MediaDeck(player: nil, mode: mode, interactive: false, animate: false, layout: tile.artwork))
        } else { cover }
    }
}

private extension GridArtwork {
    var roomDeck: Bool { deckDesign == "listening-room" }
}

private func grooves(_ ctx: GraphicsContext, room: Bool) {
    if room {
        let ink = ListeningColors.rgb(0x151718)
        let shade = Gradient(stops: [
            .init(color: .clear, location: 0.4), .init(color: ink.opacity(0.14), location: 0.48),
            .init(color: ink.opacity(0.38), location: 0.93), .init(color: ink, location: 1)
        ])
        ctx.fill(ring(spindle, 375), with: .radialGradient(shade, center: spindle, startRadius: 0, endRadius: 375))
        for i in 0..<21 {
            let radius = CGFloat(166 + i * 10)
            ctx.stroke(ring(spindle, radius), with: .color(ListeningColors.rgb(0x060805).opacity(0.4)), lineWidth: 3)
            ctx.stroke(ring(spindle, radius + 3), with: .color(ListeningColors.rgb(0x909988).opacity(0.22)), lineWidth: 1.5)
        }
        return
    }
    for i in 0..<52 {
        let gap = i % 11 == 0
        let ink = gap ? Color.black.opacity(0.20) : Color.white.opacity(0.075)
        ctx.stroke(ring(spindle, CGFloat(164 + 4 * i)), with: .color(ink), lineWidth: gap ? 4 : 1.4)
    }
}

struct VinylPrint: ViewModifier {
    let layout: GridArtwork?
    var studio = false
    private var full: Bool { layout?.fullRecord == true }
    func body(content: Content) -> some View {
        // Scale around the same spindle for a center label or a picture disc.
        let diameter: CGFloat = full ? 0.738 : studio ? 0.302 : 0.284
        let anchor = UnitPoint(x: (0.418 - diameter / 2) / (1 - diameter),
                               y: (0.515 - diameter / 2) / (1 - diameter))
        content.scaleEffect(diameter, anchor: anchor).overlay {
            if full {
                Canvas { context, size in
                    let scale = min(size.width, size.height) / 1000
                    context.scaleBy(x: scale, y: scale)
                    grooves(context, room: layout?.roomDeck == true)
                }
            }
        }
    }
}

struct PaperLabel: ViewModifier {
    let speed: RecordSpeed
    let moving: Bool
    @State private var angle = 0.0

    func body(content: Content) -> some View {
        content.rotationEffect(.degrees(angle))
            .task(id: moving ? speed.key : "off") {
                guard moving, speed.rpm > 0 else { return }
                var last = ProcessInfo.processInfo.systemUptime
                while !Task.isCancelled {
                    do { try await Task.sleep(nanoseconds: 33_333_333) } catch { return }
                    let now = ProcessInfo.processInfo.systemUptime
                    angle = speed.advance(angle, seconds: now - last)
                    last = now
                }
            }
    }
}

private let spindle = CGPoint(x: 418, y: 515)
private let pivot = CGPoint(x: 870, y: 166)
private let steel = Gradient(colors: [0x454749, 0xc7c8c7, 0xffffff, 0x797a78, 0x27282a].map(ListeningColors.rgb))

private func ring(_ center: CGPoint, _ radius: CGFloat) -> Path {
    Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: 2 * radius, height: 2 * radius))
}

private struct DeckSurface: View {
    let mode: Visualizer
    let playing: Bool
    let layout: GridArtwork?
    @Environment(\.listeningColors) private var colors

    private var finish: Gradient {
        switch layout?.finish {
        case "silver": return Gradient(colors: [0xe5ebed, 0xadb9be, 0x69767e].map(ListeningColors.rgb))
        case "cobalt": return Gradient(colors: [0x729acd, 0x4171a9, 0x1e3558].map(ListeningColors.rgb))
        case "berry": return Gradient(colors: [0xee6fa2, 0xca267a, 0x631242].map(ListeningColors.rgb))
        case "theme": return Gradient(colors: [colors.accent, colors.accent.opacity(0.58), colors.accent.opacity(0.24)])
        default: break
        }
        let stops: [Int]
        switch mode {
        case .walnut: stops = [0xa56d46, 0x79452d, 0x422114]
        case .ivory: stops = [0xf4ebd9, 0xdbd0b9, 0xa69e91]
        default: stops = [0x424953, 0x212733, 0x0e1117]
        }
        return Gradient(colors: stops.map(ListeningColors.rgb))
    }

    var body: some View {
        Canvas { ctx, size in
            let scale = min(size.width, size.height) / 1000
            ctx.scaleBy(x: scale, y: scale)
            if layout?.finish == "theme" {
                ctx.fill(Path(CGRect(x: 0, y: 0, width: 1000, height: 1000)), with: .color(.black))
            }
            ctx.fill(Path(CGRect(x: 0, y: 0, width: 1000, height: 1000)),
                     with: .linearGradient(finish, startPoint: .zero, endPoint: CGPoint(x: 420, y: 1080)))
            if mode == .walnut {
                for i in 0..<200 {
                    let y = CGFloat(i * 5) + sin(CGFloat(i) * 2.3) * 2
                    var grain = Path()
                    grain.move(to: CGPoint(x: 0, y: y))
                    grain.addLine(to: CGPoint(x: 1000, y: y + 4 * sin(CGFloat(i) * 0.29)))
                    let ink = i % 3 == 0 ? Color.orange : Color.black
                    ctx.stroke(grain, with: .color(ink.opacity(0.09)), lineWidth: CGFloat(1 + i % 4))
                }
            }
            if layout?.halo == true {
                let light = colors.accent
                let glow = Gradient(stops: [
                    .init(color: light, location: 0), .init(color: light.opacity(0.85), location: 0.65),
                    .init(color: light.opacity(0.37), location: 0.7), .init(color: .clear, location: 1)
                ])
                ctx.fill(Path(CGRect(x: 0, y: 0, width: 1000, height: 1000)), with: .color(ListeningColors.rgb(0x09090e).opacity(layout?.finish == nil ? 1 : 0.56)))
                ctx.fill(ring(spindle, 610), with: .radialGradient(glow, center: spindle, startRadius: 0, endRadius: 610))
                ctx.fill(ring(spindle, 401), with: .color(light))
            }
            if layout?.roomDeck == true {
                ctx.fill(ring(CGPoint(x: 418, y: 525), 414), with: .color(.black.opacity(0.45)))
                ctx.fill(ring(spindle, 410), with: .color(ListeningColors.rgb(0x23271f)))
                ctx.fill(ring(spindle, 398), with: .color(ListeningColors.rgb(0x272c25)))
                let interval = 2 * CGFloat.pi * 388 / 120
                ctx.stroke(ring(spindle, 388), with: .color(ListeningColors.rgb(0x575e50)),
                           style: StrokeStyle(lineWidth: 20, dash: [4, interval - 4]))
                ctx.fill(ring(spindle, 378), with: .color(ListeningColors.rgb(0x181b17)))
            } else {
                ctx.fill(ring(CGPoint(x: 418, y: 527), 399), with: .color(.black.opacity(0.41)))
                ctx.fill(ring(spindle, 395), with: .linearGradient(steel, startPoint: .zero, endPoint: CGPoint(x: 540, y: 920)))
                ctx.fill(ring(spindle, 385), with: .color(ListeningColors.rgb(0x15151b)))
            }
            let light = [0x0c0c11, 0x191a20, 0x393941, 0x17181d, 0x090a0d,
                         0x151518, 0x36373b, 0x1b1b20, 0x0c0c11].map(ListeningColors.rgb)
            ctx.fill(ring(spindle, 375), with: .conicGradient(Gradient(colors: light), center: spindle))
            grooves(ctx, room: layout?.roomDeck == true)
            ctx.fill(ring(spindle, 156), with: .color(.black))
            ctx.fill(ring(spindle, 145), with: .color(ListeningColors.rgb(0xd3ba92)))
            if layout?.roomDeck == true {
                let lamp = CGPoint(x: 68, y: 928)
                if playing {
                    let glow = Gradient(colors: [colors.action, .clear])
                    ctx.fill(ring(lamp, 31), with: .radialGradient(glow, center: lamp, startRadius: 0, endRadius: 31))
                }
                ctx.fill(ring(lamp, 12), with: .color(ListeningColors.rgb(0x171f22)))
                ctx.fill(ring(lamp, 8), with: .color(playing ? colors.action : ListeningColors.rgb(0x687274)))
                return
            }
            let dial = CGPoint(x: 880, y: 884)
            ctx.fill(ring(CGPoint(x: 880, y: 891), 54), with: .color(.black.opacity(0.4)))
            ctx.fill(ring(dial, 49), with: .linearGradient(steel, startPoint: CGPoint(x: 834, y: 848), endPoint: CGPoint(x: 918, y: 912)))
            ctx.fill(ring(dial, 39), with: .color(ListeningColors.rgb(0x252425)))
            ctx.fill(Path(CGRect(x: 877, y: 850, width: 5, height: 18)), with: .color(.white))
            let lamp = CGPoint(x: 784, y: 891)
            ctx.fill(ring(lamp, 13), with: .color(.black))
            ctx.fill(ring(lamp, 8), with: .color(ListeningColors.rgb(playing ? 0xc4f07a : 0x6f766a)))
        }
    }
}

private struct Pickup: View {
    let progress: Double
    let layout: GridArtwork?
    @Environment(\.listeningColors) private var colors

    var body: some View {
        Canvas { ctx, size in
            let scale = min(size.width, size.height) / 1000
            ctx.scaleBy(x: scale, y: scale)
            if layout?.roomDeck == true {
                for radius: CGFloat in [22, 40, 48] {
                    ctx.stroke(ring(spindle, radius), with: .color(ListeningColors.rgb(0x131a14).opacity(0.4)), lineWidth: 2)
                }
                let metal = Gradient(colors: [0xedf2ed, 0x777f75, 0x242923].map(ListeningColors.rgb))
                ctx.fill(ring(spindle, 13), with: .radialGradient(metal, center: CGPoint(x: 415, y: 511), startRadius: 0, endRadius: 16))
            } else {
                ctx.fill(ring(spindle, 17), with: .color(.black))
                ctx.fill(ring(spindle, 13), with: .linearGradient(steel, startPoint: CGPoint(x: 408, y: 504), endPoint: CGPoint(x: 425, y: 525)))
            }
            if layout?.armDesign == "listening-room" {
                roomArm(ctx, progress: progress, light: colors.action)
                return
            }
            ctx.fill(ring(CGPoint(x: 870, y: 174), 86), with: .color(.black.opacity(0.47)))
            ctx.fill(ring(pivot, 81), with: .linearGradient(steel, startPoint: CGPoint(x: 810, y: 100), endPoint: CGPoint(x: 926, y: 232)))
            ctx.fill(ring(pivot, 63), with: .color(ListeningColors.rgb(0x19191c)))
            var arm = ctx
            arm.translateBy(x: pivot.x, y: pivot.y)
            arm.rotate(by: .degrees(RecordSpeed.armAngle(progress)))
            arm.fill(Path(CGRect(x: 8, y: -6, width: 24, height: 579)), with: .color(.black.opacity(0.5)))
            arm.fill(Path(CGRect(x: -12, y: -82, width: 24, height: 626)),
                     with: .linearGradient(steel, startPoint: CGPoint(x: -12, y: 0), endPoint: CGPoint(x: 12, y: 0)))
            arm.fill(Path(roundedRect: CGRect(x: -33, y: -135, width: 66, height: 78), cornerRadius: 10),
                     with: .linearGradient(steel, startPoint: CGPoint(x: -33, y: 0), endPoint: CGPoint(x: 33, y: 0)))
            arm.translateBy(x: 0, y: 571)
            arm.rotate(by: .degrees(14))
            arm.fill(Path(roundedRect: CGRect(x: -28, y: -66, width: 54, height: 84), cornerRadius: 6), with: .color(ListeningColors.rgb(0x111216)))
            arm.fill(Path(roundedRect: CGRect(x: -24, y: -11, width: 46, height: 24), cornerRadius: 4), with: .color(ListeningColors.rgb(0xe4ba74)))
            arm.fill(Path(CGRect(x: 24, y: -49, width: 43, height: 8)), with: .color(.gray))
            arm.fill(ring(CGPoint(x: -1, y: -45), 6), with: .color(.gray))
            ctx.fill(ring(pivot, 44), with: .linearGradient(steel, startPoint: CGPoint(x: 841, y: 126), endPoint: CGPoint(x: 899, y: 209)))
            ctx.fill(ring(pivot, 34), with: .color(ListeningColors.rgb(0x28282c)))
        }
    }
}

// With this pivot and a 22° elbow, the cartridge centre travels from radius
// 334 to 201. The whole 46 × 70 head stays between the label and rim.
func roomArm(_ context: GraphicsContext, progress: Double, light: Color) {
    var base = context
    base.translateBy(x: 910, y: 116)
    base.fill(ring(CGPoint(x: 2, y: 7), 57), with: .color(.black.opacity(0.4)))
    base.fill(ring(.zero, 55), with: .color(ListeningColors.rgb(0x1c211d)))
    base.fill(ring(.zero, 50), with: .color(ListeningColors.rgb(0x383d36)))
    base.fill(ring(.zero, 31), with: .color(ListeningColors.rgb(0x141714)))
    var arm = base
    let fraction = progress.isFinite ? min(1, max(0, progress)) : 0
    arm.rotate(by: .degrees(15 + 13.3 * fraction))
    let counterweight = Path(roundedRect: CGRect(x: -26, y: -76, width: 52, height: 70), cornerRadius: 10)
    let weight = Gradient(colors: [0x454b43, 0x292e29].map(ListeningColors.rgb))
    arm.fill(counterweight, with: .linearGradient(weight, startPoint: CGPoint(x: -26, y: -76), endPoint: CGPoint(x: 26, y: -6)))
    arm.stroke(counterweight, with: .color(ListeningColors.rgb(0x666d61)), lineWidth: 2)
    func shaft(_ ctx: GraphicsContext, length: CGFloat) {
        ctx.fill(Path(CGRect(x: 0, y: 0, width: 18, height: length + 5)), with: .color(.black.opacity(0.4)))
        let rod = Path(roundedRect: CGRect(x: -8, y: -8, width: 16, height: length + 16), cornerRadius: 8)
        ctx.fill(rod, with: .linearGradient(steel, startPoint: CGPoint(x: -8, y: 0), endPoint: CGPoint(x: 8, y: 0)))
    }
    shaft(arm, length: 466)
    arm.translateBy(x: 0, y: 466)
    arm.rotate(by: .degrees(22))
    shaft(arm, length: 94)
    arm.fill(Path(roundedRect: CGRect(x: -16, y: 85, width: 46, height: 70), cornerRadius: 8), with: .color(.black.opacity(0.53)))
    var lift = Path()
    lift.move(to: CGPoint(x: 19, y: 110))
    lift.addLine(to: CGPoint(x: 62, y: 99))
    arm.stroke(lift, with: .color(ListeningColors.rgb(0xc6ced0)), style: StrokeStyle(lineWidth: 5, lineCap: .round))
    let head = Path(roundedRect: CGRect(x: -23, y: 80, width: 46, height: 70), cornerRadius: 8)
    let shell = Gradient(colors: [0x343a34, 0x161a17].map(ListeningColors.rgb))
    arm.fill(head, with: .linearGradient(shell, startPoint: CGPoint(x: -23, y: 80), endPoint: CGPoint(x: 23, y: 140)))
    arm.stroke(head, with: .color(ListeningColors.rgb(0x666d64)), lineWidth: 2)
    arm.fill(Path(CGRect(x: -10, y: 142, width: 20, height: 9)), with: .color(ListeningColors.rgb(0xdca070)))
    base.fill(ring(.zero, 19), with: .color(ListeningColors.rgb(0x1c211a)))
    base.fill(ring(.zero, 16), with: .color(light))
}
#endif
