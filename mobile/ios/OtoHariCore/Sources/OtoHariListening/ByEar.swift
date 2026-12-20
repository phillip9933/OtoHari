#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct SoundStart {
    let station: Station
    let play: UUID
    let queue: UUID
}

struct ByEar: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let initial: Track?
    let expired: () -> Void
    let play: ([Track], Int) -> Void
    let station: (Pin) -> Void
    let close: () -> Void
    @State private var selected: Track?
    @State private var choosing = false
    @FocusState private var changeFocused: Bool
    @State private var restoreChoice = false
    @State private var matches = [SoundMatch]()
    @State private var tuned: String?
    @State private var message: String?
    @State private var attempt = 0
    @State private var starting: SoundStart?
    @State private var stationNotice = ""
    private var seed: Track? { selected ?? initial }
    private var search: Bool { seed == nil || choosing }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                Text("By ear").font(.title3.bold()).foregroundStyle(colors.text)
                    .lineLimit(1).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                if !search {
                    Button("Change song") {
                        starting = nil
                        stationNotice = ""
                        choosing = true
                    }.listeningSecondary()
                }
            }
            #else
            HStack {
                Button("Back", action: back)
                Text("By ear").font(.headline).foregroundStyle(.tint)
                Spacer()
                if !search {
                    Button("Change song") {
                        starting = nil
                        stationNotice = ""
                        choosing = true
                    }
                    .focused($changeFocused)
                    .onAppear {
                        if restoreChoice { changeFocused = true; restoreChoice = false }
                    }
                }
            }
            #endif
            if search {
                SoundSeedPicker(session: session, expired: expired) { song in
                    row(song, "", active: false) {
                        if seed?.id != song.id { selected = song; reload() }
                        choosing = false
                        restoreChoice = television
                    }
                }
            } else if let seed {
                #if os(iOS)
                HStack(spacing: 12) {
                    AlbumThumbnail(session: session, id: seed.albumId, side: 58)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Similar to").font(.caption.weight(.semibold)).foregroundStyle(colors.accent)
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
                if starting != nil { ProgressView("Starting radio…") }
                else if let song = player.current { StationControls(player: player, byEarSong: song) }
                if !stationNotice.isEmpty { Text(stationNotice).foregroundStyle(.secondary) }
                if let message {
                    Text(message).foregroundStyle(.secondary)
                    Button("Retry", action: reload).listeningSecondary()
                } else if matches.isEmpty {
                    ProgressView("Finding matches…")
                }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 24 : 10) {
                        ForEach(matches.indices, id: \.self) { index in
                            let match = matches[index]
                            let song = match.track
                            let active = tuned == song.id
                            #if os(iOS)
                            VStack(alignment: .leading, spacing: 10) {
                                row(song, match.closeness, active: active) {
                                    if tuned != song.id {
                                        starting = nil
                                        stationNotice = ""
                                        tuned = song.id
                                    }
                                }
                                if active {
                                    SoundDetail(session: session, seed: seed, match: match, expired: expired,
                                                play: { play(matches.map { $0.track }, index) }, station: station,
                                                starting: starting != nil, start: startRadio)
                                        .id(song.id)
                                }
                            }
                            .padding(12)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(active ? colors.accent.opacity(0.55) : colors.line))
                            #else
                            row(song, match.closeness, active: active) {
                                if tuned != song.id {
                                    starting = nil
                                    stationNotice = ""
                                    tuned = song.id
                                }
                            }
                            if active {
                                SoundDetail(session: session, seed: seed, match: match, expired: expired,
                                            play: { play(matches.map { $0.track }, index) }, station: station,
                                            starting: starting != nil, start: startRadio)
                                    .id(song.id)
                            }
                            #endif
                        }
                    }.padding(television ? 26 : 4)
                }.id(attempt)
            }
        }
        .font(television ? .caption : .body)
        .task(id: attempt) { await load() }
        .task(id: starting?.play) { await prepareRadio() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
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
                stationNotice = "Queue changed. Start radio again to replace it."
                return
            }
            guard !tracks.isEmpty else { stationNotice = "No playable library tracks for this station."; return }
            player.startStation(request.station, tracks: tracks, session: session)
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { stationNotice = "Couldn’t start this station. Try again." } }
    }

    private func reload() {
        starting = nil
        stationNotice = ""
        matches = []
        message = nil
        tuned = nil
        attempt += 1
    }

    private func back() {
        if starting != nil { starting = nil }
        else if choosing && seed != nil { choosing = false; restoreChoice = television }
        else { close() }
    }

    private func load() async {
        guard let seed else { return }
        do {
            let rows = try await session.soundMatches(seed.id)
            try Task.checkCancellation()
            matches = rows
            tuned = rows.first?.track.id
            if rows.isEmpty { message = "No analyzed songs sound close to this one yet." }
        } catch {
            guard !Task.isCancelled else { return }
            if case DNError.signedOut = error { expired() }
            else { message = (error as? SoundUnavailable)?.rawValue ?? "Couldn’t load songs. Check the connection to DN." }
        }
    }
}

