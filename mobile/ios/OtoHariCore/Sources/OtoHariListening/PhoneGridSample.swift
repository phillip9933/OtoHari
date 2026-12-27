import OtoHariCore

// Resolve from the saved tiles, independent of whether the grid is still a preset.
extension PlayerGrid {
    var overlayHeader: Bool {
        guard let cover = item(.artwork) else { return false }
        return cover.phoneCoverFade && cover.h >= 8
    }
    // The standard transport occupies five of the forty rows. In compact
    // windows let it scroll rather than compressing the touch targets.
    var minimumPlayerHeight: Int {
        guard item(.toggle)?.h == 5 else { return 0 }
        if overlayHeader { return 480 }
        return item(.queuePanel) == nil ? 0 : 320
    }
    var needsQueueShortcut: Bool {
        !immersive && item(.queue) == nil && item(.queuePanel) == nil && item(.upNext) == nil
    }
}

extension PlayerTile {
    func phoneGlyph(playing: Bool = true, repeatOne: Bool = false) -> String? {
        switch field {
        case .toggle:
            if !playing { return playIcon ? "play" : "play_filled" }
            return playIcon ? "pause" : "pause_filled"
        case .pause: return playIcon ? "pause" : "pause_filled"
        case .play: return playIcon ? "play" : "play_filled"
        case .next: return "skip_forward"
        case .previous: return "skip_back"
        case .repeatMode: return repeatOne ? "repeat_1" : "repeat"
        case .shuffle: return "shuffle"
        case .favorite: return "heart"
        case .lyrics: return "mic_vocal"
        case .more: return "ellipsis_vertical"
        case .queue: return "list_music"
        case .playlist: return "list_plus"
        case .trackRadio: return "radio"
        case .sleep: return "timer"
        case .levels: return "audio_lines"
        case .settings: return "sliders_horizontal"
        case .download: return "download"
        case .close: return "chevron_down"
        default: return nil
        }
    }

    var phoneTimesBelow: Bool {
        field.progress && rotary != true && w >= 20 && h >= 3 && !showsFader && appearance.controlColorMode == nil
    }

    var phoneCoverFade: Bool {
        field == .artwork && artwork.mode(playerFinish) == .none && !backdrop && w == 30 && y == 0
    }
}

#if os(iOS)
import SwiftUI
import UIKit

/// The header is outside the editable grid. Only reserve space when it can't sit over artwork.
struct PhoneGridFrame<Header: View, Content: View>: View {
    @Environment(\.listeningColors) private var colors
    @Namespace private var viewport
    @State private var scroll = PlayerScroll.scrolling
    let grid: PlayerGrid
    let overlay: Bool
    var move: ((PlayerPane) -> Void)? = nil
    @ViewBuilder let header: () -> Header
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(spacing: 10) {
            if !overlay { shortcuts }
            GeometryReader { area in
                let minimum = CGFloat(grid.minimumPlayerHeight)
                if area.size.height < minimum {
                    ScrollView {
                        content().frame(height: minimum)
                            .background(GeometryReader { bounds in
                                let edge = PlayerScroll(height: Double(bounds.size.height),
                                    bottom: Double(bounds.frame(in: .named(viewport)).maxY),
                                    viewport: Double(area.size.height))
                                Color.clear.onAppear { scroll = edge }.onChange(of: edge) { scroll = $0 }
                            })
                    }
                    .coordinateSpace(name: viewport)
                    .playerSwipe(.playing, enabled: move != nil, scroll: scroll == .scrolling ? .scrolling : .bottom) { move?($0) }
                } else {
                    // Leave downward dismissal to the native sheet; only own the upward queue gesture.
                    content().playerSwipe(.playing, enabled: move != nil, scroll: .bottom) { move?($0) }
                }
            }
            .overlay(alignment: .top) {
                if overlay {
                    shortcuts.padding(.horizontal, 12).padding(.top, 4).padding(.bottom, 22)
                        .background(LinearGradient(colors: [colors.canvas.opacity(0.85), .clear],
                                                   startPoint: .top, endPoint: .bottom).allowsHitTesting(false))
                }
            }
        }
    }

    private var shortcuts: some View {
        header().playerSwipe(.playing, enabled: move != nil, scroll: .bottom) { move?($0) }
    }
}

