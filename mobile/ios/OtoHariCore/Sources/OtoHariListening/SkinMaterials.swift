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
            case .graphite: Image("skin_metal", bundle: .module).resizable().overlay(.black.opacity(0.79))
            case .silver: Image("skin_metal", bundle: .module).resizable()
            case .walnut: Image("skin_walnut", bundle: .module).resizable()
            case .leather: Image("skin_leather", bundle: .module).resizable()
            case .paper: Image("skin_paper", bundle: .module).resizable()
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
        guard let skin, skin.card != .none else {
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
        if !split, image != nil, skin.media != .original,
           let title = parts.first(where: { $0.field == .title }),
           let artist = parts.first(where: { $0.field == .artist }),
           title.x == artist.x, title.y + title.h == artist.y,
           min(title.w, artist.w) >= 18 {
            let block = frame(title).union(frame(artist))
            let side = min(block.height - 10, block.width * 0.22, 68)
            thumbnail = side >= 24 ? CGRect(x: block.minX + 8, y: block.midY - side / 2, width: side, height: side) : nil
        } else { thumbnail = nil }
    }

    func inset(for tile: PlayerTile) -> CGFloat {
        guard let thumbnail, tile.field == .title || tile.field == .artist else { return 0 }
        return thumbnail.width + 8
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
                    .clipShape(RoundedRectangle(cornerRadius: 3))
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
        case .piano: Image(center ? "skin_orange" : "skin_key", bundle: .module).resizable()
        case .silver, .gold, .graphite: Image("skin_" + material.rawValue, bundle: .module).resizable()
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
            let available = min(area.size.width, area.size.height)
            let side = max(0, available - depth - 4)
            let caption = tile.buttonLabel
            ZStack {
                face.accessibilityHidden(true)
                    .brightness(pressed ? -0.12 : 0)
                    .shadow(color: Color.black.opacity(0.65), radius: pressed ? 0 : depth * 0.7, y: pressed ? 0 : depth)
                VStack(spacing: 0) {
                    content().frame(maxWidth: .infinity, maxHeight: .infinity)
                    if let caption, side > 44 {
                        Text(caption).font(.caption2.bold()).lineLimit(1).minimumScaleFactor(0.6).accessibilityHidden(true)
                    }
                }.foregroundStyle(ink).padding(side * 0.12)
            }
            .frame(width: side, height: side)
            .scaleEffect(pressed ? 0.975 : 1)
            .offset(y: pressed ? depth * 0.75 : 0)
            .overlay {
                if focused {
                    RoundedRectangle(cornerRadius: material == .piano ? 8 : side / 2)
                        .strokeBorder(colors.action, lineWidth: 4)
                }
            }
            .overlay(alignment: .bottom) {
                if center && skin.lamp && material != .flat && material != .glass {
                    Circle().fill(ListeningColors.rgb(0xffb331))
                        .frame(width: 5, height: 5).shadow(color: .orange, radius: 3)
                        .offset(y: min(6, depth)).accessibilityHidden(true)
                }
            }
            .position(x: area.size.width / 2, y: area.size.height / 2)
        }.contentShape(Rectangle())
    }
}
#endif
