#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

/// Keep the hit and focus rectangle fixed when the face travels into the chassis.
struct DeckFaceplate<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    let style: DeckKeyStyle
    let finish: DeckKeyFinish?
    var tile: PlayerTile? = nil
    private var look: TileAppearance? { tile?.appearance }
    private var customColor: Int? { look?.buttonColor.flatMap { Int($0.dropFirst(), radix: 16) } }
    private var caption: String? { tile?.buttonLabel }
    var pressed = false
    var focused = false
    var active = false
    @ViewBuilder let content: () -> Content

    private var glass: Bool { style == .glass || style == .glassRound }
    private var round: Bool { style == .round || style == .glassRound }
    private var lit: Bool { focused || style == .lit && active }
    private var pushed: Bool { pressed || active && (style == .push || style == .rocker) }
    private var material: DeckKeyFinish {
        if let finish { return finish }
        switch style {
        case .deck, .keycap, .push: return .silver
        case .piano: return .pianoBlack
        case .rocker, .recessed: return .black
        default: return .graphite
        }
    }
    private var face: Color {
        if lit { return colors.accent }
        if let customColor { return ListeningColors.rgb(customColor) }
        if style == .outline { return .clear }
        return ListeningColors.rgb(material.face).opacity(glass ? 0.78 : 1)
    }
    private var ink: Color {
        if lit { return colors.canvas }
        if let icon = look?.buttonIconColor, let value = Int(icon.dropFirst(), radix: 16) { return ListeningColors.rgb(value) }
        if let customColor {
            let red = customColor >> 16, green = (customColor >> 8) & 255, blue = customColor & 255
            return ListeningColors.rgb(299 * red + 587 * green + 114 * blue > 150000 ? 0x191b20 : 0xfaf5e9)
        }
        if style == .outline { return colors.text }
        return ListeningColors.rgb(material.lightInk ? 0xfaf5e9 : 0x191b20)
    }
    private var depth: CGFloat {
        if pushed || style == .outline || glass { return 0 }
        if style == .recessed { return 1 }
        return style == .piano || style == .keycap ? 6 : 3
    }
    private var radius: CGFloat {
        switch style {
        case .round, .glassRound, .bar, .recessed: return 0.5
        case .square, .piano: return 0.04
        case .push, .deck: return 0.09
        default: return 0.2
        }
    }
    private var sheen: [Color] {
        if style == .outline { return [.clear, .clear] }
        if pushed || style == .recessed { return [.black.opacity(0.4), .clear, .white.opacity(0.14)] }
        if style == .rocker { return [.white.opacity(0.32), .black.opacity(0.39), .white.opacity(0.13)] }
        return [.white.opacity(glass ? 0.25 : 0.34), .clear, .black.opacity(glass ? 0.15 : 0.21)]
    }

    private func dimensions(_ size: CGSize) -> CGSize {
        let ratio: CGFloat
        if round { ratio = 1 }
        else if look?.buttonOrientation == "horizontal" { ratio = 1.75 }
        else if look?.buttonOrientation == "vertical" { ratio = 0.73 }
        else { return size }
        let width = min(size.width, size.height * ratio)
        return CGSize(width: width, height: width / ratio)
    }

    @ViewBuilder private func legend(_ height: CGFloat) -> some View {
        if let caption, !caption.isEmpty, height >= 42 {
            Text(caption).font(.system(size: television ? 16 : height >= 80 ? 13 : 9, weight: .bold, design: .monospaced))
                .minimumScaleFactor(0.65).lineLimit(1).fixedSize(horizontal: false, vertical: true)
                .accessibilityHidden(true)
        }
    }

    var body: some View {
        GeometryReader { area in
            let key = dimensions(area.size)
            let side = min(key.width, key.height)
            let shape = RoundedRectangle(cornerRadius: side * radius)
            ZStack {
                shape.fill(Color.black.opacity(style == .outline ? 0 : 0.66))
                ZStack {
                    shape.fill(face)
                    shape.fill(LinearGradient(colors: sheen, startPoint: .top, endPoint: .bottom))
                    VStack(spacing: 0) {
                        if look?.labelPosition == "above" { legend(key.height) }
                        content().frame(maxWidth: .infinity, maxHeight: .infinity)
                        if look?.labelPosition != "above" { legend(key.height) }
                    }.foregroundStyle(ink).padding(.vertical, caption == nil ? 0 : 3)
                    shape.strokeBorder(.white.opacity(0.28), lineWidth: 1)
                }
                .overlay(alignment: .bottom) {
                    if active || style == .push || style == .lit {
                        Capsule().fill(active ? ListeningColors.rgb(0xfa6331) : Color.black.opacity(0.4))
                            .frame(width: 14, height: 3).padding(.bottom, 3)
                    }
                }
                .padding(focused ? 3 : 1).padding(.top, pushed ? 3 : 0).padding(.bottom, depth)
                shape.strokeBorder(focused ? colors.text : .white.opacity(0.35), lineWidth: focused ? 3 : 1)
            }
            .frame(width: key.width, height: key.height)
            .position(x: area.size.width / 2, y: area.size.height / 2)
        }.padding(2).contentShape(Rectangle())
    }
}

