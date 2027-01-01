#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

enum SoundTool: CaseIterable, Identifiable {
    case clock, journey, map
    var id: Self { self }
    var title: InterfaceLabel {
        switch self {
        case .clock: return .earClock
        case .journey: return .earJourney
        case .map: return .earMap
        }
    }
}

private enum SoundOperation: Equatable {
    case load, inspect(Double, Double), journey, mix
}

struct SoundExplorer: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let tool: SoundTool
    let seed: Track?
    let expired: () -> Void
    let play: ([Track], Int) -> Void
    let close: () -> Void
    @State private var from: Track?
    @State private var to: Track?
    @State private var steps = 7
    @State private var route: SonicRoute?
    @State private var picking: Bool?
    @State private var clock: ListeningClock?
    @State private var map: AlbumMap?
    @State private var albums = [SoundAlbum]()
    @State private var chosen = Set<String>()
    @State private var tracks = [Track]()
    @State private var operation: SoundOperation? = .load
    @State private var failure: SoundOperation?
    @State private var empty = false
    @State private var adding = false
    private var first: Track? { from ?? seed }

    var body: some View {
        Group {
            if adding {
                PlaylistTools(session: session, tool: .add(tracks), owner: nil, expired: expired,
                              changed: { _, _ in }, close: { _ in adding = false })
            } else {
                content
                    .task(id: operation) { if let work = operation { await perform(work) } }
                    #if os(tvOS)
                    .onExitCommand(perform: back)
                    #endif
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                #if os(iOS)
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                #else
                Button(language[.back], action: back)
                #endif
                Text(language[tool.title]).font(.title2.bold()).foregroundStyle(colors.heading)
            }
            if let start = picking {
                SoundSeedPicker(session: session, expired: expired) { song in
                    Button(song.title + " · " + song.artistName) {
                        if start { from = song } else { to = song }
                        picking = nil
                        resetTracks()
                    }.listeningSecondary()
                }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 14) {
                        if tool == .journey { endpoints.disabled(operation != nil) }
                        if let clock { timeMixes(clock) }
                        if let map, !map.points.isEmpty {
                            AlbumScatter(map: map, enabled: operation == nil) { x, y in
                                resetTracks()
                                albums = []
                                chosen = []
                                operation = .inspect(x, y)
                            }
                        }
                        if operation != nil { ProgressView() }
                        if empty { Text(language[clock?.reason ?? .earNone]).foregroundStyle(colors.muted) }
                        if let failure {
                            Text(language[.earFailed])
                            Button(language[.retry]) { operation = failure }.listeningSecondary()
                        }
                        if !tracks.isEmpty {
                            HStack {
                                Button(language[.play]) { play(tracks, 0) }.listeningPrimary()
                                Button(language[.queueToPlaylist]) { adding = true }.listeningSecondary()
                            }
                        }
                        if !albums.isEmpty && operation == nil { selection }
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                            if let route, route.smoothness.indices.contains(index), let value = route.smoothness[index] {
                                let label: InterfaceLabel = route.weakest == index ? .earJump : .earSmooth
                                Text(language[label] + " · " + String(value) + "%").font(.caption).foregroundStyle(colors.muted)
                            }
                            Button { play(tracks, index) } label: {
                                HStack {
                                    AlbumThumbnail(session: session, id: track.albumId)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                    VStack(alignment: .leading) {
                                        Text(track.title).font(.headline)
                                        Text(track.artistName).font(.caption).foregroundStyle(colors.muted)
                                    }
                                    Spacer()
                                }
                            }
                            #if os(iOS)
                            .buttonStyle(.plain)
                            #endif
                        }
                    }
                    .padding(.vertical)
                }
            }
        }
    }

    @ViewBuilder private var endpoints: some View {
        Button(language[.earFrom] + (first.map { " · " + $0.title } ?? "")) { picking = true }.listeningSecondary()
        Button(language[.earTo] + (to.map { " · " + $0.title } ?? "")) { picking = false }.listeningSecondary()
        if let first, let last = to, first.id != last.id {
            Button(language[.earSwap]) { from = last; to = first; resetTracks() }.listeningSecondary()
        }
        Text(language[.earSteps]).foregroundStyle(colors.muted)
        HStack {
            ForEach([5, 7, 12, 16], id: \.self) { count in
                Button((steps == count ? "✓ " : "") + String(count)) {
                    steps = count
                    resetTracks()
                }.listeningSecondary()
            }
        }
        if let first, let to, first.id != to.id, tracks.isEmpty, failure == nil, operation == nil {
            Button(language[.earBuild]) { operation = .journey }.listeningPrimary()
        }
    }

    @ViewBuilder private func timeMixes(_ data: ListeningClock) -> some View {
        Text(language[.earHours]).font(.headline)
        let high = max(1, data.hours.max() ?? 0)
        Canvas { context, size in
            let width = size.width / 24
            for (hour, value) in data.hours.enumerated() {
                let h = size.height * CGFloat(value) / CGFloat(high)
                let bar = CGRect(x: CGFloat(hour) * width, y: size.height - h, width: width * 0.76, height: h)
                context.fill(Path(bar), with: .color(colors.accent))
            }
        }
        .frame(height: 105)
        .accessibilityLabel(data.hours.enumerated().map { "\($0.offset):00 · \($0.element)" }.joined(separator: ", "))
        HStack {
            ForEach(["00", "06", "12", "18", "24"], id: \.self) { hour in
                Text(hour)
                if hour != "24" { Spacer() }
            }
        }.font(.caption).foregroundStyle(colors.muted)
        if tracks.isEmpty {
            ForEach(Array(data.mixes.enumerated()), id: \.offset) { _, mix in
                if mix.current { Text(language[.earPeriod]).foregroundStyle(colors.accent) }
                Button(mix.name + " · " + String(mix.tracks.count)) { tracks = mix.tracks }.listeningSecondary()
            }
        }
    }

    @ViewBuilder private var selection: some View {
        Text(language[.earPick]).foregroundStyle(colors.muted)
        if !chosen.isEmpty && tracks.isEmpty && failure == nil {
            Button(language[.earMakeMix] + " · " + String(chosen.count)) { operation = .mix }.listeningPrimary()
        }
        Text(language[.earRegion]).font(.headline)
        ForEach(albums, id: \.pin.key) { album in
            SoundAlbumRow(session: session, album: album, checked: chosen.contains(album.pin.key)) {
                resetTracks()
                if !chosen.insert(album.pin.key).inserted { chosen.remove(album.pin.key) }
            }
        }
    }

    private func resetTracks() {
        route = nil
        tracks = []
        empty = false
        failure = nil
        operation = nil
    }

    private func back() {
        if picking != nil { picking = nil }
        else if tool == .clock && !tracks.isEmpty { resetTracks() }
        else { close() }
    }

    @MainActor private func perform(_ work: SoundOperation) async {
        failure = nil
        empty = false
        do {
            switch work {
            case .load where tool == .clock:
                let data = try await session.listeningClock()
                try Task.checkCancellation()
                clock = data
                empty = data.mixes.isEmpty
            case .load where tool == .map:
                let data = try await session.albumMap()
                try Task.checkCancellation()
                map = data
                empty = data.points.isEmpty
            case .load: break
            case let .inspect(x, y):
                guard let map else { throw SoundUnavailable.noData }
                let rows = try await session.inspectAlbums(on: map, x: x, y: y)
                try Task.checkCancellation()
                albums = rows
                chosen = Set(rows.map { $0.pin.key })
                empty = rows.isEmpty
            case .journey:
                guard let first, let to else { throw SoundUnavailable.noData }
                let songs = try await session.sonicJourney(from: first.id, to: to.id, steps: steps)
                try Task.checkCancellation()
                route = songs
                tracks = songs.tracks
            case .mix:
                let ids = albums.map { $0.pin.key }.filter { chosen.contains($0) }
                let songs = try await session.mapTracks(ids)
                try Task.checkCancellation()
                tracks = songs
                empty = songs.isEmpty
            }
        } catch {
            guard !Task.isCancelled else { return }
            if case DNError.signedOut = error { expired() }
            else { failure = work }
        }
        operation = nil
    }
}