struct PhoneGridGlyph: View {
    @Environment(\.listeningColors) private var colors
    var primary = false
    let tile: PlayerTile
    let icon: String

    var body: some View {
        GeometryReader { area in
            let side = min(area.size.width, area.size.height)
            let skip = tile.field == .previous || tile.field == .next
            let preferred = CGFloat(tile.iconSize ?? (tile.field == .toggle ? 32 : skip ? 28 : 21))
            let size = tile.appearance.iconMode == "fill" ? side * 0.58 : min(side * 0.85, preferred)
            Group {
                if primary && tile.field == .toggle && tile.iconSize == nil && tile.appearance.iconMode != "fill" && !tile.playIcon {
                    AppGlyph(name: icon).frame(width: size, height: size).foregroundStyle(colors.onAction)
                        .frame(width: min(side, 56), height: min(side, 56)).background(colors.action, in: Circle())
                } else { AppGlyph(name: icon).frame(width: size, height: size) }
            }.position(x: area.size.width / 2, y: area.size.height / 2)
        }.contentShape(Rectangle())
    }
}

struct PhoneGridStars: View {
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile
    let rating: Int

    var body: some View {
        HStack(spacing: 0) {
            ForEach(0..<5, id: \.self) { index in
                AppGlyph(name: index < rating ? "star_filled" : "star")
                    .frame(maxWidth: CGFloat(tile.iconSize ?? 20))
                    .frame(maxWidth: .infinity)
            }
        }.foregroundStyle(colors.accent)
    }
}

struct GridHeaderIcon: View {
    let name: String
    var body: some View {
        AppGlyph(name: name).frame(width: 21, height: 21)
            .frame(width: 44, height: 44).contentShape(Rectangle())
    }
}

struct GridCoverFade: ViewModifier {
    var enabled = true
    @Environment(\.listeningColors) private var colors

    func body(content: Content) -> some View {
        content.overlay(LinearGradient(colors: [.clear, colors.canvas.opacity(0.95)],
                                       startPoint: UnitPoint(x: 0.5, y: 0.64), endPoint: .bottom)
            .opacity(enabled ? 1 : 0).allowsHitTesting(false))
            .clipShape(RoundedRectangle(cornerRadius: 8))
    }
}


/// Noninteractive samples inside the editor's existing selection and drag target.
struct PhoneGridSample: View {
    @Environment(\.playerSkin) private var skin
    @Environment(\.listeningColors) private var colors
    let tile: PlayerTile
    let artwork: GridArtwork?
    private static let cover = Bundle.module.url(forResource: "oh_style_sample", withExtension: "webp")
        .flatMap { UIImage(contentsOfFile: $0.path) }

    var body: some View {
        Group {
            if tile.field.children.isEmpty {
                face(tile)
            } else {
                // The editor manipulates a whole group, but its children use their actual grid spans.
                GeometryReader { area in
                    let dx = area.size.width / CGFloat(max(1, tile.w))
                    let dy = area.size.height / CGFloat(max(1, tile.h))
                    ForEach(tile.displayTiles) { part in
                        face(part)
                            .frame(width: dx * CGFloat(part.w), height: dy * CGFloat(part.h))
                            .clipped()
                            .offset(x: dx * CGFloat(part.x - tile.x), y: dy * CGFloat(part.y - tile.y))
                    }
                }
            }
        }.allowsHitTesting(false)
    }

    @ViewBuilder private func face(_ part: PlayerTile) -> some View {
        if let skin, part.field == .artwork, skin.media != .original {
            SkinMedia(skin: skin).padding(CGFloat(part.padding))
        } else if let skin, skin.face(for: part) != .original {
            SkinButton(skin: skin, tile: part) { content(unpadded(part)) }
                .padding(CGFloat(part.padding))
        } else if let style = part.keyStyle(artwork) {
            // Match Now Playing. Tile padding shrinks the whole key, including its bezel.
            DeckFaceplate(style: style, finish: part.buttonFinish, tile: part) { content(unpadded(part)) }
                .padding(CGFloat(part.padding))
        } else { content(part) }
    }