struct DeckKeyControls: View {
    @Binding var tile: PlayerTile

    var body: some View {
        Text("Button style").font(.headline)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                option("Follow player", tile.buttonStyle == nil) { tile.buttonStyle = nil }
                ForEach(DeckKeyStyle.allCases, id: \.self) { style in
                    option(style.rawValue, tile.buttonStyle == style) { tile.buttonStyle = style }
                }
            }.padding(television ? 18 : 4)
        }
        Text("Key finish").font(.headline)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                option("Automatic", tile.buttonFinish == nil) { tile.buttonFinish = nil }
                ForEach(DeckKeyFinish.allCases, id: \.self) { finish in
                    option(finish.rawValue, tile.buttonFinish == finish) { tile.buttonFinish = finish }
                }
            }.padding(television ? 18 : 4)
        }
    }

    private func option(_ title: String, _ selected: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title.replacingOccurrences(of: "-", with: " ").capitalized, systemImage: selected ? "checkmark.circle.fill" : "circle")
        }.accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct DeckCaption: View {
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
        Group {
            if tile.appearance.textOrientation == "vertical" {
                // Wrap to the tile's height before turning the text. Keep the
                // face and the metadata button's focus rectangle in place.
                GeometryReader { area in
                    caption
                        .frame(width: area.size.height, height: area.size.width)
                        .rotationEffect(.degrees(90))
                        .position(x: area.size.width / 2, y: area.size.height / 2)
                }
            } else {
                caption
            }
        }
        .clipped()
        .background(focused ? colors.accent : background, in: RoundedRectangle(cornerRadius: 5))
        .padding(2)
    }

    @ViewBuilder private var lines: some View {
        if tile.maxLines == 0 { Text(text).lineLimit(nil) }
        else { Text(text).lineLimit(tile.maxLines, reservesSpace: tile.appearance.reserveLines == true) }
    }

    private var caption: some View {
        let title = tile.field == .title
        let size: Font.TextStyle = tile.appearance.textSize == "small" ? (title ? .subheadline : .caption) :
            tile.appearance.textSize == "large" ? (title ? .title2 : .headline) : (title ? .headline : .subheadline)
        let vertical: VerticalAlignment = tile.appearance.vAlign == "start" ? .top : tile.appearance.vAlign == "end" ? .bottom : .center
        return lines
            .font(.system(size, design: design, weight: title ? .bold : .regular))
            .tracking(style == .engraved ? 1 : 0)
            .foregroundStyle(focused ? colors.onAccent : ink)
            .minimumScaleFactor(0.6)
            .multilineTextAlignment(tile.align == .start ? .leading : tile.align == .end ? .trailing : .center)
            .padding(.horizontal, style == .display || style == .label ? 8 : 0)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: Alignment(horizontal: tile.align.frameAlignment.horizontal, vertical: vertical))
    }
}
#endif
