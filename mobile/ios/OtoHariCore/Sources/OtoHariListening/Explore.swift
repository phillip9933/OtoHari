#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct Explore: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let guide: DiscoverGuide?
    @Binding var cursors: [String]
    let model: HomeModel
    let started: () -> Void
    let expired: () -> Void
    let open: (Pin) -> Void
    let play: ([Track], Int) -> Void
    let add: ([Track]) -> Void
    let trackActions: (Track) -> Void
    let recommendationsChanged: () -> Void
    let close: () -> Void
    @State private var history = false
    @State private var feedback: Recommendation?
    @State private var batch: GuideBatch?
    @State var section: ExploreSection
    @State private var editingCities = false
    @State private var seenAttempt = 0
    @State private var seenFailed = false
    @State var period: ChartPeriod
    @State private var offsets = [0]
    @State private var nextCursor: String?
    @State private var stationRequest: UUID?
    private var starting: Bool { stationRequest != nil }
    @State private var songRequest: UUID?
    @State private var stationNotice = ""
    @State private var revision = 0
    @State private var result: ExplorePage?
    @State private var loading = true
    @State private var selected: CatalogArtist?
    @State private var pending: Int?
    @State private var missing: Int?

    var body: some View {
        if history {
            DiscoverChoicesScreen(session: session, initial: "", expired: expired) {
                history = false
                reload([0])
            }
        } else if let feedback {
            RecommendationFeedback(session: session, pick: feedback, expired: expired) { changed in
                self.feedback = nil
                if changed { recommendationsChanged() }
            }
        } else if let batch {
            ReviewGuide(batch: batch, session: session, player: player, expired: expired, add: add) { self.batch = nil }
        } else {
            explorer
        }
    }

    private var explorer: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            ZStack {
                browse.opacity(selected == nil ? 1 : 0).disabled(selected != nil).accessibilityHidden(selected != nil)
                if let selected {
                    ArtistCatalog(session: session, player: player, artist: selected, showLibrary: true,
                                  expired: expired, open: open, play: play, close: back)
                }
            }
        }
        .fullScreenCover(isPresented: $editingCities) {
            ConcertCities(session: session, expired: expired) { reload([0]) }
        }
        .task(id: revision) {
            seenFailed = false
            loading = true
            defer { if !Task.isCancelled { loading = false } }
            do {
                nextCursor = nil
                if let guide {
                    if let genre = guide.genre {
                        let page = try await session.genrePage(genre, offset: cursors.last.flatMap { Int($0) } ?? 0)
                        try Task.checkCancellation()
                        result = page
                    } else if let page = cursors.last {
                        let releases = try await session.artistReleases(after: page.isEmpty ? nil : page)
                        try Task.checkCancellation()
                        if let next = releases.cursor, cursors.contains(next) { throw DNError.invalidResponse }
                        nextCursor = releases.cursor
                        result = ExplorePage(items: releases.items, next: nil, notice: "New from your artists · " + String(releases.total) + " releases")
                    } else {
                        let page = try await session.guidePage(guide)
                        try Task.checkCancellation()
                        result = page
                    }
                } else {
                    let data = try await session.explore(section, period: period, offset: offsets.last ?? 0)
                    try Task.checkCancellation()
                    result = data
                }
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { result = nil } }
        }
        .task(id: stationRequest) {
            guard let request = stationRequest, let station = guide?.station else { return }
            defer { if !Task.isCancelled && stationRequest == request { stationRequest = nil } }
            stationNotice = ""
            do {
                let tracks = try await session.open(station).items
                try Task.checkCancellation()
                guard stationRequest == request, player.acceptPlay(request) else { return }
                guard !tracks.isEmpty else { stationNotice = "No playable library tracks for this station."; return }
                model.rememberArt([], detail: station, songs: tracks)
                player.startStation(Station(radio: station), tracks: tracks, session: session)
                started()
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { stationNotice = "Couldn’t start this station. Try again." } }
        }
        .task(id: pending) {
            guard let index = pending, let items = result?.items, items.indices.contains(index) else { return }
            let item = items[index]
            missing = nil
            defer { if !Task.isCancelled, pending == index { pending = nil } }
            do {
                if item.canPlay || item.canLookUp {
                    guard let request = songRequest else { return }
                    let track = try await session.guideTrack(item)
                    try Task.checkCancellation()
                    guard pending == index, player.acceptPlay(request) else { return }
                    if let track { play([track], 0) } else { missing = index }
                } else if let album = item.album {
                    let pin = try await session.libraryAlbum(album)
                    try Task.checkCancellation()
                    open(pin)
                }
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { missing = index } }
        }
    }

    private func playOrCancel(_ index: Int) {
        if pending == index { pending = nil; return }
        songRequest = player.requestPlay()
        pending = index
    }

    private func back() {
        if selected != nil {
            selected = nil
            if section == .following { revision += 1 }
        } else if !cursors.isEmpty {
            turn(Array(cursors.dropLast()))
        } else { close() }
    }

    private func turn(_ pages: [String]) {
        cursors = pages
        reload([0])
    }

    private func reload(_ pages: [Int]) {
        pending = nil
        missing = nil
        offsets = pages
        result = nil
        loading = true
        revision += 1
    }

    private var browse: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 8) {
            HStack {
                #if os(iOS)
                Button(action: back) {
                    AppGlyph(name: "arrow_left").frame(width: 22, height: 22).frame(width: 44, height: 44)
                }.buttonStyle(.plain).accessibilityLabel("Back")
                #else
                Button("Back", action: back)
                #endif
                Text(guide?.title ?? "Charts & following").font(.headline).foregroundStyle(.tint).lineLimit(2)
                Spacer()
                if guide == nil || guide?.genre != nil || !cursors.isEmpty {
                    #if os(iOS)
                    Button { reload(offsets) } label: {
                        AppGlyph(name: "refresh_cw").frame(width: 20, height: 20).frame(width: 44, height: 44)
                    }.buttonStyle(.plain).accessibilityLabel("Refresh")
                    #else
                    Button("Refresh") { reload(offsets) }
                    #endif
                }
            }
            if let guide {
                if guide.block == .topPicks || guide.canRefreshDeck {
                    HStack(spacing: television ? 28 : 10) {
                        Button("My answers") { history = true }
                        if guide.canRefreshDeck {
                            RefreshDeck(session: session, guide: guide, expired: expired, reload: recommendationsChanged)
                        }
                    }.font(.caption)
                }
                if let genre = guide.genre {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: television ? 28 : 12) { genreButtons(genre) }.fixedSize(horizontal: true, vertical: false)
                        VStack { genreButtons(genre) }
                    }.font(.caption)
                    if !cursors.isEmpty { Button("Previous page", action: back) }
                }
                if let station = guide.station {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: television ? 28 : 12) { stationButtons(station) }.fixedSize(horizontal: true, vertical: false)
                        VStack { stationButtons(station) }
                    }.font(.caption)
                    Text("Station playback uses songs from your library.").font(.caption).foregroundStyle(.secondary)
                    if !stationNotice.isEmpty { Text(stationNotice).font(.caption) }
                }
                if guide.releases {
                    if cursors.isEmpty { Button("All new releases") { turn([""]) } }
                    else { Button(cursors.count > 1 ? "Previous page" : "Back to highlights", action: back) }
                }
            } else { choices }
            if guide == nil && section == .concerts {
                Button("Concert cities") { editingCities = true }
            }
            if seenFailed && result?.seenSection == section {
                HStack {
                    Text("Couldn’t mark this list as seen.").font(.caption)
                    Button("Retry") { seenAttempt += 1 }
                }
            }
            if offsets.count > 1 { Button("Previous page") { reload(Array(offsets.dropLast())) } }
            if loading { ProgressView() }
            if let result {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
                        if !result.notice.isEmpty { Text(result.notice).foregroundStyle(.secondary) }
                        if result.items.isEmpty && (section != .concerts || result.notice.isEmpty) {
                            Text("Nothing here yet.").foregroundStyle(.secondary)
                        }
                        if !loading && pending == nil && !starting {
                            ForEach(GuideBatch.choices(result.items), id: \.title) { choice in
                                Button(choice.title) { batch = choice }
                            }
                        }
                        ForEach(result.items.indices, id: \.self) { index in
                            if let title = result.heading(at: index) {
                                Text(title).font(.headline).foregroundStyle(.tint)
                            }
                            #if os(iOS)
                            phoneEntry(result, index: index)
                            #else
                            row(result.items[index], index: index)
                            if let pick = result.items[index].recommendation, pending == nil {
                                Button("Feedback") { feedback = pick }
                            }
                            #endif
                            if missing == index {
                                Text(result.items[index].canLookUp ? "Couldn’t verify a single library copy. Try Search."
                                     : result.items[index].canPlay ? "Couldn’t match that recording. Open the album to choose a track."
                                     : "Couldn’t open this copy. Refresh to check your library.").foregroundStyle(.secondary)
                            }
                        }
                        if result.hasJamBase {
                            #if os(iOS)
                            if let url = URL(string: "https://www.jambase.com/") {
                                Link("Concert data by JamBase ↗", destination: url)
                            }
                            #else
                            Text("Concert data by JamBase · jambase.com").foregroundStyle(.secondary)
                            #endif
                        }
                        if let next = result.next {
                            Button("Next page") {
                                if guide?.genre != nil { turn(cursors + [String(next)]) }
                                else { reload(offsets + [next]) }
                            }
                        }
                        if let nextCursor { Button("Next page") { turn(cursors + [nextCursor]) } }
                    }.padding(television ? 36 : 6)
                }.disabled(starting).id(revision)
                .task(id: seenAttempt) {
                    guard guide == nil, let fullList = result.seenSection else { return }
                    seenFailed = false
                    do { try await session.markFollowingSeen(fullList) }
                    catch DNError.signedOut { if !Task.isCancelled { expired() } }
                    catch { if !Task.isCancelled { seenFailed = true } }
                }
            } else if !loading { Text("Couldn’t load this section. Check your connection or server version.") }
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder private func genreButtons(_ pin: Pin) -> some View {
        Button("Library tracks") { open(pin) }
        if let radio = pin.libraryRadio { Button("Genre radio") { open(radio) } }
        PinButton(pin, model: model)
    }

    @ViewBuilder private func stationButtons(_ pin: Pin) -> some View {
        Button(starting ? "Cancel" : "Start station") {
            stationRequest = starting ? nil : player.requestPlay()
        }.disabled(pending != nil)
        Button("View station queue") { open(pin) }.disabled(starting)
        PinButton(pin, model: model)
    }

    @ViewBuilder private var choices: some View {
        #if os(iOS)
        HStack(spacing: 8) {
            Menu {
                ForEach(ExploreSection.allCases, id: \.rawValue) { option in
                    Button(option.rawValue) { section = option; reload([0]) }
                }
            } label: { Label(section.rawValue, systemImage: "chevron.down") }
            if section.chart {
                Menu {
                    ForEach(ChartPeriod.allCases, id: \.rawValue) { option in
                        Button(option.rawValue) { period = option; reload([0]) }
                    }
                } label: { Label(period.rawValue, systemImage: "chevron.down") }
            }
        }.listeningSecondary()
        #else
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 28 : 10) {
                ForEach(ExploreSection.allCases, id: \.rawValue) { option in
                    Button(option.rawValue) { section = option; reload([0]) }
                        .foregroundStyle(section == option ? uiColors.accent : .primary)
                        .accessibilityAddTraits(section == option ? .isSelected : [])
                }
            }.padding(television ? 22 : 2)
        }
        if section.chart {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 28 : 10) {
                    ForEach(ChartPeriod.allCases, id: \.rawValue) { option in
                        Button(option.rawValue) { period = option; reload([0]) }
                            .foregroundStyle(period == option ? uiColors.accent : .primary)
                            .accessibilityAddTraits(period == option ? .isSelected : [])
                    }
                }.padding(television ? 22 : 2)
            }.font(.caption)
        }
        #endif
    }

    #if os(iOS)
    private func phoneEntry(_ page: ExplorePage, index: Int) -> some View {
        let item = page.items[index]
        let single = guide != nil && page.items.count == 1 && guide?.genre == nil && guide?.station == nil
        let rank = guide == nil && section.chart ? UInt(offsets.last ?? 0) + UInt(index) + 1 : nil
        return PhoneGuideEntry(session: session, player: player, item: item, single: single, rank: rank,
                               pending: pending == index, expired: expired, open: open, artist: { selected = $0 },
                               feedback: { feedback = $0 }, more: trackActions, playSong: { play([$0], 0) }) {
            if item.canPlay || item.canLookUp { playOrCancel(index) }
            else { pending = pending == index ? nil : index }
        }
        .disabled(starting || (pending != nil && pending != index))
        .id(EntryIdentity(revision: revision, index: index, title: item.title, detail: item.subtitle))
    }

    private struct EntryIdentity: Hashable {
        let revision, index: Int
        let title, detail: String
    }
    #endif

    private func row(_ item: ExploreItem, index: Int) -> some View {
        HStack(spacing: television ? 30 : 12) {
            if guide == nil && section.chart { Text(String(UInt(offsets.last ?? 0) + UInt(index) + 1)).foregroundStyle(.secondary) }
            if let tile = item.tile { AlbumThumbnail(session: session, id: "", tile: tile) }
            VStack(alignment: .leading) {
                Text(item.title).font(.headline).lineLimit(2)
                if !item.subtitle.isEmpty { Text(item.subtitle).font(.caption).foregroundStyle(.secondary) }
                if !item.note.isEmpty { Text(item.note).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if item.canLookUp {
                VStack(spacing: television ? 24 : 8) {
                    Button(pending == index ? "Cancel" : "Play if owned") { playOrCancel(index) }
                    if let sample = item.trackPreview {
                        CatalogSampleButton(session: session, player: player, item: sample).disabled(pending != nil)
                    }
                }
            } else if item.canPlay, let pin = item.local {
                VStack(spacing: television ? 24 : 8) {
                    Button(pending == index ? "Cancel" : "Play") { playOrCancel(index) }
                    Button("Album") { open(pin) }
                }
            } else if let artist = item.artist { Button("Artist") { selected = artist } }
            else if let pin = item.local { Button("Open") { open(pin) } }
            else if let sample = item.trackPreview {
                CatalogSampleButton(session: session, player: player, item: sample)
            } else if let album = item.album {
                if album.owned {
                    VStack(spacing: television ? 24 : 8) {
                        Button(pending == index ? "Cancel" : "Open") { pending = pending == index ? nil : index }
                        if pending == nil, let sample = item.libraryPreview {
                            CatalogSampleButton(session: session, player: player, item: sample)
                        }
                    }
                } else {
                    VStack(spacing: television ? 24 : 8) {
                        if !album.sample.artist.isEmpty {
                            CatalogSampleButton(session: session, player: player, item: album.sample)
                        }
                        CatalogDetails(session: session, player: player, item: album.sample, expired: expired)
                    }
                }
            }
        }
        .disabled(pending != nil && pending != index)
    }
}

#if os(iOS)
private struct PhoneGuideEntry: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let item: ExploreItem
    let single: Bool
    let rank: UInt?
    let pending: Bool
    let expired: () -> Void
    let open: (Pin) -> Void
    let artist: (CatalogArtist) -> Void
    let feedback: (Recommendation) -> Void
    let more: (Track) -> Void
    let playSong: (Track) -> Void
    let resolve: () -> Void
    @State private var details = false
    @State private var matched: Track?
    @State private var checked = false
    @State private var attempt = 0
    @Environment(\.listeningColors) private var colors

    private var song: Bool { item.canLookUp || item.canPlay }
    private var sample: CatalogItem? {
        if let preview = item.trackPreview ?? item.libraryPreview { return preview }
        if let album = item.album, !album.owned { return album.sample }
        return nil
    }
    private var action: String? {
        if pending { return "Cancel" }
        if song { return single && matched == nil ? "Check library" : "Play" }
        if item.artist != nil { return "View artist" }
        if let album = item.album, album.owned || album.group != nil { return "View album" }
        return item.local == nil ? nil : "Open"
    }
    private func activate() {
        if pending { resolve() }
        else if let matched { playSong(matched) }
        else if single && song { checked = false; attempt += 1 }
        else if song { resolve() }
        else if let pin = item.local { open(pin) }
        else if let target = item.artist { artist(target) }
        else if item.album?.owned == true { resolve() }
        else if item.album?.group != nil { details = true }
    }

    @ViewBuilder private func artwork(_ side: CGFloat) -> some View {
        if let matched {
            AlbumThumbnail(session: session, id: matched.albumId, side: side)
        } else if let tile = item.tile {
            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
        } else {
            AppGlyph(name: item.artist == nil ? "disc_3" : "user_round")
                .frame(width: side * 0.68, height: side * 0.68).foregroundStyle(colors.muted)
                .frame(width: side, height: side)
        }
    }

    private var hero: some View {
        VStack(spacing: 12) {
            artwork(220)
            Text(item.title).font(.title2.bold())
            if !item.subtitle.isEmpty { Text(item.subtitle).foregroundStyle(colors.muted) }
            if !item.note.isEmpty { Text(item.note).font(.callout).foregroundStyle(colors.muted) }
            if song && !checked { ProgressView() }
            else if song && matched == nil && !pending {
                Text("Couldn’t verify a single library copy. Try Search.").font(.caption).foregroundStyle(colors.muted)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { controls }.fixedSize(horizontal: true, vertical: false)
                VStack(spacing: 6) { controls }
            }
            if song, let pin = matched?.albumPin ?? item.local {
                Button { open(pin) } label: { Label("View album", systemImage: "opticaldisc") }.listeningSecondary()
            }
            if let pick = item.recommendation {
                Button("Feedback") { feedback(pick) }.listeningSecondary()
            }
        }
        .frame(maxWidth: .infinity).multilineTextAlignment(.center)
        .task(id: attempt) {
            guard song && !checked else { return }
            do {
                let track = try await session.guideTrack(item)
                try Task.checkCancellation()
                matched = track
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Preview and manual retry remain available. */ }
            if !Task.isCancelled { checked = true }
        }
    }

    @ViewBuilder private var controls: some View {
        if let action, !song || checked {
            Button(action, action: activate).listeningPrimary()
        }
        if let sample, !pending {
            MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true)
        }
        if let matched {
            Button { more(matched) } label: {
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20).frame(width: 44, height: 44)
            }.buttonStyle(.plain).accessibilityLabel("Track actions")
        }
    }

    private var compact: some View {
        HStack(spacing: 6) {
            Button(action: activate) {
                HStack(spacing: 10) {
                    if let rank { Text(String(rank)).font(.caption).foregroundStyle(colors.muted) }
                    artwork(52)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.title).font(.headline).lineLimit(2)
                        if !item.subtitle.isEmpty { Text(item.subtitle).font(.subheadline).foregroundStyle(colors.muted) }
                        if !item.note.isEmpty { Text(item.note).font(.caption).foregroundStyle(colors.muted) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if action != nil {
                        AppGlyph(name: pending ? "x" : song ? "play" : "chevron_right")
                            .frame(width: 18, height: 18).foregroundStyle(colors.muted)
                    }
                }.contentShape(Rectangle())
            }.buttonStyle(.plain).disabled(action == nil).accessibilityHint(Text(action ?? ""))
            if !pending {
                if let sample {
                    MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true).frame(width: 44)
                }
                if let pick = item.recommendation {
                    Button { feedback(pick) } label: {
                        Image(systemName: "checklist").frame(width: 44, height: 44)
                    }.accessibilityLabel("Feedback")
                }
                if song, let pin = item.local {
                    Button { open(pin) } label: {
                        Image(systemName: "opticaldisc").frame(width: 44, height: 44)
                    }.accessibilityLabel("View album")
                }
            }
        }.buttonStyle(.plain)
    }

    var body: some View {
        Group { if single { hero } else { compact } }
            .fullScreenCover(isPresented: $details) {
                if let album = item.album {
                    AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: open,
                                  item: album.sample, close: { details = false }).padding(16)
                }
            }
    }
}
#endif

