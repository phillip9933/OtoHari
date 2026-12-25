#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

private enum ArtistSpotlightTab: Int, CaseIterable, Hashable {
    case topSongs = 0
    case favorites = 1
    case rated = 2

    var title: String {
        switch self {
        case .topSongs: return "Top Songs"
        case .favorites: return "My Favorites"
        case .rated: return "My Rated"
        }
    }

    var artistSection: ArtistSection {
        switch self {
        case .topSongs: return .popularity
        case .favorites: return .favorites
        case .rated: return .rated
        }
    }
}

struct ArtistHeroCircleIcon: View {
    @Environment(\.listeningColors) private var colors
    let name: String
    var active = false

    var body: some View {
        AppGlyph(name: name)
            .frame(width: 20, height: 20)
            .foregroundStyle(active ? colors.accent : colors.text)
            .frame(width: 44, height: 44)
            .background(.ultraThinMaterial, in: Circle())
            .overlay(Circle().fill(colors.canvas.opacity(0.32)))
            .overlay(Circle().strokeBorder(colors.line.opacity(0.35), lineWidth: 1))
            .contentShape(Circle())
    }
}

@MainActor
struct ArtistHeroPortrait: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.portraitScope) private var portraits
    let session: DroppedNeedle.LibrarySession
    var artist: Pin? = nil
    var tile: String? = nil
    @State private var loaded: (key: String, image: UIImage)?

    private var portraitKey: String? { portraits.key(artist, tile) }

    private var artID: String {
        let origin = tile.map { "tile:" + $0 } ?? ("artist:" + (artist?.key ?? ""))
        let source = "hero:\(session.sessionScope):\(session.offlineOnly):\(portraits.sharedCoverRevision):\(origin)"
        guard let key = portraitKey else { return source }
        return "portrait:\(key):\(portraits.revisions[key] ?? 0):\(source)"
    }

    var body: some View {
        Color.clear
            .aspectRatio(1.25, contentMode: .fit)
            .frame(maxWidth: 560)
            .frame(maxHeight: 320)
            .frame(maxWidth: .infinity)
            .overlay {
                GeometryReader { geo in
                    if let art = loaded?.key == artID ? loaded?.image : nil {
                        Image(uiImage: art)
                            .resizable()
                            .scaledToFill()
                            .frame(width: geo.size.width, height: geo.size.height)
                            .clipped()
                    } else {
                        ZStack {
                            LinearGradient(colors: [colors.raised, colors.surface],
                                           startPoint: .top, endPoint: .bottom)
                            Image(systemName: "person.fill")
                                .font(.system(size: 64))
                                .foregroundStyle(colors.muted.opacity(0.32))
                        }
                    }
                }
            }
            .overlay {
                LinearGradient(stops: [
                    .init(color: colors.canvas.opacity(0.28), location: 0.0),
                    .init(color: .clear, location: 0.28),
                    .init(color: colors.canvas.opacity(0.76), location: 0.74),
                    .init(color: colors.canvas, location: 1.0)
                ], startPoint: .top, endPoint: .bottom)
            }
            .accessibilityHidden(true)
            .task(id: artID) {
                let key = artID
                loaded = nil
                let data: Data?
                if let customKey = portraitKey, let custom = await PortraitFiles.shared.read(customKey) {
                    data = custom
                } else if session.offlineOnly {
                    data = await session.cachedArtwork(artist?.key ?? "", artist: artist, tile: tile)
                } else if let artist {
                    data = try? await session.artistImage(artist)
                } else if let tile {
                    data = try? await session.artwork(tile)
                } else {
                    data = nil
                }
                guard !Task.isCancelled, let data, let image = await AlbumThumbnail.decode(data, limit: 1024) else { return }
                if !Task.isCancelled { loaded = (key, UIImage(cgImage: image)) }
            }
            .onDisappear { loaded = nil }
    }
}

