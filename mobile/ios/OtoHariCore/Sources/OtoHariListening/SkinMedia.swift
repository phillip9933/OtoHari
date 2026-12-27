#if os(iOS) || os(tvOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariPlayback

/// The gallery, canvas and player all use this view. Live art comes from the existing playback cache.
struct SkinMedia: View {
    let skin: PlayerSkin
    var player: LibraryPlayer?
    var image: UIImage?
    var progress: Double = 0.38
    var running = false
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @AppStorage(RecordSpeed.preference) private var speedKey = RecordSpeed.normal.key

    private var active: Bool { running && phase == .active && !reduced }
    private var motion: Bool { active && skin.spin }
    private var speed: RecordSpeed { .restore(speedKey) }
    private var zoom: CGFloat { CGFloat(skin.zoom) / 100 }
    private var cover: some View {
        Color.clear.overlay {
            if let image { Image(uiImage: image).resizable().scaledToFill() }
            else if player == nil { Image("skin_sample", bundle: .module).resizable().scaledToFill() }
            else {
                Color(red: 0.06, green: 0.18, blue: 0.19)
                Image(systemName: "music.note").resizable().scaledToFit().foregroundStyle(.white.opacity(0.65)).padding(12)
            }
        }.scaleEffect(zoom).clipped()
    }

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            switch skin.media {
            case .sleeve, .original: cover
            case .glass:
                cover.blur(radius: 24).overlay(Color.black.opacity(0.35))
                cover.frame(width: side * 0.82, height: side * 0.82)
                    .clipShape(RoundedRectangle(cornerRadius: side * 0.06))
                    .overlay(RoundedRectangle(cornerRadius: side * 0.06).strokeBorder(.white.opacity(0.45)))
                    .shadow(color: .black.opacity(0.4), radius: 14, y: 8)
                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
            case .meters:
                let meterHeight = min(geo.size.height * 0.25, geo.size.width / 3)
                VStack(spacing: 5) {
                    cover.clipShape(RoundedRectangle(cornerRadius: 6))
                        .overlay(RoundedRectangle(cornerRadius: 6).strokeBorder(ListeningColors.rgb(0xdca761), lineWidth: 1))
                    SkinSignal(player: player, active: active, mode: skin.media)
                        .frame(width: 3 * meterHeight, height: meterHeight)
                }.padding(6).frame(width: geo.size.width, height: geo.size.height)
            case .desktop, .spectrum:
                spectrum.frame(width: geo.size.width, height: geo.size.height)
            case .tape:
                // Fill the panel even when its aspect changes on a taller phone.
                hardware(side: side)
                    .frame(width: side, height: side)
                    .scaleEffect(x: geo.size.width / max(1, side), y: geo.size.height / max(1, side))
                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
            case .realistic, .cd:
                hardware(side: side)
                    .frame(width: side, height: side)
                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
            }
        }.clipped().accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(skin.media.label))
    }

    @ViewBuilder private func hardware(side: CGFloat) -> some View {
        switch skin.media {
        case .tape:
            ZStack {
                Image("skin_tape", bundle: .module).resizable()
                cover.frame(width: side * 0.746, height: side * 0.12)
                    .clipShape(RoundedRectangle(cornerRadius: side * 0.024))
                    .position(x: side * 0.5, y: side * 0.269)
                ForEach([0, 1], id: \.self) { i in
                    Image("skin_reel", bundle: .module).resizable()
                        .frame(width: side * 0.142, height: side * 0.142).clipShape(Circle())
                        .modifier(PaperLabel(speed: .normal, moving: motion))
                        .position(x: side * (i == 0 ? 0.312 : 0.688), y: side * 0.41)
                }
                SkinSignal(player: player, active: active, mode: skin.media)
            }
        case .realistic:
            // Rotate printed matter only. Reflections, spindle and needle belong to the chassis.
            ZStack {
                Image("skin_platter", bundle: .module).resizable()
                cover.frame(width: side * 0.284, height: side * 0.284)
                    .clipShape(Circle()).modifier(PaperLabel(speed: speed, moving: motion))
                    .position(x: side * 0.418, y: side * 0.515)
                spindle(side).position(x: side * 0.418, y: side * 0.515)
                Image("skin_arm", bundle: .module).resizable()
                    .frame(width: side * 0.2, height: side * 0.8)
                    .rotationEffect(.degrees(RecordSpeed.armAngle(progress)), anchor: UnitPoint(x: 0.5, y: 0.2075))
                    .position(x: side * 0.87, y: side * 0.4)
            }.scaleEffect(1.18, anchor: UnitPoint(x: 0.94, y: 0.62))
        case .cd:
            ZStack {
                Circle().fill(AngularGradient(colors: [.white, .cyan, .pink, .gray, .white, .orange, .purple, .white], center: .center))
                cover.frame(width: side * 0.86, height: side * 0.86)
                    .clipShape(Circle()).modifier(PaperLabel(speed: speed, moving: motion))
                Circle().fill(AngularGradient(colors: [.white.opacity(0.6), .clear, .clear, .white.opacity(0.4), .clear, .white.opacity(0.6)], center: .center))
                Circle().fill(.black.opacity(0.82)).frame(width: side * 0.17, height: side * 0.17)
                spindle(side * 3)
            }.padding(side * 0.028).shadow(radius: 6, y: 4)
        default: EmptyView()
        }
    }

    private func spindle(_ side: CGFloat) -> some View {
        Circle().fill(LinearGradient(colors: [.white, .gray, .black], startPoint: .topLeading, endPoint: .bottomTrailing))
            .frame(width: side * 0.026, height: side * 0.026).shadow(radius: 2, y: 2)
    }

    private var spectrum: some View {
        let desktop = skin.media == .desktop
        return ZStack(alignment: .bottom) {
            cover.opacity(desktop ? 1 : 0.8)
            LinearGradient(colors: [.clear, .black.opacity(0.95)], startPoint: .center, endPoint: .bottom)
            SkinSignal(player: player, active: active, mode: skin.media)
        }
        .overlay {
            if desktop { Rectangle().strokeBorder(.gray, lineWidth: 3) }
        }.padding(desktop ? 10 : 0)
    }
}

