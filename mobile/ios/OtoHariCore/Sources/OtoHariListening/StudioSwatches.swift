#if os(iOS) || os(tvOS)
import OtoHariCore
import SwiftUI

/// One selector for key material, type, geometry, and inherited values.
struct StudioSwatches<Sample: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let names: [String]
    let selected: Int?
    let choose: (Int) -> Void
    @ViewBuilder let sample: (Int) -> Sample

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.subheadline.weight(.semibold)).accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 145 : 76), spacing: 8)], spacing: 8) {
                ForEach(names.indices, id: \.self) { index in
                    let active = selected == index
                    Button { choose(index) } label: {
                        VStack(spacing: 6) {
                            sample(index).frame(height: television ? 72 : 46)
                            Text(names[index]).font(.caption.weight(.medium))
                                .foregroundStyle(active ? colors.accent : colors.text)
                                .multilineTextAlignment(.center).lineLimit(2)
                        }
                        .padding(6).frame(maxWidth: .infinity, minHeight: television ? 124 : 96)
                        .background(colors.raised, in: RoundedRectangle(cornerRadius: 10))
                        .overlay {
                            RoundedRectangle(cornerRadius: 10)
                                .strokeBorder(active ? colors.accent : colors.line.opacity(0.48), lineWidth: active ? 2 : 1)
                        }
                        .contentShape(Rectangle())
                    }
                    .accessibilityLabel(Text(names[index]))
                    .accessibilityAddTraits(active ? .isSelected : [])
                    #if os(iOS)
                    .buttonStyle(.plain)
                    #endif
                }
            }
        }
    }
}

struct StudioArtChoices: View {
    var lettering = false
    let selected: String?
    var mixed = false
    let choose: (String?) -> Void

    var body: some View {
        let options = lettering ? LayoutStudio.typeArt : LayoutStudio.keyArt
        let index = selected.flatMap { options.firstIndex(of: $0) }
        StudioSwatches(title: lettering ? "Lettering" : "Key finish",
                       names: ["Layout default"] + options.map { $0.capitalized },
                       selected: mixed ? nil : (index ?? -1) + 1,
                       choose: { choose($0 == 0 ? nil : options[$0 - 1]) }) { i in
            if i == 0 {
                Image(systemName: "arrow.uturn.backward").font(.title3)
            } else if lettering {
                TypeArtSample(name: options[i - 1]).frame(width: television ? 100 : 58)
            } else {
                KeyArtSample(name: options[i - 1]).frame(width: television ? 72 : 46)
            }
        }
    }
}

struct StudioKeyChoices: View {
    @Binding var tile: PlayerTile
    private var styles: [DeckKeyStyle?] { [nil] + DeckKeyStyle.allCases.map(Optional.some) }
    private var finishes: [DeckKeyFinish?] { [nil] + DeckKeyFinish.allCases.map(Optional.some) }

    var body: some View {
        StudioSwatches(title: "Button style",
                       names: styles.map { $0?.rawValue.editorName ?? "Follow player" },
                       selected: styles.firstIndex(of: tile.buttonStyle),
                       choose: { tile.buttonStyle = styles[$0] }) { i in
            if let style = styles[i] { face(style, tile.buttonFinish) }
            else { Image(systemName: "arrow.uturn.backward") }
        }
        if tile.buttonStyle != .outline {
            StudioSwatches(title: "Base material",
                           names: finishes.map { $0?.rawValue.editorName ?? "Automatic" },
                           selected: finishes.firstIndex(of: tile.buttonFinish),
                           choose: { tile.buttonFinish = finishes[$0] }) { i in
                face(tile.buttonStyle ?? .round, finishes[i])
            }
        }
    }

    private func face(_ style: DeckKeyStyle, _ finish: DeckKeyFinish?) -> some View {
        DeckFaceplate(style: style, finish: finish) {
            Image(systemName: "play.fill").font(.system(size: television ? 26 : 15))
        }.frame(width: television ? 72 : 46, height: television ? 72 : 46)
    }
}

extension String {
    var editorName: String { replacingOccurrences(of: "-", with: " ").capitalized }
}
#endif
