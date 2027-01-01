#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct LcdGlass: View {
    let tiles: [PlayerTile]

    var body: some View {
        Canvas { context, size in
            let dx = size.width / 30, dy = size.height / 40
            for tint in LcdPanel.allCases {
                let parts = tiles.filter { $0.lcd == tint }
                guard !parts.isEmpty else { continue }
                let base = ListeningColors.rgb(tint.palette.surface)
                let light = ListeningColors.rgb(tint.palette.text)
                var shape = Path()
                for tile in parts {
                    shape.addRect(CGRect(x: dx * CGFloat(tile.x), y: dy * CGFloat(tile.y),
                                         width: dx * CGFloat(tile.w), height: dy * CGFloat(tile.h)))
                }
                context.fill(shape, with: .color(base))
                var glass = context
                glass.clip(to: shape)
                let gradient = Gradient(colors: [.clear, light.opacity(0.075), .clear])
                glass.fill(shape, with: .linearGradient(gradient, startPoint: .zero,
                                                       endPoint: CGPoint(x: size.width, y: size.height)))
                var shadow = Path(), highlight = Path()
                for edge in lcdEdges(parts) {
                    let a = CGPoint(x: dx * CGFloat(edge.x), y: dy * CGFloat(edge.y))
                    let b = CGPoint(x: dx * CGFloat(edge.right), y: dy * CGFloat(edge.bottom))
                    if edge.shadow { shadow.move(to: a); shadow.addLine(to: b) }
                    else { highlight.move(to: a); highlight.addLine(to: b) }
                }
                let width = min(3, dx * 0.35, dy * 0.35)
                glass.stroke(shadow, with: .color(.black.opacity(0.52)), style: StrokeStyle(lineWidth: width * 2, lineCap: .square))
                glass.stroke(highlight, with: .color(.white.opacity(0.19)), style: StrokeStyle(lineWidth: width, lineCap: .square))
                var lines = Path()
                for y in stride(from: CGFloat.zero, to: size.height, by: 3) {
                    lines.move(to: CGPoint(x: 0, y: y))
                    lines.addLine(to: CGPoint(x: size.width, y: y))
                }
                glass.stroke(lines, with: .color(light.opacity(0.04)), lineWidth: 0.5)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}
#endif
