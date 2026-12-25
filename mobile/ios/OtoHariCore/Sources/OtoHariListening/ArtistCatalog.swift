#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

#if os(iOS)
/// Reserve room for transport in artist charts. Selection supplies its own action bar.
struct ArtistBrowseDock<Controls: View>: ViewModifier {
    @Environment(\.choosingMusic) private var choosing
    let controls: Controls
    let inset: CGFloat

    func body(content: Content) -> some View {
        VStack(spacing: 8) {
            content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .modifier(PhoneDock(controls: Group { if !choosing { controls } }, inset: choosing ? 0 : inset))
        }
    }
}

/// Only the active artist chart contributes selectable rows on these routes.
struct ArtistSelectionScope: ViewModifier {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let layout: HomeLayout
    let source: String
    let expired: () -> Void
    let add: ([Track]) -> Void
    @ObservedObject var selection: PhoneSelection

    func body(content: Content) -> some View {
        content.environment(\.choosingMusic, selection.isSelecting)
            .modifier(PhoneSelectionScope(session: session, player: player, layout: layout,
                                          route: [source], expired: expired, add: add, model: selection))
    }
}
#endif

struct ArtistCatalog: View {
    @Environment(\.appLanguage) private var language
    #if os(iOS)
    @Environment(\.musicSelection) private var selection
    @Environment(\.choosingMusic) private var choosing
    #endif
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
    @State private var warning: InterfaceLabel?
    @State private var followRetry = 0
    @State private var checkingFollow = false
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
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 14) {
                            phoneHeroHeader(proxy)
                                .id("artist-top")
                            if view == .releases && !highlights.isEmpty {
                                ArtistHighlights(session: session, player: player, albums: highlights, expired: expired, open: open) {
                                    view = .albums
                                    focusedSection = .topAlbums
                                }
                            }
                            filters
                            VStack(alignment: .leading, spacing: 12) {
                                if view == .releases {
                                    HStack(spacing: 8) {
                                        Text("Full discography")
                                            .font(.title3.bold())
                                            .foregroundStyle(uiColors.text)
                                            .accessibilityAddTraits(.isHeader)
                                        Spacer(minLength: 8)
                                        Button {
                                            withAnimation { proxy.scrollTo("artist-top", anchor: .top) }
                                        } label: {
                                            Image(systemName: "arrow.up")
                                                .font(.subheadline.weight(.semibold))
                                                .foregroundStyle(uiColors.text)
                                                .frame(width: 44, height: 44)
                                                .phoneSurface(uiColors.surface, in: Circle(), role: .control)
                                                .contentShape(Circle())
                                        }
                                        .buttonStyle(.plain)
                                        .accessibilityLabel("Scroll to top")
                                    }
                                    ArtistDiscographySection(
                                        session: session,
                                        player: player,
                                        artist: artist,
                                        profileLoaded: true,
                                        revision: revision,
                                        expired: expired,
                                        openAlbum: open,
                                        playAlbum: { songs, index, _ in play(songs, index) }
                                    )
                                } else {
                                    ArtistResults(session: session, player: player, artist: artist, section: section, expired: expired,
                                                  open: open, play: play)
                                        .id(section.rawValue + String(revision))
                                }
                            }
                            .id("full-discography")
                        }.padding(12)
                    }
                }
            } else {
                HStack {
                    Button(language[.back], action: close)
                    Text(artist.name).font(.headline).foregroundStyle(.tint).lineLimit(1)
                    Spacer()
                    Button(language[.refresh]) { revision += 1 }.disabled(changing)
                    CatalogPinAction(pin: artist.homePin)
                }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 30) {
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
                    }.padding(36)
                }
            }
            #else
            HStack {
                Button(language[.back], action: close)
                Text(artist.name).font(.headline).foregroundStyle(.tint).lineLimit(1)
                Spacer()
                Button(language[.refresh]) { revision += 1 }.disabled(changing)
                CatalogPinAction(pin: artist.homePin)
            }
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
            #endif
        }
        #if os(iOS)
        .onDisappear { selection?.close() }
        .onChange(of: section) { _ in selection?.close() }
        .sheet(isPresented: $about) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(artist.name).font(.title2.bold()).foregroundStyle(uiColors.accent)
                    Spacer()
                    Button(language[.close]) { about = false }.frame(minHeight: 44)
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
        .task(id: [revision, followRetry]) {
            checkingFollow = true
            defer { if !Task.isCancelled { checkingFollow = false } }
            do {
                let value = try await session.availableFollowStatus(artist)
                try Task.checkCancellation()
                follow = value
                warning = nil
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { follow = nil; warning = .artistCheckFailed } }
        }
        .alert(language[follow?.followed == true ? .artistUnfollowAsk : .artistFollowAsk]
            .replacingOccurrences(of: "{artist}", with: artist.name), isPresented: $confirm) {
            Button(language[.cancel], role: .cancel) {}
            Button(follow?.followed == true ? language[.artistUnfollow] : language[.artistFollow]) { changing = true }
        } message: {
            if let follow, follow.followed && follow.autoDownload {
                Text(language[follow.pendingDownload ? .artistDropRequest : .artistDropDownloads])
            } else {
                Text(language[.artistAccount])
            }
        }
        .task(id: changing) {
            guard changing, let previous = follow else { return }
            defer { changing = false }
            do { follow = try await session.toggleFollow(artist, previous: previous) }
            catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { follow = nil; warning = .artistSaveFailed } }
        }
    }

    @ViewBuilder private var filters: some View {
        #if os(tvOS)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 28) {
                ForEach(Discography.allCases, id: \.rawValue) { option in
                    Button(language[option.label]) {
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
        PhoneSettingsChoice(label: language[.artistView], options: ArtistView.allCases, selection: $view, name: { language[$0.chart?.label ?? .artistReleases] })
    }

    @ViewBuilder
    private func phoneHeroHeader(_ proxy: ScrollViewProxy) -> some View {
        let summary = (profile?.summary ?? "").isEmpty ? artist.detail : (profile?.summary ?? "")
        let bio = profile?.biography ?? ""
        let tags = profile?.tags.prefix(5).joined(separator: " · ") ?? ""
        VStack(spacing: 10) {
            ZStack(alignment: .top) {
                ArtistHeroPortrait(session: session, artist: artist.local, tile: "artist:" + artist.id)
                    .padding(.horizontal, -12)
                HStack(spacing: 8) {
                    Button {
                        if choosing { selection?.close() } else { close() }
                    } label: {
                        ArtistHeroCircleIcon(name: "arrow_left")
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(language[.back]))
                    .environment(\.choosingMusic, false)
                    Spacer()
                    CatalogPinAction(pin: artist.homePin)
                    Menu {
                        Button(language[.refresh]) { revision += 1 }
                            .disabled(changing || choosing)
                        if !summary.isEmpty || !bio.isEmpty || !tags.isEmpty {
                            Button(language[.artistReadAbout]) { about = true }
                        }
                        if showLibrary, let local = artist.local {
                            Button(language[.exploreOwnedBadge]) { open(local) }
                        }
                        Button(language[.artistRadio]) { open(artist.radio) }
                    } label: {
                        ArtistHeroCircleIcon(name: "ellipsis_vertical")
                    }
                    .accessibilityLabel("Artist actions")
                }
                .padding(.top, 8)
            }
            .overlay(alignment: .bottom) {
                VStack(spacing: 4) {
                    Text(artist.name)
                        .font(.title.bold())
                        .foregroundStyle(uiColors.text)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .accessibilityAddTraits(.isHeader)
                    if !summary.isEmpty {
                        Text(summary)
                            .font(.subheadline)
                            .foregroundStyle(uiColors.muted)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.bottom, 4)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { phoneActions }
                    .fixedSize(horizontal: true, vertical: false)
                    .frame(maxWidth: .infinity)
                VStack(spacing: 8) { phoneActions }
                    .frame(maxWidth: .infinity)
            }
            Button {
                view = .releases
                withAnimation { proxy.scrollTo("full-discography", anchor: .top) }
            } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "disc_3").frame(width: 15, height: 15)
                    Text("Full discography").font(.subheadline.weight(.semibold))
                    Image(systemName: "arrow.down").font(.caption.weight(.bold))
                }
                .foregroundStyle(uiColors.accent)
                .padding(.horizontal, 14)
                .frame(minHeight: 38)
                .phoneSurface(uiColors.surface, in: Capsule(), role: .control)
                .overlay(Capsule().strokeBorder(uiColors.accent.opacity(0.35), lineWidth: 1))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if !bio.isEmpty || !tags.isEmpty {
                Button { about = true } label: {
                    Text(bio.isEmpty ? tags : bio)
                        .font(.caption)
                        .foregroundStyle(uiColors.muted)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .padding(.horizontal, 12)
                }
                .buttonStyle(.plain)
                .accessibilityHint(language[.artistReadAbout])
            }
            if let warning { Text(language[warning]).foregroundStyle(uiColors.muted) }
            Divider().background(uiColors.line)
        }
    }
    #endif

    @ViewBuilder private var header: some View {
        tvHeader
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
                        Button(about ? language[.lessPick] : language[.appAbout]) { about.toggle() }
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
        if let warning { Text(language[warning]).foregroundStyle(.secondary) }
    }

    #if os(iOS)
    @ViewBuilder private var phoneActions: some View {
        if showLibrary, let local = artist.local {
            Button { open(local) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "library_big").frame(width: 17, height: 17)
                    Text(language[.exploreOwnedBadge])
                }.font(.subheadline.bold()).foregroundStyle(uiColors.onAction).padding(.horizontal, 16)
                    .frame(minHeight: 44).phoneSurface(uiColors.action, in: Capsule(), role: .action)
            }.buttonStyle(.plain)
            PhoneAlbumButton(label: language[.artistRadio], icon: "radio") { open(artist.radio) }
        } else {
            Button { open(artist.radio) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "radio").frame(width: 17, height: 17)
                    Text(language[.artistRadio])
                }.font(.subheadline.bold()).foregroundStyle(uiColors.onAction).padding(.horizontal, 16)
                    .frame(minHeight: 44).phoneSurface(uiColors.action, in: Capsule(), role: .action)
            }.buttonStyle(.plain)
        }
        followAction.listeningSecondary()
        LovedArtistButton(session: session, artist: artist, expired: expired, compact: true).id(artist.id)
    }
    #endif

    private var followLabel: InterfaceLabel {
        if checkingFollow { return .appChecking }
        if changing { return .artistSaving }
        if warning != nil { return .artistRecheck }
        guard follow?.followed == true else { return .artistFollowOn }
        #if os(tvOS)
        return .artistUnfollowOn
        #else
        return .artistFollowing
        #endif
    }

    @ViewBuilder private var followAction: some View {
        if follow != nil || warning != nil {
            Button(language[followLabel]) {
                guard !checkingFollow && !changing else { return }
                if warning != nil { followRetry += 1 } else { confirm = true }
            }
        }
    }

    @ViewBuilder private var actions: some View {
        if showLibrary, let local = artist.local { Button(language[.exploreOwnedBadge]) { open(local) } }
        Button(language[.artistRadio]) { open(artist.radio) }
        followAction
    }
}

