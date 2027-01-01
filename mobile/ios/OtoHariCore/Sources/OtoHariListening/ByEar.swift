#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct SoundStart {
    let station: Station
    let play: UUID
    let queue: UUID
}

// Retain completed matches when browsing a station. A pending search or
// station request belongs to the visible view and must never restart on Back.
final class ByEarVisit: ObservableObject {
    @Published var seed: Track?
    @Published var matches = [SoundMatch]()
    @Published var tuned: String?
    @Published var compare = false
    @Published var plot: SoundComparison?
    enum Control: Hashable { case play, browse }
    var returnControl: Control?

    init(seed: Track?) { self.seed = seed }
}

struct ByEar: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var visit: ByEarVisit
    let expired: () -> Void
    let play: ([Track], Int) -> Void
    let station: (Pin) -> Void
    let close: () -> Void
    let inset: CGFloat
    let interactive: Bool
    @State private var choosing = false
    @FocusState private var changeFocused: Bool
    @State private var restoreChoice = false
    @State private var message: String?
    @State private var attempt = 0
    @State private var starting: SoundStart?
    @State private var stationNotice = ""
    private var seed: Track? { visit.seed }
    private var search: Bool { seed == nil || choosing }

    @Environment(\.dynamicTypeSize) private var textSize

    private func chooseSong() {
        starting = nil
        stationNotice = ""
        choosing = true
    }

    @State private var status: SoundStatus?
    @State private var tool: SoundTool?

    var body: some View {
        bench
            .task(id: session.offlineOnly) {
                status = nil
                guard !session.offlineOnly, player.downloads?.online != false else { return }
                do {
                    let available = try await session.soundStatus()
                    try Task.checkCancellation()
                    if available.enabled { status = available }
                } catch {
                    if !Task.isCancelled, case DNError.signedOut = error { expired() }
                }
            }
            .fullScreenCover(item: $tool) { selected in
                SoundExplorer(session: session, tool: selected, seed: seed, expired: expired,
                    play: { tracks, index in tool = nil; play(tracks, index) }, close: { tool = nil })
                    .padding(inset)
                    .background(colors.canvas.ignoresSafeArea())
            }
    }

    @ViewBuilder private var tools: some View {
        if let status, !session.offlineOnly {
            HStack {
                ForEach(SoundTool.allCases.filter { $0 != .map || status.mapped > 0 }) { choice in
                    Button(language[choice.title]) { starting = nil; tool = choice }.listeningSecondary()
                }
            }
            if status.indexing { Text(language[.earPending]).font(.caption).foregroundStyle(colors.muted) }
        }
    }

    @ViewBuilder private var bench: some View {
        #if os(iOS)
        Group {
            if let seed {
                VStack(alignment: .leading, spacing: 12) {
                    byEarHeader(allowChange: true)
                    tools
                    results(seed)
                }
                .navigationDestination(isPresented: $choosing) {
                    VStack(alignment: .leading, spacing: 12) {
                        byEarHeader(allowChange: false)
                        seedPickerContent
                    }
                    .padding(inset)
                    .modifier(PhoneDockPage())
                    .background(colors.canvas.ignoresSafeArea())
                    .toolbar(.hidden, for: .navigationBar)
                    .interactivePop(enabled: interactive)
                }
            } else {
                VStack(alignment: .leading, spacing: 12) {
                    byEarHeader(allowChange: false)
                    tools
                    seedPickerContent
                }
            }
        }
        .font(.body)
        .task(id: attempt) { await load() }
        .task(id: starting?.play) { await prepareRadio() }
        .onChange(of: interactive) { visible in
            if !visible { starting = nil; stationNotice = "" }
        }
        #else
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button(language[.back], action: back)
                Text(language[.discoverByEar]).font(.headline).foregroundStyle(.tint)
                Spacer()
                if !search {
                    Button(language[.earChange], action: chooseSong)
                    .focused($changeFocused)
                    .onAppear {
                        if restoreChoice { changeFocused = true; restoreChoice = false }
                    }
                }
            }
            if !choosing { tools }
            if search {
                seedPickerContent
            } else if let seed {
                summary(seed)
                results(seed)
            }
        }
        .font(television ? .caption : .body)
        .task(id: attempt) { await load() }
        .task(id: starting?.play) { await prepareRadio() }
        .onExitCommand(perform: back)
        #endif
    }

    #if os(iOS)
    private func byEarHeader(allowChange: Bool) -> some View {
        HStack(spacing: 8) {
            PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
            Text(language[.discoverByEar]).font(.title3.bold()).foregroundStyle(colors.text)
                .lineLimit(2).accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
            if allowChange {
                if textSize >= .xxLarge {
                    PhoneAlbumButton(label: language[.earChange], icon: "search", action: chooseSong)
                } else {
                    Button(language[.earChange], action: chooseSong).listeningSecondary()
                }
            }
        }
    }
    #endif

    private var seedPickerContent: some View {
        SoundSeedPicker(session: session, expired: expired) { song in
            row(song, "", active: false) {
                if seed?.id != song.id { visit.seed = song; reload() }
                choosing = false
                restoreChoice = television
            }
        }
    }

    @ViewBuilder private func summary(_ seed: Track) -> some View {
        #if os(iOS)
        HStack(spacing: 12) {
            AlbumThumbnail(session: session, id: seed.albumId, side: 58)
                .clipShape(RoundedRectangle(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 2) {
                Text(language[.earSimilar]).font(.caption.weight(.semibold)).foregroundStyle(colors.accent)
                Text(seed.title).font(.headline).foregroundStyle(colors.text).lineLimit(1)
                Text(seed.artistName).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
        HStack {
            AlbumThumbnail(session: session, id: seed.albumId)
            VStack(alignment: .leading) {
                Text(seed.title).bold()
                Text(seed.artistName).foregroundStyle(.secondary)
            }.lineLimit(1)
        }
        #endif
        if starting != nil { ProgressView(language[.earStarting]) }
        else if let song = player.current { StationControls(player: player, byEarSong: song) }
        if !stationNotice.isEmpty { Text(stationNotice).foregroundStyle(.secondary) }
        if let message {
            Text(message).foregroundStyle(.secondary)
            Button(language[.retry], action: reload).listeningSecondary()
        } else if visit.matches.isEmpty {
            ProgressView(language[.earFinding])
        }
    }

    private func results(_ seed: Track) -> some View {
        ScrollViewReader { reader in
            matchList(seed)
                .onAppear {
                    guard visit.returnControl != nil, let id = visit.tuned else { return }
                    reader.scrollTo(id, anchor: .center)
                    if !television { visit.returnControl = nil }
                }
        }
    }

    private func matchList(_ seed: Track) -> some View {
        let matches = visit.matches
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 24 : 10) {
                if !television { summary(seed) }
                ForEach(matches.indices, id: \.self) { index in
                    let match = matches[index]
                    let song = match.track
                    let active = visit.tuned == song.id
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 10) {
                        row(song, match.closeness(in: language), active: active) {
                            selectMatch(song.id)
                        }
                        if active {
                            SoundDetail(session: session, seed: seed, match: match, expired: expired,
                                        play: { play(matches.map { $0.track }, index) }, station: station,
                                        starting: starting != nil, start: startRadio, compare: $visit.compare, plot: $visit.plot, visit: visit)
                                .id("detail:" + song.id)
                        }
                    }
                    .id(song.id)
                    .padding(12)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(active ? colors.accent.opacity(0.55) : colors.line))
                    #else
                    row(song, match.closeness(in: language), active: active) {
                        selectMatch(song.id)
                    }
                    if active {
                        SoundDetail(session: session, seed: seed, match: match, expired: expired,
                                    play: { play(matches.map { $0.track }, index) }, station: station,
                                    starting: starting != nil, start: startRadio, compare: $visit.compare, plot: $visit.plot, visit: visit)
                            .id(song.id)
                    }
                    #endif
                }
            }.padding(television ? 26 : 4)
        }.id(attempt)
    }

    private func row(_ song: Track, _ detail: String, active: Bool, action: @escaping () -> Void) -> some View {
        #if os(iOS)
        Button(action: action) {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: song.albumId, side: 50)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).font(.body.weight(.semibold))
                        .foregroundStyle(active ? colors.accent : colors.text).lineLimit(1)
                    Text([song.artistName, detail].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                }
                Spacer(minLength: 0)
                AppGlyph(name: active ? "chevron_down" : "chevron_right").frame(width: 16, height: 16)
                    .foregroundStyle(colors.muted)
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
        #else
        Button(action: action) {
            HStack {
                AlbumThumbnail(session: session, id: song.albumId)
                VStack(alignment: .leading) {
                    Text(song.title).bold()
                    Text([song.artistName, detail].filter { !$0.isEmpty }.joined(separator: " · "))
                }.lineLimit(1)
                Spacer()
                Image(systemName: active ? "checkmark" : "chevron.right")
            }
        }.accessibilityAddTraits(active ? .isSelected : [])
        #endif
    }

    private func startRadio(_ pin: Pin) {
        stationNotice = ""
        if starting != nil { starting = nil; return }
        starting = SoundStart(station: Station(radio: pin), play: player.requestPlay(), queue: player.queueRevision)
    }

    @MainActor private func prepareRadio() async {
        guard let request = starting else { return }
        defer { if !Task.isCancelled && starting?.play == request.play { starting = nil } }
        do {
            let tracks = try await request.station.next(session, queue: [])
            try Task.checkCancellation()
            guard starting?.play == request.play, player.acceptPlay(request.play) else { return }
            guard request.queue == player.queueRevision else {
                stationNotice = language[.earQueueChanged]
                return
            }
            guard !tracks.isEmpty else { stationNotice = language[.exploreStationEmpty]; return }
            player.startStation(request.station, tracks: tracks, session: session)
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { stationNotice = language[.exploreStationError] } }
    }

    private func selectMatch(_ id: String?) {
        guard id != visit.tuned else { return }
        starting = nil
        stationNotice = ""
        visit.compare = false
        visit.plot = nil
        visit.tuned = id
        visit.returnControl = nil
    }

    private func reload() {
        starting = nil
        stationNotice = ""
        visit.matches = []
        message = nil
        selectMatch(nil)
        attempt += 1
    }

    private func back() {
        if starting != nil { starting = nil }
        else if choosing && seed != nil { choosing = false; restoreChoice = television }
        else { close() }
    }

    private func load() async {
        guard let seed, visit.matches.isEmpty else { return }
        do {
            let rows = try await session.soundMatches(seed.id, place: seed.membership)
            try Task.checkCancellation()
            visit.matches = rows
            selectMatch(rows.first?.track.id)
            if rows.isEmpty { message = language[.earEmpty] }
        } catch {
            guard !Task.isCancelled else { return }
            if case DNError.signedOut = error { expired() }
            else { message = (error as? SoundUnavailable).map { language[$0.label] } ?? language[.earFailed] }
        }
    }
}

