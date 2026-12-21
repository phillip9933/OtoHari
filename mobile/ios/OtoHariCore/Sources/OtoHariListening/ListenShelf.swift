#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariHome
import OtoHariPlayback
import OtoHariCore

struct ListenTime: View {
    let instant: Date
    var body: some View {
        Text(instant, format: .dateTime.year().month().day().hour().minute())
            .font(.caption2).opacity(0.8).lineLimit(2)
    }
}

enum ListenAction { case open, options }
typealias ListenSelection = (RecentListen, ListenAction) -> Void

struct ListenOptions: View {
    @Environment(\.appLanguage) private var language
    let event: RecentListen
    let listen: ListenSelection

    var body: some View {
        if event.canShowActions {
            Button { listen(event, .options) } label: {
                #if os(tvOS)
                Text(language[.more]).font(.caption)
                #else
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
                #endif
            }
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
            .accessibilityLabel(Text(language[.more] + " · " + event.title))
        }
    }
}

struct ListenShelf: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let model: HomeModel
    let data: LibraryContents
    let display: ShelfDisplay?
    let expanded: Bool
    let restoreID: String?
    let restored: () -> Void
    @FocusState private var focused: Int?
    let listen: ListenSelection

    var body: some View {
        let style = display ?? LibraryLayout().display(.played, tv: television)
        if expanded || style.preview {
            if data.listens.isEmpty {
                Text(language[data.note ?? .historyEmpty]).foregroundStyle(.secondary)
            } else if expanded {
                ForEach(data.listens.indices, id: \.self) { i in
                    let event = data.listens[i]
                    HStack {
                        Button { listen(event, .open) } label: {
                            HStack {
                                if let album = event.albumID { AlbumThumbnail(session: session, id: album) }
                                else if let tile = event.tile { AlbumThumbnail(session: session, id: "", tile: tile) }
                                VStack(alignment: .leading) {
                                    Text(event.title).font(.headline).lineLimit(1)
                                    Text(event.detail).font(.caption).opacity(0.8).lineLimit(1)
                                    if let time = event.playedAt { ListenTime(instant: time) }
                                }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            }
                        }
                        .id(event.isAlbum ? "listen:" + event.albumKey : "song-listen:" + String(i))
                        .focused($focused, equals: i)
                        .task(id: restoreID) {
                            guard event.isAlbum, restoreID == event.albumKey else { return }
                            await Task.yield()
                            guard !Task.isCancelled else { return }
                            if television { focused = i }
                            restored()
                        }
                        ListenOptions(event: event, listen: listen)
                    }
                }
            } else {
                ShelfPreview(session: session, model: model, display: style, picks: [],
                             restoreID: restoreID, restored: restored, listens: data.listens, listenMenu: listen) {
                    listen(data.listens[$0], .open)
                }
            }
        }
    }
}

/// Resolve a listening event only on selection. Cancel and remote Back must prevent late playback.
struct ListenLookup: ViewModifier {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var pending: RecentListen?
    let request: UUID?
    let action: ListenAction
    let options: (Track) -> Void
    let expired: () -> Void
    let openAlbum: (Pin, RecentListen) -> Void
    @State private var failure: String?

    private func dismiss() { pending = nil; failure = nil }

    func body(content: Content) -> some View {
        content.disabled(pending != nil).accessibilityHidden(pending != nil)
            .overlay {
                if let event = pending {
                    VStack(spacing: 16) {
                        Text(event.title).font(.headline).lineLimit(2)
                        Text(failure ?? (event.isAlbum ? "Finding this album…" : "Finding this recording…"))
                        Button(failure == nil ? "Cancel" : "Dismiss", action: dismiss)
                    }
                    .padding(24)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                    .padding()
                    #if os(tvOS)
                    .onExitCommand(perform: dismiss)
                    #endif
                    .task(id: event) {
                        do {
                            if event.isAlbum {
                                let album = try await session.listenAlbum(event)
                                guard !Task.isCancelled, pending == event else { return }
                                if let album {
                                    dismiss()
                                    openAlbum(album, event)
                                } else { failure = "Couldn’t identify this album in your library." }
                                return
                            }
                            let match = try await session.findListen(event)
                            guard !Task.isCancelled, pending == event else { return }
                            if action == .options {
                                guard let song = match.track else { failure = match.message; return }
                                dismiss()
                                options(song)
                            } else {
                                guard let request, player.acceptPlay(request) else { dismiss(); return }
                                if let song = match.track {
                                    dismiss()
                                    player.play([song], at: 0, session: session)
                                } else { failure = match.message }
                            }
                        } catch DNError.signedOut {
                            if !Task.isCancelled, pending == event { dismiss(); expired() }
                        } catch {
                            if !Task.isCancelled, pending == event { failure = "Couldn’t check your library. Try again." }
                        }
                    }
                }
            }
    }
}
#endif
