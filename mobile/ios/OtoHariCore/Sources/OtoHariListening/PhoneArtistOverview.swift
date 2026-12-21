#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome

/// The artist's Songs source still owns the playback queue. Each shelf below
/// reads just its first page and can fail independently of playback.
struct PhoneArtistOverview<Shuffle: View>: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.dynamicTypeSize) private var textSize
    @ObservedObject var model: HomeModel
    let session: DroppedNeedle.LibrarySession
    let artist: Pin
    let canPlay: Bool
    let revision: Int
    let current: String?
    let expired: () -> Void
    let play: () -> Void
    let shuffle: Shuffle
    let open: (Pin, [Pin]) -> Void
    let browse: (CatalogArtist) -> Void
    let change: (ArtistSection, LibraryRelease) -> Void
    let showSongs: () -> Void
    let playTrack: ([Track], Int, QueueContinuation?) -> Void
    let more: (Track) -> Void

    @State private var profile: ArtistProfile?
    @State private var reading = false
    @State private var release = LibraryRelease.all
    @State private var albums: BrowsePage?
    @State private var songs: BrowsePage?
    @State private var ratings: [String: Int] = [:]
    @State private var albumError = false
    @State private var songError = false
    @AppStorage("interface.artist.rated") private var rated = false

    private var personal: ArtistSection { rated ? .rated : .favorites }
    private var summary: String {
        if let title = profile?.summary, !title.isEmpty { return title }
        return artist.detail
    }
    private var bio: String { profile?.biography ?? "" }
    private var tags: String { profile?.tags.joined(separator: " · ") ?? "" }
    private var divider: some View { Rectangle().fill(colors.line).frame(height: 1) }

    private var biography: some View {
        HStack(spacing: 12) {
            ArtistPicture(session: session, name: artist.title, side: 98, link: profile?.portrait, artist: artist)
            if !summary.isEmpty || !bio.isEmpty || !tags.isEmpty {
                Button { reading = true } label: {
                    VStack(alignment: .leading, spacing: 5) {
                        if !summary.isEmpty { Text(summary).font(.footnote).lineLimit(2) }
                        if !bio.isEmpty || !tags.isEmpty { Text(bio.isEmpty ? tags : bio).lineLimit(3) }
                    }.multilineTextAlignment(.leading).foregroundStyle(colors.muted)
                        .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityHint("Read artist information")
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private var menu: some View {
        Menu {
            PinButton(artist, model: model)
            if let catalog = profile?.catalog { Button("All releases") { browse(catalog) } }
            if let station = profile?.radio ?? artist.libraryRadio { Button("Artist radio") { open(station, []) } }
            Button("All songs", action: showSongs)
            WebDetail(url: session.webPage(artist), label: "Open artist in web app")
            ForEach(ArtistSection.allCases.filter { $0 != .songs }, id: \.self) { option in
                Button(option.rawValue) { change(option, option == .albums ? release : .all) }
            }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                .frame(width: 44, height: 44).foregroundStyle(colors.text)
                .phoneSurface(colors.raised, in: Circle(), role: .control)
        }.accessibilityLabel("Artist actions")
    }

    @ViewBuilder private var actions: some View {
        Button(action: play) {
            HStack(spacing: 4) {
                AppGlyph(name: "play").frame(width: 17, height: 17)
                Text(language[.playAll])
            }.font(.subheadline.bold()).foregroundStyle(colors.onAction).padding(.horizontal, 12)
                .frame(minHeight: 44).phoneSurface(colors.action, in: Capsule(), role: .action)
        }.buttonStyle(.plain).disabled(!canPlay).opacity(canPlay ? 1 : 0.5)
        shuffle.disabled(!canPlay).opacity(canPlay ? 1 : 0.5)
    }

    @ViewBuilder private var extras: some View {
        if let catalog = profile?.catalog {
            LovedArtistButton(session: session, artist: catalog, expired: expired, compact: true).id(catalog.id)
        }
        menu
    }

    private func tile(_ pick: Pick, in picks: [Pick]) -> some View {
        Button { open(pick.pin, picks.map(\.pin)) } label: {
            VStack(alignment: .leading, spacing: 3) {
                RoundedRectangle(cornerRadius: 10).fill(colors.surface).aspectRatio(1, contentMode: .fit)
                    .overlay {
                        GeometryReader { geo in
                            AlbumThumbnail(session: session, id: pick.pin.key, side: geo.size.width)
                        }
                    }
                    .overlay(alignment: .topTrailing) {
                        AppGlyph(name: "library_big").frame(width: 13, height: 13)
                            .foregroundStyle(colors.accent).frame(width: 22, height: 22)
                            .background(colors.canvas, in: Circle()).padding(4)
                    }
                Text(pick.pin.title).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Text(artist.title).font(.footnote).foregroundStyle(colors.muted).lineLimit(1)
            }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain).contextMenu { PinButton(pick.pin, model: model) }
    }

    private var releases: some View {
        VStack(spacing: 10) {
            HStack {
                Text(language[.library]).font(.headline)
                Spacer()
                PhoneSettingsChoice(label: "Release type", options: LibraryRelease.allCases,
                                    selection: $release, name: { $0.rawValue }).frame(maxWidth: 170)
            }
            if let albums {
                let rows = Array(albums.picks.prefix(6))
                if rows.isEmpty { Text("No library releases of this type.").foregroundStyle(colors.muted) }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 5, alignment: .top),
                                         count: textSize.isAccessibilitySize ? 2 : 3), spacing: 12) {
                    ForEach(rows, id: \.pin.id) { pick in tile(pick, in: rows) }
                }
                if albums.owned?.partial == true { Text("Some release types are missing. Look under Unknown.").font(.footnote) }
                if albums.picks.count > 6 || albums.next != nil || albums.owned?.partial == true {
                    Button("View all albums") { change(.albums, release) }.frame(minHeight: 44)
                }
            } else if albumError {
                Button("Open library albums") { change(.albums, release) }.frame(minHeight: 44)
            } else { ProgressView() }
        }
    }

    private func segment(_ option: ArtistSection) -> some View {
        let active = personal == option
        return Button { rated = option == .rated } label: {
            HStack(spacing: 4) {
                AppGlyph(name: option == .rated ? "star" : "heart").frame(width: 15, height: 15)
                Text(option.rawValue).font(.footnote.weight(.medium))
            }.frame(minHeight: 44).padding(.horizontal, 8)
                .foregroundStyle(active ? colors.onAction : colors.text)
                .phoneSurface(colors.action, in: RoundedRectangle(cornerRadius: 9), role: .action, visible: active)
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
    }

    private func song(_ page: BrowsePage, index: Int) -> some View {
        let track = page.tracks[index]
        return HStack(spacing: 5) {
            Button {
                let source = BrowseSource(.artists, detail: artist, artistSection: personal)
                playTrack(page.tracks, index, source.continuation(page.next, extent: page.extent))
            } label: {
                HStack(spacing: 8) {
                    Text(String(index + 1)).font(.caption).frame(minWidth: 22)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(track.title).font(.headline).lineLimit(1).foregroundStyle(current == track.id ? colors.accent : colors.text)
                        Text(track.artistName).font(.subheadline).lineLimit(1)
                        if rated, let count = ratings[track.id], count > 0 {
                            Text(String(repeating: "★", count: count)).font(.caption).foregroundStyle(colors.accent)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if let duration = track.durationSeconds, (0...604800).contains(duration) {
                        Text(String(format: "%d:%02d", Int(duration) / 60, Int(duration) % 60)).font(.caption)
                    }
                }.foregroundStyle(colors.muted).frame(minHeight: 58).contentShape(Rectangle())
            }.buttonStyle(.plain)
            PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: false) { more(track) }
        }.selectSong(page.tracks, at: index)
    }

    private var personalSongs: some View {
        VStack(spacing: 0) {
            let flow = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
            flow {
                Text("Your tracks").font(.headline).frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: 0) { segment(.favorites); segment(.rated) }.padding(3)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
            if let songs {
                if songs.tracks.isEmpty { Text("No matches for " + personal.rawValue + ".").foregroundStyle(colors.muted).padding(.vertical) }
                ForEach(songs.tracks.indices.prefix(4), id: \.self) { index in
                    if index != 0 { divider }
                    song(songs, index: index)
                }
                if songs.tracks.count > 4 || songs.next != nil {
                    Button("View all " + personal.rawValue) { change(personal, .all) }.frame(minHeight: 44)
                }
            } else if songError {
                Button("Open " + personal.rawValue) { change(personal, .all) }.frame(minHeight: 44)
            } else { ProgressView() }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            biography
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 5) { actions; extras }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading) { HStack { actions }; HStack { extras } }
            }
            divider
            releases
            divider
            personalSongs
        }.fullScreenCover(isPresented: $reading) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    Text(artist.title).font(.title2.bold()).foregroundStyle(colors.accent)
                    Spacer()
                    Button(language[.close]) { reading = false }
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if !summary.isEmpty { Text(summary).font(.headline) }
                        if !bio.isEmpty { Text(bio) }
                        if !tags.isEmpty { Text(tags).foregroundStyle(colors.muted) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }.padding(24).foregroundStyle(colors.text).background(colors.canvas.ignoresSafeArea())
        }
        .task(id: artist.id) {
            do {
                let result = try await session.artistProfile(artist)
                if !Task.isCancelled { profile = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Optional artist metadata. */ }
        }
        .task(id: release) {
            albums = nil
            albumError = false
            do {
                let source = BrowseSource(.artists, detail: artist, artistSection: .albums, release: release)
                let result = try await source.load(session, layout: model.layout)
                if !Task.isCancelled { albums = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { albumError = true } }
        }
        .task(id: personal.rawValue + String(revision)) {
            songs = nil
            ratings = [:]
            songError = false
            do {
                let source = BrowseSource(.artists, detail: artist, artistSection: personal)
                let result = try await source.load(session, layout: model.layout)
                try Task.checkCancellation()
                songs = result
                if rated && !result.tracks.isEmpty {
                    let values = try await session.ratings(Array(result.tracks.prefix(4)))
                    if !Task.isCancelled { ratings = values }
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { songError = true } }
        }
    }
}
#endif
