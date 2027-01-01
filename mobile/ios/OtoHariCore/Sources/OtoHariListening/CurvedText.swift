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

struct TypeArtSample: View {
    let name: String
    private var tile: PlayerTile {
        var tile = PlayerTile(.title, 0, 0, 5, 4)
        tile.align = .center
        tile.typeArt = name
        tile.appearance.textSize = "large"
        return tile
    }
    var body: some View {
        StyledDeckCaption(tile: tile, text: "Aa").frame(height: television ? 72 : 44).accessibilityHidden(true)
    }
}

/// The same defaults drive the editor, still samples, marquee and curved lettering.
/// An explicit font weight or tracking value in the layout wins over the preset.
private struct LetterArt: ViewModifier {
    let name: String?
    let ink: Color
    let edge: Color
    var weight: TileFontWeight? {
        switch name {
        case "engraved": return .semibold
        case "slab", "pixel", "poster": return .heavy
        case "typewriter": return .regular
        case "neon": return .medium
        default: return nil
        }
    }
    var tracking: CGFloat? {
        switch name {
        case "engraved": return 1.5
        case "slab": return -0.18
        case "neon": return 0.8
        case "poster": return 0.38
        case "typewriter": return 0.28
        case "pixel": return 1
        default: return nil
        }
    }
    var design: Font.Design? {
        switch name {
        case "slab": return .serif
        case "typewriter", "pixel": return .monospaced
        case .some: return .default
        default: return nil
        }
    }
    var width: CGFloat {
        switch name {
        case "slab": return 1.08
        case "pixel": return 1.2
        case "poster": return 0.86
        default: return 1
        }
    }
    func body(content: Content) -> some View {
        switch name {
        case "engraved": content.shadow(color: edge.opacity(0.83), radius: 0.45, y: 1)
        case "slab": content.shadow(color: edge.opacity(0.46), radius: 0, x: 1, y: 1)
        case "neon": content.shadow(color: ink.opacity(0.95), radius: 4.5)
        case "pixel": content.shadow(color: edge.opacity(0.8), radius: 0, x: 1, y: 1.5)
        default: content
        }
    }
}

