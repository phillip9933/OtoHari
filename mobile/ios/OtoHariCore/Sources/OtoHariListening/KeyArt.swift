#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

/// A text-only button already puts its caption in the main face. Reserve a
/// second line only when there is an icon and enough room to read both.
struct KeyLegend<Content: View>: View {
    let tile: PlayerTile?
    let height: CGFloat
    @ViewBuilder var content: () -> Content

    @ViewBuilder private var face: some View {
        if let tile, let name = tile.chosenGlyph, tile.field.button {
            if name == "none" {
                Text(tile.buttonLabel ?? tile.displayTitle).lineLimit(1).minimumScaleFactor(0.55)
                    .font(.system(size: television ? 20 : 14, weight: .semibold))
            } else {
                let size = tile.appearance.iconMode == "fill" ? height * 0.58 : CGFloat(tile.iconSize ?? 21)
                LayoutGlyph(name: name).frame(maxWidth: size, maxHeight: size)
            }
        } else { content() }
    }

    @ViewBuilder private var framed: some View {
        if let tile, tile.frameInsideKey { face.modifier(TileInnerFrame(tile: tile)) }
        else { face }
    }

    var body: some View {
        if let tile, tile.appearance.glyph != "none", let text = tile.buttonLabel, !text.isEmpty, height >= 42 {
            let caption = Text(text)
                .font(.system(size: television ? 16 : height >= 80 ? 13 : 9, weight: .bold, design: .monospaced))
                .lineLimit(1).minimumScaleFactor(0.7).fixedSize(horizontal: false, vertical: true)
                .accessibilityHidden(true)
            VStack(spacing: 0) {
                if tile.appearance.labelPosition == "above" { caption }
                framed.frame(maxWidth: .infinity, maxHeight: .infinity)
                if tile.appearance.labelPosition != "above" { caption }
            }.padding(.vertical, 3)
        } else {
            framed
        }
    }
}

struct KeyArtSample: View {
    let name: String
    var body: some View {
        ArtKeyFace(tile: PlayerTile(.toggle, 0, 0, 4, 4), art: name) {
            Image(systemName: "play.fill").font(.system(size: 17))
        }.frame(width: 46, height: 46).accessibilityHidden(true)
    }
}

/// Movement is confined to the face so key travel never changes the tap target.
struct ArtKeyFace<Content: View>: View {
    let tile: PlayerTile
    let art: String
    var pressed = false
    var focused = false
    var active = false
    @ViewBuilder let content: () -> Content

    private var round: Bool { art == "chrome" || art == "bakelite" }
    private var ink: Color {
        if let hex = tile.appearance.buttonIconColor, let rgb = Int(hex.dropFirst(), radix: 16) {
            return ListeningColors.rgb(rgb)
        }
        switch art {
        case "chrome": return ListeningColors.rgb(0x10141a)
        case "bakelite": return ListeningColors.rgb(0xffe0a7)
        case "enamel": return ListeningColors.rgb(0xfff6e8)
        case "neon": return ListeningColors.rgb(0xadfff8)
        case "print": return ListeningColors.rgb(0x211916)
        default: return ListeningColors.rgb(0x221738)
        }
    }

    private func dimensions(_ space: CGSize) -> CGSize {
        let ratio: CGFloat
        if round { ratio = 1 }
        else if tile.appearance.buttonOrientation == "horizontal" { ratio = 1.75 }
        else if tile.appearance.buttonOrientation == "vertical" { ratio = 0.73 }
        else { return space }
        let width = min(space.width, space.height * ratio)
        return CGSize(width: width, height: width / ratio)
    }

