#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

extension PlayerSkin.Media {
    var label: String {
        switch self {
        case .original: return "As designed"
        case .realistic: return "Realistic turntable"
        case .sleeve: return "Album sleeve"
        case .tape: return "Tape deck"
        case .cd: return "Compact disc"
        case .meters: return "Cover and VU meters"
        default: return rawValue.capitalized
        }
    }
}

private struct SkinKey: EnvironmentKey {
    static let defaultValue: PlayerSkin? = nil
}
extension EnvironmentValues {
    var playerSkin: PlayerSkin? {
        get { self[SkinKey.self] }
        set { self[SkinKey.self] = newValue }
    }
}

struct SkinSurface: View {
    let surface: PlayerSkin.Surface
    @Environment(\.listeningColors) private var colors

    var body: some View {
        Group {
            switch surface {
            case .theme: Color.clear
            case .graphite: FinishImage("skin_metal").overlay(.black.opacity(0.79))
            case .silver: FinishImage("skin_metal")
            case .walnut: FinishImage("skin_walnut")
            case .leather: FinishImage("skin_leather")
            case .paper: FinishImage("skin_paper")
            case .petrol, .midnight:
                let palette = surface.palette.map(ListeningColors.init) ?? colors
                LinearGradient(colors: [palette.surface, palette.canvas], startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct SkinCard: View {
    let card: PlayerSkin.Card

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: card == .paper ? 4 : 12)
        Group {
            switch card {
            case .none: Color.clear
            case .paper: SkinSurface(surface: .paper)
            case .petrol: SkinSurface(surface: .petrol)
            case .amber: ListeningColors.rgb(0x18130f)
            case .lcdAmber, .lcdGreen, .lcdCyan, .lcdSilver:
                ListeningColors.rgb(card.palette?.surface ?? 0x18130f)
            case .frosted:
                shape.fill(.ultraThinMaterial)
                    .overlay(LinearGradient(colors: [0x263044, 0x3a414e].map(ListeningColors.rgb),
                                            startPoint: .topLeading, endPoint: .bottomTrailing).opacity(0.84))
            }
        }
        .clipShape(shape)
        .overlay(shape.strokeBorder(card == .paper ? Color.black.opacity(0.45) : Color.white.opacity(0.14)))
        .shadow(color: .black.opacity(0.30), radius: 3, y: 2)
        .allowsHitTesting(false).accessibilityHidden(true)
    }
}

/// Fit a single card around adjacent metadata. An unrelated control inside that
/// rectangle splits the card into independent panels without changing hit targets.
struct SkinCardPlacement: View {
    let card: PlayerSkin.Card
    let panels: [CGRect]
    let thumbnail: CGRect?
    let image: Image?

    init(tiles: [PlayerTile], skin: PlayerSkin?, dx: CGFloat, dy: CGFloat, image: Image?) {
        self.card = skin?.card ?? .none
        self.image = image
        guard let skin, skin.card != .none, skin.card.display == nil else {
            panels = []
            thumbnail = nil
            return
        }
        func frame(_ tile: PlayerTile) -> CGRect {
            CGRect(x: CGFloat(tile.x) * dx, y: CGFloat(tile.y) * dy,
                   width: CGFloat(tile.w) * dx, height: CGFloat(tile.h) * dy)
        }
        let parts = tiles.filter { $0.field.skinLayer == .card }
        let rect = parts.map(frame).reduce(CGRect.null) { $0.union($1) }
        let split = tiles.contains {
            !$0.backdrop && $0.field.skinLayer != .card && frame($0).intersects(rect.insetBy(dx: 0.1, dy: 0.1))
        }
        panels = rect.isNull ? [] : (split ? parts.map(frame) : [rect])
        if !split, image != nil,
           let title = parts.first(where: { $0.field == .title }),
           let artist = parts.first(where: { $0.field == .artist }),
           title.lcd == nil, artist.lcd == nil, title.heading == nil, artist.heading == nil,
           title.x == artist.x, title.y + title.h == artist.y, frame(title).minX == rect.minX,
           CGFloat(min(title.w, artist.w)) * dx >= 220 {
            let block = frame(title).union(frame(artist))
            let side = min(block.height - 18, 64)
            thumbnail = side >= 32 ? CGRect(x: block.minX + 10, y: block.midY - side / 2, width: side, height: side) : nil
        } else { thumbnail = nil }
    }

    func inset(for tile: PlayerTile) -> CGFloat {
        guard let thumbnail, tile.field == .title || tile.field == .artist else { return 0 }
        return thumbnail.width + 10
    }

    var body: some View {
        GeometryReader { _ in
            ForEach(panels.indices, id: \.self) { index in
                let panel = panels[index]
                SkinCard(card: card)
                    .frame(width: max(0, panel.width - 4), height: max(0, panel.height - 2))
                    .position(x: panel.midX, y: panel.midY)
            }
            if let thumbnail, let image {
                image.resizable().scaledToFill()
                    .frame(width: thumbnail.width, height: thumbnail.height)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .position(x: thumbnail.midX, y: thumbnail.midY)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}

struct SkinInk: ViewModifier {
    let palette: OtoHariCore.Palette?
    @ViewBuilder func body(content: Content) -> some View {
        if let palette {
            let colors = ListeningColors(palette)
            content.environment(\.listeningColors, colors)
                .foregroundStyle(colors.text, colors.muted)
                .tint(colors.accent)
        } else { content }
    }
}

/// A shared native face for real transport actions and the editor's inert samples.
struct SkinButton<Content: View>: View {
    @Environment(\.deckPlaying) private var playing
    @Environment(\.listeningColors) private var colors
    let skin: PlayerSkin
    let tile: PlayerTile
    var pressed = false
    var focused = false
    @ViewBuilder var content: () -> Content
    private var center: Bool { tile.field.centerKey }
    private var material: PlayerSkin.Keys { skin.face(for: tile) }
    private var ink: Color {
        if let hex = tile.appearance.buttonIconColor, let value = Int(hex.dropFirst(), radix: 16) {
            return ListeningColors.rgb(value)
        }
        switch material {
        case .graphite, .glass: return .white
        case .flat: return center ? colors.canvas : colors.text
        default: return ListeningColors.rgb(0x191511)
        }
    }
    @ViewBuilder private var face: some View {
        switch material {
        case .piano: hardwareLayer(center ? "skin_orange" : "skin_key").resizable()
        case .silver, .gold, .graphite: hardwareLayer("skin_" + material.rawValue).resizable()
        case .ivory:
            Circle().fill(LinearGradient(colors: [0xfffbef, 0xebd9b6, 0xd2bb8e].map(ListeningColors.rgb),
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                .overlay(Circle().strokeBorder(.black.opacity(0.4), lineWidth: 2))
        case .flat, .original: Circle().fill(center ? colors.text : .clear)
        case .glass:
            Circle().fill(ListeningColors.rgb(0x344256))
                .overlay(Circle().fill(LinearGradient(colors: [.white.opacity(0.22), .clear], startPoint: .topLeading, endPoint: .bottomTrailing)))
                .overlay(Circle().strokeBorder(.white.opacity(0.4)))
        }
    }

    var body: some View {
        GeometryReader { area in
            let depth: CGFloat = material == .flat ? 0 : CGFloat(skin.depth)
            let lamp = center && skin.lamp && material != .flat && material != .glass
            let width = max(0, area.size.width - 4)
            let height = max(0, area.size.height - (lamp ? 16 : 6))
            let side = min(width, height)
            ZStack {
                face.accessibilityHidden(true)
                    .brightness(pressed ? -0.12 : 0)
                    .shadow(color: Color.black.opacity(0.65), radius: pressed ? 0 : depth * 0.7, y: pressed ? 0 : depth)
                KeyLegend(tile: tile, height: material == .piano ? height : side, content: content)
                    .foregroundStyle(ink).padding(side * 0.12)
            }
            .frame(width: material == .piano ? width : side, height: material == .piano ? height : side)
            .scaleEffect(pressed ? 0.97 - depth * 0.008 : 1)
            .offset(y: pressed ? depth * 0.75 : 0)
            .overlay {
                if focused {
                    RoundedRectangle(cornerRadius: material == .piano ? 8 : side / 2)
                        .strokeBorder(colors.action, lineWidth: 4)
                }
            }
            .overlay(alignment: .bottom) {
                if lamp {
                    let lit = playing || pressed
                    let stops = lit ? [0xffffff, 0xffa114, 0x642100] : [0x584134, 0x281710, 0x120b09]
                    Circle().fill(RadialGradient(colors: stops.map(ListeningColors.rgb), center: .center, startRadius: 0, endRadius: 3.5))
                        .frame(width: 7, height: 7).shadow(color: lit ? .orange : .clear, radius: 3)
                        .offset(y: min(6, depth)).accessibilityHidden(true)
                }
            }
            .position(x: area.size.width / 2, y: area.size.height / 2)
        }.contentShape(Rectangle())
    }
}
#endif
