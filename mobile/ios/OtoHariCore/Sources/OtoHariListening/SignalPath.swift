#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TrackReportButton: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let track: Track
    @State private var open = false

    var body: some View {
        Button(language[.signalTrackDetails]) { open = true }
            #if os(iOS)
            .listeningSecondary()
            #endif
            .sheet(isPresented: $open) {
                TrackReportSheet(session: session, player: player, track: track)
            }
    }
}

struct TrackReportSheet: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.dismiss) private var dismiss
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let track: Track

    var body: some View {
        VStack(spacing: television ? 20 : 12) {
            Text(language[.signalTrackDetails]).font(.headline)
            ScrollView {
                if let store = player.downloads {
                    SavedTrackFacts(session: session, player: player, track: track, store: store)
                } else {
                    TrackFacts(session: session, player: player, track: track, saved: nil, storageReady: false)
                }
            }
            Button(language[.close]) { dismiss() }
                #if os(iOS)
                .listeningSecondary()
                .controlSize(.large)
                #endif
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
    @Environment(\.appLanguage) private var language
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
    private func fact(_ label: InterfaceLabel, _ value: String?, _ icon: String) -> some View {
        if let value {
            HStack(spacing: 8) {
                AppGlyph(name: icon).frame(width: television ? 28 : 18, height: television ? 28 : 18)
                    .foregroundStyle(.secondary)
                Text(language[label]).foregroundStyle(.secondary)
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
        Text(language[.signalFile]).font(.headline).foregroundStyle(.tint).padding(.top)
        fact(.songProvider, "DroppedNeedle", "library_big")
        if storageReady {
            fact(.songOffline, saved.map { language.signalValue($0.playbackSource) } ?? language[.songNotSaved], "download")
        }
        fact(.songFileSize, info.bytes.map { ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) }, "hard_drive")
        if storageReady {
            fact(.songDeviceSize, saved.map { ByteCountFormatter.string(fromByteCount: $0.bytes, countStyle: .file) }, "smartphone")
        }
        if duration != nil || !info.audio.isEmpty {
            Text(language[.songFormat]).font(.headline).foregroundStyle(.tint).padding(.top)
            fact(.songLength, duration.map { TimelineOptions(showElapsed: false).stamp(position: 0, length: $0) }, "timer")
            fact(.songCodec, info.codec, "disc_3")
            fact(.audioBitrate, info.bitrate.map { "\($0) kbps" }, "gauge")
            fact(.songRate, info.sampleRate.map { "\($0) Hz" }, "audio_lines")
            fact(.songDepth, info.depth.map { "\($0)-bit" }, "sliders_horizontal")
            fact(.songChannels, info.channels.map { String($0) }, "headphones")
        }
        if info.hasCredits || plays != nil {
            Text(language[.songMetadata]).font(.headline).foregroundStyle(.tint).padding(.top)
            fact(.miniArtist, info.artist, "user_round")
            fact(.miniAlbum, info.album, "disc_3")
            fact(.songAlbumArtist, info.albumArtist, "users_round")
            fact(.pinGenre, info.genre, "tags")
            fact(.sortPlays, plays.map { String($0) }, "chart_no_axes_combined")
            fact(.songYear, info.year.map { String($0) }, "calendar_days")
            fact(.songDisc, info.disc.map { String($0) }, "disc_3")
            fact(.pinTrack, info.number.map { String($0) }, "list_music")
            fact(.songAdded, info.added.map { Date(timeIntervalSince1970: $0).formatted(date: .abbreviated, time: .omitted) }, "calendar_plus")
        }
        if current, let stream = player.streamInfo {
            Text(language[.signalCurrent]).font(.headline).foregroundStyle(.tint).padding(.top)
            SignalShortcut(session: session, player: player, track: track, badge: false, detail: stream)
        }
    }

    var body: some View {
        let info = loaded ?? TrackReport(track, stored: saved?.track)
        VStack(alignment: .leading, spacing: television ? 20 : 12) {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: track.artworkKey, side: television ? 84 : 52,
                               preferredCache: player.downloads, reportTrack: track).accessibilityHidden(true)
                Text(track.title).font(.title2.bold())
            }
            if loaded == nil {
                Text(language[session.offlineOnly ? .songLocal : checking ? .signalChecking : .songLocalFallback])
                    .foregroundStyle(.secondary)
            }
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
                    }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
                    .frame(minHeight: 44).disabled(removing)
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
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let track: Track
    @State private var expanded = false

    var body: some View {
        let current = track.id == player.current?.id
        let label: InterfaceLabel = current ? (expanded ? .signalHide : .signalPath)
            : (expanded ? .signalHideQuality : .signalQuality)
        Button(language[label]) { expanded.toggle() }
            #if os(iOS)
            .listeningSecondary()
            #endif
        if expanded {
            SignalDetails(session: session, player: player, prefs: prefs, track: track)
        }
    }
}

struct SignalShortcut: View {
    @Environment(\.appLanguage) private var language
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
                        Text(language.signalValue(detail.source)).foregroundStyle(.secondary)
                        Spacer()
                        Text(format.isEmpty ? language[.signalFormat] : format).multilineTextAlignment(.trailing)
                    }
                    Label(language[.signalPath], systemImage: "waveform.path.ecg").foregroundStyle(.tint)
                }.frame(minHeight: 48).contentShape(Rectangle())
            } else {
                Text(badge ? (format.isEmpty ? language[.signalQuality] : format) : language[.signalPath])
                    .lineLimit(1).minimumScaleFactor(0.5)
                    .frame(maxWidth: badge ? .infinity : nil, maxHeight: badge ? .infinity : nil)
                    .contentShape(Rectangle())
            }
        }
        .accessibilityLabel(Text(language[.signalPath]))
        .accessibilityValue(Text(format))
        .onChange(of: player.occurrence) { _ in open = false }
        .sheet(isPresented: $open) {
            SignalReport(session: session, player: player, track: track)
        }
    }
}

