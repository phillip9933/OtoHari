#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

@MainActor
struct QueueCover: View {
    let track: Track?
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    var side: CGFloat = television ? 72 : 44
    var cacheOnly = false
    @State private var loaded: (key: QueueCoverKey, image: CGImage)?

    var body: some View {
        let online = !cacheOnly && !player.preferences.offlineOnly && player.downloads?.online != false
        let key = QueueCoverKey(session, album: track?.artworkKey ?? "", online: online)
        let image = (loaded?.key == key ? loaded?.image : nil) ?? key.flatMap { player.queueCovers.cached($0) }
        ZStack {
            Color.secondary.opacity(0.10)
            if let image {
                Image(decorative: image, scale: 1).resizable().scaledToFill()
            } else {
                Image(systemName: "music.note").font(.system(size: side * 0.42)).foregroundStyle(.secondary)
            }
        }
        .frame(width: side, height: side)
        .clipShape(RoundedRectangle(cornerRadius: side * 0.13))
        .accessibilityHidden(true)
        .allowsHitTesting(false)
        .task(id: key) {
            guard let key, let track else { loaded = nil; return }
            if let hit = player.queueCovers.cached(key) {
                loaded = (key, hit)
                return
            }
            loaded = nil
            let result = await player.queueCovers.image(key) { [session, saved = player.downloads] in
                let bytes: Data?
                if let local = await saved?.cover(track) { bytes = local }
                else if Task.isCancelled { return nil }
                else if key.offline || session.offlineOnly || saved?.online == false {
                    bytes = await session.cachedArtwork(track)
                } else {
                    // Only debounce remote network fetches so quick flings don't flood the server.
                    do { try await Task.sleep(nanoseconds: 55_000_000) } catch { return nil }
                    bytes = try? await session.cover(track)
                }
                guard let bytes, !Task.isCancelled else { return nil }
                return await AlbumThumbnail.decode(bytes, limit: 144)
            }
            if let result, !Task.isCancelled { loaded = (key, result) }
        }
        // A lazy stack can retain the state of an offscreen row.
        .onDisappear { loaded = nil }
    }
}

struct JamQueueLabel: View {
    @Environment(\.appLanguage) private var language
    let song: JamSong
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer

    var body: some View {
        HStack(spacing: television ? 18 : 10) {
            QueueCover(track: song.track, session: session, player: player)
            if let track = song.track {
                VStack(alignment: .leading, spacing: 3) {
                    Text(track.title).font(.body.weight(.semibold))
                    Text(track.artistName).font(.subheadline).foregroundStyle(.secondary)
                }.lineLimit(1)
            } else {
                Text(language[.queueSongUnavailable])
            }
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}
#endif