/// Observe the existing meter only while visible. Idle and unsupported streams park at zero.
private struct SkinSignal: View {
    let player: LibraryPlayer?
    let active: Bool
    let mode: PlayerSkin.Media
    @State private var values: [Double] = []
    private var bands: Bool { mode == .desktop || mode == .spectrum }

    var body: some View {
        ZStack {
            if mode == .meters { Image("skin_vu", bundle: .module).resizable() }
            Canvas { context, size in
                let samples = player == nil ? [0.57, 0.72, 0.36, 0.92, 0.32, 0.59, 0.41, 0.15] : values
                if bands {
                    drawSpectrum(&context, size, samples)
                } else {
                    let tape = mode == .tape
                    for i in 0..<2 {
                        let level = i < samples.count ? CGFloat(samples[i]) : 0
                        let x = size.width * (i == 0 ? 0.267 : 0.733)
                        let y = size.height * (tape ? 0.938 : 0.85)
                        var needle = Path()
                        needle.move(to: CGPoint(x: x, y: y))
                        needle.addLine(to: CGPoint(x: x + (level * 2 - 1) * 0.136 * size.width,
                                                   y: size.height * (tape ? 0.82 : 0.49)))
                        context.stroke(needle, with: .color(ListeningColors.rgb(0x9e2516)), lineWidth: max(1, size.width * 0.004))
                    }
                }
            }
        }.task(id: active) {
            values = []
            guard let player, active else { return }
            await observe(player)
        }
    }

    private func drawSpectrum(_ context: inout GraphicsContext, _ size: CGSize, _ samples: [Double]) {
        let desktop = mode == .desktop
        let colors: [Color] = desktop ? [.green, .yellow, .red] : [.cyan, .indigo, .pink]
        let gradient = GraphicsContext.Shading.linearGradient(Gradient(colors: colors),
            startPoint: CGPoint(x: 0, y: size.height), endPoint: CGPoint(x: 0, y: size.height * 0.55))
        let step = size.width / 9
        for (index, value) in samples.prefix(8).enumerated() {
            let x = (CGFloat(index) + 0.5) * step
            let height = CGFloat(value) * size.height * 0.45
            let rect = CGRect(x: x, y: size.height * 0.96 - height, width: step * 0.82, height: height + 1)
            context.fill(Path(roundedRect: rect, cornerRadius: desktop ? 0 : 4), with: gradient)
        }
    }

    @MainActor private func observe(_ player: LibraryPlayer) async {
        let token = player.observeVisuals()
        defer { player.stopVisuals(token) }
        while !Task.isCancelled {
            let sample = player.visualSample(bands: bands)
            let frame = sample?.map { $0.isFinite ? min(1, max(0, $0)) : 0 } ?? []
            if frame != values { values = frame }
            do { try await Task.sleep(nanoseconds: frame.isEmpty ? 125_000_000 : 41_666_667) }
            catch { return }
        }
    }
}
#endif
