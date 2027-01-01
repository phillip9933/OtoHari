#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome

struct PhoneLibraryPin: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.choosingMusic) private var choosing
    @Environment(\.listeningColors) private var colors
    @ObservedObject var model: HomeModel
    let pin: Pin
    var raised = false

    var body: some View {
        if model.canPin {
            let pinned = model.layout.contains(pin)
            Button { model.toggle(pin) } label: {
                AppGlyph(name: "pin").frame(width: 18, height: 18)
                    .foregroundStyle(pinned ? colors.accent : colors.muted).frame(width: 44, height: 44)
                    .phoneSurface(colors.raised, in: Circle(), role: .control, visible: raised)
            }.buttonStyle(.plain).opacity(choosing ? 0 : 1).allowsHitTesting(!choosing)
                .accessibilityAddTraits(pinned ? .isSelected : [])
                .accessibilityLabel(language[pinned ? .unpinNamed : .pinNamed].replacingOccurrences(of: "{title}", with: pin.title))
        }
    }
}

/// Only for search results verified to be in the listener's library.
struct PhoneLibraryHit: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let pin: Pin
    let display: ShelfDisplay
    let open: () -> Void
    @Environment(\.listeningColors) private var colors

    private var badge: some View {
        AppGlyph(name: "library_big").frame(width: 14, height: 14)
            .foregroundStyle(colors.accent).accessibilityLabel("In library")
    }

    private var pinAction: some View {
        PhoneLibraryPin(model: model, pin: pin, raised: display.grid)
    }

    var body: some View {
        let artist = pin.kind == .artist
        let compact = display.density == .compact
        if display.grid {
            VStack(alignment: .leading, spacing: compact ? 2 : 5) {
                Button(action: open) {
                    VStack(alignment: .leading, spacing: compact ? 2 : 5) {
                        Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                            GeometryReader { geo in
                                AlbumThumbnail(session: session, id: pin.key, side: geo.size.width, artist: artist ? pin : nil)
                            }
                        }
                        HStack(spacing: 4) {
                            badge
                            Text(pin.title).font(.body.weight(.medium)).lineLimit(1).foregroundStyle(colors.text)
                        }
                        if !pin.detail.isEmpty {
                            Text(pin.detail).font(.caption).lineLimit(1).foregroundStyle(colors.muted)
                        }
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain)
                    .overlay(alignment: .topTrailing) { if display.columns <= 4 { pinAction } }
                if display.columns > 4 { pinAction }
            }
        } else {
            listRow(artist: artist, compact: compact)
        }
    }

    private func listRow(artist: Bool, compact: Bool) -> some View {
        HStack(spacing: 8) {
            Button(action: open) {
                HStack(spacing: 10) {
                    AlbumThumbnail(session: session, id: pin.key, side: compact ? 38 : 48, artist: artist ? pin : nil)
                        .overlay(alignment: .topTrailing) {
                            if !artist { badge.padding(4).background(colors.surface, in: Circle()).padding(3) }
                        }
                    if artist { badge }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(pin.title).font(.body).lineLimit(compact ? 1 : 2).foregroundStyle(colors.text)
                        if !pin.detail.isEmpty {
                            Text(pin.detail).font(.subheadline).lineLimit(1).foregroundStyle(colors.muted)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.contentShape(Rectangle())
            }.buttonStyle(.plain)
            pinAction
        }
    }
}
#endif
