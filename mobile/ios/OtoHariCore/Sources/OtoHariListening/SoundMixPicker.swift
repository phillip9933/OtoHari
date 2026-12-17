#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct SoundMixPicker: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track
    let expired: () -> Void
    var standalone = false
    let done: (Bool) -> Void
    @State private var pattern: SoundPattern?
    @State private var retry = 0
    @State private var results: [Track]?
    @Environment(\.appLanguage) private var language
    @State private var origin: UUID?
    @State private var notice: String?
    @State private var failure: String?
    @FocusState private var modeFocus: SoundPattern?

    private var initialMode: SoundPattern {
        player.stationStatus?.station.patternFor(track.id) ?? .close
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if standalone {
                HStack(spacing: 12) {
                    AlbumThumbnail(session: session, id: track.albumId, side: television ? 84 : 60,
                                   preferredCache: player.downloads)
                    VStack(alignment: .leading) {
                        Text("Starting track").font(.caption).foregroundStyle(.secondary)
                        Text(track.title).bold()
                        Text(track.artistName).foregroundStyle(.secondary)
                    }.lineLimit(1)
                }
            } else {
                Button(pattern == nil ? "Sound mix" : "Close sound mix") {
                    select(pattern == nil ? initialMode : nil)
                }
            }
            if let pattern {
                #if os(iOS)
                PhoneRadioMode(selected: pattern) { if pattern != $0 { select($0) } }
                #else
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 14) {
                        ForEach(SoundPattern.allCases, id: \.self) { option in
                            Button(option.label) { if pattern != option { select(option) } }
                                .focused($modeFocus, equals: option)
                                .overlay(alignment: .bottom) {
                                    if pattern == option { Capsule().fill(.tint).frame(height: 3) }
                                }
                                .accessibilityAddTraits(pattern == option ? .isSelected : [])
                        }
                    }.padding(18)
                }
                .onAppear { if standalone { modeFocus = pattern } }
                #endif
                Text(pattern.hint).foregroundStyle(.secondary)
                if player.stationStatus?.station.pattern != nil {
                    Button("Stop adding songs", action: player.finishStation)
                }
                if failure != nil || results?.isEmpty == true {
                    Text(failure ?? "No matches found. Check that DN has analyzed your library.")
                    Button("Retry sound matches") { select(pattern) }
                } else if let results {
                    preview(pattern, songs: results)
                } else { ProgressView("Finding matches…") }
            }
        }
        .font(television ? .caption : .body)
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: retry) {
            if standalone && pattern == nil { pattern = initialMode }
            guard let pattern else { return }
            origin = player.current == nil ? nil : player.queueID
            do {
                let songs = try await Station(pattern, seed: track).next(session, queue: [])
                if !Task.isCancelled { results = songs }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failure = (error as? SoundUnavailable)?.rawValue ?? "Couldn’t load sound matches." } }
        }
    }

    private func start(_ pattern: SoundPattern, _ songs: [Track], at index: Int) {
        player.startStation(Station(pattern, seed: track), tracks: [track] + songs, session: session, index: index)
        done(true)
    }

    @ViewBuilder private func actions(_ pattern: SoundPattern, songs: [Track]) -> some View {
        Button { start(pattern, songs, at: 0) } label: {
            Label("Start radio queue", systemImage: "play.fill")
        }
        #if os(iOS)
        .listeningPrimary()
        #endif
        if let origin, player.stationStatus == nil, player.listeningAlong == nil {
            Button {
                guard origin == player.manualQueueID else {
                    notice = language[.queueUnavailable]
                    return
                }
                let fresh = unqueuedMixTracks([track] + songs, queue: player.queue)
                if fresh.isEmpty { notice = "These songs are already in the queue." }
                else if player.enqueueQuick(origin: origin, tracks: fresh, placement: .next) { done(false) }
                else { notice = language[.queueUnavailable] }
            } label: {
                Label("Add next", systemImage: "text.badge.plus")
            }
            #if os(iOS)
            .listeningSecondary()
            #endif
        }
    }

    @ViewBuilder private func preview(_ pattern: SoundPattern, songs: [Track]) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack { actions(pattern, songs: songs) }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading) { actions(pattern, songs: songs) }
        }
        if let notice { Text(notice).foregroundStyle(.secondary) }
        Text("Coming up · " + String(songs.count)).bold().foregroundStyle(.tint)
        Text("Choose a song to start the radio queue there.").foregroundStyle(.secondary)
        ForEach(Array(songs.enumerated()), id: \.element.id) { index, song in
            Button { start(pattern, songs, at: index + 1) } label: {
                HStack(spacing: 14) {
                    AlbumThumbnail(session: session, id: song.albumId, preferredCache: player.downloads)
                    VStack(alignment: .leading) {
                        Text(song.title).bold()
                        Text(song.artistName).font(.caption).foregroundStyle(.secondary)
                    }.lineLimit(1)
                    Spacer(minLength: 0)
                }.contentShape(Rectangle())
            }
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
            .accessibilityHint("Start the radio queue at this song")
        }
    }

    private func select(_ option: SoundPattern?) {
        pattern = option
        notice = nil
        results = nil
        failure = nil
        retry += 1
    }
}

