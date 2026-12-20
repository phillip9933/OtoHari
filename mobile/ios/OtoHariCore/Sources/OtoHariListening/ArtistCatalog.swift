#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct ArtistCatalog: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Environment(\.dynamicTypeSize) private var textSize
    let artist: CatalogArtist
    let showLibrary: Bool
    let expired: () -> Void
    let open: (Pin) -> Void
    let play: ([Track], Int) -> Void
    let close: () -> Void

    @State private var profile: ArtistProfile?
    @State private var about = false
    @State private var follow: FollowState?
    @State private var confirm = false
    @State private var changing = false
    @State private var warning = ""
    @State private var revision = 0
    @State private var release = Discography.all
    @State private var view = ArtistView.releases
    @State private var highlights = [ArtistEntry]()
    @FocusState private var focusedSection: Discography?
    private var section: Discography { view.chart ?? release }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 10) {
            #if os(iOS)
            if !television {
                HStack(spacing: 4) {
                    PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                    Text(artist.name).font(.title2.bold()).foregroundStyle(uiColors.accent).lineLimit(2)
                    Spacer()
                    PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { revision += 1 }
                        .disabled(changing)
                }
            } else {
                HStack {
                    Button("Back", action: close)
                    Text(artist.name).font(.headline).foregroundStyle(.tint).lineLimit(1)
                    Spacer()
                    Button("Refresh") { revision += 1 }.disabled(changing)
                }
            }
            #else
            HStack {
                Button("Back", action: close)
                Text(artist.name).font(.headline).foregroundStyle(.tint).lineLimit(1)
                Spacer()
                Button("Refresh") { revision += 1 }.disabled(changing)
            }
            #endif
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
                    header
                    if view == .releases && !highlights.isEmpty {
                        ArtistHighlights(session: session, player: player, albums: highlights, expired: expired, open: open) {
                            view = .albums
                            focusedSection = .topAlbums
                        }
                    }
                    filters
                    ArtistResults(session: session, player: player, artist: artist, section: section, expired: expired,
                                  open: open, play: play).id(section.rawValue + String(revision))
                }.padding(television ? 36 : 12)
            }
        }
        #if os(iOS)
        .sheet(isPresented: $about) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(artist.name).font(.title2.bold()).foregroundStyle(uiColors.accent)
                    Spacer()
                    Button("Close") { about = false }.frame(minHeight: 44)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        let summary = profile?.summary ?? ""
                        let summaryLine = summary.isEmpty ? artist.detail : summary
                        if !summaryLine.isEmpty { Text(summaryLine).font(.headline) }
                        if let bio = profile?.biography, !bio.isEmpty { Text(bio) }
                        if let tags = profile?.tags, !tags.isEmpty {
                            Text(tags.prefix(5).joined(separator: " · ")).foregroundStyle(uiColors.muted)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }.padding(20).foregroundStyle(uiColors.text).background(uiColors.canvas.ignoresSafeArea())
        }
        #endif
        .task(id: revision) {
            do {
                let value = try await session.catalogProfile(artist)
                try Task.checkCancellation()
                profile = value
            } catch DNError.signedOut { expired() }
            catch { /* Optional profile. */ }
        }
        .task(id: revision) {
            highlights = []
            do {
                let result = try await session.artistHighlights(artist)
                try Task.checkCancellation()
                highlights = result
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* The discography is usable without a listening service. */ }
        }
        .task(id: revision) {
            follow = nil
            warning = ""
            do {
                let value = try await session.followStatus(artist)
                try Task.checkCancellation()
                follow = value
            } catch DNError.signedOut { expired() }
            catch { /* Older servers can still browse. */ }
        }
        .alert((follow?.followed == true ? "Unfollow " : "Follow ") + artist.name + "?", isPresented: $confirm) {
            Button("Cancel", role: .cancel) {}
            Button(follow?.followed == true ? "Unfollow" : "Follow") { changing = true }
        } message: {
            Text("This changes your DN account." + (follow?.autoDownload == true ? " Automatic downloads are enabled for this artist." : ""))
        }
        .task(id: changing) {
            guard changing, let previous = follow else { return }
            defer { changing = false }
            do { follow = try await session.toggleFollow(artist, previous: previous) }
            catch DNError.signedOut { expired() }
            catch { follow = nil; warning = "Couldn’t confirm the change. Refresh to check." }
        }
    }

    @ViewBuilder private var filters: some View {
        #if os(tvOS)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 28) {
                ForEach(Discography.allCases, id: \.rawValue) { option in
                    Button(option.rawValue) {
                        view = ArtistView.allCases.first { $0.chart == option } ?? .releases
                        if view == .releases { release = option }
                    }
                    .focused($focusedSection, equals: option)
                    .foregroundStyle(option == section ? uiColors.accent : .primary)
                    .accessibilityAddTraits(option == section ? .isSelected : [])
                }
            }.padding(24)
        }
        #else
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        layout { selectors }
        #endif
    }

    #if os(iOS)
    @ViewBuilder private var selectors: some View {
        PhoneSettingsChoice(label: "Artist view", options: ArtistView.allCases, selection: $view, name: { $0.rawValue })
        if view == .releases {
            PhoneSettingsChoice(label: "Release type", options: [.all, .albums, .eps, .singles],
                                selection: $release, name: { $0.rawValue })
        }
    }
    #endif

    @ViewBuilder private var header: some View {
        #if os(iOS)
        if !television {
            let summary = (profile?.summary ?? "").isEmpty ? artist.detail : (profile?.summary ?? "")
            let bio = profile?.biography ?? ""
            let tags = profile?.tags.prefix(5).joined(separator: " · ") ?? ""
            HStack(alignment: .center, spacing: 12) {
                ArtistPicture(session: session, name: artist.name, side: 98,
                              link: profile?.portrait, tile: "artist:" + artist.id)
                if !summary.isEmpty || !bio.isEmpty || !tags.isEmpty {
                    Button { about = true } label: {
                        VStack(alignment: .leading, spacing: 5) {
                            if !summary.isEmpty { Text(summary).font(.footnote).lineLimit(bio.isEmpty ? 2 : 1) }
                            if !bio.isEmpty || !tags.isEmpty { Text(bio.isEmpty ? tags : bio).lineLimit(3) }
                        }.multilineTextAlignment(.leading).foregroundStyle(uiColors.muted)
                            .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityHint("Read artist information")
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { phoneActions }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 8) { phoneActions }
            }
            if !warning.isEmpty { Text(warning).foregroundStyle(uiColors.muted) }
            Divider().background(uiColors.line)
        } else {
            tvHeader
        }
        #else
        tvHeader
        #endif
    }

    @ViewBuilder private var tvHeader: some View {
        HStack(alignment: .top, spacing: television ? 32 : 14) {
            ArtistPicture(session: session, name: artist.name, side: television ? 180 : 82,
                          link: profile?.portrait, tile: "artist:" + artist.id)
            VStack(alignment: .leading, spacing: 10) {
                let summary = profile?.summary ?? ""
                Text(summary.isEmpty ? artist.detail : summary).foregroundStyle(.tint)
                if let profile {
                    if !profile.biography.isEmpty {
                        Text(profile.biography).lineLimit(about ? nil : 3)
                        #if os(tvOS)
                        .focusable(about)
                        #endif
                        Button(about ? "Less" : "About") { about.toggle() }
                    }
                    if !profile.tags.isEmpty { Text(profile.tags.prefix(5).joined(separator: " · ")).foregroundStyle(.secondary) }
                }
            }.font(.caption)
        }
        ViewThatFits(in: .horizontal) {
            HStack(spacing: television ? 32 : 12) { actions }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading, spacing: 12) { actions }
        }
        LovedArtistButton(session: session, artist: artist, expired: expired).id(artist.id)
        if !warning.isEmpty { Text(warning).foregroundStyle(.secondary) }
    }

    #if os(iOS)
    @ViewBuilder private var phoneActions: some View {
        if showLibrary, let local = artist.local {
            Button { open(local) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "library_big").frame(width: 17, height: 17)
                    Text("In library")
                }.font(.subheadline.bold()).foregroundStyle(uiColors.onAction).padding(.horizontal, 14)
                    .frame(minHeight: 44).phoneSurface(uiColors.action, in: Capsule(), role: .action)
            }.buttonStyle(.plain)
            Button { open(artist.radio) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "radio").frame(width: 17, height: 17)
                    Text("Artist radio")
                }.font(.subheadline.weight(.medium)).foregroundStyle(uiColors.text).padding(.horizontal, 12)
                    .frame(minHeight: 44).phoneSurface(uiColors.raised, in: Capsule(), role: .control)
            }.buttonStyle(.plain)
        } else {
            Button { open(artist.radio) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "radio").frame(width: 17, height: 17)
                    Text("Artist radio")
                }.font(.subheadline.bold()).foregroundStyle(uiColors.onAction).padding(.horizontal, 14)
                    .frame(minHeight: 44).phoneSurface(uiColors.action, in: Capsule(), role: .action)
            }.buttonStyle(.plain)
        }
        if let follow {
            Button(follow.followed ? "Following on DN" : "Follow on DN") { confirm = true }
                .listeningSecondary().disabled(changing)
        }
        LovedArtistButton(session: session, artist: artist, expired: expired, compact: true).id(artist.id)
    }
    #endif

    @ViewBuilder private var actions: some View {
        if showLibrary, let local = artist.local { Button("In library") { open(local) } }
        Button("Artist radio") { open(artist.radio) }
        if let follow {
            Button(follow.followed ? "Unfollow on DN" : "Follow on DN") { confirm = true }.disabled(changing)
        }
    }
}

