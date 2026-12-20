#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TrackReportButton: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let track: Track
    @State private var open = false

    var body: some View {
        Button("Track details") { open = true }
            .sheet(isPresented: $open) {
                TrackReportSheet(session: session, player: player, track: track)
            }
    }
}

struct TrackReportSheet: View {
    @Environment(\.dismiss) private var dismiss
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let track: Track

    var body: some View {
        VStack(spacing: television ? 20 : 12) {
            Text("Track details").font(.headline)
            ScrollView {
                if let store = player.downloads {
                    SavedTrackFacts(session: session, player: player, track: track, store: store)
                } else {
                    TrackFacts(session: session, player: player, track: track, saved: nil, storageReady: false)
                }
            }
            Button("Close") { dismiss() }
        }.padding().listeningSheetSurface()
    }
}

private struct SavedTrackFacts: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let track: Track
    @ObservedObject var store: SavedMusic

    var body: some View {
        TrackFacts(session: session, player: player, track: track,
                   saved: store.songs.first { $0.track.id == track.id }, storageReady: store.ready)
    }
}

private struct TrackFacts: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track
    let saved: SavedTrack?
    let storageReady: Bool
    @State private var loaded: TrackReport?
    @State private var checking = true
    @State private var plays: Int64?
    @State private var canCurate = false
    @State private var confirmRemove = false
    @State private var removing = false
    @State private var removedReceipt: RemovalReceipt?
    @State private var removalMessage = ""

    @ViewBuilder
    private func fact(_ label: String, _ value: String?) -> some View {
        if let value {
            HStack(alignment: .firstTextBaseline, spacing: 16) {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 0)
                Text(value).multilineTextAlignment(.trailing)
            }
            .accessibilityElement(children: .combine)
            #if os(tvOS)
            .focusable()
            #endif
        }
    }

    @ViewBuilder
    private func file(_ info: TrackReport, current: Bool) -> some View {
        let duration = info.duration ?? (current && player.duration > 0 ? player.duration : nil)
        Text("Library file").font(.headline).foregroundStyle(.tint).padding(.top)
        fact("Media provider", "DroppedNeedle")
        fact("Duration", duration.map { TimelineOptions(showElapsed: false).stamp(position: 0, length: $0) })
        fact("Codec or container", info.codec)
        fact("Bitrate", info.bitrate.map { "\($0) kbps" })
        fact("Sample rate", info.sampleRate.map { "\($0) Hz" })
        fact("Bit depth", info.depth.map { "\($0)-bit" })
        fact("Channels", info.channels.map { String($0) })
        fact("File size", info.bytes.map { ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) })
        if storageReady {
            fact("Offline copy", saved?.playbackSource ?? "Not saved")
            fact("Size on device", saved.map { ByteCountFormatter.string(fromByteCount: $0.bytes, countStyle: .file) })
        }
        if current, let stream = player.streamInfo {
            Text("Current playback").font(.headline).foregroundStyle(.tint).padding(.top)
            SignalShortcut(session: session, player: player, track: track, badge: false, detail: stream)
        }
    }

    var body: some View {
        let info = loaded ?? TrackReport(track, stored: saved?.track)
        VStack(alignment: .leading, spacing: television ? 20 : 12) {
            Text(track.title).font(.title2.bold())
            if loaded == nil {
                Text(session.offlineOnly ? "Offline · Showing details on this device" :
                        checking ? "Checking library…" : "Library details unavailable · Showing details on this device")
                    .foregroundStyle(.secondary)
            }
            fact("Artist", info.artist)
            fact("Album", info.album)
            fact("Album artist", info.albumArtist)
            fact("Genre", info.genre)
            fact("Server plays", plays.map { String($0) })
            fact("Year", info.year.map { String($0) })
            fact("Disc", info.disc.map { String($0) })
            fact("Track", info.number.map { String($0) })
            fact("Added to library", info.added.map { Date(timeIntervalSince1970: $0).formatted(date: .abbreviated, time: .omitted) })
            file(info, current: player.current?.id == track.id)
            if !television && !session.offlineOnly && canCurate {
                Divider().padding(.top, 8)
                Text("Library file management").font(.headline).foregroundStyle(.tint)
                if !removalMessage.isEmpty {
                    Text(removalMessage).font(.caption).foregroundStyle(.tint)
                }
                if let receipt = removedReceipt {
                    if receipt.removalId != nil {
                        Button(removing ? "Restoring…" : "Put back") {
                            guard !removing else { return }
                            removing = true
                            Task {
                                defer { removing = false }
                                do {
                                    removalMessage = try await session.putBackRemoval(receipt)
                                    removedReceipt = nil
                                } catch {
                                    removalMessage = "Couldn’t restore file from recycle bin. Check DroppedNeedle."
                                }
                            }
                        }.listeningSecondary().disabled(removing)
                    }
                } else {
                    Button(removing ? "Removing…" : "Remove file from DN library…", role: .destructive) {
                        confirmRemove = true
                    }.frame(minHeight: 44).disabled(removing)
                }
            }
        }
        .padding()
        .task(id: track.id + ":" + String(session.offlineOnly)) {
            canCurate = false
            guard !television, !session.offlineOnly else { return }
            canCurate = (try? await session.libraryPermissions().canCurate) == true
        }
        .alert("Remove file from DN library?", isPresented: $confirmRemove) {
            Button("Cancel", role: .cancel) {}
            Button("Move to recycle bin", role: .destructive) {
                guard !removing else { return }
                removing = true
                removalMessage = ""
                Task {
                    defer { removing = false }
                    do {
                        let receipt = try await session.removeLibraryTrack(track)
                        removedReceipt = receipt
                        removalMessage = receipt.message
                    } catch {
                        removalMessage = "Couldn’t remove file (it may have changed on DroppedNeedle). Reopen to check."
                    }
                }
            }
        } message: {
            Text("Moves “\(track.title)” (\(info.codec ?? track.format ?? "audio")) to DroppedNeedle’s recycle bin for everyone on this server. This is separate from offline downloads on this device, and you can put the file back right after or from DroppedNeedle.")
        }
        .task(id: track.id) {
            plays = try? await session.serverPlays(track)
        }
        .task(id: saved?.track.id) {
            let value = try? await session.trackReport(track, stored: saved?.track)
            guard !Task.isCancelled else { return }
            loaded = value
            checking = false
        }
    }
}

