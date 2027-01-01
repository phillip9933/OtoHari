#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct ArtistHeader: View {
    @Environment(\.appLanguage) private var language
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
    #if os(tvOS)
    @State private var choosing = false
    #endif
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
            #if os(iOS)
            phoneControls
            #else
            HStack(alignment: .top, spacing: 32) {
                ArtistPicture(session: session, name: artist.title, side: 190,
                              link: profile?.portrait, artist: artist)
                VStack(alignment: .leading, spacing: 14) {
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
                HStack(spacing: 28) {
                    ForEach(ArtistSection.allCases, id: \.rawValue) { option in
                        Button(option.rawValue) { if section != option { change(option, .all) } }
                            .font(.caption).frame(minHeight: 44)
                            .foregroundStyle(option == section ? uiColors.accent : .primary)
                            .accessibilityAddTraits(option == section ? .isSelected : [])
                    }
                }.padding(22)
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
            #endif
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
                    Button(language[.close]) { reading = false }
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        #if os(iOS)
                        ArtistPicture(session: session, name: artist.title, side: 88, link: profile?.portrait, artist: artist)
                        #endif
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

    #if os(iOS)
    // The artist name, Back and Pin already live in the fixed navigation row.
    @ViewBuilder private var phoneControls: some View {
        HStack(spacing: 8) {
            PhoneSettingsChoice(label: language[.artistView], options: ArtistSection.allCases,
                                selection: Binding(get: { section }, set: { change($0, .all) }),
                                name: sectionTitle)
                .id(artist.id)
                .accessibilityIdentifier("artist-section-picker")
            if let catalog = profile?.catalog {
                LovedArtistButton(session: session, artist: catalog, expired: expired, compact: true)
                    .id(catalog.id)
            }
            if hasInfo || profile?.catalog != nil || station != nil {
                Menu {
                    Section(artist.title) {
                        if hasInfo {
                            Button { reading = true } label: {
                                Label(language[.artistReadAbout], systemImage: "info.circle")
                            }
                        }
                        if let catalog = profile?.catalog {
                            Button { browse(catalog) } label: {
                                Label(language[.artistAllReleases], systemImage: "opticaldisc")
                            }
                        }
                        if let station {
                            Button { radio(station) } label: {
                                Label(language[.artistRadio], systemImage: "radio")
                            }
                        }
                    }
                } label: {
                    SubpageIconBadge(icon: "ellipsis_vertical")
                }
                .accessibilityLabel(Text(language[.more]))
                .accessibilityIdentifier("artist-section-actions")
            }
        }
        if section == .albums {
            releasePicker
            if partial {
                Text(language[.artistTypesPartial]).font(.callout).foregroundStyle(uiColors.muted)
                Button(language[.artistRefreshTypes]) { change(section, release) }.listeningSecondary()
            }
        }
    }

    private var hasInfo: Bool { profile?.portrait != nil || !bio.isEmpty || !tags.isEmpty || !summary.isEmpty }
    private var station: Pin? { profile?.radio ?? artist.libraryRadio }

    private var releasePicker: some View {
        let title = language[.artistReleaseType]
        let value = releaseTitle(release)
        let selection = Binding(get: { release }, set: { if $0 != release { change(section, $0) } })
        return Menu {
            Picker(title, selection: selection) {
                ForEach(LibraryRelease.allCases, id: \.self) { option in
                    Text(releaseTitle(option)).tag(option)
                }
            }
        } label: {
            HStack(spacing: 8) {
                Text(title).foregroundStyle(uiColors.muted)
                Spacer(minLength: 0)
                Text(value).fontWeight(.semibold).foregroundStyle(uiColors.text)
                Image(systemName: "chevron.down").font(.footnote.weight(.semibold))
                    .foregroundStyle(uiColors.accent)
            }
            .font(.subheadline)
            .fixedSize(horizontal: false, vertical: true)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(title + " · " + value))
        .accessibilityIdentifier("artist-release-picker")
    }

    private func sectionTitle(_ option: ArtistSection) -> String {
        switch option {
        case .songs: return language[.searchSongs]
        case .popularity: return language[.artistTopSongs]
        case .albums: return language[.navAlbums]
        case .appearances: return language[.artistAppearances]
        case .favorites: return language[.savedFavorites]
        case .rated: return language[.offlineRated]
        case .related: return language[.artistSimilar]
        }
    }

    private func releaseTitle(_ option: LibraryRelease) -> String {
        switch option {
        case .all: return language[.artistAllReleases]
        case .albums: return language[.navAlbums]
        case .eps: return language[.artistEPs]
        case .singles: return language[.artistSingles]
        case .compilations: return language[.artistCompilations]
        case .other: return language[.artistOther]
        case .unknown: return language[.appUnknown]
        }
    }
    #else
    @ViewBuilder private var actions: some View {
        if !bio.isEmpty || !tags.isEmpty || !summary.isEmpty { Button("About") { reading = true } }
        if let catalog = profile?.catalog { Button("All releases") { browse(catalog) } }
        if let station = profile?.radio ?? artist.libraryRadio { Button("Artist radio") { radio(station) } }
    }
    #endif
}
#endif