private enum ArtistView: String, CaseIterable {
    case releases = "Releases", albums = "Top albums", songs = "Top songs"
    var chart: Discography? {
        switch self {
        case .releases: return nil
        case .albums: return .topAlbums
        case .songs: return .topSongs
        }
    }
}

private struct ArtistHighlights: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let albums: [ArtistEntry]
    let expired: () -> Void
    let open: (Pin) -> Void
    let seeAll: () -> Void
    @State private var pending: Int?
    @State private var missing = false

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 8) {
            HStack {
                Text("Top albums").font(.headline)
                Spacer()
                Button("See all", action: seeAll).frame(minHeight: 44)
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: television ? 32 : 8, alignment: .top),
                                     count: !television && textSize.isAccessibilitySize ? 2 : 3), spacing: 12) {
                ForEach(albums.indices, id: \.self) { index in
                    ChartAlbum(session: session, player: player, entry: albums[index], expired: expired,
                               opening: pending == index) { pending = index }
                }
            }
            if missing { Text("Couldn’t open this copy. Refresh to check your library.").foregroundStyle(.secondary) }
        }
        .task(id: pending) {
            guard let index = pending, albums.indices.contains(index) else { return }
            missing = false
            defer { if pending == index { pending = nil } }
            do {
                let album = try await session.libraryAlbum(albums[index])
                try Task.checkCancellation()
                open(album)
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { missing = true } }
        }
    }
}