#if os(iOS)
private struct PhoneRadioMode: View {
    @Environment(\.listeningColors) private var colors
    let selected: SoundPattern
    let choose: (SoundPattern) -> Void

    private func icon(_ mode: SoundPattern) -> String {
        switch mode {
        case .close: return "audio_lines"
        case .trail: return "compass"
        case .artists: return "users_round"
        case .albums: return "disc_3"
        case .detour: return "shuffle"
        case .contrast: return "blend"
        }
    }

    var body: some View {
        Menu {
            Picker("Radio mode", selection: Binding(get: { selected }, set: choose)) {
                ForEach(SoundPattern.allCases, id: \.self) { mode in Text(mode.label).tag(mode) }
            }
        } label: {
            HStack(spacing: 12) {
                AppGlyph(name: icon(selected)).frame(width: 22, height: 22).foregroundStyle(colors.accent)
                VStack(alignment: .leading) {
                    Text("Radio mode").font(.caption).foregroundStyle(colors.muted)
                    Text(selected.label).bold()
                }
                Spacer(minLength: 0)
                AppGlyph(name: "chevron_down").frame(width: 18, height: 18)
            }.padding(14).foregroundStyle(colors.text)
                .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 12), role: .control)
        }.accessibilityLabel("Radio mode").accessibilityValue(selected.label)
    }
}
#endif

struct StationControls: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    var byEarSong: Track? = nil

    private func message(_ phase: StationPhase) -> String {
        switch phase {
        case .loading: return language[.loadingSongs] + " · "
        case .failed: return language[.loadSongsFailed] + " · "
        case .exhausted: return language[.noMoreMatches] + " · "
        case .ready: return ""
        }
    }

    var body: some View {
        if let status = player.stationStatus, byEarSong == nil || status.station.isSoundRadio {
            let label = byEarSong.map { language[.onStation] + " · " + $0.title + " · " + $0.artistName } ?? status.station.label
            VStack(spacing: 8) {
                Text(message(status.phase) + label).foregroundStyle(.tint).lineLimit(1)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 14) {
                        if status.station.pattern == nil {
                            Button(language[.moreLikeThis]) { player.steer(.more) }
                            Button(language[.notThis]) { player.steer(.less) }
                        }
                        if byEarSong != nil {
                            Button(language[.stopRadio]) {
                                player.finishStation()
                                player.pause()
                            }
                        } else {
                            Button(status.station.pattern == nil ? language[.endStation] : language[.endMix], action: player.finishStation)
                        }
                        if status.phase == .failed || status.phase == .exhausted { Button(language[.tryAgain]) { player.steer() } }
                    }.padding(16)
                }
            }.font(.caption)
        }
    }
}
#endif
