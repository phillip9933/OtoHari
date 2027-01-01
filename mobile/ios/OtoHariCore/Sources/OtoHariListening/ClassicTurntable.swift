#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

private struct ClassicWalnutKey: EnvironmentKey {
    static let defaultValue: PlayerTile? = nil
}

extension EnvironmentValues {
    var classicWalnut: PlayerTile? {
        get { self[ClassicWalnutKey.self] }
        set { self[ClassicWalnutKey.self] = newValue }
    }
}

extension PlayerTile {
    func classicPush(_ art: PlayerTile?, style: DeckKeyStyle?) -> Bool {
        art != nil && style == .push && keyArt == nil &&
            (buttonFinish == nil || buttonFinish == .silver) && appearance.buttonColor == nil &&
            appearance.buttonIconColor == nil && appearance.buttonOrientation == nil && buttonLabel == nil
    }
}

private let hub = CGPoint(x: 500, y: 500)
private let joint = CGPoint(x: 950, y: 130)
private let vinyl: CGFloat = 440 * 0.87
private let brushed = Gradient(colors: [0xbfc9c9, 0x667171, 0xe0e9e6, 0x798681, 0xbfc9c9].map(ListeningColors.rgb))

private func ring(_ center: CGPoint, _ radius: CGFloat) -> Path {
    Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
}

/// The Community walnut record has a centred platter and its own pivot.
/// Only the printed label spins. Lighting and the chassis stay fixed.
struct ClassicTurntable<Cover: View>: View {
    @Environment(\.classicWalnut) private var art
    @Environment(\.listeningColors) private var colors
    @Environment(\.accessibilityReduceMotion) private var reduced
    let layout: GridArtwork
    let progress: Double
    let playing: Bool
    @ViewBuilder var cover: () -> Cover

    private var fraction: Double { progress.isFinite ? min(1, max(0, progress)) : 0 }
    var body: some View {
        GeometryReader { area in
            let side = min(area.size.width, area.size.height) * 0.96
            let diameter = side * vinyl / 500 * (layout.fullRecord ? 0.96 : 0.46)
            ZStack {
                if art?.finishLinked != true { FinishBackground(finish: .walnut) }
                ZStack {
                    Canvas { context, size in
                        let scale = size.width / 1000
                        context.scaleBy(x: scale, y: scale)
                        platter(context)
                    }
                    cover().frame(width: diameter, height: diameter).clipShape(Circle())
                    Canvas { context, size in
                        let scale = size.width / 1000
                        context.scaleBy(x: scale, y: scale)
                        surface(context)
                        if layout.armDesign == "listening-room" {
                            roomArm(context, progress: progress, light: colors.action)
                        }
                    }
                    if layout.armDesign != "listening-room" {
                        ClassicPickup(angle: 16 + fraction * 16.8)
                            .animation(reduced ? nil : .linear(duration: 0.45), value: fraction)
                    }
                }.frame(width: side, height: side)
            }.frame(width: area.size.width, height: area.size.height)
        }
    }

    private func platter(_ ctx: GraphicsContext) {
        let origin = CGPoint(x: 500, y: 521)
        let shadow = Gradient(stops: [
            .init(color: .black.opacity(0.56), location: 0.82),
            .init(color: .black.opacity(0.31), location: 0.9),
            .init(color: .clear, location: 1)
        ])
        ctx.fill(ring(origin, 501), with: .radialGradient(shadow, center: origin, startRadius: 0, endRadius: 501))
        ctx.fill(ring(hub, 444), with: .color(ListeningColors.rgb(0x101312)))
        let rim = Gradient(stops: [
            .init(color: ListeningColors.rgb(0x171a18), location: 0),
            .init(color: ListeningColors.rgb(0x151715), location: 0.925),
            .init(color: ListeningColors.rgb(0x313939), location: 1)
        ])
        ctx.fill(ring(hub, 440), with: .radialGradient(rim, center: hub, startRadius: 0, endRadius: 440))
        let graduation = Gradient(colors: [.clear, ListeningColors.rgb(0xa5b2b2).opacity(0.57)])
        let interval = 2 * CGFloat.pi * 423 / 150
        ctx.stroke(ring(hub, 423), with: .radialGradient(graduation, center: hub, startRadius: 406, endRadius: 440),
                   style: StrokeStyle(lineWidth: 34, dash: [3.3, interval - 3.3]))
        ctx.stroke(ring(hub, 440), with: .color(.white.opacity(0.25)), lineWidth: 2)
        ctx.fill(ring(hub, vinyl + 4), with: .color(ListeningColors.rgb(0x0c0e0d)))
        ctx.fill(ring(hub, vinyl), with: .color(ListeningColors.rgb(0x252826)))
        let lamp = CGPoint(x: 45, y: 945)
        ctx.fill(ring(lamp, 10), with: .color(ListeningColors.rgb(0x11171a)))
        ctx.fill(ring(lamp, 7), with: .color(ListeningColors.rgb(playing ? 0xc4f07a : 0x626d6b)))
    }