private struct ChartAlbum: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let entry: ArtistEntry
    let expired: () -> Void
    let opening: Bool
    let open: () -> Void
    @State private var details = false

    private var cover: some View {
        RoundedRectangle(cornerRadius: 10).fill(colors.surface).aspectRatio(1, contentMode: .fit)
            .overlay {
                GeometryReader { geo in
                    AlbumThumbnail(session: session, id: entry.albumID ?? "", side: geo.size.width,
                                   tile: entry.group.map { "group:" + $0 })
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(alignment: .topTrailing) {
                if entry.owned {
                    AppGlyph(name: "library_big").frame(width: television ? 24 : 13, height: television ? 24 : 13)
                        .foregroundStyle(colors.accent).padding(5)
                        .background(colors.canvas, in: Circle()).padding(5)
                }
            }
    }

    private var titles: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(entry.sample.title).font(.subheadline.weight(.semibold)).lineLimit(2)
            if opening { Text("Opening…").font(.caption) }
            else if television && !entry.sample.context.isEmpty {
                Text(entry.sample.context).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
    }

    var body: some View {
        Button {
            if entry.owned { open() } else { details = true }
        } label: {
            #if os(tvOS)
            HStack(spacing: 22) {
                cover.frame(width: 180, height: 180)
                titles
            }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
            #else
            VStack(alignment: .leading, spacing: 5) {
                cover
                titles
            }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
            #endif
        }
        .accessibilityValue(Text(entry.owned ? "In library" : "Album details"))
        #if os(tvOS)
        .buttonStyle(.card)
        #else
        .buttonStyle(.plain)
        #endif
        .fullScreenCover(isPresented: $details) {
            AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: { _ in },
                          item: entry.sample, close: { details = false }).padding(television ? 64 : 0)
        }
    }
}

