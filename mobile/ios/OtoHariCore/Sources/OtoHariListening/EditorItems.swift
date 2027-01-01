#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

enum ItemCategory: String, CaseIterable {
    case playback = "Playback", track = "Track information", time = "Time & progress"
    case queue = "Queue & library", artwork = "Artwork & widgets", more = "More actions"
}

private func itemDetails(_ field: PlayerField) -> (category: ItemCategory, glyph: String) {
    switch field {
    case .transport: return (.playback, "play")
    case .previous: return (.playback, "skip_back")
    case .toggle: return (.playback, "play")
    case .next: return (.playback, "skip_forward")
    case .play: return (.playback, "play_filled")
    case .pause: return (.playback, "pause_filled")
    case .modes: return (.playback, "shuffle")
    case .repeatMode: return (.playback, "repeat")
    case .shuffle: return (.playback, "shuffle")
    case .volume: return (.playback, "volume_2")
    case .output: return (.playback, "headphones")
    case .trackInfo: return (.track, "info")
    case .title: return (.track, "eighth_note")
    case .artist: return (.track, "user_round")
    case .album: return (.track, "disc_3")
    case .text: return (.track, "pencil")
    case .heading: return (.track, "panel_bottom")
    case .quality: return (.track, "audio_lines")
    case .lyrics: return (.track, "mic_vocal")
    case .timeline: return (.time, "gauge")
    case .seek: return (.time, "sliders_horizontal")
    case .elapsed: return (.time, "clock_arrow_left")
    case .duration: return (.time, "timer")
    case .remaining: return (.time, "timer")
    case .queue: return (.queue, "list_music")
    case .queuePanel: return (.queue, "list")
    case .upNext: return (.queue, "list_end")
    case .playlist: return (.queue, "list_plus")
    case .favorite: return (.queue, "heart")
    case .rating: return (.queue, "star")
    case .download: return (.queue, "download")
    case .trackRadio: return (.queue, "radio")
    case .artwork: return (.artwork, "disc_3")
    case .fireplace: return (.artwork, "sun")
    case .clock: return (.artwork, "timer")
    case .vu: return (.artwork, "gauge")
    case .levels: return (.artwork, "audio_lines")
    case .sleep: return (.more, "timer")
    case .settings: return (.more, "sliders_horizontal")
    case .more: return (.more, "ellipsis_vertical")
    case .close: return (.more, "chevron_down")
    }
}

struct EditorAddItems: View {
    @Environment(\.listeningColors) private var colors
    let grid: PlayerGrid
    @Binding var selected: ItemCategory?
    let returning: PlayerField?
    let choose: (PlayerField) -> Void
    #if os(tvOS)
    private enum Entry: Hashable { case category, item(PlayerField) }
    @FocusState private var entry: Entry?
    #endif

    var body: some View {
        let available = PlayerField.allCases.filter { grid.canAdd($0) && (!television || $0 != .download) }
        let groups = Dictionary(grouping: available) { itemDetails($0).category }
        let categories = ItemCategory.allCases.filter { groups[$0] != nil }
        if let first = categories.first {
            let current = selected.flatMap { categories.contains($0) ? $0 : nil } ?? first
            EditorMenu(title: "Category", value: current.rawValue, choices: categories.map(\.rawValue)) {
                selected = categories[$0]
            }
            #if os(tvOS)
            .focused($entry, equals: .category)
            .onAppear {
                if let returning, groups[current]?.contains(returning) == true { entry = .item(returning) }
                else { entry = .category }
            }
            #endif
            VStack(spacing: television ? 16 : 0) {
                ForEach(groups[current] ?? [], id: \.self) { field in
                    Button { choose(field) } label: {
                        HStack(spacing: 14) {
                            AppGlyph(name: itemDetails(field).glyph)
                                .frame(width: television ? 30 : 22, height: television ? 30 : 22)
                                .foregroundStyle(colors.accent)
                            Text(field.title).font(.body.weight(.medium)).multilineTextAlignment(.leading)
                            Spacer()
                            AppGlyph(name: "plus").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                        }.padding(.horizontal, 8).frame(minHeight: 52).contentShape(Rectangle())
                    }
                    #if os(iOS)
                    .buttonStyle(.plain)
                    .overlay(alignment: .bottom) { Divider().overlay(colors.line.opacity(0.4)) }
                    #else
                    .focused($entry, equals: .item(field))
                    #endif
                }
            }
        } else {
            Text("All available items are already in this layout.").foregroundStyle(colors.muted)
        }
    }
}

struct EditorMenu: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let value: String
    let choices: [String]
    let select: (Int) -> Void
    #if os(tvOS)
    @State private var open = false
    #endif

    var body: some View {
        #if os(tvOS)
        Button { open = true } label: { label }
            .confirmationDialog(title, isPresented: $open, titleVisibility: .visible) { actions }
        #else
        Menu { actions } label: {
            label.padding(.horizontal, 14).padding(.vertical, 10)
                .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12), role: .control)
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(colors.line.opacity(0.55)))
                .contentShape(Rectangle())
        }.buttonStyle(.plain)
        #endif
    }

    private var label: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.caption).foregroundStyle(colors.muted)
                Text(value).font(.body.weight(.medium)).multilineTextAlignment(.leading)
            }
            Spacer()
            AppGlyph(name: "chevron_down").frame(width: 18, height: 18).foregroundStyle(colors.accent)
        }
    }

    private var actions: some View {
        ForEach(choices.indices, id: \.self) { index in
            Button { select(index) } label: {
                if choices[index] == value { Label(choices[index], systemImage: "checkmark") }
                else { Text(choices[index]) }
            }
        }
    }
}

struct EditorProperties<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            Text(title).font(.headline).foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            content()
        }
        .padding(television ? 22 : 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(colors.line.opacity(0.42)).allowsHitTesting(false))
    }
}
#endif