    private func surface(_ ctx: GraphicsContext) {
        let ink = ListeningColors.rgb(0x151718)
        let shade = Gradient(stops: [
            .init(color: .clear, location: 0.455), .init(color: ink.opacity(0.52), location: 0.472),
            .init(color: ink.opacity(0.4), location: 0.5), .init(color: ink.opacity(0.58), location: 1)
        ])
        ctx.fill(ring(hub, vinyl), with: .radialGradient(shade, center: hub, startRadius: 0, endRadius: vinyl))
        for r: CGFloat in [0.466, 0.659, 0.843] {
            ctx.stroke(ring(hub, vinyl * r), with: .color(.black.opacity(0.38)), lineWidth: 5)
            ctx.stroke(ring(hub, vinyl * r + 4), with: .color(.white.opacity(0.14)), lineWidth: 2)
        }
        let gloss = Gradient(stops: [
            .init(color: .clear, location: 0), .init(color: .white.opacity(0.15), location: 0.09),
            .init(color: .clear, location: 0.18), .init(color: .clear, location: 0.51),
            .init(color: .white.opacity(0.11), location: 0.62), .init(color: .clear, location: 0.72)
        ])
        ctx.stroke(ring(hub, vinyl * 0.73), with: .conicGradient(gloss, center: hub, angle: .degrees(-74)), lineWidth: vinyl * 0.54)
        ctx.stroke(ring(hub, vinyl - 3), with: .color(ListeningColors.rgb(0x323536)), lineWidth: 5)
        ctx.fill(ring(CGPoint(x: 500, y: 502), 14), with: .color(.black.opacity(0.55)))
        ctx.fill(ring(hub, 12), with: .conicGradient(brushed, center: hub))
        ctx.stroke(ring(hub, 12), with: .color(ListeningColors.rgb(0x444f50)), lineWidth: 2)
    }
}

private struct ClassicPickup: View, Animatable {
    var angle: Double
    var animatableData: Double {
        get { angle }
        set { angle = newValue }
    }