private struct RefreshDeck: View {
    let session: DroppedNeedle.LibrarySession
    let guide: DiscoverGuide
    let expired: () -> Void
    let reload: () -> Void
    @State private var confirm = false
    @State private var pending: Task<Void, Never>?
    @State private var result: DeckRefresh?
    @State private var failed = false

    var body: some View {
        Group {
            if pending != nil { ProgressView("Updating picks…") }
            else if let result {
                if result == .ready { Button(result.rawValue, action: reload) }
                else { Text(result.rawValue).foregroundStyle(.secondary) }
            } else if failed { Text("Couldn’t confirm the refresh. Reopen Discover to check.") }
            else { Button("Refresh queue") { confirm = true } }
        }
        .modalDialog("Refresh Discover queue?", isPresented: $confirm) {
            Button("Refresh") {
                guard pending == nil else { return }
                pending = Task {
                    defer { pending = nil }
                    do {
                        let update = try await session.refreshDeck(guide)
                        if !Task.isCancelled { result = update }
                    } catch DNError.signedOut { expired() }
                    catch { if !Task.isCancelled { failed = true } }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Replace the recommendations on your DroppedNeedle account. Your play queue stays the same.") }
        .onDisappear { pending?.cancel() }
    }
}

private struct ReviewGuide: View {
    let batch: GuideBatch
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let expired: () -> Void
    let add: ([Track]) -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var draft: TrackSelection?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 16 : 12) {
            if let selection = Binding($draft), !selection.wrappedValue.rows.isEmpty {
                Text("Library matches · \(selection.wrappedValue.rows.count) of \(batch.count)")
                    .font(television ? .body : .caption.weight(.medium))
                    .foregroundStyle(.tint)
                TrackPicker(session: session, player: player, draft: selection, add: add, cancel: close, close: close)
            } else {
                #if os(iOS)
                VStack(alignment: .leading, spacing: 16) {
                    HStack(spacing: 10) {
                        PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                        Text("Library matches").font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                        Spacer()
                    }
                    VStack(spacing: 12) {
                        if failed {
                            Text("Couldn’t check your library.").font(.body).foregroundStyle(colors.text)
                            Button("Retry") { attempt += 1 }.listeningSecondary()
                        } else if draft == nil {
                            ProgressView("Checking your library…")
                        } else {
                            Text("No unique library matches. Try Search.")
                                .font(.subheadline).foregroundStyle(colors.muted)
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    Spacer(minLength: 0)
                }
                #else
                VStack {
                    Button("Back", action: close)
                    if failed {
                        Text("Couldn’t check your library.")
                        Button("Retry") { attempt += 1 }
                    } else if draft == nil {
                        ProgressView("Checking your library…")
                    } else {
                        Text("No unique library matches. Try Search.")
                    }
                }
                .onExitCommand(perform: close)
                #endif
            }
        }
        .task(id: attempt) {
            failed = false
            do {
                var choices = TrackSelection(try await batch.resolve(session))
                try Task.checkCancellation()
                choices.all()
                draft = choices
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}
#endif