private struct AlbumScatter: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let map: AlbumMap
    let enabled: Bool
    let inspect: (Double, Double) -> Void
    @State private var position = CGPoint(x: 0.5, y: 0.5)
    @State private var index: Int?

    private var count: Int { map.regions.isEmpty ? min(16, map.points.count) : map.regions.count }

    private func move(_ step: Int) {
        guard count > 0 else { return }
        let i = ((index ?? (step < 0 ? 0 : -1)) + step + count) % count
        index = i
        if map.regions.isEmpty {
            let point = map.points[i * map.points.count / count]
            position = CGPoint(x: point.x, y: point.y)
        } else {
            let region = map.regions[i]
            position = CGPoint(x: region.x, y: region.y)
        }
        inspect(position.x, position.y)
    }

    var body: some View {
        Text(language[.earExplore]).foregroundStyle(colors.muted)
        GeometryReader { geometry in
            Canvas { context, size in
                let step = max(1, (map.points.count + 5999) / 6000)
                for i in stride(from: 0, to: map.points.count, by: step) {
                    let p = map.points[i]
                    let color = p.tag == 255 ? colors.text : colors.accent.opacity(1 - Double(p.tag % 6) * 0.10)
                    let dot = CGRect(x: CGFloat(p.x) * size.width - 2, y: CGFloat(p.y) * size.height - 2, width: 4, height: 4)
                    context.fill(Path(ellipseIn: dot), with: .color(color))
                }
                let marker = CGRect(x: position.x * size.width - 14, y: position.y * size.height - 14, width: 28, height: 28)
                context.stroke(Path(ellipseIn: marker), with: .color(colors.text), lineWidth: 2)
            }
            .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
            .contentShape(Rectangle())
            #if os(iOS)
            .onTapGesture { location in
                guard enabled, geometry.size.width > 0, geometry.size.height > 0 else { return }
                index = nil
                position = CGPoint(x: location.x / geometry.size.width, y: location.y / geometry.size.height)
                inspect(position.x, position.y)
            }
            #endif
        }
        .frame(height: television ? 360 : 260)
        HStack {
            Button(language[.previous]) { move(-1) }.listeningSecondary()
            Spacer()
            if let index {
                Text(map.regions.isEmpty ? String(index + 1) : map.regions[index].label).font(.caption)
            } else {
                Text(language[.earRegion]).font(.caption)
            }
            Spacer()
            Button(language[.next]) { move(1) }.listeningSecondary()
        }
        .disabled(!enabled)
    }
}
#endif
