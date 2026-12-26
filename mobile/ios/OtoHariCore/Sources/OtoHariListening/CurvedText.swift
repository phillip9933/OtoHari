#if os(tvOS) || os(iOS)
import SwiftUI
import UIKit
import OtoHariCore

extension TileFontWeight {
    var swiftUIWeight: Font.Weight {
        switch self {
        case .regular: return .regular
        case .medium: return .medium
        case .semibold: return .semibold
        case .bold: return .bold
        case .heavy: return .heavy
        }
    }

    var uiKitWeight: UIFont.Weight {
        switch self {
        case .regular: return .regular
        case .medium: return .medium
        case .semibold: return .semibold
        case .bold: return .bold
        case .heavy: return .heavy
        }
    }
}

private extension Font.Design {
    var uiKitDesign: UIFontDescriptor.SystemDesign {
        switch self {
        case .serif: return .serif
        case .monospaced: return .monospaced
        case .rounded: return .rounded
        default: return .default
        }
    }
}

/// Renders text along a circular arc (positive angle = top arch curving downward;
/// negative angle = bottom bowl curving upward) while preserving VoiceOver accessibility.
struct CurvedText: View {
    let text: String
    let angle: Double
    var radiusMultiplier: Double = 1.0
    var fontSize: CGFloat = 17
    var fontWeight: TileFontWeight = .regular
    var fontDesign: Font.Design = .default
    var tracking: CGFloat = 0
    var color: Color = .primary
    var shadow: Bool = false
    var outline: Bool = false
    var outlineColor: Color = .black.opacity(0.85)
    var horizontalAlign: TileAlign = .center
    var verticalAlign: String? = nil

    private struct GlyphPlacement {
        let char: Character
        let x: CGFloat
        let y: CGFloat
        let rotation: Angle
        let width: CGFloat
    }

    static func makeUIFont(size: CGFloat, weight: UIFont.Weight, design: UIFontDescriptor.SystemDesign) -> UIFont {
        let base = UIFont.systemFont(ofSize: size, weight: weight)
        if let descriptor = base.fontDescriptor.withDesign(design) {
            return UIFont(descriptor: descriptor, size: size)
        }
        return base
    }

    var body: some View {
        let characters = Array(text)
        let clampedAngle = PlayerTile.clampCurveAngle(angle)
        let clampedRadius = PlayerTile.clampCurveRadius(radiusMultiplier)
        let swiftFont = Font.system(size: fontSize, weight: fontWeight.swiftUIWeight, design: fontDesign)
        if characters.isEmpty {
            Color.clear
        } else if abs(clampedAngle) < 0.5 {
            Text(text)
                .font(swiftFont)
                .tracking(tracking)
                .foregroundStyle(color)
                .shadow(color: shadow ? .black.opacity(0.6) : .clear, radius: shadow ? 2.5 : 0, x: 0, y: shadow ? 1.5 : 0)
                .accessibilityLabel(Text(text))
        } else {
            GeometryReader { area in
                let uiFont = Self.makeUIFont(size: fontSize, weight: fontWeight.uiKitWeight, design: fontDesign.uiKitDesign)
                let widths = characters.map { max(1, (String($0) as NSString).size(withAttributes: [.font: uiFont]).width) }
                let totalWidth = max(1, widths.reduce(0, +) + CGFloat(max(0, characters.count - 1)) * tracking)
                let topArch = clampedAngle > 0
                let theta = CGFloat(abs(clampedAngle) * .pi / 180)
                let nominalWidth = max(totalWidth, max(1, area.size.width) * 0.45)
                let rawRadius = (nominalWidth / theta) * CGFloat(clampedRadius)
                let minSafeRadius = totalWidth / CGFloat(1.75 * .pi)
                let radius = max(rawRadius, minSafeRadius)
                let lineHeight = max(fontSize, uiFont.lineHeight)

                let layout = computePlacements(
                    characters: characters,
                    widths: widths,
                    totalWidth: totalWidth,
                    radius: radius,
                    topArch: topArch,
                    lineHeight: lineHeight,
                    bounds: area.size
                )

                Canvas { context, _ in
                    let outlineOffsets: [(CGFloat, CGFloat)] = outline
                        ? [(-1.1, -1.1), (0, -1.1), (1.1, -1.1), (-1.1, 0), (1.1, 0), (-1.1, 1.1), (0, 1.1), (1.1, 1.1)]
                        : []
                    for item in layout.items {
                        let px = layout.originX + (item.x - layout.minX) * layout.scale
                        let py = layout.originY + (item.y - layout.minY) * layout.scale
                        let glyph = String(item.char)
                        context.drawLayer { layer in
                            layer.translateBy(x: px, y: py)
                            layer.scaleBy(x: layout.scale, y: layout.scale)
                            layer.rotate(by: item.rotation)
                            if outline {
                                let strokeText = layer.resolve(
                                    Text(glyph).font(swiftFont).foregroundColor(outlineColor)
                                )
                                for (ox, oy) in outlineOffsets {
                                    layer.draw(strokeText, at: CGPoint(x: ox, y: oy), anchor: .center)
                                }
                            }
                            let fillText = layer.resolve(
                                Text(glyph).font(swiftFont).foregroundColor(color)
                            )
                            layer.draw(fillText, at: .zero, anchor: .center)
                        }
                    }
                }
                .shadow(color: shadow ? .black.opacity(0.6) : .clear, radius: shadow ? 2.5 : 0, x: 0, y: shadow ? 1.5 : 0)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(text))
        }
    }