    var body: some View {
        GeometryReader { area in
            let size = dimensions(area.size)
            let unit = min(size.width, size.height)
            ZStack {
                PaintedKey(art: art, active: active).equatable().accessibilityHidden(true)
                KeyLegend(tile: tile, height: size.height, content: content)
                    .foregroundStyle(ink)
                    .padding(.horizontal, unit * (round ? 0.14 : 0.10))
                    .padding(.vertical, unit * 0.09).padding(.bottom, unit * 0.05)
            }
            .frame(width: size.width, height: size.height)
            .scaleEffect(pressed ? 0.96 : 1)
            .offset(y: pressed ? min(2, size.height * 0.05) : 0)
            .overlay {
                if focused { RoundedRectangle(cornerRadius: round ? unit / 2 : unit * 0.12).strokeBorder(.white, lineWidth: 2) }
            }
            .position(x: area.size.width / 2, y: area.size.height / 2)
        }.padding(2).contentShape(Rectangle())
    }
}

private struct PaintedKey: View, Equatable {
    let art: String
    let active: Bool

    private func disc(_ context: inout GraphicsContext, _ side: CGFloat) {
        let center = CGPoint(x: side / 2, y: side * 0.474)
        func circle(_ r: CGFloat) -> Path {
            Path(ellipseIn: CGRect(x: center.x - r * side, y: center.y - r * side, width: 2 * r * side, height: 2 * r * side))
        }
        let end = CGPoint(x: 0, y: side)
        context.fill(Path(ellipseIn: CGRect(x: 0, y: 0, width: side, height: side)), with: .color(ListeningColors.rgb(0x100d0e)))
        let rim = Gradient(colors: [0xf5e6c7, 0x674b36, 0x271b19].map(ListeningColors.rgb))
        context.fill(circle(0.47), with: .linearGradient(rim, startPoint: .zero, endPoint: end))
        context.fill(circle(0.44), with: .color(ListeningColors.rgb(0x160f0e)))
        if art == "chrome" {
            let stops = [0x999fa4, 0xf5f6f4, 0xa7acb0, 0xe3e0d9, 0x93989e, 0xfafafa, 0xadb2b6, 0xe1ded8, 0x999fa4]
            context.fill(circle(0.414), with: .conicGradient(Gradient(colors: stops.map(ListeningColors.rgb)), center: center))
            for index in 1...16 {
                context.stroke(circle(0.024 * CGFloat(index)), with: .color(.black.opacity(0.10)), lineWidth: side * 0.005)
            }
        } else {
            let resin = Gradient(colors: [0x75422a, 0x482317, 0x261411].map(ListeningColors.rgb))
            let light = CGPoint(x: side * 0.38, y: side * 0.22)
            context.fill(circle(0.414), with: .radialGradient(resin, center: light, startRadius: 0, endRadius: side * 0.68))
            var ridges = Path()
            for index in 0..<48 {
                let a = CGFloat(index) * .pi / 24
                ridges.move(to: CGPoint(x: center.x + cos(a) * side * 0.409, y: center.y + sin(a) * side * 0.409))
                ridges.addLine(to: CGPoint(x: center.x + cos(a) * side * 0.347, y: center.y + sin(a) * side * 0.347))
            }
            context.stroke(ridges, with: .color(.black.opacity(0.55)), style: StrokeStyle(lineWidth: side * 0.016, lineCap: .round))
            context.stroke(circle(0.34), with: .color(.black.opacity(0.47)), lineWidth: side * 0.022)
        }
        let sheen = Gradient(colors: [.white.opacity(0.60), .clear, .black.opacity(0.28)])
        context.stroke(circle(0.399), with: .linearGradient(sheen, startPoint: .zero, endPoint: end), lineWidth: side * 0.024)
    }