    var body: some View {
        Canvas { ctx, size in
            let scale = size.width / 1000
            ctx.scaleBy(x: scale, y: scale)
            ctx.fill(ring(CGPoint(x: joint.x, y: joint.y + 7), 50), with: .color(.black.opacity(0.4)))
            ctx.fill(ring(joint, 48), with: .color(ListeningColors.rgb(0x161b1d)))
            ctx.fill(ring(joint, 45), with: .conicGradient(brushed, center: joint))
            ctx.fill(ring(joint, 30), with: .color(ListeningColors.rgb(0x2c3232)))
            ctx.translateBy(x: joint.x, y: joint.y)
            ctx.rotate(by: .degrees(angle))
            let chrome = Gradient(colors: [0x525f65, 0xdae2df, 0x849092, 0x30393d].map(ListeningColors.rgb))
            ctx.fill(Path(roundedRect: CGRect(x: -7, y: 14, width: 23, height: 511), cornerRadius: 11), with: .color(.black.opacity(0.29)))
            ctx.fill(Path(roundedRect: CGRect(x: -8, y: 0, width: 16, height: 524), cornerRadius: 8),
                     with: .linearGradient(chrome, startPoint: CGPoint(x: -8, y: 0), endPoint: CGPoint(x: 8, y: 0)))
            let weight = Gradient(colors: [0x606c70, 0xacb8b8, 0x40484b, 0x1c2325].map(ListeningColors.rgb))
            ctx.fill(Path(roundedRect: CGRect(x: -26, y: -57, width: 52, height: 80), cornerRadius: 12),
                     with: .linearGradient(weight, startPoint: CGPoint(x: 0, y: -57), endPoint: CGPoint(x: 0, y: 23)))
            for i in -3...3 {
                ctx.fill(Path(CGRect(x: CGFloat(i * 6), y: -55, width: 2, height: 75)), with: .color(.black.opacity(0.3)))
            }
            ctx.translateBy(x: 0, y: 527)
            ctx.rotate(by: .degrees(-11))
            ctx.fill(Path(roundedRect: CGRect(x: -21, y: -31, width: 52, height: 80), cornerRadius: 9), with: .color(.black.opacity(0.41)))
            var lever = Path()
            lever.move(to: CGPoint(x: 14, y: 7))
            lever.addCurve(to: CGPoint(x: 64, y: -24), control1: CGPoint(x: 62, y: 1), control2: CGPoint(x: 66, y: -6))
            ctx.stroke(lever, with: .color(ListeningColors.rgb(0xb4bfc0)), style: StrokeStyle(lineWidth: 5, lineCap: .round))
            ctx.fill(Path(roundedRect: CGRect(x: -24, y: -38, width: 48, height: 78), cornerRadius: 9),
                     with: .color(ListeningColors.rgb(0x171e20)))
            let cartridge = Gradient(colors: [0x1d2428, 0x576265, 0x394349, 0x222b31].map(ListeningColors.rgb))
            ctx.fill(Path(roundedRect: CGRect(x: -21, y: -35, width: 42, height: 72), cornerRadius: 7),
                     with: .linearGradient(cartridge, startPoint: CGPoint(x: -21, y: 0), endPoint: CGPoint(x: 21, y: 0)))
            ctx.fill(Path(CGRect(x: -9, y: 30, width: 18, height: 7)), with: .color(ListeningColors.rgb(0xda955d)))
        }
    }
}

struct ClassicVolume: View {
    let tile: PlayerTile
    let fraction: Double
    let caption: String

    var body: some View {
        GeometryReader { area in
            let fill = tile.appearance.iconMode == "fill"
            let label = !tile.knobOnly && area.size.height >= 38 && area.size.width >= 32
            let side = max(0, min(fill ? area.size.width : CGFloat(tile.diameter), area.size.width, area.size.height - (label ? 14 : 0)))
            VStack(spacing: 1) {
                Canvas { ctx, size in
                    let r = size.width / 2
                    let center = CGPoint(x: r, y: r)
                    var tick = ctx
                    tick.translateBy(x: r, y: r)
                    tick.rotate(by: .degrees(-135))
                    for _ in 0...20 {
                        tick.fill(Path(CGRect(x: -r * 0.0175, y: -r, width: r * 0.035, height: r * 0.17)),
                                  with: .color(ListeningColors.rgb(0xd7caa8).opacity(0.64)))
                        tick.rotate(by: .degrees(13.5))
                    }
                    ctx.fill(ring(CGPoint(x: r, y: 1.08 * r), r * 0.85), with: .color(.black.opacity(0.52)))
                    ctx.fill(ring(center, r * 0.82), with: .conicGradient(brushed, center: center))
                    let cap = Gradient(colors: [0xbcb9ab, 0x7f7e75, 0x3a3936].map(ListeningColors.rgb))
                    ctx.fill(ring(center, r * 0.75), with: .linearGradient(cap, startPoint: .zero, endPoint: CGPoint(x: 2 * r, y: 2 * r)))
                    ctx.translateBy(x: r, y: r)
                    ctx.rotate(by: .degrees(-135 + 270 * min(1, max(0, fraction))))
                    ctx.fill(Path(roundedRect: CGRect(x: -r * 0.065, y: -r * 0.67, width: r * 0.13, height: r * 0.26), cornerRadius: r * 0.065),
                             with: .color(ListeningColors.rgb(0x37312c)))
                }.frame(width: side, height: side)
                if label { Text(caption).font(.system(size: 10, weight: .medium)).lineLimit(1) }
            }.position(x: area.size.width / 2, y: area.size.height / 2)
        }
    }
}