    private func computePlacements(
        characters: [Character],
        widths: [CGFloat],
        totalWidth: CGFloat,
        radius: CGFloat,
        topArch: Bool,
        lineHeight: CGFloat,
        bounds: CGSize
    ) -> (items: [GlyphPlacement], minX: CGFloat, minY: CGFloat, scale: CGFloat, originX: CGFloat, originY: CGFloat) {
        var items = [GlyphPlacement]()
        items.reserveCapacity(characters.count)
        var cursor = -totalWidth / 2
        var minX = CGFloat.greatestFiniteMagnitude
        var maxX = -CGFloat.greatestFiniteMagnitude
        var minY = CGFloat.greatestFiniteMagnitude
        var maxY = -CGFloat.greatestFiniteMagnitude

        for (index, ch) in characters.enumerated() {
            let w = widths[index]
            let mid = cursor + w / 2
            let angleRad = mid / radius
            let gx = radius * sin(angleRad)
            let gy = topArch ? radius * (1 - cos(angleRad)) : -radius * (1 - cos(angleRad))
            let rot = Angle(radians: Double(topArch ? angleRad : -angleRad))
            items.append(GlyphPlacement(char: ch, x: gx, y: gy, rotation: rot, width: w))
            let halfExtent = max(w, lineHeight) * 0.55
            minX = min(minX, gx - halfExtent)
            maxX = max(maxX, gx + halfExtent)
            minY = min(minY, gy - halfExtent)
            maxY = max(maxY, gy + halfExtent)
            cursor += w + tracking
        }

        let arcW = max(1, maxX - minX)
        let arcH = max(1, maxY - minY)
        let pad: CGFloat = outline ? 4 : 2
        let availW = max(1, bounds.width - pad * 2)
        let availH = max(1, bounds.height - pad * 2)
        let scale = min(1, min(availW / arcW, availH / arcH))
        let scaledW = arcW * scale
        let scaledH = arcH * scale

        let originX: CGFloat
        switch horizontalAlign {
        case .start: originX = pad
        case .end: originX = bounds.width - pad - scaledW
        case .center: originX = (bounds.width - scaledW) / 2
        }

        let originY: CGFloat
        switch verticalAlign {
        case "start": originY = pad
        case "end": originY = bounds.height - pad - scaledH
        default: originY = (bounds.height - scaledH) / 2
        }

        return (items, minX, minY, scale, originX, originY)
    }
}

