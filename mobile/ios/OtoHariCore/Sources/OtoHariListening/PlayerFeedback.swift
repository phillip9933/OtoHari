#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct SavedMarks<Content: View>: View {
    @ObservedObject var store: SavedMusic
    let content: (SavedMusic) -> Content

    var body: some View { content(store) }
}

struct PlayerFeedback: View {
    let player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let track: Track
    let field: FeedbackField
    let open: () -> Void
    let changed: () -> Void
    var style: DeckKeyStyle?
    var tile: PlayerTile?

    var body: some View {
        if let store = player.downloads {
            SavedMarks(store: store) { keys($0) }
        } else {
            keys(nil)
        }
    }

    private func keys(_ store: SavedMusic?) -> some View {
        let saved = store.flatMap { $0.ready && $0.keepsFeedback(track.id) ? $0 : nil }
        return MarkKeys(config: self, store: saved, edit: saved?.feedback[track.id, field],
                        ready: store?.ready != false && saved?.feedbackUnreadable != true,
                        online: !session.offlineOnly && store?.online != false)
    }
}

private struct MarkKeys: View {
    @Environment(\.classicWalnut) private var classicWalnut
    @Environment(\.listeningColors) private var colors
    let config: PlayerFeedback
    let store: SavedMusic?
    let edit: SongEdit?
    let ready: Bool
    let online: Bool
    @Environment(\.scenePhase) private var phase
    @State private var request: Request?
    @State private var token = UUID()
    @State private var remote: Int?
    @State private var busy = false
    @State private var failed = false

    private struct Request: Equatable {
        let id: String
        let field: FeedbackField
        let saved, ready, online, active: Bool
    }

    private var source: Request {
        Request(id: config.track.id, field: config.field, saved: store != nil,
                ready: ready, online: online, active: phase == .active)
    }

    private var mark: PlaybackMark {
        let value = store == nil ? (request == source && online ? remote : nil) : edit?.value
        return PlaybackMark(id: config.track.id, field: config.field, value: ready ? value : nil, state: edit?.state)
    }

    private var vectorMarks: Bool {
        guard let tile = config.tile else { return false }
        return tile.keyArt != nil || tile.classicPush(classicWalnut, style: config.style)
    }

    var body: some View {
        let mark = self.mark
        GeometryReader { bounds in
            let count = config.field == .rating && bounds.size.width >= (television ? 300 : vectorMarks ? 160 : 220) ? 5 : 1
            HStack(spacing: 0) {
                ForEach(0..<count, id: \.self) { index in
                    key(mark, star: count == 1 ? nil : index + 1)
                }
            }
            .overlay(alignment: .topTrailing) {
                Group {
                    if (request == source && failed) || mark.state == .blocked {
                        Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.orange)
                    } else if (request == source && busy) || mark.state == .waiting {
                        Image(systemName: "ellipsis")
                    }
                }.font(.caption2).allowsHitTesting(false).accessibilityHidden(true)
            }
        }
        .task(id: source) { await read(source) }
    }

    private func markIcon(selected: Bool, symbol: String, compact: Bool, rating: Int?) -> some View {
        HStack(spacing: 2) {
            if !television && vectorMarks {
                let size = CGFloat(config.tile?.iconSize ?? 20)
                AppGlyph(name: selected ? symbol + "_filled" : symbol)
                    .frame(maxWidth: size, maxHeight: size)
            } else if !television && config.style == nil && config.tile?.appearance.iconMode != "fill" {
                AppGlyph(name: selected ? symbol + "_filled" : symbol)
                    .frame(width: CGFloat(config.tile?.iconSize ?? 20), height: CGFloat(config.tile?.iconSize ?? 20))
                    .foregroundStyle(selected || config.field == .rating ? colors.accent : colors.text)
            } else {
                Image(systemName: selected ? symbol + ".fill" : symbol)
            }
            if compact, let rating, rating > 0 { Text(String(rating)) }
        }
        .lineLimit(1).minimumScaleFactor(0.5)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func key(_ mark: PlaybackMark, star: Int?) -> some View {
        let selected = (mark.value ?? 0) >= (star ?? 1)
        let symbol = config.field == .favorite ? "heart" : "star"
        let compact = config.field == .rating && star == nil
        let label = request == source && failed ? "Couldn’t save. Review song changes" : mark.label(star)
        let value = config.field == .rating ? mark.value.map { "\($0) of 5" } ?? "" : ""
        return Button { choose(mark, star: star) } label: {
            #if os(iOS)
            if compact, let tile = config.tile, config.style == nil {
                PhoneGridStars(tile: tile, rating: mark.value ?? 0)
            } else {
                markIcon(selected: selected, symbol: symbol, compact: compact, rating: mark.value)
            }
            #else
            markIcon(selected: selected, symbol: symbol, compact: compact, rating: mark.value)
            #endif
        }
        .buttonStyle(GridKeyStyle(style: config.style, finish: config.tile?.buttonFinish, tile: config.tile, active: selected))
        .accessibilityLabel(Text(label))
        .accessibilityValue(Text(value + (mark.state == .waiting ? " Waiting to sync" : "")))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    // Preserve remote focus on track changes while discarding callbacks for old songs or earlier taps.
    @MainActor private func read(_ source: Request) async {
        let ticket = UUID()
        token = ticket
        request = source
        remote = nil
        failed = false
        busy = false
        guard source.active, ready, online else { return }
        let before = edit
        if let before, before.state != .confirmed { return }
        do {
            let value: Int
            switch source.field {
            case .favorite:
                guard let liked = try await config.session.favoriteStatus(config.track) else { return }
                value = liked ? 1 : 0
            case .rating: value = try await config.session.rating(config.track)
            }
            guard !Task.isCancelled, ticket == token else { return }
            if let store { try await store.observe(source.id, source.field, value, before: before) }
            else { remote = value }
        } catch { /* Keep saved choices and offer explicit edits when the server cannot confirm a mark. */ }
    }

    @MainActor private func choose(_ mark: PlaybackMark, star: Int?) {
        guard phase == .active, config.player.current?.id == mark.id, !busy else { return }
        guard request == source, !failed, let target = mark.target(current: config.player.current?.id, star: star),
              store?.feedback[mark.id, mark.field] == edit else {
            config.open()
            return
        }
        let ticket = UUID()
        token = ticket
        busy = true
        Task { @MainActor in
            defer { if ticket == token { busy = false } }
            do {
                if let store {
                    try await store.edit(mark.id, mark.field, target)
                } else {
                    let value: Int
                    switch mark.field {
                    case .favorite: value = try await config.session.favorite(config.track, enabled: target == 1) ? 1 : 0
                    case .rating: value = try await config.session.rate(config.track, stars: target)
                    }
                    if ticket == token {
                        remote = value
                        failed = value != target
                    }
                    config.changed()
                }
            } catch { if ticket == token { failed = true } }
        }
    }
}
#endif