// Dismissing this picker cancels its lookup without reloading the current sound matches.
private struct SoundSeedPicker<ResultRow: View>: View {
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
        Text("Pick a library song to find similar music.").foregroundStyle(.secondary)
        HStack(spacing: 8) {
            TextField("Song or artist", text: Binding(get: { text }, set: edit))
                .focused($inputFocused).onSubmit(submit)
                .listeningInput()
            if case .failed = phase { Button("Retry", action: submit).listeningPrimary() }
            else { Button("Search", action: submit).listeningPrimary() }
        }
        .onAppear { if television { inputFocused = true } }
        .task(id: lookup) { [lookup] in await find(lookup) }

        if lookup.term.utf16.count < 2 {
            Text("Enter at least two characters.").font(.caption).foregroundStyle(.secondary)
        } else {
            switch phase {
            case .waiting: EmptyView()
            case .loading: ProgressView("Finding matches…")
            case .failed: Text("Couldn’t load songs. Check the connection to DN.").foregroundStyle(.secondary)
            case .results(let songs):
                if songs.isEmpty { Text("No library matches.").foregroundStyle(.secondary) }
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
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let seed: Track
    let match: SoundMatch
    let expired: () -> Void
    let play: () -> Void
    let station: (Pin) -> Void
    let starting: Bool
    let start: (Pin) -> Void
    @State private var compare = false
    @State private var plot: SoundComparison?
    @State private var failed = false
    private var blue: Color { uiColors.dark ? Color(red: 0.47, green: 0.81, blue: 1) : Color(red: 0, green: 0.28, blue: 0.49) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !match.tags.isEmpty { Text(match.tags.joined(separator: " · ")).foregroundStyle(.secondary) }
            ViewThatFits(in: .horizontal) {
                HStack { actions }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading) { actions }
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
                    Text("DN sound measurements on the same scale. Overlap shows where the two songs are alike.")
                        .foregroundStyle(.secondary)
                } else if failed { Text("Sound comparison unavailable.") }
                else { ProgressView("Comparing…") }
            }
        }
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

    @ViewBuilder private var actions: some View {
        #if os(iOS)
        Button { play() } label: {
            HStack(spacing: 5) {
                AppGlyph(name: "play_filled").frame(width: 14, height: 14)
                Text("Play").font(.subheadline.weight(.semibold))
            }
        }.listeningPrimary()
        if let pin = match.track.soundRadio {
            Button(starting ? "Cancel" : "Start radio") { start(pin) }.listeningSecondary()
            Button("Browse radio") { station(pin) }.listeningSecondary()
        }
        Button(compare ? "Hide comparison" : "Compare sound") { compare.toggle() }.listeningSecondary()
        #else
        Button("Play", action: play)
        if let pin = match.track.soundRadio {
            Button(starting ? "Cancel" : "Start radio") { start(pin) }
            Button("Browse radio") { station(pin) }
        }
        Button(compare ? "Hide comparison" : "Compare sound") { compare.toggle() }
        #endif
    }
}
#endif