/// Renders player metadata captions with expanded typography, marquee scrolling, and curved-text support,
/// delegating straight legacy captions to `DeckCaption` for identical rendering.
struct StyledDeckCaption: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.isFocused) private var focused
    let tile: PlayerTile
    let text: String
    var hearth = false

    private var style: InfoStyle { tile.infoStyle ?? .plain }
    private var ink: Color {
        switch style {
        case .display: return ListeningColors.rgb(0xaefcde)
        case .label: return ListeningColors.rgb(0x262323)
        case .engraved: return colors.text
        default: return hearth ? ListeningColors.rgb(0xfff3dc) : (tile.field == .title ? colors.accent : colors.muted)
        }
    }
    private var background: Color {
        switch style {
        case .display: return ListeningColors.rgb(0x0f1919)
        case .label: return ListeningColors.rgb(0xece5d3)
        default: return .clear
        }
    }
    private var design: Font.Design {
        switch style {
        case .sleeve: return .serif
        case .display, .label: return .monospaced
        default: return .default
        }
    }

    var body: some View {
        if !tile.hasCustomTextEffects {
            DeckCaption(tile: tile, text: text, hearth: hearth)
        } else {
            enhancedBody
        }
    }

    private var enhancedBody: some View {
        let isTitle = tile.field == .title
        let resolvedWeight = tile.fontWeight ?? (isTitle ? .bold : .regular)
        let baseSize: CGFloat = {
            switch tile.appearance.textSize {
            case "small": return isTitle ? 15 : 12
            case "large": return isTitle ? 22 : 17
            default: return isTitle ? 17 : 15
            }
        }()
        let pointSize = baseSize * (television ? 1.55 : 1.0)
        let tracking = tile.letterSpacing.map { CGFloat($0) } ?? (style == .engraved ? 1 : 0)
        let activeColor = focused ? colors.onAccent : ink
        let outlineColor = (style == .label || (!colors.dark && style != .display))
            ? Color.white.opacity(0.85)
            : Color.black.opacity(0.85)
        let shadow = tile.textShadow == true
        let outline = tile.textOutline == true
        let curve = tile.curveAngle ?? 0

        return Group {
            if abs(curve) >= 0.5 {
                CurvedText(
                    text: text,
                    angle: curve,
                    radiusMultiplier: tile.curveRadius ?? 1.0,
                    fontSize: pointSize,
                    fontWeight: resolvedWeight,
                    fontDesign: design,
                    tracking: tracking,
                    color: activeColor,
                    shadow: shadow,
                    outline: outline,
                    outlineColor: outlineColor,
                    horizontalAlign: tile.align,
                    verticalAlign: tile.appearance.vAlign
                )
                .padding(.horizontal, style == .display || style == .label ? 6 : 0)
            } else {
                let swiftFont = Font.system(size: pointSize, weight: resolvedWeight.swiftUIWeight, design: design)
                let uiFont = CurvedText.makeUIFont(size: pointSize, weight: resolvedWeight.uiKitWeight, design: design.uiKitDesign)
                let vertical: VerticalAlignment = tile.appearance.vAlign == "start" ? .top : tile.appearance.vAlign == "end" ? .bottom : .center
                let alignment = Alignment(horizontal: tile.align.frameAlignment.horizontal, vertical: vertical)
                let straightContent = Group {
                    if tile.marquee == true {
                        MarqueeCaptionText(
                            text: text,
                            font: swiftFont,
                            uiFont: uiFont,
                            tracking: tracking,
                            color: activeColor,
                            shadow: shadow,
                            outline: outline,
                            outlineColor: outlineColor,
                            alignment: alignment
                        )
                    } else {
                        straightText(
                            font: swiftFont,
                            tracking: tracking,
                            color: activeColor,
                            shadow: shadow,
                            outline: outline,
                            outlineColor: outlineColor,
                            alignment: alignment
                        )
                    }
                }
                .padding(.horizontal, style == .display || style == .label ? 8 : 0)

                if tile.appearance.textOrientation == "vertical" {
                    GeometryReader { area in
                        straightContent
                            .frame(width: area.size.height, height: area.size.width)
                            .rotationEffect(.degrees(90))
                            .position(x: area.size.width / 2, y: area.size.height / 2)
                    }
                } else {
                    straightContent
                }
            }
        }
        .clipped()
        .background(focused ? colors.accent : background, in: RoundedRectangle(cornerRadius: 5))
        .padding(2)
    }

    private func straightText(
        font: Font,
        tracking: CGFloat,
        color: Color,
        shadow: Bool,
        outline: Bool,
        outlineColor: Color,
        alignment: Alignment
    ) -> some View {
        let textAlignment: TextAlignment = tile.align == .start ? .leading : tile.align == .end ? .trailing : .center
        return ZStack {
            if outline {
                let offsets: [(CGFloat, CGFloat)] = [
                    (-1, -1), (0, -1), (1, -1), (-1, 0), (1, 0), (-1, 1), (0, 1), (1, 1)
                ]
                ForEach(offsets.indices, id: \.self) { index in
                    straightLine(outlineColor, font: font, tracking: tracking, textAlignment: textAlignment)
                        .offset(x: offsets[index].0, y: offsets[index].1)
                        .accessibilityHidden(true)
                }
            }
            straightLine(color, font: font, tracking: tracking, textAlignment: textAlignment)
        }
        .shadow(color: shadow ? .black.opacity(0.6) : .clear, radius: shadow ? 2.5 : 0, x: 0, y: shadow ? 1.5 : 0)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: alignment)
    }

    @ViewBuilder
    private func straightLine(_ fill: Color, font: Font, tracking: CGFloat, textAlignment: TextAlignment) -> some View {
        Group {
            if tile.maxLines == 0 {
                Text(text).lineLimit(nil)
            } else {
                Text(text).lineLimit(tile.maxLines, reservesSpace: tile.appearance.reserveLines == true)
            }
        }
        .font(font)
        .tracking(tracking)
        .foregroundStyle(fill)
        .minimumScaleFactor(0.6)
        .multilineTextAlignment(textAlignment)
    }
}