struct ClassicPushFace<Content: View>: View {
    let tile: PlayerTile
    let pressed: Bool
    let focused: Bool
    let active: Bool
    @ViewBuilder var content: () -> Content
    private var edge: CGFloat {
        switch tile.field {
        case .toggle, .play, .pause: return 66
        case .previous, .next: return 48
        case .rating: return 34
        default: return 38
        }
    }
    private var shade: LinearGradient {
        LinearGradient(stops: [
            .init(color: .white.opacity(0.53), location: 0), .init(color: .white.opacity(0.13), location: 0.18),
            .init(color: .clear, location: 0.48), .init(color: .black.opacity(0.13), location: 0.84),
            .init(color: .black.opacity(0.47), location: 0.86), .init(color: .black.opacity(0.33), location: 1)
        ], startPoint: .topLeading, endPoint: UnitPoint(x: 0.07, y: 1))
    }
    var body: some View {
        GeometryReader { area in
            let down = pressed || active && tile.field != .rating
            let side = max(0, min(area.size.width - 3, area.size.height - 3, edge))
            let shape = RoundedRectangle(cornerRadius: 3)
            let dark = ListeningColors.rgb(0x171613)
            ZStack {
                shape.fill(dark)
                ZStack {
                    shape.fill(ListeningColors.rgb(0xcac6b9))
                    shape.fill(shade)
                    if let grain = FinishBackground.grain {
                        Image(uiImage: grain).resizable().scaledToFill().opacity(0.16).accessibilityHidden(true)
                    }
                    KeyLegend(tile: tile, height: side, content: content)
                        .foregroundStyle(ListeningColors.rgb(0x292826))
                        .padding(side < edge && tile.appearance.iconMode != "fill" ? side * 0.12 : 0)
                    shape.strokeBorder(down ? .black.opacity(0.33) : .white.opacity(0.38))
                }
                .clipShape(shape).padding(focused ? 2 : 1)
                .padding(.top, down ? 2 : 0).padding(.bottom, down ? 0 : 2)
                if focused { shape.strokeBorder(.white, lineWidth: 2) }
            }.frame(width: side, height: side)
                .overlay(alignment: .top) {
                    if active {
                        Capsule().fill(tile.field == .rating ? dark : ListeningColors.rgb(0xa34c0f))
                            .frame(width: side * 0.26, height: 2).padding(.top, 3)
                    }
                }
                .position(x: area.size.width / 2, y: area.size.height / 2)
        }.contentShape(Rectangle())
    }
}