/// Scale the glyphs within the available width, preserving the cell's alignment.
private struct PrintWidth: ViewModifier {
    let scale: CGFloat
    func body(content: Content) -> some View {
        if scale == 1 { content }
        else {
            GeometryReader { area in
                content.frame(width: area.size.width / scale, height: area.size.height)
                    .scaleEffect(x: scale, y: 1, anchor: .topLeading)
            }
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
    var rim = false
    var widthScale: CGFloat = 1
    var poster = false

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
        let baseFont = Font.system(size: fontSize, weight: fontWeight.swiftUIWeight, design: fontDesign)
        let swiftFont = poster ? baseFont.italic() : baseFont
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
                let widths = characters.map { max(1, (String($0) as NSString).size(withAttributes: [.font: uiFont]).width * widthScale) }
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
                            layer.scaleBy(x: widthScale, y: 1)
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

    /// The frame already represents the selected record radius. Keep its
    /// centre fixed and truncate long titles instead of shrinking the circle.
    private func rimPlacements(
        _ characters: [Character], _ widths: [CGFloat], topArch: Bool, lineHeight: CGFloat, bounds: CGSize
    ) -> (items: [GlyphPlacement], minX: CGFloat, minY: CGFloat, scale: CGFloat, originX: CGFloat, originY: CGFloat) {
        let side = min(bounds.width, bounds.height)
        let scale = min(1, max(0.01, side * 0.104 / max(1, lineHeight)))
        let radius = max(1, side * 0.44 / scale)
        let extent = CGFloat(abs(PlayerTile.clampCurveAngle(angle))) * .pi / 180
        let available = max(0, radius * extent - 4)
        var fitted = [(Character, CGFloat)]()
        var width: CGFloat = 0
        for (index, character) in characters.enumerated() {
            let advance = widths[index] + (index == 0 ? 0 : tracking)
            if width + advance > available {
                let mark = min(available, fontSize * widthScale)
                while !fitted.isEmpty, width + mark + tracking > available {
                    let glyph = fitted.removeLast()
                    width -= glyph.1 + (fitted.isEmpty ? 0 : tracking)
                }
                if available >= mark && mark > 0 {
                    width += mark + (fitted.isEmpty ? 0 : tracking)
                    fitted.append(("…", mark))
                }
                break
            }
            width += advance
            fitted.append((character, widths[index]))
        }
        var cursor = -width / 2
        let sign: CGFloat = topArch ? 1 : -1
        let items = fitted.map { item in
            let theta = (cursor + item.1 / 2) / radius
            cursor += item.1 + tracking
            return GlyphPlacement(char: item.0, x: radius * sin(theta), y: -sign * radius * cos(theta),
                                  rotation: .radians(Double(sign * theta)), width: item.1)
        }
        return (items, 0, 0, scale, bounds.width / 2, bounds.height / 2)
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
        if rim {
            return rimPlacements(characters, widths, topArch: topArch, lineHeight: lineHeight, bounds: bounds)
        }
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
        case .display: return tile.lcd == nil ? ListeningColors.rgb(0xaefcde) : colors.text
        case .label: return ListeningColors.rgb(0x262323)
        case .engraved: return colors.text
        default: return hearth ? ListeningColors.rgb(0xfff3dc) : (tile.field == .title ? colors.accent : colors.muted)
        }
    }
    private var background: Color {
        switch style {
        case .display: return tile.lcd == nil ? ListeningColors.rgb(0x0f1919) : .clear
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
        if !tile.hasCustomTextEffects && tile.typeArt == nil && tile.rim == nil {
            DeckCaption(tile: tile, text: text, hearth: hearth)
        } else {
            enhancedBody
        }
    }

    private var enhancedBody: some View {
        let isTitle = tile.field == .title
        let rim = tile.rim != nil
        let foreground = rim ? ListeningColors.rgb(0xfff9ea) : ink
        let activeColor = focused ? colors.onAccent : foreground
        let lightBackground = !rim && (style == .label || (!colors.dark && style != .display))
        let edge: Color = lightBackground ? .white : .black
        let art = LetterArt(name: tile.typeArt, ink: activeColor, edge: edge)
        let resolvedWeight = tile.fontWeight ?? art.weight ?? (isTitle ? .bold : .regular)
        let resolvedDesign = art.design ?? design
        let baseSize: CGFloat = {
            switch tile.appearance.textSize {
            case "small": return isTitle ? 15 : 12
            case "large": return isTitle ? 22 : 17
            default: return isTitle ? 17 : 15
            }
        }()
        let pointSize = baseSize * (television ? 1.55 : 1.0)
        let tracking = tile.letterSpacing.map { CGFloat($0) } ?? art.tracking ?? (style == .engraved ? 1 : 0)
        let outlineColor = edge.opacity(0.85)
        let shadow = tile.textShadow == true
        let outline = rim || tile.textOutline == true
        let requested = tile.curveAngle ?? 0
        let span = abs(requested) < 1 ? 110 : abs(requested)
        let curve = rim ? (tile.rim == "above" ? span : -span) : requested

        return Group {
            if abs(curve) >= 0.5 {
                CurvedText(
                    text: text,
                    angle: curve,
                    radiusMultiplier: tile.curveRadius ?? 1.0,
                    fontSize: pointSize,
                    fontWeight: resolvedWeight,
                    fontDesign: resolvedDesign,
                    tracking: tracking,
                    color: activeColor,
                    shadow: shadow,
                    outline: outline,
                    outlineColor: outlineColor,
                    horizontalAlign: tile.align,
                    verticalAlign: tile.appearance.vAlign,
                    rim: rim,
                    widthScale: art.width,
                    poster: tile.typeArt == "poster"
                )
                .padding(.horizontal, rim ? 0 : tile.captionFaceInset)
            } else {
                let baseFont = Font.system(size: pointSize, weight: resolvedWeight.swiftUIWeight, design: resolvedDesign)
                let swiftFont = tile.typeArt == "poster" ? baseFont.italic() : baseFont
                let uiFont = CurvedText.makeUIFont(size: pointSize, weight: resolvedWeight.uiKitWeight, design: resolvedDesign.uiKitDesign)
                let vertical: VerticalAlignment = tile.appearance.vAlign == "start" ? .top : tile.appearance.vAlign == "end" ? .bottom : .center
                let alignment = Alignment(horizontal: tile.align.frameAlignment.horizontal, vertical: vertical)
                let straightContent = Group {
                    if tile.marquee == true {
                        MarqueeCaptionText(
                            text: tile.captionForDisplay(text),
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
                .modifier(PrintWidth(scale: art.width))
                .padding(.horizontal, tile.captionFaceInset)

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
        .modifier(art)
        .clipped()
        .background(focused ? colors.accent : (rim ? .clear : background), in: RoundedRectangle(cornerRadius: 5))
        .padding(rim ? 0 : 2)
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
                    .lineLimit(1)
                    .offset(x: offset)
                    .frame(width: area.size.width, height: area.size.height,
                           alignment: Alignment(horizontal: .leading, vertical: alignment.vertical))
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