// Dismissing this picker cancels its lookup without reloading the current sound matches.
struct SoundSeedPicker<ResultRow: View>: View {
    @Environment(\.appLanguage) private var language
    private struct Lookup: Equatable {
        let term: String
        var attempt = 0
    }

    private enum Phase {
        case waiting, loading, failed, results([Track])
    }

    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let result: (Track) -> ResultRow
    @FocusState private var inputFocused: Bool
    @State private var text = ""
    @State private var lookup = Lookup(term: "")
    @State private var phase = Phase.waiting

    var body: some View {
        Text(language[.earChoose]).foregroundStyle(.secondary)
        HStack(spacing: 8) {
            TextField(language[.earQuery], text: Binding(get: { text }, set: edit))
                .focused($inputFocused).onSubmit(submit)
                .listeningInput()
            if case .failed = phase { Button(language[.retry], action: submit).listeningPrimary() }
            else { Button(language[.search], action: submit).listeningPrimary() }
        }
        .onAppear { if television { inputFocused = true } }
        .task(id: lookup) { [lookup] in await find(lookup) }

        if lookup.term.utf16.count < 2 {
            Text(language[.earShort]).font(.caption).foregroundStyle(.secondary)
        } else {
            switch phase {
            case .waiting: EmptyView()
            case .loading: ProgressView(language[.earFinding])
            case .failed: Text(language[.earFailed]).foregroundStyle(.secondary)
            case .results(let songs):
                if songs.isEmpty { Text(language[.earNoResults]).foregroundStyle(.secondary) }
                else {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: television ? 24 : 8) {
                            ForEach(songs) { song in
                                #if os(iOS)
                                result(song)
                                    .padding(10)
                                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(uiColors.line))
                                #else
                                result(song)
                                #endif
                            }
                        }.padding(television ? 26 : 4)
                    }.id(lookup.term)
                }
            }
        }
    }

    private func edit(_ value: String) {
        text = value
        let term = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard term != lookup.term else { return }
        phase = .waiting
        lookup = Lookup(term: term)
    }

    private func submit() {
        if !television { inputFocused = false }
        switch phase {
        case .waiting, .failed: lookup.attempt += 1
        case .loading, .results: break
        }
    }

    @MainActor private func find(_ request: Lookup) async {
        guard request.term.utf16.count >= 2 else { return }
        do {
            if request.attempt == 0 { try await Task.sleep(nanoseconds: 250_000_000) }
            guard !Task.isCancelled, lookup == request else { return }
            phase = .loading
            let songs = try await session.soundSeeds(request.term)
            guard !Task.isCancelled, lookup == request else { return }
            phase = .results(songs)
        } catch {
            guard !Task.isCancelled, lookup == request else { return }
            if case DNError.signedOut = error { expired() }
            else { phase = .failed }
        }
    }
}

