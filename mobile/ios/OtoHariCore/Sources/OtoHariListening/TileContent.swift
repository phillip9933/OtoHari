#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

/// Clip only the outer half-ring. The centre remains available for artwork,
/// lyrics, tonearm and playback gestures, including in the editor.
struct RimHitShape: Shape {
    let above: Bool

    func path(in rect: CGRect) -> Path {
        let center = CGPoint(x: rect.midX, y: rect.midY)
        let side = min(rect.width, rect.height)
        let start = Angle.degrees(above ? 180 : 0)
        let end = Angle.degrees(above ? 360 : 180)
        var result = Path()
        result.addArc(center: center, radius: side * 0.5, startAngle: start, endAngle: end, clockwise: false)
        result.addArc(center: center, radius: side * 0.36, startAngle: end, endAngle: start, clockwise: true)
        result.closeSubpath()
        return result
    }
}

private struct FollowArmKey: EnvironmentKey {
    static let defaultValue = true
}
private struct DeckPlayingKey: EnvironmentKey {
    static let defaultValue = true
}
extension EnvironmentValues {
    var studioFollowArm: Bool {
        get { self[FollowArmKey.self] }
        set { self[FollowArmKey.self] = newValue }
    }
    var deckPlaying: Bool {
        get { self[DeckPlayingKey.self] }
        set { self[DeckPlayingKey.self] = newValue }
    }
}

extension PlayerTile {
    var tileAlignment: Alignment {
        let vertical: VerticalAlignment = appearance.vAlign == "start" ? .top : appearance.vAlign == "end" ? .bottom : .center
        return Alignment(horizontal: align.frameAlignment.horizontal, vertical: vertical)
    }
    var frameInsideKey: Bool { field.button && field != .rating && field != .upNext }
    var chosenGlyph: String? {
        guard field.canChooseIcon, let glyph = appearance.glyph, glyph != "default" else { return nil }
        return glyph
    }
}

/// Custom symbols change the appearance only. The original Button action,
/// selected state, focus and accessibility label stay on the control.
struct LayoutGlyph: View {
    let name: String
    private var symbol: String {
        switch name {
        case "play": return "play"
        case "circle-play": return "play.circle"
        case "square-play": return "play.square"
        case "skip-back": return "backward.end"
        case "skip-forward": return "forward.end"
        case "rewind": return "backward"
        case "fast-forward": return "forward"
        case "shuffle": return "shuffle"
        case "repeat": return "repeat"
        case "heart": return "heart"
        case "star": return "star"
        case "disc": return "opticaldisc"
        case "music": return "music.note"
        case "user-round": return "person"
        case "album": return "square.stack"
        case "type": return "textformat"
        case "list": return "list.bullet"
        case "plus": return "plus"
        case "download": return "arrow.down.to.line"
        case "settings": return "slider.horizontal.3"
        case "cast": return "airplayaudio"
        case "chevron-down": return "chevron.down"
        case "volume": return "speaker.wave.2"
        default: return "music.note"
        }
    }
    var body: some View {
        Image(systemName: symbol).resizable().scaledToFit().accessibilityHidden(true)
    }
}

/// Align within the original cell instead of changing the grid or its hit target.
/// On keys this goes inside the faceplate, so its bezel keeps its original dimensions.
struct TileInnerFrame: ViewModifier {
    let tile: PlayerTile
    func body(content: Content) -> some View {
        if let percent = tile.appearance.contentWidth, percent < 100 {
            GeometryReader { area in
                content.frame(width: area.size.width * CGFloat(percent) / 100,
                              height: area.size.height, alignment: tile.tileAlignment)
                    .frame(width: area.size.width, height: area.size.height, alignment: tile.tileAlignment)
            }
        } else if tile.appearance.vAlign != nil && !tile.field.metadata {
            content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: tile.tileAlignment)
        } else { content }
    }
}

struct TileContentFrame: ViewModifier {
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile

    private var caption: String? { tile.field.button ? nil : tile.buttonLabel }
    private var graphic: String? {
        guard !tile.field.button, tile.chosenGlyph != "none" else { return nil }
        return tile.chosenGlyph
    }

    @ViewBuilder private func inside(_ content: Content) -> some View {
        if caption == nil && graphic == nil { content }
        else {
            let above = tile.appearance.labelPosition == "above"
            VStack(alignment: tile.tileAlignment.horizontal, spacing: 0) {
                if above { label }
                HStack(alignment: tile.tileAlignment.vertical, spacing: 4) {
                    if let graphic {
                        let side = CGFloat(tile.iconSize ?? 18)
                        LayoutGlyph(name: graphic).frame(width: side, height: side).foregroundStyle(colors.text)
                    }
                    content.frame(maxWidth: .infinity, alignment: tile.tileAlignment)
                }
                if !above { label }
            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: tile.tileAlignment)
        }
    }

    @ViewBuilder private var label: some View {
        if let caption {
            Text(caption).font(.system(size: television ? 16 : 11)).lineLimit(1)
                .foregroundStyle(colors.muted).layoutPriority(1)
        }
    }

    func body(content: Content) -> some View {
        if tile.rim != nil { content }
        else if tile.frameInsideKey { content.padding(tile.contentPadding) }
        else { inside(content).modifier(TileInnerFrame(tile: tile)).padding(tile.contentPadding) }
    }
}
#endif