private enum ArtistView: Hashable, CaseIterable {
    case releases, albums, songs
    var chart: Discography? {
        switch self {
        case .releases: return nil
        case .albums: return .topAlbums
        case .songs: return .topSongs
        }
    }
}

private struct ArtistHighlights: View {
    @Environment(\.appLanguage) private var language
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
                Text(language[.artistTopAlbums]).font(.headline)
                Spacer()
                Button(language[.savedSeeAll], action: seeAll).frame(minHeight: 44)
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: television ? 32 : 8, alignment: .top),
                                     count: !television && textSize.isAccessibilitySize ? 2 : 3), spacing: 12) {
                ForEach(albums.indices, id: \.self) { index in
                    ChartAlbum(session: session, player: player, entry: albums[index], expired: expired,
                               opening: pending == index) { pending = index }
                }
            }
            if missing { Text(language[.artistOpenFailed]).foregroundStyle(.secondary) }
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
    @Environment(\.appLanguage) private var language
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
            if opening { Text(language[.artistOpening]).font(.caption) }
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
        .accessibilityValue(Text(entry.owned ? (entry.place?.label ?? language[.exploreOwnedBadge]) : language[.artistAlbumDetails]))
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
    @Environment(\.isEnabled) private var enabled
    @FocusState private var focusedPlay: Int?
    @State private var returnPlay: Int?
    @Environment(\.appLanguage) private var language
    #if os(iOS)
    @Environment(\.choosingMusic) private var choosing
    @Environment(\.musicSelection) private var selection
    #else
    private let choosing = false
    #endif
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
    @State private var notice: InterfaceLabel?
    @State private var loading = true
    @State private var failed = false
    @State private var revision = 0
    @State private var pending: Int?
    @State private var missing: Int?
    @State private var details: CatalogItem?
    private var songs: [Track] { entries.compactMap(\.song) }

    var body: some View {
        LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
            if let notice { Text(language[notice]).foregroundStyle(.secondary) }
            if songs.count > 1 {
                Button(language[.artistPlayLocal].replacingOccurrences(of: "{n}", with: String(songs.count))) {
                    if television { returnPlay = -1 }
                    play(songs, 0)
                }.disabled(choosing).focused($focusedPlay, equals: -1)
            }
            ForEach(entries.indices, id: \.self) { index in
                #if os(iOS)
                if entries[index].song != nil {
                    let playableIndex = entries.prefix(index).compactMap(\.song).count
                    // Preview-only rows contribute to the chart rank but never the playable index.
                    row(entries[index], index: index)
                        .selectSong(songs, at: playableIndex)
                        // A nested scroll host may consume the range recognizer. A stationary
                        // hold still selects the owned song, without toggling an existing range.
                        .simultaneousGesture(LongPressGesture(minimumDuration: 0.55, maximumDistance: 8)
                            .onEnded { _ in selection?.holdSong(songs, at: playableIndex) })
                } else {
                    row(entries[index], index: index).disabled(choosing)
                }
                #else
                row(entries[index], index: index)
                #endif
                if missing == index { Text(language[.artistOpenFailed]).foregroundStyle(.secondary) }
            }
            if loading { ProgressView() }
            else if failed { Button(language[.artistPageFailed] + " " + language[.tryAgain]) { revision += 1 } }
            else if let next { Button(language[.loadMore]) { offset = next; revision += 1 } }
            else if entries.isEmpty && notice == nil { Text(language[.artistNoResults]).foregroundStyle(.secondary) }
        }
        .onChange(of: enabled) { active in
            if active, let index = returnPlay {
                focusedPlay = index
                returnPlay = nil
            }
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
                notice = page.message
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
                      entry.owned ? (entry.place?.label ?? language[.exploreOwnedBadge]) : item.requested ? language[.pickRequested] : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        #if os(iOS)
        if !television {
            let canOpen = entry.song != nil || entry.owned || (item.kind == .album && item.group != nil)
            HStack(spacing: 12) {
                Button {
                    guard selection?.isSelecting != true else { return }
                    if entry.song != nil {
                        play(songs, entries.prefix(index).compactMap(\.song).count)
                    } else if entry.owned {
                        if pending == nil { pending = index }
                    } else if item.kind == .album && item.group != nil {
                        details = item
                    }
                } label: {
                    HStack(spacing: 12) {
                        if section == .topSongs {
                            Text(String(index + 1)).monospacedDigit().foregroundStyle(colors.muted)
                                .frame(minWidth: 20, alignment: .trailing)
                        }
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
                                Text(language[.artistOpening]).font(.caption).foregroundStyle(colors.accent)
                            } else if !detail.isEmpty {
                                Text(detail).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain).disabled(!canOpen)
                if entry.song != nil {
                    AppGlyph(name: "play").frame(width: 18, height: 18).foregroundStyle(colors.accent)
                        .frame(width: 32).opacity(choosing ? 0 : 1).accessibilityHidden(true)
                } else if entry.owned {
                    AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                } else {
                    MixSampleButton(session: session, player: player, sample: item, expired: expired, onCard: true)
                        .frame(width: 44)
                    if item.kind == .album && item.group != nil {
                        AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                    }
                }
            }.padding(.vertical, 4).padding(.horizontal, 8)
        } else {
            tvRow(entry, index: index, detail: detail)
        }
        #else
        tvRow(entry, index: index, detail: detail)
        #endif
    }

    private func tvRow(_ entry: ArtistEntry, index: Int, detail: String) -> some View {
        HStack(spacing: television ? 30 : 12) {
            if section == .topSongs { Text(String(index + 1)).monospacedDigit().foregroundStyle(.secondary) }
            if let group = entry.group { AlbumThumbnail(session: session, id: "", tile: "group:" + group) }
            VStack(alignment: .leading) {
                Text(entry.sample.title).font(.headline).lineLimit(2)
                if !detail.isEmpty { Text(detail).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if entry.song != nil {
                Button(language[.play]) {
                    returnPlay = index
                    play(songs, entries.prefix(index).compactMap(\.song).count)
                }.focused($focusedPlay, equals: index)
            }
            else if entry.owned { Button(pending == index ? language[.artistOpening] : language[.artistOpen]) { pending = index }.disabled(pending != nil) }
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