private struct SoundDetail: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let seed: Track
    let match: SoundMatch
    let expired: () -> Void
    let play: () -> Void
    let station: (Pin) -> Void
    let starting: Bool
    let start: (Pin) -> Void
    @Binding var compare: Bool
    @Binding var plot: SoundComparison?
    let visit: ByEarVisit
    @FocusState private var focused: ByEarVisit.Control?
    @State private var failed = false
    private var blue: Color { uiColors.dark ? Color(red: 0.47, green: 0.81, blue: 1) : Color(red: 0, green: 0.28, blue: 0.49) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !match.tags.isEmpty { Text(match.tags.joined(separator: " · ")).foregroundStyle(.secondary) }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { actions(compact: false) }.fixedSize(horizontal: true, vertical: false)
                #if os(iOS)
                HStack(spacing: 6) { actions(compact: true) }
                #else
                VStack(alignment: .leading) { actions(compact: false) }
                #endif
            }
            if compare {
                if let plot {
                    Text(seed.title).foregroundStyle(.tint).lineLimit(1)
                    Text(match.track.title).foregroundStyle(blue).lineLimit(1)
                    Canvas { context, size in
                        for (values, color) in [(plot.seed, uiColors.accent), (plot.match, blue)] {
                            var path = Path()
                            for (index, value) in values.enumerated() {
                                let point = CGPoint(x: CGFloat(index) * size.width / CGFloat(values.count - 1),
                                                    y: size.height * CGFloat(1 - value))
                                if index == 0 { path.move(to: point) } else { path.addLine(to: point) }
                            }
                            context.stroke(path, with: .color(color.opacity(0.82)), lineWidth: 1.5)
                        }
                    }.frame(height: television ? 170 : 104)
                    Text(language[.earChart])
                        .foregroundStyle(.secondary)
                } else if failed { Text(language[.earChartFailed]) }
                else { ProgressView(language[.earComparing]) }
            }
        }
        #if os(tvOS)
        .task {
            guard let target = visit.returnControl else { return }
            await Task.yield()
            guard !Task.isCancelled, visit.returnControl == target else { return }
            focused = target
            visit.returnControl = nil
        }
        #endif
        .task(id: compare) {
            guard compare, plot == nil else { return }
            failed = false
            do {
                let data = try await session.compareSound(seed.id, match.track.id)
                if !Task.isCancelled { plot = data }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    @ViewBuilder private func actions(compact: Bool) -> some View {
        #if os(iOS)
        Button(action: play) {
            HStack(spacing: 5) {
                AppGlyph(name: "play_filled").frame(width: 16, height: 16)
                if !compact { Text(language[.play]).font(.subheadline.weight(.semibold)) }
            }
        }.listeningPrimary().accessibilityLabel(language[.play]).accessibilityIdentifier("by-ear-play")
        if let pin = match.track.soundRadio {
            let label = language[starting ? .cancel : .earStart]
            if compact {
                PhoneAlbumButton(label: label, icon: starting ? "x" : "radio") { start(pin) }
            } else {
                Button(label) { start(pin) }.listeningSecondary()
            }
            PhoneAlbumButton(label: language[.earBrowse], icon: "list_music") { station(pin) }
        }
        PhoneAlbumButton(label: language[compare ? .earHide : .earCompare], icon: "audio_lines", active: compare) {
            compare.toggle()
        }.accessibilityAddTraits(compare ? .isSelected : [])
        #else
        Button(language[.play], action: play).focused($focused, equals: .play)
        if let pin = match.track.soundRadio {
            Button(starting ? language[.cancel] : language[.earStart]) { start(pin) }
            Button(language[.earBrowse]) { station(pin) }
                .focused($focused, equals: .browse)
        }
        Button(compare ? language[.earHide] : language[.earCompare]) { compare.toggle() }
        #endif
    }
}
#endif