struct ArtistDiscographySection: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer?
    let artist: CatalogArtist?
    let profileLoaded: Bool
    let revision: Int
    let expired: () -> Void
    let openAlbum: (Pin) -> Void
    let playAlbum: ([Track], Int, QueueContinuation?) -> Void

    @State private var bucket: DiscographyBucket = .albums
    @State private var discography: ArtistDiscography?
    @State private var loading = false
    @State private var loadingMore = false
    @State private var errorMessage: String?
    @State private var retryCount = 0
    @State private var openingGroup: String?
    @State private var playingGroup: String?
    @State private var requestingGroup: String?
    @State private var requestedGroups = [String: String]()
    @State private var confirmRequest: ArtistEntry?
    @State private var actionNotice: String?
    @State private var detailsItem: CatalogItem?

    private var taskKey: String {
        "\(artist?.id ?? "none"):\(revision):\(retryCount):\(session.offlineOnly)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            bucketBar
            if let actionNotice {
                Text(actionNotice)
                    .font(.caption)
                    .foregroundStyle(colors.muted)
            }
            if let artist {
                if let discography {
                    if discography.warming {
                        Text(language[.artistWarming])
                            .font(.caption)
                            .foregroundStyle(colors.muted)
                    }
                    if let errorMessage {
                        fallbackBanner(errorMessage, canRetry: !session.offlineOnly)
                    }
                    let entries = discography.entries(for: bucket)
                    if entries.isEmpty {
                        Text("No \(bucket.rawValue.lowercased()) found.")
                            .font(.subheadline)
                            .foregroundStyle(colors.muted)
                            .padding(.vertical, 8)
                    } else {
                        LazyVStack(alignment: .leading, spacing: 6) {
                            ForEach(entries.indices, id: \.self) { index in
                                releaseRow(entries[index], artist: artist)
                            }
                        }
                    }
                    if let nextOffset = discography.nextOffset {
                        if loadingMore {
                            ProgressView().frame(maxWidth: .infinity).padding(.vertical, 8)
                        } else {
                            Button(language[.loadMore]) {
                                loadMore(artist: artist, offset: nextOffset)
                            }
                            .listeningSecondary()
                            .frame(maxWidth: .infinity, minHeight: 44)
                        }
                    }
                } else if loading {
                    loadingPlaceholders
                } else if let errorMessage {
                    fallbackBanner(errorMessage, canRetry: !session.offlineOnly)
                } else if session.offlineOnly {
                    fallbackBanner("Offline mode is on. Turn off offline mode to view the full discography.", canRetry: false)
                }
            } else if !profileLoaded {
                loadingPlaceholders
            } else {
                fallbackBanner("External discography isn’t linked for this artist.", canRetry: false)
            }
        }
        .task(id: taskKey) {
            await loadInitial()
        }
        .alert("Request " + (confirmRequest?.sample.title ?? "") + " on DN?",
               isPresented: Binding(get: { confirmRequest != nil }, set: { if !$0 { confirmRequest = nil } })) {
            Button(language[.cancel], role: .cancel) { confirmRequest = nil }
            Button("Request") {
                guard let entry = confirmRequest else { return }
                confirmRequest = nil
                submitRequest(entry)
            }
        } message: {
            if let entry = confirmRequest {
                Text([entry.sample.artist, entry.year].compactMap { $0 }.joined(separator: " · "))
            }
        }
        .adaptiveSheet(isPresented: Binding(get: { detailsItem != nil }, set: { if !$0 { detailsItem = nil } })) {
            if let item = detailsItem, let player {
                AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired,
                              open: { _ in }, item: item, close: { detailsItem = nil })
            }
        }
    }

    private var bucketBar: some View {
        HStack(spacing: 4) {
            ForEach(DiscographyBucket.allCases, id: \.self) { option in
                let active = bucket == option
                Button { bucket = option } label: {
                    Text(language[option.label])
                        .font(.subheadline.weight(active ? .semibold : .medium))
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                        .foregroundStyle(active ? colors.onAction : colors.text)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .phoneSurface(colors.action, in: RoundedRectangle(cornerRadius: 10), role: .action, visible: active)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(3)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
    }

    private var loadingPlaceholders: some View {
        VStack(spacing: 10) {
            ForEach(0..<4, id: \.self) { _ in
                HStack(spacing: 12) {
                    RoundedRectangle(cornerRadius: 10)
                        .fill(colors.surface)
                        .frame(width: 56, height: 56)
                    VStack(alignment: .leading, spacing: 6) {
                        RoundedRectangle(cornerRadius: 4)
                            .fill(colors.surface)
                            .frame(width: 170, height: 14)
                        RoundedRectangle(cornerRadius: 4)
                            .fill(colors.surface.opacity(0.75))
                            .frame(width: 110, height: 12)
                    }
                    Spacer()
                }
                .padding(.vertical, 4)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading discography")
    }

    private func fallbackBanner(_ message: String, canRetry: Bool) -> some View {
        HStack(spacing: 10) {
            Text(message)
                .font(.subheadline)
                .foregroundStyle(colors.muted)
                .frame(maxWidth: .infinity, alignment: .leading)
            if canRetry {
                Button(language[.tryAgain]) { retryCount += 1 }
                    .listeningSecondary()
            }
        }
        .padding(12)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
    }

    @ViewBuilder
    private func releaseRow(_ entry: ArtistEntry, artist: CatalogArtist) -> some View {
        let item = entry.sample
        let group = entry.group
        let key = group ?? entry.albumID ?? item.title
        let pendingReceipt = group.flatMap { requestedGroups[$0] }
        let isPending = !entry.owned && (item.requested || pendingReceipt != nil)
        let isOpening = openingGroup == key
        let isPlaying = playingGroup == key
        let isRequesting = group != nil && requestingGroup == group

        HStack(spacing: 10) {
            Button {
                if entry.owned {
                    openOwned(entry, key: key)
                } else if item.group != nil, player != nil {
                    detailsItem = item
                }
            } label: {
                HStack(spacing: 12) {
                    AlbumThumbnail(session: session, id: entry.albumID ?? "", side: 56,
                                   tile: group.map { "group:" + $0 })
                        .frame(width: 56, height: 56)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.title)
                            .font(.body.weight(.medium))
                            .foregroundStyle(colors.text)
                            .lineLimit(2)
                        if isOpening {
                            Text(language[.artistOpening])
                                .font(.caption)
                                .foregroundStyle(colors.accent)
                        } else if entry.owned {
                            HStack(spacing: 4) {
                                if let year = entry.year {
                                    Text(year).foregroundStyle(colors.muted)
                                    Text("·").foregroundStyle(colors.muted)
                                }
                                Text("✓ " + language[.exploreOwnedBadge])
                                    .foregroundStyle(colors.accent)
                            }
                            .font(.caption.weight(.medium))
                            .lineLimit(1)
                        } else if isPending {
                            let status = pendingReceipt ?? language[.pickRequested]
                            let detail = [entry.year, status].compactMap { $0 }.joined(separator: " · ")
                            Text(detail)
                                .font(.caption)
                                .foregroundStyle(colors.muted)
                                .lineLimit(1)
                        } else if let subtitle = entry.year ?? (item.context.isEmpty ? nil : item.context) {
                            Text(subtitle)
                                .font(.caption)
                                .foregroundStyle(colors.muted)
                                .lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!entry.owned && (item.group == nil || player == nil))

            if entry.owned {
                Button {
                    playOwned(entry, key: key)
                } label: {
                    Group {
                        if isPlaying {
                            ProgressView()
                        } else {
                            AppGlyph(name: "play")
                                .frame(width: 17, height: 17)
                                .foregroundStyle(colors.accent)
                        }
                    }
                    .frame(width: 44, height: 44)
                    .phoneSurface(colors.phoneRaised, in: Circle(), role: .control)
                    .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .disabled(playingGroup != nil || openingGroup != nil)
                .accessibilityLabel("Play " + item.title)
            } else {
                if let player {
                    MixSampleButton(session: session, player: player, sample: item,
                                    expired: expired, onCard: true)
                }
                if isPending {
                    Image(systemName: "clock")
                        .font(.system(size: 16, weight: .medium))
                        .foregroundStyle(colors.muted)
                        .frame(width: 44, height: 44)
                        .phoneSurface(colors.surface, in: Circle(), role: .panel)
                        .accessibilityLabel(pendingReceipt ?? language[.pickRequested])
                } else {
                    Button {
                        confirmRequest = entry
                    } label: {
                        Group {
                            if isRequesting {
                                ProgressView()
                            } else {
                                AppGlyph(name: "plus")
                                    .frame(width: 18, height: 18)
                                    .foregroundStyle(colors.text)
                            }
                        }
                        .frame(width: 44, height: 44)
                        .phoneSurface(colors.phoneRaised, in: Circle(), role: .control)
                        .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .disabled(!item.requestable || session.offlineOnly || requestingGroup != nil)
                    .opacity((!item.requestable || session.offlineOnly) ? 0.45 : 1)
                    .accessibilityLabel("Request " + item.title)
                }
            }
        }
        .padding(.vertical, 4)
    }

    @MainActor
    private func loadInitial() async {
        actionNotice = nil
        errorMessage = nil
        guard let artist else {
            discography = nil
            loading = false
            return
        }
        if let cached = await session.cachedDiscography(artist) {
            if !Task.isCancelled {
                discography = cached
            }
        } else {
            discography = nil
        }
        guard !Task.isCancelled, !session.offlineOnly else {
            loading = false
            return
        }
        loading = (discography == nil)
        do {
            let fresh = try await session.fetchDiscography(artist, offset: 0)
            try Task.checkCancellation()
            discography = fresh
            errorMessage = nil
            loading = false
        } catch DNError.signedOut {
            if !Task.isCancelled { expired() }
        } catch {
            if !Task.isCancelled {
                loading = false
                errorMessage = discography == nil
                    ? "External discography is currently unavailable."
                    : "Couldn’t refresh discography. Showing saved releases."
            }
        }
    }

    private func loadMore(artist: CatalogArtist, offset: Int) {
        guard !loadingMore, !session.offlineOnly else { return }
        loadingMore = true
        Task { @MainActor in
            defer { loadingMore = false }
            do {
                let page = try await session.fetchDiscography(artist, offset: offset)
                discography = discography?.merging(page) ?? page
                errorMessage = nil
            } catch DNError.signedOut {
                expired()
            } catch {
                actionNotice = language[.artistPageFailed]
            }
        }
    }

    private func openOwned(_ entry: ArtistEntry, key: String) {
        guard openingGroup == nil, playingGroup == nil else { return }
        openingGroup = key
        actionNotice = nil
        Task { @MainActor in
            defer { if openingGroup == key { openingGroup = nil } }
            do {
                let pin = try await session.libraryAlbum(entry)
                openAlbum(pin)
            } catch DNError.signedOut {
                expired()
            } catch {
                actionNotice = language[.artistOpenFailed]
            }
        }
    }

    private func playOwned(_ entry: ArtistEntry, key: String) {
        guard playingGroup == nil, openingGroup == nil else { return }
        playingGroup = key
        actionNotice = nil
        Task { @MainActor in
            defer { if playingGroup == key { playingGroup = nil } }
            do {
                let pin = try await session.libraryAlbum(entry)
                let page = try await session.open(pin)
                guard !page.items.isEmpty else { throw DNError.invalidResponse }
                let continuation = BrowseSource(.collection, detail: pin).continuation(page.next, extent: page.extent)
                playAlbum(page.items, 0, continuation)
            } catch DNError.signedOut {
                expired()
            } catch {
                actionNotice = language[.artistOpenFailed]
            }
        }
    }

    private func submitRequest(_ entry: ArtistEntry) {
        guard let artist, let group = entry.group, requestingGroup == nil else { return }
        requestingGroup = group
        actionNotice = nil
        Task { @MainActor in
            defer { if requestingGroup == group { requestingGroup = nil } }
            do {
                let receipt = try await session.requestAlbum(entry.sample, edition: nil)
                requestedGroups[group] = receipt
                discography = discography?.markingRequested(group)
                await session.markDiscographyRequested(artist: artist, group: group)
            } catch DNError.signedOut {
                expired()
            } catch {
                actionNotice = "Couldn’t confirm the request. Check Requests before trying again."
            }
        }
    }
}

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
    var back: (() -> Void)? = nil

    @State private var profile: ArtistProfile?
    @State private var profileLoaded = false
    @State private var reading = false
    @State private var customizing = false
    @State private var albums: BrowsePage?
    @State private var albumYears: [String: Int] = [:]
    @State private var albumError = false
    @State private var topSongs: BrowsePage?
    @State private var topSongsError = false
    @State private var favoriteSongs: BrowsePage?
    @State private var favoriteSongsError = false
    @State private var ratedSongs: BrowsePage?
    @State private var ratedSongsError = false
    @State private var ratings: [String: Int] = [:]
    @State private var similarArtists: [Pick]?
    @State private var discographyRevision = 0
    @State private var spotlightTab: ArtistSpotlightTab = .topSongs
    @State private var showDownloadOptions = false
    @AppStorage("interface.artist.libraryOnly") private var libraryOnly = false
    @AppStorage(ArtistPageLayout.storageKey) private var savedLayoutData = Data()

    private var pageLayout: ArtistPageLayout {
        ArtistPageLayout.decode(from: savedLayoutData)
    }

    private func updateLayout(_ edit: (inout ArtistPageLayout) -> Void) {
        var next = pageLayout
        edit(&next)
        if let data = try? next.encode() {
            savedLayoutData = data
        }
    }

    private var effectiveCatalog: CatalogArtist? {
        profile?.catalog ?? artist.radioID.flatMap {
            CatalogArtist(id: $0, name: artist.title, detail: artist.detail, local: artist)
        }
    }
    private var summary: String {
        if let title = profile?.summary, !title.isEmpty { return title }
        return artist.detail
    }
    private var librarySubtitle: String? {
        if let albumCount = profile?.albumCount, let trackCount = profile?.trackCount {
            let a = albumCount == 1 ? "album" : "albums"
            let t = trackCount == 1 ? "track" : "tracks"
            return "\(albumCount) \(a) · \(trackCount) \(t) in your library"
        }
        if let albums {
            let count = albums.picks.count
            let suffix = albums.next != nil ? "+" : ""
            return "\(count)\(suffix) \(count == 1 && albums.next == nil ? "album" : "albums") in your library"
        }
        return summary.isEmpty ? nil : summary
    }
    private var bio: String { profile?.biography ?? "" }
    private var tags: String { profile?.tags.joined(separator: " · ") ?? "" }
    private var divider: some View { Rectangle().fill(colors.line).frame(height: 1) }

    private var heroHeader: some View {
        VStack(spacing: 10) {
            ZStack(alignment: .top) {
                ArtistHeroPortrait(session: session, artist: artist,
                                   tile: effectiveCatalog.map { "artist:" + $0.id })
                    .padding(.horizontal, -4)
                HStack(spacing: 8) {
                    if let back {
                        Button(action: back) {
                            ArtistHeroCircleIcon(name: "arrow_left")
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text(language[.back]))
                    }
                    Spacer()
                    menu
                }
                .padding(.top, 8)
                .padding(.horizontal, 8)
            }
            .overlay(alignment: .bottom) {
                VStack(spacing: 4) {
                    Text(artist.title)
                        .font(.title.bold())
                        .foregroundStyle(colors.text)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .accessibilityAddTraits(.isHeader)
                    if let librarySubtitle {
                        Text(librarySubtitle)
                            .font(.subheadline)
                            .foregroundStyle(colors.muted)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.bottom, 4)
            }
        }
    }

    private func fullDiscographyShortcut(_ proxy: ScrollViewProxy) -> some View {
        Button {
            withAnimation { proxy.scrollTo("full-discography", anchor: .top) }
        } label: {
            HStack(spacing: 6) {
                AppGlyph(name: "disc_3").frame(width: 15, height: 15)
                Text("Full discography").font(.subheadline.weight(.semibold))
                Image(systemName: "arrow.down").font(.caption.weight(.bold))
            }
            .foregroundStyle(colors.accent)
            .padding(.horizontal, 14)
            .frame(minHeight: 38)
            .phoneSurface(colors.surface, in: Capsule(), role: .control)
            .overlay(Capsule().strokeBorder(colors.accent.opacity(0.35), lineWidth: 1))
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var downloadOptionsShortcut: some View {
        Button {
            showDownloadOptions = true
        } label: {
            HStack(spacing: 6) {
                AppGlyph(name: "download").frame(width: 15, height: 15)
                Text("Download options").font(.subheadline.weight(.semibold))
            }
            .foregroundStyle(colors.text)
            .padding(.horizontal, 14)
            .frame(minHeight: 38)
            .phoneSurface(colors.surface, in: Capsule(), role: .control)
            .overlay(Capsule().strokeBorder(colors.line.opacity(0.65), lineWidth: 1))
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Download options")
    }

    @ViewBuilder
    private func shortcutCluster(proxy: ScrollViewProxy, showFullDiscography: Bool, hasDownloads: Bool) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) {
                if showFullDiscography {
                    fullDiscographyShortcut(proxy)
                }
                if hasDownloads {
                    downloadOptionsShortcut
                }
            }
            .fixedSize(horizontal: true, vertical: false)
            .frame(maxWidth: .infinity)

            VStack(spacing: 8) {
                if showFullDiscography {
                    fullDiscographyShortcut(proxy)
                }
                if hasDownloads {
                    downloadOptionsShortcut
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private var playPill: some View {
        Button(action: play) {
            HStack(spacing: 6) {
                AppGlyph(name: "play").frame(width: 18, height: 18)
                Text(language[.play]).font(.headline)
            }
            .foregroundStyle(colors.onAction)
            .padding(.horizontal, 20)
            .frame(minHeight: 44)
            .phoneSurface(colors.action, in: Capsule(), role: .action)
        }
        .buttonStyle(.plain)
        .disabled(!canPlay)
        .opacity(canPlay ? 1 : 0.5)
    }

    @ViewBuilder
    private var radioButton: some View {
        if let station = profile?.radio ?? artist.libraryRadio {
            PhoneAlbumButton(label: language[.artistRadio], icon: "radio") {
                open(station, [])
            }
            .disabled(session.offlineOnly)
            .opacity(session.offlineOnly ? 0.5 : 1)
        }
    }

    @ViewBuilder
    private var favoriteButton: some View {
        if let catalog = effectiveCatalog {
            LovedArtistButton(session: session, artist: catalog, expired: expired, compact: true)
                .id(catalog.id)
        }
    }

    private var actionCluster: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) {
                shuffle.disabled(!canPlay).opacity(canPlay ? 1 : 0.5)
                playPill
                radioButton
                favoriteButton
            }
            .fixedSize(horizontal: true, vertical: false)
            .frame(maxWidth: .infinity)

            VStack(spacing: 8) {
                HStack(spacing: 10) {
                    playPill
                    shuffle.disabled(!canPlay).opacity(canPlay ? 1 : 0.5)
                }
                HStack(spacing: 10) {
                    radioButton
                    favoriteButton
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var menu: some View {
        Menu {
            Button { customizing = true } label: {
                Label("Customize artist page", systemImage: "slider.horizontal.3")
            }
            PinButton(artist, model: model)
            if !summary.isEmpty || !bio.isEmpty || !tags.isEmpty {
                Button(language[.artistReadAbout]) { reading = true }
            }
            if let catalog = effectiveCatalog {
                Button("All releases") { browse(catalog) }
            }
            if let station = profile?.radio ?? artist.libraryRadio {
                Button(language[.artistRadio]) { open(station, []) }
            }
            Button("All songs", action: showSongs)
            if ListeningRuntime.shared.account?.player.downloads != nil {
                Button { showDownloadOptions = true } label: {
                    Label("Download options", systemImage: "arrow.down.circle")
                }
            }
            if !libraryOnly && effectiveCatalog != nil {
                Button("Refresh discography") { discographyRevision += 1 }
            }
            WebDetail(url: session.webPage(artist), label: "Open artist in web app")
            ForEach(ArtistSection.allCases.filter { $0 != .songs }, id: \.self) { option in
                Button(option.rawValue) { change(option, .all) }
            }
        } label: {
            ArtistHeroCircleIcon(name: "ellipsis_vertical")
        }
        .accessibilityLabel("Artist actions")
    }

    private var libraryOnlyCheckbox: some View {
        Button {
            libraryOnly.toggle()
        } label: {
            HStack(spacing: 6) {
                Image(systemName: libraryOnly ? "checkmark.square.fill" : "square")
                    .font(.body.weight(.semibold))
                    .symbolRenderingMode(.palette)
                    .foregroundStyle(libraryOnly ? colors.onAction : colors.muted, colors.action)
                    .accessibilityHidden(true)
                Text("Library only")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(libraryOnly ? colors.text : colors.muted)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Library only")
        .accessibilityValue(libraryOnly ? "On" : "Off")
    }

    private func libraryAlbumCard(_ pick: Pick, in picks: [Pick]) -> some View {
        Button { open(pick.pin, picks.map(\.pin)) } label: {
            VStack(alignment: .leading, spacing: 5) {
                RoundedRectangle(cornerRadius: 10)
                    .fill(colors.surface)
                    .frame(width: 132, height: 132)
                    .overlay {
                        AlbumThumbnail(session: session, id: pick.pin.key, side: 132)
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                Text(pick.pin.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(colors.text)
                    .lineLimit(1)
                if let year = albumYears[pick.pin.key] {
                    Text(String(year))
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .lineLimit(1)
                } else if !pick.pin.detail.isEmpty, pick.pin.detail != artist.title {
                    Text(pick.pin.detail)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .lineLimit(1)
                }
            }
            .frame(width: 132, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu { PinButton(pick.pin, model: model) }
    }

    private var inLibraryWidget: some View {
        VStack(alignment: .leading, spacing: 10) {
            let headerLayout = textSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                : AnyLayout(HStackLayout(spacing: 8))
            headerLayout {
                HStack(spacing: 8) {
                    Text("In your library")
                        .font(.title3.bold())
                        .foregroundStyle(colors.text)
                        .accessibilityAddTraits(.isHeader)
                    if let albums, albums.picks.count > 12 || albums.next != nil {
                        Button(language[.savedSeeAll]) { change(.albums, .all) }
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(colors.accent)
                            .frame(minHeight: 44)
                    }
                }
                if !textSize.isAccessibilitySize { Spacer(minLength: 8) }
                libraryOnlyCheckbox
            }

            if let albums {
                let rows = Array(albums.picks.prefix(12))
                if rows.isEmpty {
                    Text("No albums in your library.")
                        .font(.subheadline)
                        .foregroundStyle(colors.muted)
                        .padding(.vertical, 8)
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 12) {
                            ForEach(rows, id: \.pin.id) { pick in
                                libraryAlbumCard(pick, in: rows)
                            }
                        }
                        .padding(.vertical, 2)
                    }
                    .preserveHorizontalScroll()
                }
            } else if albumError {
                Button("Open library albums") { change(.albums, .all) }
                    .frame(minHeight: 44)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(0..<3, id: \.self) { _ in
                            VStack(alignment: .leading, spacing: 6) {
                                RoundedRectangle(cornerRadius: 10)
                                    .fill(colors.surface)
                                    .frame(width: 132, height: 132)
                                RoundedRectangle(cornerRadius: 4)
                                    .fill(colors.surface)
                                    .frame(width: 96, height: 14)
                            }
                        }
                    }
                }
                .accessibilityHidden(true)
            }
        }
    }

    private func spotlightPage(for tab: ArtistSpotlightTab) -> BrowsePage? {
        switch tab {
        case .topSongs: return topSongs
        case .favorites: return favoriteSongs
        case .rated: return ratedSongs
        }
    }

    private func spotlightError(for tab: ArtistSpotlightTab) -> Bool {
        switch tab {
        case .topSongs: return topSongsError
        case .favorites: return favoriteSongsError
        case .rated: return ratedSongsError
        }
    }

    private func spotlightEmptyMessage(for tab: ArtistSpotlightTab) -> String {
        switch tab {
        case .topSongs: return "No songs found in your library."
        case .favorites: return "No favorite tracks yet."
        case .rated: return "No rated tracks yet."
        }
    }

    private var spotlightHeight: CGFloat {
        let page = spotlightPage(for: spotlightTab)
        let failed = spotlightError(for: spotlightTab)
        let rowHeight: CGFloat = textSize.isAccessibilitySize ? 84 : 60
        if let page {
            if page.tracks.isEmpty { return 72 }
            let visibleCount = min(page.tracks.count, 5)
            let hasMore = page.tracks.count > 5 || page.next != nil
            return CGFloat(visibleCount) * rowHeight + (hasMore ? 48 : 8)
        }
        return failed ? 64 : 140
    }

    private var trackSpotlightWidget: some View {
        VStack(alignment: .leading, spacing: 10) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(ArtistSpotlightTab.allCases, id: \.self) { tab in
                        let active = spotlightTab == tab
                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) { spotlightTab = tab }
                        } label: {
                            HStack(spacing: 6) {
                                AppGlyph(name: tab == .topSongs ? "play" : (tab == .favorites ? "heart" : "star"))
                                    .frame(width: 14, height: 14)
                                Text(tab.title)
                                    .font(.subheadline.weight(active ? .semibold : .medium))
                            }
                            .foregroundStyle(active ? colors.onAction : colors.text)
                            .padding(.horizontal, 14)
                            .frame(minHeight: 36)
                            .phoneSurface(active ? colors.action : colors.surface,
                                          in: Capsule(),
                                          role: active ? .action : .panel)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }
            }
            .preserveHorizontalScroll()

            TabView(selection: $spotlightTab) {
                ForEach(ArtistSpotlightTab.allCases, id: \.self) { tab in
                    VStack(alignment: .leading, spacing: 0) {
                        trackListContent(
                            section: tab.artistSection,
                            page: spotlightPage(for: tab),
                            failed: spotlightError(for: tab),
                            emptyMessage: spotlightEmptyMessage(for: tab),
                            showRatings: tab == .rated
                        )
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    .tag(tab)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .frame(height: spotlightHeight)
            .animation(.easeInOut(duration: 0.2), value: spotlightHeight)
        }
    }

    private func songRow(_ page: BrowsePage, index: Int, section: ArtistSection, showRatings: Bool) -> some View {
        let track = page.tracks[index]
        return HStack(spacing: 5) {
            Button {
                let source = BrowseSource(.artists, detail: artist, artistSection: section)
                playTrack(page.tracks, index, source.continuation(page.next, extent: page.extent))
            } label: {
                HStack(spacing: 8) {
                    Text(String(index + 1)).monospacedDigit().font(.caption).frame(minWidth: 22)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(track.title)
                            .font(.headline)
                            .lineLimit(1)
                            .foregroundStyle(current == track.id ? colors.accent : colors.text)
                        Text(track.albumTitle.isEmpty ? track.artistName : track.albumTitle)
                            .font(.subheadline)
                            .lineLimit(1)
                        if showRatings, let count = ratings[track.id], count > 0 {
                            Text(String(repeating: "★", count: count))
                                .font(.caption)
                                .foregroundStyle(colors.accent)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if let duration = track.durationSeconds, (0...604800).contains(duration) {
                        Text(String(format: "%d:%02d", Int(duration) / 60, Int(duration) % 60))
                            .font(.caption)
                            .monospacedDigit()
                    }
                }
                .foregroundStyle(colors.muted)
                .frame(minHeight: 58)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: false) { more(track) }
        }
        .selectSong(page.tracks, at: index)
    }

    @ViewBuilder
    private func trackListContent(
        section: ArtistSection,
        page: BrowsePage?,
        failed: Bool,
        emptyMessage: String,
        showRatings: Bool
    ) -> some View {
        if let page {
            if page.tracks.isEmpty {
                Text(emptyMessage)
                    .font(.subheadline)
                    .foregroundStyle(colors.muted)
                    .padding(.vertical, 12)
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                let limit = min(page.tracks.count, 5)
                ForEach(0..<limit, id: \.self) { index in
                    if index != 0 { divider }
                    songRow(page, index: index, section: section, showRatings: showRatings)
                }
                if page.tracks.count > 5 || page.next != nil {
                    Button("View all " + section.rawValue) { change(section, .all) }
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(colors.accent)
                        .frame(minHeight: 44)
                }
            }
        } else if failed {
            Button("Open " + section.rawValue) { change(section, .all) }
                .frame(minHeight: 44)
        } else {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
        }
    }

    private func standaloneTracksWidget(
        title: String,
        section: ArtistSection,
        page: BrowsePage?,
        failed: Bool,
        emptyMessage: String,
        showRatings: Bool
    ) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.title3.bold())
                .foregroundStyle(colors.text)
                .accessibilityAddTraits(.isHeader)
            trackListContent(section: section, page: page, failed: failed,
                             emptyMessage: emptyMessage, showRatings: showRatings)
        }
    }

    @ViewBuilder
    private func fullDiscographyWidget(_ proxy: ScrollViewProxy) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Text("Full discography")
                    .font(.title3.bold())
                    .foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                Button {
                    withAnimation { proxy.scrollTo("artist-top", anchor: .top) }
                } label: {
                    Image(systemName: "arrow.up")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(colors.text)
                        .frame(width: 44, height: 44)
                        .phoneSurface(colors.surface, in: Circle(), role: .control)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Scroll to top")
            }
            .id("full-discography")

            ArtistDiscographySection(
                session: session,
                player: ListeningRuntime.shared.account?.player,
                artist: effectiveCatalog,
                profileLoaded: profileLoaded,
                revision: discographyRevision,
                expired: expired,
                openAlbum: { open($0, []) },
                playAlbum: playTrack
            )
        }
    }

    @ViewBuilder
    private var bioWidget: some View {
        if !bio.isEmpty || !tags.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Artist bio")
                    .font(.title3.bold())
                    .foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                VStack(alignment: .leading, spacing: 8) {
                    if !tags.isEmpty {
                        Text(tags)
                            .font(.caption.weight(.medium))
                            .foregroundStyle(colors.accent)
                            .lineLimit(2)
                    }
                    if !bio.isEmpty {
                        Text(bio)
                            .font(.subheadline)
                            .foregroundStyle(colors.text)
                            .lineLimit(5)
                        Button("Read more") { reading = true }
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(colors.accent)
                            .frame(minHeight: 44)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }

    @ViewBuilder
    private var similarArtistsWidget: some View {
        if let similarArtists, !similarArtists.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Similar artists")
                    .font(.title3.bold())
                    .foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        ForEach(similarArtists, id: \.pin.id) { pick in
                            Button { open(pick.pin, similarArtists.map(\.pin)) } label: {
                                VStack(spacing: 6) {
                                    AlbumThumbnail(session: session, id: pick.pin.key, side: 88, artist: pick.pin)
                                        .frame(width: 88, height: 88)
                                        .clipShape(Circle())
                                    Text(pick.pin.title)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(colors.text)
                                        .multilineTextAlignment(.center)
                                        .lineLimit(2)
                                }
                                .frame(width: 96)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 2)
                }
                .preserveHorizontalScroll()
            }
        }
    }

    @ViewBuilder
    private func widgetView(for widget: ArtistWidget, proxy: ScrollViewProxy) -> some View {
        switch widget {
        case .inLibrary:
            inLibraryWidget
        case .trackSpotlight:
            trackSpotlightWidget
        case .fullDiscography:
            if !libraryOnly {
                fullDiscographyWidget(proxy)
            }
        case .bio:
            bioWidget
        case .favorites:
            standaloneTracksWidget(
                title: "My favorites",
                section: .favorites,
                page: favoriteSongs,
                failed: favoriteSongsError,
                emptyMessage: "No favorite tracks yet.",
                showRatings: false
            )
        case .rated:
            standaloneTracksWidget(
                title: "My rated",
                section: .rated,
                page: ratedSongs,
                failed: ratedSongsError,
                emptyMessage: "No rated tracks yet.",
                showRatings: true
            )
        case .similarArtists:
            similarArtistsWidget
        }
    }

    private func loadTrackSection(_ section: ArtistSection) async -> (page: BrowsePage?, failed: Bool) {
        do {
            let source = BrowseSource(.artists, detail: artist, artistSection: section)
            let result = try await source.load(session, layout: model.layout)
            try Task.checkCancellation()
            return (result, false)
        } catch DNError.signedOut {
            if !Task.isCancelled { expired() }
            return (nil, true)
        } catch {
            return (nil, !Task.isCancelled)
        }
    }

    var body: some View {
        let visible = pageLayout.visibleWidgets
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 18) {
                heroHeader
                    .id("artist-top")
                actionCluster
                let showFullDiscography = !libraryOnly && pageLayout.isVisible(.fullDiscography)
                let hasDownloads = ListeningRuntime.shared.account?.player.downloads != nil
                if showFullDiscography || hasDownloads {
                    shortcutCluster(proxy: proxy, showFullDiscography: showFullDiscography, hasDownloads: hasDownloads)
                }
                ForEach(visible) { widget in
                    widgetView(for: widget, proxy: proxy)
                }
            }
        }
        .adaptiveSheet(isPresented: $showDownloadOptions) {
            if let store = ListeningRuntime.shared.account?.player.downloads {
                ArtistDownloadOptionsSheet(
                    session: session,
                    artist: artist,
                    model: model,
                    store: store,
                    topSongs: topSongs,
                    expired: expired,
                    close: { showDownloadOptions = false }
                )
            }
        }
        .sheet(isPresented: $customizing) {
            ArtistLayoutSheet(
                layout: pageLayout,
                onToggle: { widget, isOn in updateLayout { $0.setVisible(widget, isOn) } },
                onMove: { widget, delta in updateLayout { $0.move(widget, by: delta) } },
                onReset: { updateLayout { $0.reset() } },
                close: { customizing = false }
            )
        }
        .adaptiveSheet(isPresented: $reading) {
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
            profileLoaded = false
            defer { if !Task.isCancelled { profileLoaded = true } }
            do {
                let result = try await session.artistProfile(artist)
                if !Task.isCancelled { profile = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Optional artist metadata. */ }
        }
        .task(id: artist.id) {
            albums = nil
            albumYears = [:]
            albumError = false
            do {
                let result = try await session.artistLibraryAlbums(artist)
                if !Task.isCancelled {
                    albums = result.page
                    albumYears = result.years
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { albumError = true } }
        }
        .task(id: "\(artist.id):\(revision)") {
            topSongs = nil
            topSongsError = false
            favoriteSongs = nil
            favoriteSongsError = false
            ratedSongs = nil
            ratedSongsError = false
            ratings = [:]
            async let popularResult = loadTrackSection(.popularity)
            async let favoritesResult = loadTrackSection(.favorites)
            async let ratedResult = loadTrackSection(.rated)
            let (pop, fav, rat) = await (popularResult, favoritesResult, ratedResult)
            guard !Task.isCancelled else { return }
            topSongs = pop.page
            topSongsError = pop.failed
            favoriteSongs = fav.page
            favoriteSongsError = fav.failed
            ratedSongs = rat.page
            ratedSongsError = rat.failed
            if let ratedTracks = rat.page?.tracks, !ratedTracks.isEmpty {
                if let values = try? await session.ratings(Array(ratedTracks.prefix(5))), !Task.isCancelled {
                    ratings = values
                }
            }
        }
        .task(id: "\(artist.id):\(libraryOnly):\(session.offlineOnly)") {
            similarArtists = nil
            guard !libraryOnly, !session.offlineOnly else { return }
            do {
                let source = BrowseSource(.artists, detail: artist, artistSection: .related)
                let result = try await source.load(session, layout: model.layout)
                if !Task.isCancelled { similarArtists = result.picks }
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch { /* Similar artists are optional. */ }
        }
    }
}

private struct ArtistLayoutSheet: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let layout: ArtistPageLayout
    let onToggle: (ArtistWidget, Bool) -> Void
    let onMove: (ArtistWidget, Int) -> Void
    let onReset: () -> Void
    let close: () -> Void

    var body: some View {
        let ordered = layout.allOrderedWidgets
        let activeWidgets = layout.widgets
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Customize artist page")
                    .font(.title2.bold())
                    .foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(language[.close], action: close)
                    .frame(minHeight: 44)
            }
            Text("Choose which sections appear on artist pages and arrange their order.")
                .font(.caption)
                .foregroundStyle(colors.muted)
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(Array(ordered.enumerated()), id: \.element) { index, widget in
                        if index > 0 {
                            Rectangle().fill(colors.line).frame(height: 1)
                        }
                        let activeIndex = activeWidgets.firstIndex(of: widget)
                        HStack(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(widget.title)
                                    .font(.body.weight(.medium))
                                    .foregroundStyle(colors.text)
                                Text(widget.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(colors.muted)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            if let activeIndex {
                                HStack(spacing: 0) {
                                    moveButton(widget, direction: -1, enabled: activeIndex > 0)
                                    moveButton(widget, direction: 1, enabled: activeIndex < activeWidgets.count - 1)
                                }
                            }
                            Toggle(widget.title, isOn: Binding(
                                get: { layout.isVisible(widget) },
                                set: { onToggle(widget, $0) }
                            ))
                            .labelsHidden()
                            .toggleStyle(.switch)
                            .tint(colors.action)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .frame(minHeight: 56)
                    }
                }
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
            Button("Reset to defaults", action: onReset)
                .listeningSecondary()
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .padding(20)
        .foregroundStyle(colors.text)
        .background(colors.canvas.ignoresSafeArea())
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func moveButton(_ widget: ArtistWidget, direction: Int, enabled: Bool) -> some View {
        let label = direction < 0 ? language[.moveUp] : language[.moveDown]
        return Button {
            onMove(widget, direction)
        } label: {
            Image(systemName: direction < 0 ? "arrow.up" : "arrow.down")
                .font(.body)
                .foregroundStyle(colors.text)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.35)
        .accessibilityLabel(Text(label + " · " + widget.title))
    }
}

private struct ArtistDownloadOptionsSheet: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let artist: Pin
    @ObservedObject var model: HomeModel
    @ObservedObject var store: SavedMusic
    let topSongs: BrowsePage?
    let expired: () -> Void
    let close: () -> Void

    @State private var resolvingMode: ArtistDownloadMode?
    @State private var statusNotice: String?
    @State private var resolveTask: Task<Void, Never>?

    private var savedCounts: (downloaded: Int, cached: Int) {
        var downloaded = 0
        var cached = 0
        for song in store.songs where matchesArtist(song.track) {
            if song.cached { cached += 1 } else { downloaded += 1 }
        }
        return (downloaded, cached)
    }

    private func matchesArtist(_ track: Track) -> Bool {
        if track.artistId == artist.key || track.albumArtistId == artist.key { return true }
        if track.artistId == nil && track.albumArtistId == nil {
            return track.artistName.caseInsensitiveCompare(artist.title) == .orderedSame
                || track.albumArtistName?.caseInsensitiveCompare(artist.title) == .orderedSame
        }
        return false
    }

    var body: some View {
        let counts = savedCounts
        let controlsDisabled = session.offlineOnly || !store.ready || store.busy || resolvingMode != nil
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Download options")
                    .font(.title2.bold())
                    .foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(language[.close], action: close)
                    .frame(minHeight: 44)
            }

            VStack(alignment: .leading, spacing: 4) {
                Text(artist.title)
                    .font(.headline)
                    .foregroundStyle(colors.text)
                if !store.ready {
                    Text("Checking offline library…")
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                } else if counts.downloaded > 0 || counts.cached > 0 {
                    Text("\(counts.downloaded) downloaded · \(counts.cached) cached on this device")
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                } else {
                    Text("Choose how much of this artist to save for offline playback.")
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                }
            }

            if store.busy {
                StoragePanel {
                    TransferStatus(store: store)
                }
                .overlay(RoundedRectangle(cornerRadius: 13).strokeBorder(colors.line.opacity(0.65), lineWidth: 1))
            } else if session.offlineOnly {
                StoragePanel {
                    Text("Turn off offline mode to download.")
                        .font(.subheadline)
                        .foregroundStyle(colors.muted)
                }
                .overlay(RoundedRectangle(cornerRadius: 13).strokeBorder(colors.line.opacity(0.65), lineWidth: 1))
            }

            if let statusNotice {
                Text(statusNotice)
                    .font(.caption)
                    .foregroundStyle(colors.muted)
            } else if store.current == nil, let message = store.message {
                Text(message)
                    .font(.caption)
                    .foregroundStyle(colors.muted)
            }

            ScrollView {
                StoragePanel {
                    modeRow(.fullDiscography, primary: true, disabled: controlsDisabled)
                    Rectangle().fill(colors.line).frame(height: 1)
                    modeRow(.topTracks(limit: ArtistDownloadMode.defaultTopTracksLimit), primary: false, disabled: controlsDisabled)
                    Rectangle().fill(colors.line).frame(height: 1)
                    modeRow(.shuffledMix(limit: ArtistDownloadMode.defaultShuffledMixLimit), primary: false, disabled: controlsDisabled)
                }
                .overlay(RoundedRectangle(cornerRadius: 13).strokeBorder(colors.line.opacity(0.65), lineWidth: 1))
            }
        }
        .padding(20)
        .foregroundStyle(colors.text)
        .background(colors.canvas.ignoresSafeArea())
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onDisappear { resolveTask?.cancel() }
    }

    @ViewBuilder
    private func modeRow(_ mode: ArtistDownloadMode, primary: Bool, disabled: Bool) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            let button = Button {
                startDownload(mode)
            } label: {
                HStack(spacing: 8) {
                    if resolvingMode == mode {
                        ProgressView()
                    } else {
                        AppGlyph(name: "download").frame(width: 16, height: 16)
                    }
                    Text(mode.title)
                }
                .frame(maxWidth: .infinity)
            }
            .disabled(disabled)
            .accessibilityLabel(Text("Download " + mode.title))

            if primary {
                button.listeningPrimary()
            } else {
                button.listeningSecondary()
            }

            Text(mode.subtitle)
                .font(.caption)
                .foregroundStyle(colors.muted)
        }
    }

    private func startDownload(_ mode: ArtistDownloadMode) {
        guard !session.offlineOnly, store.ready, !store.busy, resolvingMode == nil else { return }
        resolvingMode = mode
        statusNotice = nil
        resolveTask?.cancel()
        resolveTask = Task { @MainActor in
            defer {
                if resolvingMode == mode { resolvingMode = nil }
            }
            do {
                let candidateTracks: [Track]
                switch mode {
                case .topTracks(let limit):
                    candidateTracks = try await fetchTopTracks(limit: limit)
                case .fullDiscography, .shuffledMix:
                    candidateTracks = try await fetchAllArtistTracks()
                }
                try Task.checkCancellation()
                let seed = UInt64.random(in: 0 ... .max)
                let selected = ArtistDownloadPlan.select(tracks: candidateTracks, mode: mode, seed: seed)
                guard !selected.isEmpty else {
                    statusNotice = "No tracks found to download for this artist."
                    return
                }
                store.save(selected)
                statusNotice = "Queued \(selected.count) \(selected.count == 1 ? "track" : "tracks") (\(mode.title))."
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch is CancellationError {
            } catch {
                if !Task.isCancelled {
                    statusNotice = "Couldn’t load tracks for this artist. Try again."
                }
            }
        }
    }

    private func fetchTopTracks(limit: Int) async throws -> [Track] {
        if let topSongs, topSongs.tracks.count >= limit || topSongs.next == nil {
            return topSongs.tracks
        }
        let source = BrowseSource(.artists, detail: artist, artistSection: .popularity)
        let page = try await source.load(session, layout: model.layout)
        if page.tracks.count >= limit || page.next == nil {
            return page.tracks
        }
        var collected = page.tracks
        var seen = Set(collected.map(\.id))
        var cursor = page.next
        var visited = Set<String>()
        while let nextCursor = cursor, collected.count < limit {
            guard visited.count < 100, visited.insert(nextCursor).inserted else { break }
            try Task.checkCancellation()
            let nextPage = try await session.tracks(favorites: false, cursor: nextCursor, source: artist, limit: 100)
            for track in nextPage.items where seen.insert(track.id).inserted {
                collected.append(track)
            }
            cursor = nextPage.next
        }
        return collected
    }

    private func fetchAllArtistTracks() async throws -> [Track] {
        var collected = [Track]()
        var seen = Set<String>()
        var cursor: String?
        var visited = Set<String>()
        repeat {
            try Task.checkCancellation()
            let page = try await session.tracks(favorites: false, cursor: cursor, source: artist, limit: 100)
            for track in page.items where seen.insert(track.id).inserted {
                collected.append(track)
            }
            cursor = page.next
            if let nextCursor = cursor {
                guard visited.count < 100, visited.insert(nextCursor).inserted else { break }
            }
        } while cursor != nil
        return collected
    }
}
#endif