    private func unpadded(_ part: PlayerTile) -> PlayerTile {
        var face = part
        face.padding = 0
        return face
    }

    @ViewBuilder private func content(_ part: PlayerTile) -> some View {
        if part.field == .artwork, part.artwork.mode(part.playerFinish) == .none, let image = Self.cover {
            Group {
                if part.phoneCoverFade {
                    Color.clear.overlay { Image(uiImage: image).resizable().scaledToFill() }
                        .modifier(GridCoverFade())
                } else {
                    Image(uiImage: image).resizable().scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 26))
                }
            }.padding(CGFloat(part.padding))
        } else if part.field == .queuePanel {
            queueSample.padding(CGFloat(part.padding))
        } else if part.field == .rating {
            PhoneGridStars(tile: part, rating: 3).padding(CGFloat(part.padding))
        } else if part.field.metadata {
            StyledDeckCaption(tile: part, text: caption(part)).padding(CGFloat(part.padding))
        } else if part.phoneTimesBelow {
            PlaybackBarPreview(options: part.timeline, tile: part).padding(CGFloat(part.padding))
        } else if let icon = part.phoneGlyph() {
            PhoneGridGlyph(primary: part.keyStyle(artwork) == nil && (skin?.face(for: part) ?? .original) == .original, tile: part, icon: icon)
                .padding(CGFloat(part.padding))
        } else if part.field == .output {
            Image(systemName: "airplayaudio").resizable().scaledToFit()
                .frame(maxWidth: CGFloat(part.iconSize ?? 21)).padding(CGFloat(part.padding))
        } else {
            SampleTile(tile: part, preview: true)
        }
    }

    private var queueSample: some View {
        GeometryReader { area in
            let iconOnly = area.size.width < 120
            let titles = ["Midnight Lines", "Daylight", "After Hours"]
            VStack(spacing: 4) {
                QueuePanelLabel(iconOnly: iconOnly, counter: area.size.width >= 220 ? "1 / 12" : nil)
                    .foregroundStyle(colors.accent)
                if !iconOnly && area.size.height >= 100 {
                    ForEach(titles.indices, id: \.self) { index in
                        QueuePanelRow(number: index + 1, active: index == 0, title: titles[index], artist: "Mira") {
                            if area.size.width >= 208, let cover = Self.cover {
                                Image(uiImage: cover).resizable().scaledToFill()
                                    .frame(width: 36, height: 36).clipShape(RoundedRectangle(cornerRadius: 6))
                            }
                        }.overlay(alignment: .leading) {
                            if index == 0 { Capsule().fill(colors.accent).frame(width: 3) }
                        }
                        Divider()
                    }
                }
            }.font(.body)
        }.clipped()
    }

    private func caption(_ part: PlayerTile) -> String {
        switch part.field {
        case .elapsed: return "1:24"
        case .duration: return "3:42"
        case .remaining: return "−2:18"
        default: return part.caption(title: skin == nil ? "Track Title" : "Midnight Lines", artist: skin == nil ? "Artist Name" : "Mira", album: "After Hours", index: 0, count: 12, position: 84, duration: 222)
        }
    }
}

struct PhoneGridGuides: View {
    @Environment(\.listeningColors) private var colors
    var body: some View {
        Canvas { context, size in
            var path = Path()
            for i in 0...30 {
                let x = size.width * CGFloat(i) / 30
                path.move(to: CGPoint(x: x, y: 0))
                path.addLine(to: CGPoint(x: x, y: size.height))
            }
            for i in 0...40 {
                let y = size.height * CGFloat(i) / 40
                path.move(to: CGPoint(x: 0, y: y))
                path.addLine(to: CGPoint(x: size.width, y: y))
            }
            context.stroke(path, with: .color(colors.text.opacity(0.18)), lineWidth: 0.5)
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}
#endif