private struct MarqueeCaptionText: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let text: String
    let font: Font
    let uiFont: UIFont
    let tracking: CGFloat
    let color: Color
    let shadow: Bool
    let outline: Bool
    let outlineColor: Color
    let alignment: Alignment

    @State private var start = Date()

    private static func measureWidth(_ text: String, font: UIFont, tracking: CGFloat) -> CGFloat {
        let base = (text as NSString).size(withAttributes: [.font: font]).width
        let extra = CGFloat(max(0, text.count - 1)) * tracking
        return max(0, base + extra)
    }

    var body: some View {
        GeometryReader { area in
            let measured = Self.measureWidth(text, font: uiFont, tracking: tracking)
            let needsScroll = measured > area.size.width + 2 && !reduceMotion
            if needsScroll {
                let gap: CGFloat = 36
                let cycle = measured + gap
                let speed: Double = 34
                let pause: Double = 1.4
                let totalPeriod = pause + Double(cycle) / speed
                TimelineView(.animation(minimumInterval: nil, paused: false)) { timeline in
                    let elapsed = max(0, timeline.date.timeIntervalSince(start))
                    let phase = elapsed.truncatingRemainder(dividingBy: totalPeriod)
                    let progress = max(0, phase - pause)
                    let offset = -CGFloat(progress * speed)
                    HStack(spacing: gap) {
                        styledLine.fixedSize(horizontal: true, vertical: false)
                        styledLine.fixedSize(horizontal: true, vertical: false)
                            .accessibilityHidden(true)
                    }
                    .offset(x: offset)
                    .frame(height: area.size.height, alignment: alignment)
                }
                .clipped()
                .onAppear { start = Date() }
                .onChange(of: text) { _ in start = Date() }
            } else {
                styledLine
                    .lineLimit(1)
                    .frame(width: area.size.width, height: area.size.height, alignment: alignment)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(text))
    }

    @ViewBuilder private var styledLine: some View {
        ZStack {
            if outline {
                let offsets: [(CGFloat, CGFloat)] = [
                    (-1, -1), (0, -1), (1, -1), (-1, 0), (1, 0), (-1, 1), (0, 1), (1, 1)
                ]
                ForEach(offsets.indices, id: \.self) { index in
                    Text(text).font(font).tracking(tracking).foregroundStyle(outlineColor)
                        .offset(x: offsets[index].0, y: offsets[index].1)
                        .accessibilityHidden(true)
                }
            }
            Text(text).font(font).tracking(tracking).foregroundStyle(color)
        }
        .shadow(color: shadow ? .black.opacity(0.6) : .clear, radius: shadow ? 2.5 : 0, x: 0, y: shadow ? 1.5 : 0)
    }
}

