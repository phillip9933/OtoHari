#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

private enum ArtistOverviewTab: String, CaseIterable {
    case library = "In your library"
    case discography = "Full discography"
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
        .fullScreenCover(isPresented: Binding(get: { detailsItem != nil }, set: { if !$0 { detailsItem = nil } })) {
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

    @State private var profile: ArtistProfile?
    @State private var profileLoaded = false
    @State private var reading = false
    @State private var release = LibraryRelease.all
    @State private var albums: BrowsePage?
    @State private var songs: BrowsePage?
    @State private var ratings: [String: Int] = [:]
    @State private var albumError = false
    @State private var songError = false
    @State private var discographyRevision = 0
    @State private var activeTab: ArtistOverviewTab = .library
    @AppStorage("interface.artist.rated") private var rated = false
    @AppStorage("interface.artist.libraryOnly") private var libraryOnly = false

    private var personal: ArtistSection { rated ? .rated : .favorites }
    private var prefetchKey: String {
        guard !libraryOnly, !session.offlineOnly, effectiveTab == .library, let id = effectiveCatalog?.id else { return "" }
        return "\(id):\(discographyRevision)"
    }
    private var effectiveCatalog: CatalogArtist? {
        profile?.catalog ?? artist.radioID.flatMap {
            CatalogArtist(id: $0, name: artist.title, detail: artist.detail, local: artist)
        }
    }
    private var effectiveTab: ArtistOverviewTab { libraryOnly ? .library : activeTab }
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
            ZStack(alignment: .topTrailing) {
                ArtistHeroPortrait(session: session, artist: artist,
                                   tile: effectiveCatalog.map { "artist:" + $0.id })
                    .padding(.horizontal, -4)
                menu
                    .padding(.top, 8)
                    .padding(.trailing, 8)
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
            if !bio.isEmpty || !tags.isEmpty {
                Button { reading = true } label: {
                    Text(bio.isEmpty ? tags : bio)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .padding(.horizontal, 12)
                }
                .buttonStyle(.plain)
                .accessibilityHint(language[.artistReadAbout])
            }
        }
    }

    private func fullDiscographyShortcut(_ proxy: ScrollViewProxy) -> some View {
        Button {
            activeTab = .discography
            withAnimation { proxy.scrollTo("full-discography", anchor: .top) }
        } label: {
            HStack(spacing: 6) {
                AppGlyph(name: "disc_3").frame(width: 15, height: 15)
                Text("Full discography").font(.caption.weight(.semibold))
                AppGlyph(name: "chevron_right").frame(width: 12, height: 12)
            }
            .foregroundStyle(colors.accent)
            .padding(.horizontal, 12)
            .frame(minHeight: 36)
            .phoneSurface(colors.surface, in: Capsule(), role: .control)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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
            if !libraryOnly && effectiveCatalog != nil {
                Button("Refresh discography") { discographyRevision += 1 }
            }
            WebDetail(url: session.webPage(artist), label: "Open artist in web app")
            ForEach(ArtistSection.allCases.filter { $0 != .songs }, id: \.self) { option in
                Button(option.rawValue) { change(option, option == .albums ? release : .all) }
            }
        } label: {
            ArtistHeroCircleIcon(name: "ellipsis_vertical")
        }
        .accessibilityLabel("Artist actions")
    }

    private var modeAndFilterBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 0) {
                ForEach(ArtistOverviewTab.allCases, id: \.self) { tab in
                    if !libraryOnly || tab == .library {
                        let active = effectiveTab == tab
                        Button {
                            activeTab = tab
                        } label: {
                            VStack(spacing: 8) {
                                Text(tab.rawValue)
                                    .font(.subheadline.weight(active ? .bold : .medium))
                                    .foregroundStyle(active ? colors.text : colors.muted)
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.85)
                                Rectangle()
                                    .fill(active ? colors.accent : Color.clear)
                                    .frame(height: 2.5)
                            }
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }
            }
            .overlay(alignment: .bottom) { divider }

            Toggle("Library only", isOn: $libraryOnly)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(colors.muted)
                .frame(minHeight: 44)
        }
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
                Text("Your albums").font(.headline)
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
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 14) {
                heroHeader
                if !libraryOnly {
                    fullDiscographyShortcut(proxy)
                        .frame(maxWidth: .infinity)
                }
                actionCluster
                modeAndFilterBar
                    .id("full-discography")
                if effectiveTab == .library {
                    releases
                    divider
                    personalSongs
                } else {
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
        }
        .onChange(of: libraryOnly) { only in
            if only { activeTab = .library }
        }
        .fullScreenCover(isPresented: $reading) {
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
        .task(id: prefetchKey) {
            guard !prefetchKey.isEmpty, let catalog = effectiveCatalog else { return }
            do {
                _ = try await session.fetchDiscography(catalog, offset: 0)
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch { /* Prefetch is silent; Full discography handles inline fallback. */ }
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