private struct OpenSettingKey: EnvironmentKey {
    static let defaultValue: ((SettingsTopic) -> Void)? = nil
}

extension EnvironmentValues {
    var openSetting: ((SettingsTopic) -> Void)? {
        get { self[OpenSettingKey.self] }
        set { self[OpenSettingKey.self] = newValue }
    }
}

private enum SignalTone {
    case lossless, enhanced, standard

    func color(_ colors: ListeningColors) -> Color {
        switch self {
        case .lossless: return colors.accent
        case .enhanced: return Color(red: 0.941, green: 0.706, blue: 0.298)
        case .standard: return colors.muted
        }
    }
}

private func signalIsLossless(_ text: String?) -> Bool {
    guard let upper = text?.uppercased(), !upper.isEmpty else { return false }
    return upper.contains("FLAC") || upper.contains("ALAC") || upper.contains("WAV") ||
        upper.contains("AIFF") || upper.contains("PCM") || upper.contains("DSD")
}

private func signalIsHiRes(_ text: String?) -> Bool {
    guard signalIsLossless(text), let upper = text?.uppercased() else { return false }
    if upper.contains("24-BIT") || upper.contains("32-BIT") { return true }
    return upper.range(of: #"\b(88\.2|96|176\.4|192|352\.8|384)\s*K?HZ\b"#, options: .regularExpression) != nil
}

private struct SignalPill: View {
    @Environment(\.listeningColors) private var colors
    let label: String
    let tone: SignalTone

    var body: some View {
        let tint = tone.color(colors)
        Text(label)
            .font(.system(size: television ? 16 : 10, weight: .semibold, design: .monospaced))
            .foregroundStyle(tone == .standard ? colors.muted : tint)
            .padding(.horizontal, television ? 14 : 8)
            .padding(.vertical, television ? 5 : 3)
            .background(tone == .standard ? colors.phoneRaised : tint.opacity(0.14), in: Capsule())
            .overlay(Capsule().stroke(tone == .standard ? colors.line : tint.opacity(0.55), lineWidth: 1))
            .fixedSize()
    }
}

private struct SignalStageNode<Body: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let tone: SignalTone
    let badge: String?
    let last: Bool
    @ViewBuilder let bodyContent: () -> Body

    var body: some View {
        let dot = tone.color(colors)
        HStack(alignment: .top, spacing: television ? 20 : 12) {
            VStack(spacing: 0) {
                ZStack {
                    if tone != .standard {
                        Circle().fill(dot.opacity(0.22)).frame(width: television ? 24 : 16, height: television ? 24 : 16)
                    }
                    Circle().fill(dot).frame(width: television ? 13 : 9, height: television ? 13 : 9)
                }
                .padding(.top, 4)
                if !last {
                    Rectangle().fill(colors.line).frame(width: 1.5)
                        .frame(maxHeight: .infinity)
                        .padding(.top, 4)
                }
            }
            .frame(width: television ? 26 : 18)
            VStack(alignment: .leading, spacing: television ? 8 : 4) {
                HStack(spacing: 8) {
                    Text(title).font(.headline).foregroundStyle(colors.text)
                    Spacer(minLength: 4)
                    if let badge { SignalPill(label: badge, tone: tone) }
                }
                bodyContent()
            }
            .padding(.bottom, last ? 2 : (television ? 22 : 14))
        }
        .accessibilityElement(children: .combine)
        #if os(tvOS)
        .focusable()
        #endif
    }
}

