#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct ArtistHeader: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let artist: Pin
    let section: ArtistSection
    let release: LibraryRelease
    let partial: Bool
    let expired: () -> Void
    let radio: (Pin) -> Void
    let browse: (CatalogArtist) -> Void
    let change: (ArtistSection, LibraryRelease) -> Void
    @State private var choosing = false
    @State private var profile: ArtistProfile?
    @State private var reading = false
    private var summary: String {
        if let albumCount = profile?.albumCount, let trackCount = profile?.trackCount {
            let a = albumCount == 1 ? "album" : "albums"
            let t = trackCount == 1 ? "track" : "tracks"
            return "\(albumCount) \(a) · \(trackCount) \(t) in your library"
        }
        guard let text = profile?.summary, !text.isEmpty else { return artist.detail }
        return text
    }
    private var bio: String { profile?.biography ?? "" }
    private var tags: [String] { profile?.tags ?? [] }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack(alignment: .top, spacing: television ? 32 : 14) {
                ArtistPicture(session: session, name: artist.title, side: television ? 190 : 88,
                              link: profile?.portrait, artist: artist)
                VStack(alignment: .leading, spacing: television ? 14 : 6) {
                    if !summary.isEmpty { Text(summary).foregroundStyle(.tint).lineLimit(2) }
                    if !bio.isEmpty { Text(bio).lineLimit(2) }
                    if !tags.isEmpty { Text(tags.prefix(4).joined(separator: " · ")).foregroundStyle(.secondary).lineLimit(1) }
                    ViewThatFits(in: .horizontal) {
                        HStack { actions }.fixedSize(horizontal: true, vertical: false)
                        VStack(alignment: .leading) { actions }
                    }
                }.font(.caption).frame(maxWidth: .infinity, alignment: .leading)
            }
            if let catalog = profile?.catalog {
                LovedArtistButton(session: session, artist: catalog, expired: expired).id(catalog.id)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 28 : 10) {
                    ForEach(ArtistSection.allCases, id: \.rawValue) { option in
                        Button(option.rawValue) { if section != option { change(option, .all) } }
                            .font(.caption).frame(minHeight: 44)
                            .foregroundStyle(option == section ? uiColors.accent : .primary)
                            .accessibilityAddTraits(option == section ? .isSelected : [])
                    }
                }.padding(television ? 22 : 2)
            }.preserveHorizontalScroll()
            if section == .albums {
                Button("Release type · " + release.rawValue) { choosing = true }
                    .modalDialog("Release type", isPresented: $choosing) {
                        ForEach(LibraryRelease.allCases, id: \.self) { option in
                            Button(option.rawValue) { if release != option { change(section, option) } }
                        }
                        Button("Cancel", role: .cancel) {}
                    }
                if partial {
                    Text("Some release types are missing. Look under Unknown.").foregroundStyle(.secondary)
                    Button("Refresh types") { change(section, release) }
                }
            }
        }
        .task(id: artist.id) {
            profile = nil
            do {
                let result = try await session.artistProfile(artist)
                try Task.checkCancellation()
                profile = result
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Library tracks and albums remain independent. */ }
        }
        .adaptiveSheet(isPresented: $reading) {
            VStack(alignment: .leading, spacing: 20) {
                HStack {
                    Text(artist.title).font(.title2.bold()).foregroundStyle(.tint)
                    Spacer()
                    Button("Close") { reading = false }
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        if !summary.isEmpty { Text(summary).font(.headline) }
                        if !bio.isEmpty { Text(bio) }
                        if !tags.isEmpty { Text(tags.joined(separator: " · ")).foregroundStyle(.secondary) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    #if os(tvOS)
                    .focusable()
                    #endif
                }
            }.padding(television ? 64 : 24)
            #if os(iOS)
            .listeningSheetSurface()
            #endif
            #if os(tvOS)
            .onExitCommand { reading = false }
            #endif
        }
    }

    @ViewBuilder private var actions: some View {
        if !bio.isEmpty || !tags.isEmpty || !summary.isEmpty { Button("About") { reading = true } }
        if let catalog = profile?.catalog { Button("All releases") { browse(catalog) } }
        if let station = profile?.radio ?? artist.libraryRadio { Button("Artist radio") { radio(station) } }
    }
}
#endif