private struct ArtistResults: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let artist: CatalogArtist
    let section: Discography
    let expired: () -> Void
    let open: (Pin) -> Void
    let play: ([Track], Int) -> Void
    @State private var loadedOffset: Int?
    @State private var entries = [ArtistEntry]()
    @State private var next: Int?
    @State private var offset = 0
    @State private var notice = ""
    @State private var loading = true
    @State private var failed = false
    @State private var revision = 0
    @State private var pending: Int?
    @State private var missing: Int?
    @State private var details: CatalogItem?
    private var songs: [Track] { entries.compactMap(\.song) }

    var body: some View {
        LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
            if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
            if songs.count > 1 { Button("Play library songs (\(songs.count))") { play(songs, 0) } }
            ForEach(entries.indices, id: \.self) { index in
                row(entries[index], index: index)
                if missing == index { Text("Couldn’t open this copy. Refresh to check your library.").foregroundStyle(.secondary) }
            }
            if loading { ProgressView() }
            else if failed { Button("Couldn’t load this page. Try again") { revision += 1 } }
            else if let next { Button("Load more") { offset = next; revision += 1 } }
            else if entries.isEmpty && notice.isEmpty { Text("No results for this selection.").foregroundStyle(.secondary) }
        }
        .task(id: revision) {
            guard loadedOffset != offset else { return }
            loading = true
            failed = false
            defer { loading = false }
            do {
                let page = try await session.artistPage(artist, section: section, offset: offset)
                try Task.checkCancellation()
                var seen = Set(entries.compactMap(\.group))
                entries += page.entries.filter { entry in
                    guard section != .topSongs, let group = entry.group else { return true }
                    return seen.insert(group).inserted
                }
                loadedOffset = offset
                next = page.next
                notice = page.notice
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { failed = true } }
        }
        .task(id: pending) {
            guard let index = pending else { return }
            missing = nil
            defer { if pending == index { pending = nil } }
            do {
                let album = try await session.libraryAlbum(entries[index])
                try Task.checkCancellation()
                open(album)
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { missing = index } }
        }
        .fullScreenCover(isPresented: Binding(get: { details != nil }, set: { if !$0 { details = nil } })) {
            if let item = details {
                AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: { _ in },
                              item: item, close: { details = nil })
                    .padding(television ? 64 : 0)
            }
        }
    }

    @ViewBuilder private func row(_ entry: ArtistEntry, index: Int) -> some View {
        let item = entry.sample
        let detail = [item.artist == artist.name ? "" : item.artist, item.context,
                      entry.owned ? "In library" : item.requested ? "Requested" : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        #if os(iOS)
        if !television {
            let canOpen = entry.song != nil || entry.owned || (item.kind == .album && item.group != nil)
            HStack(spacing: 12) {
                Button {
                    if entry.song != nil {
                        play(songs, entries.prefix(index).compactMap(\.song).count)
                    } else if entry.owned {
                        if pending == nil { pending = index }
                    } else if item.kind == .album && item.group != nil {
                        details = item
                    }
                } label: {
                    HStack(spacing: 12) {
                        if let group = entry.group {
                            AlbumThumbnail(session: session, id: entry.albumID ?? "", side: 56, tile: "group:" + group)
                                .frame(width: 56, height: 56)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                                .overlay(alignment: .topTrailing) {
                                    if entry.owned {
                                        AppGlyph(name: "library_big").frame(width: 12, height: 12)
                                            .foregroundStyle(colors.accent).padding(4)
                                            .background(colors.canvas, in: Circle()).padding(3)
                                    }
                                }
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(2)
                            if pending == index {
                                Text("Opening…").font(.caption).foregroundStyle(colors.accent)
                            } else if !detail.isEmpty {
                                Text(detail).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain).disabled(!canOpen)
                if entry.song != nil {
                    AppGlyph(name: "play").frame(width: 18, height: 18).foregroundStyle(colors.accent)
                } else if entry.owned {
                    AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                } else {
                    MixSampleButton(session: session, player: player, sample: item, expired: expired, onCard: true)
                        .frame(width: 44)
                    if item.kind == .album && item.group != nil {
                        AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                    }
                }
            }.padding(.vertical, 4)
        } else {
            tvRow(entry, index: index, detail: detail)
        }
        #else
        tvRow(entry, index: index, detail: detail)
        #endif
    }

    private func tvRow(_ entry: ArtistEntry, index: Int, detail: String) -> some View {
        HStack(spacing: television ? 30 : 12) {
            if let group = entry.group { AlbumThumbnail(session: session, id: "", tile: "group:" + group) }
            VStack(alignment: .leading) {
                Text(entry.sample.title).font(.headline).lineLimit(2)
                if !detail.isEmpty { Text(detail).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if entry.song != nil { Button("Play") { play(songs, entries.prefix(index).compactMap(\.song).count) } }
            else if entry.owned { Button(pending == index ? "Opening…" : "Open") { pending = index }.disabled(pending != nil) }
            else {
                VStack(spacing: television ? 24 : 8) {
                    CatalogSampleButton(session: session, player: player, item: entry.sample)
                    CatalogDetails(session: session, player: player, item: entry.sample, expired: expired)
                }
            }
        }
    }
}
#endif
