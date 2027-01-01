#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct SimilarAlbumsByEar: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let id: String
    let place: AlbumPlace?
    let expired: () -> Void
    let open: (Pin) -> Void
    @State private var albums = [SoundAlbum]()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !albums.isEmpty {
                Text(language[.earAlbums]).font(.headline).foregroundStyle(colors.heading).accessibilityAddTraits(.isHeader)
                ForEach(albums, id: \.pin.key) { item in
                    SoundAlbumRow(session: session, album: item, checked: nil) { open(item.pin) }
                }
            }
        }
        .task(id: [id, place?.rawValue ?? ""]) {
            albums = []
            do {
                let rows = try await session.albumsByEar(id, place: place)
                try Task.checkCancellation()
                albums = rows
            } catch {
                if !Task.isCancelled, case DNError.signedOut = error { expired() }
            }
        }
    }
}

struct SoundAlbumRow: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let album: SoundAlbum
    let checked: Bool?
    let choose: () -> Void

    var body: some View {
        Button(action: choose) {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: album.pin.key)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                VStack(alignment: .leading) {
                    Text(album.pin.title).font(.headline)
                    Text(album.pin.detail).font(.caption).foregroundStyle(colors.muted)
                }
                Spacer()
                if let percent = album.match { Text(String(percent) + "%").foregroundStyle(colors.accent) }
                if let checked { Image(systemName: checked ? "checkmark.circle.fill" : "circle") }
            }
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
        .accessibilityAddTraits(checked == true ? .isSelected : [])
    }
}
#endif