struct SignalReport: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 14) {
            HStack {
                Text(language[.signalPath]).font(.title3.bold()).foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                #if os(iOS)
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                #else
                Button(language[.close]) { dismiss() }
                #endif
            }
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: track.artworkKey, side: television ? 64 : 44,
                               preferredCache: player.downloads, reportTrack: track)
                    .clipShape(RoundedRectangle(cornerRadius: 8)).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title).font(.headline).foregroundStyle(colors.text).lineLimit(2)
                    let subtitle = [track.artistName, track.albumTitle].filter { !$0.isEmpty }.joined(separator: " · ")
                    if !subtitle.isEmpty {
                        Text(subtitle).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            ScrollView {
                SignalDetails(session: session, player: player, prefs: player.preferences, track: track, dismiss: { dismiss() })
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 4)
            }
        }.padding(television ? 44 : 20).listeningSheetSurface()
    }
}

private struct SignalDetails: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.openSetting) private var openSetting
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let track: Track
    var dismiss: (() -> Void)? = nil
    @State private var source: String?

    var body: some View {
        let sourceText = source ?? language[.signalChecking]
        let sourceLossless = signalIsLossless(source)
        let sourceHiRes = signalIsHiRes(source)
        let sourceTone: SignalTone = sourceLossless ? .lossless : .standard
        let sourceBadge: String? = sourceHiRes ? "HI-RES" : (sourceLossless ? "LOSSLESS" : nil)
        let current = track.id == player.current?.id

        VStack(alignment: .leading, spacing: 0) {
            if current {
                let stream = player.streamInfo
                let format = stream?.format ?? ""
                // “Original after conversion declined” still delivers the original file.
                let converted = stream?.delivery?.response == AppLanguage.en[.signalFileLive]
                let streamLossless = !converted && (signalIsLossless(format) || (sourceLossless && format.isEmpty))
                let deliveryTone: SignalTone = streamLossless ? .lossless : .standard
                let deliveryBadge: String? = converted ? "CONVERTED"
                    : (stream?.source.localizedCaseInsensitiveContains("download") == true || stream?.source.localizedCaseInsensitiveContains("cache") == true ? "LOCAL"
                    : (streamLossless ? "DIRECT" : nil))
                let sound = player.signalProcessing
                let dspActive = (sound?.enabled == true) || (sound.map { $0.gain != .off } == true) || abs(player.speed - 1) > 0.01
                let processingTone: SignalTone = dspActive ? .enhanced : .lossless
                let processingBadge = dspActive ? "ENHANCED" : "BYPASSED"
                let overallTone: SignalTone = !streamLossless ? .standard : (dspActive ? .enhanced : .lossless)
                let overallLabel = overallTone == .lossless && sourceHiRes ? "Hi-Res Lossless"
                    : overallTone == .lossless ? "Lossless"
                    : overallTone == .enhanced ? "Enhanced"
                    : converted ? "Converted" : "Standard"

                // Overall path quality summary strip
                let summaryDetail = overallTone == .lossless ? "Direct lossless"
                    : overallTone == .enhanced ? "DSP active"
                    : converted ? "Server stream" : "Direct stream"
                HStack(spacing: 8) {
                    Circle().fill(overallTone.color(colors)).frame(width: 8, height: 8)
                    Text(overallLabel).font(.subheadline.weight(.semibold))
                        .foregroundStyle(overallTone == .standard ? colors.text : overallTone.color(colors))
                    Spacer(minLength: 4)
                    Text(summaryDetail).font(.caption)
                        .foregroundStyle(colors.muted).lineLimit(1)
                }
                .padding(.horizontal, 12).padding(.vertical, 9)
                .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(overallTone.color(colors).opacity(0.35), lineWidth: 1))
                .padding(.bottom, 16)

                // Direction A: Connected vertical signal chain
                SignalStageNode(title: language[.signalFile], tone: sourceTone, badge: sourceBadge, last: false) {
                    Text(sourceText).font(.subheadline).foregroundStyle(colors.muted)
                }
                SignalStageNode(title: stream.map { language.signalValue($0.source) } ?? language[.signalPlayback],
                                tone: deliveryTone, badge: deliveryBadge, last: false) {
                    Text(format.isEmpty ? language[.signalFormat] : format).font(.subheadline).foregroundStyle(colors.muted)
                    if let delivery = stream?.delivery {
                        Text(language[.signalProfile] + " · " + language.signalValue(delivery.profile)).font(.caption).foregroundStyle(colors.muted)
                        Text(language[.signalRequested] + " · " + language.signalValue(delivery.requested)).font(.caption).foregroundStyle(colors.muted)
                        if let response = delivery.response {
                            Text(language[.signalResponse] + " · " + language.signalValue(response)).font(.caption).foregroundStyle(colors.muted)
                        }
                    }
                }
                if let sound {
                    SignalStageNode(title: language[.signalProcessing], tone: processingTone, badge: processingBadge, last: false) {
                        Text(language[.speed] + " · " + speedLabel(player.speed)).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalEqualizer] + " · " + (sound.enabled ? language[.signalEnabled] : language[.signalDisabled])).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalGain] + " · " + language.signalValue(sound.gain.rawValue)).font(.subheadline).foregroundStyle(colors.muted)
                    }
                }
                if let reason = player.smartFadeStatus {
                    SignalStageNode(title: language[.smartFades], tone: .lossless, badge: nil, last: false) {
                        Text(language[reason]).font(.subheadline).foregroundStyle(colors.muted)
                    }
                }
                let output = prefs.equalizer.output
                let outputTitle = output?.name ?? language[.signalOutput]
                SignalStageNode(title: outputTitle, tone: streamLossless ? .lossless : .standard, badge: nil, last: true) {
                    if let output, !output.format.isEmpty {
                        Text(output.format).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalSystem]).font(.caption).foregroundStyle(colors.muted)
                    } else {
                        Text(output?.external == true ? language[.signalAirplay] : language[.signalOutputFormat])
                            .font(.subheadline).foregroundStyle(colors.muted)
                    }
                }

                // Direction C: Quick-jump audio tools strip on iOS
                #if os(iOS)
                if let openSetting {
                    HStack(spacing: 8) {
                        jumpButton(language[.equalizer], topic: .equalizer, open: openSetting)
                        jumpButton(language[.quality], topic: .quality, open: openSetting)
                        jumpButton(language[.fades], topic: .fades, open: openSetting)
                    }
                    .padding(.top, 14)
                }
                #endif
            } else {
                SignalStageNode(title: language[.signalFile], tone: sourceTone, badge: sourceBadge, last: true) {
                    Text(sourceText).font(.subheadline).foregroundStyle(colors.muted)
                }
            }
        }
        .task(id: track.id) {
            if track.id == player.current?.id { player.refreshOutput() }
            source = nil
            let value = try? await session.libraryAudio(track)
            guard !Task.isCancelled else { return }
            // Stream format can differ from the original, especially for a cached transcode.
            let saved = player.downloads?.downloaded(ids: [track.id]).first
            let audio = TrackReport(track, stored: saved).audio
            source = value ?? (audio.isEmpty ? language[.appUnavailable] : audio + " · " + language[.signalMetadata])
        }
    }

    #if os(iOS)
    private func jumpButton(_ label: String, topic: SettingsTopic, open: @escaping (SettingsTopic) -> Void) -> some View {
        Button {
            dismiss?()
            open(topic)
        } label: {
            Text(label).font(.caption.weight(.semibold))
                .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity)
        }.listeningSecondary()
    }
    #endif
}
#endif