struct SignalPath: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let track: Track
    @State private var expanded = false

    var body: some View {
        let current = track.id == player.current?.id
        let title = current ? "Signal path" : "Audio quality"
        Button(expanded ? "Hide " + title.lowercased() : title) { expanded.toggle() }
        if expanded {
            SignalDetails(session: session, player: player, prefs: prefs, track: track)
        }
    }
}

struct SignalShortcut: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track
    let badge: Bool
    var detail: StreamInfo? = nil
    @State private var open = false

    var body: some View {
        let format = detail?.format ?? (badge ? player.streamInfo?.format ?? "" : "")
        Button {
            open = true
        } label: {
            if let detail {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(detail.source).foregroundStyle(.secondary)
                        Spacer()
                        Text(format.isEmpty ? "Format unavailable" : format).multilineTextAlignment(.trailing)
                    }
                    Label("Signal path", systemImage: "waveform.path.ecg").foregroundStyle(.tint)
                }.frame(minHeight: 48).contentShape(Rectangle())
            } else {
                Text(badge ? (format.isEmpty ? "Audio quality" : format) : "Signal path")
                    .lineLimit(1).minimumScaleFactor(0.5)
                    .frame(maxWidth: badge ? .infinity : nil, maxHeight: badge ? .infinity : nil)
                    .contentShape(Rectangle())
            }
        }
        .accessibilityLabel(Text("Signal path"))
        .accessibilityValue(Text(format))
        .onChange(of: player.occurrence) { _ in open = false }
        .sheet(isPresented: $open) {
            SignalReport(session: session, player: player, track: track)
        }
    }
}

struct SignalReport: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track

    var body: some View {
        VStack(spacing: television ? 22 : 12) {
            Text("Signal path").font(.headline)
            Text(track.title).lineLimit(2)
            ScrollView {
                SignalDetails(session: session, player: player, prefs: player.preferences, track: track)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
            }
            Button(language[.close]) { dismiss() }
        }.padding().listeningSheetSurface()
    }
}

private struct SignalDetails: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let track: Track
    @State private var source = "Checking library…"

    private func section(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.headline).foregroundStyle(.tint)
            Text(value).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
        #if os(tvOS)
        .focusable()
        #endif
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 16 : 8) {
            section("Library file", source)
            if track.id == player.current?.id {
                let stream = player.streamInfo
                let format = stream?.format ?? ""
                section(stream?.source ?? "Playback", format.isEmpty ? "Format unavailable" : format)
                if let delivery = stream?.delivery {
                    section("Stream profile", delivery.profile)
                    section("Requested quality", delivery.requested)
                    if let response = delivery.response { section("DN response", response) }
                }
                let output = prefs.equalizer.output
                if let sound = player.signalProcessing {
                    section("Audio processing", [
                        "Playback speed · " + speedLabel(player.speed),
                        "Equalizer · " + (sound.enabled ? "On" : "Off"),
                        "ReplayGain setting · " + sound.gain.rawValue
                    ].joined(separator: "\n"))
                }
                if let output, !output.format.isEmpty {
                    section(output.name, output.format)
                    Text("The system or receiver may convert this signal again.").font(.caption)
                } else {
                    section(output?.name ?? "Audio output", output?.external == true
                            ? "AirPlay controls the output format." : "Output format unavailable.")
                }
            }
        }
        .task(id: track.id) {
            if track.id == player.current?.id { player.refreshOutput() }
            source = "Checking library…"
            let value = try? await session.libraryAudio(track)
            guard !Task.isCancelled else { return }
            // Stream format can differ from the original, especially for a cached transcode.
            let saved = player.downloads?.downloaded(ids: [track.id]).first
            let codec = TrackReport(track, stored: saved).codec
            source = value ?? codec.map { $0 + " · Local metadata" } ?? "Unavailable"
        }
    }
}
#endif