/// Applies Symfonium-grade per-tile box styling (corner radius, background tint/opacity, border width).
struct TileBoxStyleModifier: ViewModifier {
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile

    private var tintColor: Color? {
        guard let hex = tile.backgroundTint, hex.utf8.count == 7, hex.hasPrefix("#"),
              let rgb = Int(hex.dropFirst(), radix: 16) else { return nil }
        return ListeningColors.rgb(rgb)
    }

    func body(content: Content) -> some View {
        let radius = CGFloat(tile.cornerRadius ?? 0)
        let shape = RoundedRectangle(cornerRadius: radius)
        let hasFill = tile.backgroundTint != nil || (tile.backgroundOpacity ?? 0) > 0
        let fillOpacity = tile.backgroundOpacity ?? (tile.backgroundTint != nil ? 0.35 : 0)
        let border = CGFloat(tile.borderWidth ?? 0)
        content
            .background {
                if hasFill {
                    shape.fill((tintColor ?? colors.surface).opacity(fillOpacity))
                }
            }
            .clipShape(shape)
            .overlay {
                if border > 0 {
                    shape.strokeBorder((tintColor ?? colors.line).opacity(0.85), lineWidth: border)
                        .allowsHitTesting(false)
                }
            }
    }
}

/// Renders grid-level background treatment with configurable dim & blur intensity.
struct GridBackdropLayer: View {
    @Environment(\.listeningColors) private var colors
    let treatment: GridBackgroundTreatment
    let dim: Double?
    let blur: Double?
    let artworkImage: UIImage?
    let finish: PlayerFinish

    static let sampleCover: UIImage? = Bundle.module.url(forResource: "oh_style_sample", withExtension: "webp")
        .flatMap { UIImage(contentsOfFile: $0.path) }

    private var defaultDim: Double {
        switch treatment {
        case .theme, .oledBlack: return 0
        case .albumBlur: return 0.35
        case .albumGradient: return 0.25
        case .mesh: return 0.20
        }
    }

    private var defaultBlur: Double {
        switch treatment {
        case .theme, .oledBlack: return 0
        case .albumBlur: return 0.55
        case .albumGradient: return 0.35
        case .mesh: return 0.30
        }
    }

    var body: some View {
        let dimAlpha = PlayerGrid.clampUnit(dim ?? defaultDim)
        let blurRadius = CGFloat(PlayerGrid.clampUnit(blur ?? defaultBlur) * 40)
        ZStack {
            baseLayer
                .blur(radius: blurRadius)
                .clipped()
            if dimAlpha > 0 {
                Color.black.opacity(dimAlpha * 0.85)
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    @ViewBuilder private var baseLayer: some View {
        switch treatment {
        case .theme:
            if finish == .frosted {
                LinearGradient(colors: [0x393058, 0x101527, 0x204343].map(ListeningColors.rgb),
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            } else {
                FinishBackground(finish: finish)
            }
        case .oledBlack:
            Color.black
        case .albumBlur:
            if let image = artworkImage ?? Self.sampleCover {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                LinearGradient(colors: [0x393058, 0x101527, 0x204343].map(ListeningColors.rgb),
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        case .albumGradient:
            ZStack {
                if let image = artworkImage ?? Self.sampleCover {
                    Image(uiImage: image).resizable().scaledToFill().opacity(0.45)
                }
                LinearGradient(
                    colors: [colors.accent.opacity(0.5), colors.canvas, colors.surface.opacity(0.9)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            }
        case .mesh:
            GeometryReader { proxy in
                let side = max(proxy.size.width, proxy.size.height)
                ZStack {
                    colors.canvas
                    RadialGradient(colors: [colors.accent.opacity(0.55), .clear],
                                   center: .topLeading, startRadius: 0, endRadius: side * 0.85)
                    RadialGradient(colors: [colors.action.opacity(0.40), .clear],
                                   center: .bottomTrailing, startRadius: 0, endRadius: side * 0.8)
                    RadialGradient(colors: [colors.surface.opacity(0.75), .clear],
                                   center: .center, startRadius: 0, endRadius: side * 0.65)
                }
            }
        }
    }
}
#endif
