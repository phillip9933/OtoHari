#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore

/// Noninteractive samples inside the editor's existing selection and drag target.
struct PhoneGridSample: View {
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
        if let style = part.keyStyle(artwork) {
            DeckFaceplate(style: style, finish: part.buttonFinish, tile: part) { content(part) }
        } else { content(part) }
    }

    @ViewBuilder private func content(_ part: PlayerTile) -> some View {
        if part.field == .artwork, part.artwork.mode(part.playerFinish) == .none, let image = Self.cover {
            Color.clear.overlay {
                Image(uiImage: image).resizable().scaledToFill()
            }
            .overlay(LinearGradient(colors: [.clear, colors.canvas.opacity(0.95)],
                                    startPoint: UnitPoint(x: 0.5, y: 0.64), endPoint: .bottom))
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .padding(CGFloat(part.padding))
        } else if part.field == .rating {
            HStack(spacing: 4) {
                ForEach(0..<5, id: \.self) { index in
                    AppGlyph(name: index < 3 ? "star_filled" : "star")
                        .frame(maxWidth: CGFloat(part.iconSize ?? 20))
                }
            }.foregroundStyle(colors.accent).padding(CGFloat(part.padding))
        } else if part.field.metadata {
            DeckCaption(tile: part, text: caption(part)).padding(CGFloat(part.padding))
        } else if part.field.progress && part.rotary != true && part.timeline.style == .standard &&
                    !part.showsFader && part.appearance.controlColorMode == nil {
            timeline(part.timeline).padding(CGFloat(part.padding))
        } else if let icon = glyph(part) {
            GeometryReader { area in
                let side = min(area.size.width, area.size.height)
                let preferred = CGFloat(part.iconSize ?? (part.field == .toggle ? 32 : 21))
                let size = part.appearance.iconMode == "fill" ? side * 0.58 : min(side * 0.85, preferred)
                AppGlyph(name: icon).frame(width: size, height: size)
                    .position(x: area.size.width / 2, y: area.size.height / 2)
            }.padding(CGFloat(part.padding))
        } else if part.field == .output {
            Image(systemName: "airplayaudio").resizable().scaledToFit()
                .frame(maxWidth: CGFloat(part.iconSize ?? 21)).padding(CGFloat(part.padding))
        } else {
            SampleTile(tile: part, preview: true)
        }
    }

    private func glyph(_ part: PlayerTile) -> String? {
        switch part.field {
        case .toggle, .pause: return part.playIcon ? "pause" : "pause_filled"
        case .play: return part.playIcon ? "play" : "play_filled"
        case .next: return "skip_forward"
        case .previous: return "skip_back"
        case .repeatMode: return "repeat"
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

    private func caption(_ part: PlayerTile) -> String {
        switch part.field {
        case .elapsed: return "1:24"
        case .duration: return "3:42"
        case .remaining: return "−2:18"
        default: return part.caption(title: "Track Title", artist: "Artist Name", album: "Album", index: 0, count: 12, position: 84, duration: 222)
        }
    }

    private func timeline(_ options: TimelineOptions) -> some View {
        VStack(spacing: 2) {
            GeometryReader { bar in
                let x = bar.size.width * (84.0 / 222.0)
                ZStack(alignment: .leading) {
                    Capsule().fill(colors.muted.opacity(0.45)).frame(height: 3)
                    Capsule().fill(colors.accent).frame(width: x, height: 3)
                    Circle().fill(colors.accent).frame(width: 9, height: 9).offset(x: x - 4.5)
                }.frame(height: bar.size.height)
            }.frame(height: 12)
            if options.elapsed || options.remaining || options.duration {
                HStack(spacing: 2) {
                    if options.elapsed { Text("1:24") }
                    Spacer(minLength: 0)
                    if options.remaining { Text("−2:18") }
                    if options.duration { Text("3:42") }
                }
                .font(.caption2.monospacedDigit()).foregroundStyle(colors.muted)
                .minimumScaleFactor(0.55).lineLimit(1)
            }
        }.padding(.horizontal, 4)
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