    private func cap(_ context: inout GraphicsContext, _ size: CGSize, _ unit: CGFloat) {
        let area = CGRect(origin: .zero, size: size)
        let end = CGPoint(x: 0, y: size.height)
        switch art {
        case "enamel":
            let lacquer = Gradient(stops: [
                .init(color: ListeningColors.rgb(0xff6049), location: 0),
                .init(color: ListeningColors.rgb(0xd5232a), location: 0.43),
                .init(color: ListeningColors.rgb(0xaa1119), location: 0.47),
                .init(color: ListeningColors.rgb(0xdb2726), location: 0.86),
                .init(color: ListeningColors.rgb(0x75161c), location: 1)
            ])
            let span = area.insetBy(dx: 0.038 * unit, dy: 0.061 * unit).offsetBy(dx: 0, dy: -0.043 * unit)
            let front = Path(roundedRect: span, cornerRadius: 0.21 * unit)
            context.fill(Path(roundedRect: area, cornerRadius: 0.24 * unit), with: .color(ListeningColors.rgb(0x300c15)))
            context.fill(front, with: .linearGradient(lacquer, startPoint: .zero, endPoint: end))
            let gleam = Gradient(colors: [.white.opacity(0.68), .clear, .white.opacity(0.28)])
            context.stroke(front, with: .linearGradient(gleam, startPoint: .zero, endPoint: end), lineWidth: 0.03 * unit)
        case "neon":
            let plate = Gradient(colors: [0x33215d, 0x08192d, 0x291439].map(ListeningColors.rgb))
            let outer = Path(roundedRect: area, cornerRadius: 0.28 * unit)
            context.fill(outer, with: .linearGradient(plate, startPoint: .zero, endPoint: CGPoint(x: size.width, y: size.height)))
            let light = Path(roundedRect: area.insetBy(dx: unit * 0.086, dy: unit * 0.086), cornerRadius: 0.20 * unit)
            let glow = ListeningColors.rgb(0x22fff1)
            context.stroke(light, with: .color(glow.opacity(0.14)), lineWidth: unit * 0.165)
            context.stroke(light, with: .color(glow.opacity(0.35)), lineWidth: unit * 0.084)
            context.stroke(light, with: .color(ListeningColors.rgb(0x94fff8)), lineWidth: unit * 0.032)
        case "print":
            let span = CGRect(x: 0, y: 0, width: size.width - 0.10 * unit, height: size.height - 0.12 * unit)
            for rect in [span, span.offsetBy(dx: 0.10 * unit, dy: 0.12 * unit)] {
                context.fill(Path(roundedRect: rect, cornerRadius: 0.085 * unit), with: .color(ListeningColors.rgb(0x211916)))
            }
            let face = span.insetBy(dx: unit * 0.045, dy: unit * 0.045)
            context.fill(Path(roundedRect: face, cornerRadius: 0.05 * unit), with: .color(ListeningColors.rgb(0xffcc52)))
        default:
            let p = unit / 16
            func step(_ inset: CGFloat, _ bottom: CGFloat, _ color: Int) {
                let x = inset * p, y = x, w = size.width - x - min(p, x), h = size.height - y - bottom * p
                var shape = Path()
                shape.addRect(CGRect(x: x + p, y: y, width: w - 2 * p, height: h))
                shape.addRect(CGRect(x: x, y: y + p, width: w, height: h - 2 * p))
                context.fill(shape, with: .color(ListeningColors.rgb(color)))
            }
            step(0, 0, 0x23183e)
            step(1, 1, 0x7954ad)
            step(1, 3, 0xf8ebff)
            step(2, 3, 0xcfaffe)
        }
    }

    var body: some View {
        Canvas { context, size in
            let unit = min(size.width, size.height)
            guard unit > 0 else { return }
            if art == "chrome" || art == "bakelite" { disc(&context, unit) }
            else { cap(&context, size, unit) }
            if active {
                var lamp = Path()
                lamp.move(to: CGPoint(x: size.width / 2 - 0.106 * unit, y: 0.16 * unit))
                lamp.addLine(to: CGPoint(x: size.width / 2 + 0.106 * unit, y: 0.16 * unit))
                context.stroke(lamp, with: .color(.black), style: StrokeStyle(lineWidth: unit * 0.079, lineCap: .round))
                context.stroke(lamp, with: .color(ListeningColors.rgb(0xffa437)), style: StrokeStyle(lineWidth: unit * 0.045, lineCap: .round))
            }
        }
    }
}
#endif