/// OtoHari Community green.svg, sampled exactly as Android's oh_evergreen.
/// The hill outlines have one y coordinate every two units on the 400-unit cover.
struct EvergreenSample: View {
    private static let hills: [(Int, [Int])] = [
        (0xa1b694, [
            187, 187, 185, 185, 183, 181, 181, 180, 178, 179, 176, 174, 173, 175, 177, 175, 173, 172, 174, 174, 173,
            173, 175, 176, 177, 176, 176, 177, 177, 176, 178, 178, 179, 182, 181, 179, 177, 176, 177, 176, 179, 180,
            179, 181, 179, 182, 184, 183, 183, 184, 182, 180, 182, 184, 182, 184, 183, 185, 187, 188, 186, 188, 190,
            189, 189, 188, 189, 191, 190, 191, 194, 193, 195, 198, 200, 199, 198, 198, 201, 201, 201, 202, 201, 203,
            203, 202, 201, 203, 206, 204, 205, 207, 206, 208, 206, 209, 211, 210, 210, 208, 208, 210, 209, 209, 210,
            208, 209, 207, 207, 206, 206, 206, 205, 207, 205, 207, 204, 205, 207, 204, 205, 204, 207, 209, 210, 210,
            212, 209, 209, 209, 208, 207, 208, 208, 210, 210, 209, 209, 210, 209, 210, 210, 212, 214, 213, 216, 217,
            220, 218, 218, 219, 217, 217, 219, 217, 220, 222, 222, 221, 222, 224, 224, 226, 227, 228, 228, 225, 226,
            227, 228, 228, 229, 229, 229, 231, 230, 229, 229, 231, 232, 234, 232, 234, 234, 236, 234, 234, 236, 235,
            238, 239, 240, 242, 244, 244, 244, 241, 242, 240, 239, 241,
        ]),
        (0x788e6e, [
            294, 294, 295, 295, 295, 293, 294, 292, 292, 293, 293, 295, 292, 292, 292, 291, 293, 291, 292, 289, 287,
            285, 284, 283, 282, 281, 283, 282, 281, 281, 281, 283, 282, 283, 282, 283, 286, 285, 287, 287, 288, 288,
            287, 288, 291, 292, 292, 293, 296, 295, 299, 301, 300, 300, 303, 304, 305, 306, 306, 306, 308, 307, 305,
            307, 305, 305, 303, 305, 306, 303, 302, 300, 298, 295, 296, 293, 293, 293, 292, 291, 292, 290, 287, 285,
            283, 284, 283, 282, 280, 280, 278, 277, 276, 275, 274, 272, 273, 272, 274, 276, 275, 276, 276, 273, 270,
            268, 266, 266, 265, 267, 264, 263, 262, 260, 259, 258, 256, 253, 253, 253, 249, 247, 247, 246, 246, 245,
            246, 245, 243, 243, 241, 237, 234, 235, 231, 232, 231, 231, 229, 230, 230, 228, 225, 225, 222, 222, 223,
            223, 222, 221, 222, 225, 223, 223, 225, 223, 221, 224, 223, 224, 225, 226, 229, 231, 231, 230, 231, 231,
            234, 233, 236, 238, 239, 240, 239, 239, 241, 241, 242, 244, 243, 243, 245, 245, 247, 245, 243, 242, 239,
            238, 237, 238, 238, 237, 239, 236, 238, 238, 239, 239, 240,
        ]),
        (0x466449, [
            290, 290, 288, 285, 283, 284, 284, 282, 283, 282, 282, 278, 275, 274, 273, 270, 268, 267, 264, 264, 264,
            264, 263, 260, 259, 261, 262, 260, 261, 258, 259, 256, 256, 256, 254, 256, 253, 252, 250, 250, 247, 246,
            244, 242, 243, 242, 243, 243, 242, 239, 238, 237, 235, 233, 230, 228, 229, 227, 224, 222, 218, 218, 219,
            217, 215, 214, 214, 211, 211, 213, 212, 214, 214, 213, 215, 216, 214, 217, 215, 215, 216, 218, 219, 219,
            219, 222, 225, 226, 226, 229, 231, 231, 230, 233, 237, 237, 238, 240, 242, 242, 242, 244, 246, 244, 242,
            244, 244, 244, 247, 247, 246, 245, 247, 247, 247, 246, 245, 243, 244, 243, 246, 246, 244, 244, 245, 243,
            246, 247, 249, 248, 251, 253, 255, 255, 254, 256, 256, 255, 256, 255, 257, 257, 257, 260, 260, 263, 266,
            265, 264, 266, 265, 268, 268, 269, 267, 266, 266, 265, 264, 267, 267, 266, 264, 263, 263, 263, 261, 261,
            262, 265, 264, 265, 263, 263, 263, 263, 263, 264, 263, 262, 263, 262, 263, 263, 264, 266, 265, 268, 270,
            272, 271, 274, 273, 273, 274, 276, 277, 277, 277, 279, 282,
        ]),
        (0x1d4439, [
            367, 369, 371, 371, 369, 369, 368, 367, 369, 371, 369, 369, 369, 366, 364, 365, 363, 362, 362, 363, 364,
            362, 361, 359, 360, 360, 358, 357, 359, 360, 360, 360, 359, 357, 358, 359, 362, 359, 362, 361, 360, 361,
            364, 366, 367, 368, 367, 367, 367, 368, 371, 371, 373, 376, 379, 378, 377, 376, 377, 376, 379, 378, 380,
            381, 379, 380, 381, 381, 381, 380, 381, 380, 380, 377, 374, 375, 374, 372, 368, 369, 368, 368, 365, 363,
            359, 357, 356, 354, 352, 352, 353, 351, 350, 348, 346, 345, 344, 343, 342, 341, 341, 341, 342, 339, 335,
            334, 332, 334, 333, 334, 332, 330, 329, 330, 328, 326, 322, 320, 319, 319, 316, 312, 313, 312, 312, 309,
            305, 304, 301, 298, 294, 292, 290, 287, 285, 284, 281, 279, 278, 279, 278, 277, 276, 274, 272, 272, 271,
            272, 271, 273, 271, 271, 270, 270, 274, 275, 278, 280, 278, 281, 283, 283, 282, 285, 287, 289, 288, 289,
            288, 290, 291, 294, 295, 293, 295, 293, 292, 293, 294, 292, 293, 291, 290, 292, 290, 292, 294, 292, 294,
            292, 294, 292, 294, 291, 292, 292, 291, 293, 291, 290, 291,
        ]),
        (0x102d23, [
            350, 351, 349, 349, 348, 345, 344, 342, 340, 339, 340, 341, 342, 340, 338, 339, 340, 342, 339, 341, 339,
            337, 339, 340, 340, 342, 340, 342, 343, 341, 342, 344, 342, 342, 342, 341, 343, 340, 340, 341, 343, 345,
            347, 348, 346, 344, 345, 346, 347, 344, 344, 345, 344, 343, 345, 346, 348, 348, 350, 352, 349, 348, 351,
            354, 354, 357, 355, 353, 356, 359, 361, 361, 363, 363, 362, 363, 363, 364, 364, 367, 368, 369, 369, 369,
            371, 373, 372, 371, 370, 372, 375, 375, 374, 373, 376, 375, 375, 377, 375, 374, 373, 373, 373, 373, 374,
            375, 375, 373, 373, 373, 376, 377, 376, 374, 372, 371, 373, 372, 372, 374, 376, 373, 371, 374, 375, 375,
            373, 373, 373, 373, 377, 377, 376, 375, 377, 379, 381, 383, 381, 381, 381, 381, 384, 385, 384, 387, 388,
            389, 388, 386, 385, 387, 389, 389, 391, 390, 391, 393, 395, 395, 395, 395, 398, 398, 397, 395, 397, 399,
            400, 402, 403, 400, 402, 400, 399, 402, 400, 399, 398, 402, 404, 406, 404, 405, 408, 409, 412, 414, 414,
            412, 412, 414, 417, 420, 420, 418, 417, 419, 420, 422, 420,
        ]),
    ]
    var body: some View {
        Canvas { context, size in
            context.scaleBy(x: size.width / 400, y: size.height / 400)
            let sky = Gradient(colors: [0xa5c7b7, 0xe5eabc, 0xb0c975].map(ListeningColors.rgb))
            context.fill(Path(CGRect(x: 0, y: 0, width: 400, height: 400)),
                         with: .linearGradient(sky, startPoint: .zero, endPoint: CGPoint(x: 0, y: 400)))
            context.fill(ring(CGPoint(x: 141, y: 123), 69), with: .color(ListeningColors.rgb(0xf9f0c5)))
            for (color, heights) in Self.hills {
                var path = Path()
                path.move(to: CGPoint(x: 0, y: 400))
                for (index, height) in heights.enumerated() {
                    path.addLine(to: CGPoint(x: index * 2, y: height))
                }
                path.addLine(to: CGPoint(x: 400, y: 400))
                path.closeSubpath()
                context.fill(path, with: .color(ListeningColors.rgb(color)))
            }
        }
    }
}
#endif
