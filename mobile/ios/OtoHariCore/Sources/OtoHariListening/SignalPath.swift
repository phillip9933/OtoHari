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
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let track: Track
    let saved: SavedTrack?
    let storageReady: Bool
    @State private var loaded: TrackReport?
    @State private var checking = true
    @State private var plays: Int64?
    @State private var canCurate = false
    @State private var sharedRemoval: SharedRemoval?
    @State private var confirmRemove = false
    @State private var removing = false
    @State private var removedReceipt: RemovalReceipt?
    @State private var removalMessage = ""
    @State private var showCredits = false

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
            Button {
                showCredits = true
            } label: {
                HStack(spacing: 10) {
                    AppGlyph(name: "users_round").frame(width: television ? 24 : 18, height: television ? 24 : 18)
                        .foregroundStyle(colors.accent)
                    Text(language[.songCredits])
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(colors.text)
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(colors.muted)
                        .accessibilityHidden(true)
                }
                .padding(.horizontal, 14)
                .frame(minHeight: 48)
                .contentShape(Rectangle())
                #if os(iOS)
                .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12), role: .control)
                #endif
            }
            #if os(iOS)
            .buttonStyle(.plain)
            #else
            .listeningSecondary()
            #endif
            .padding(.top, 8)
            .sheet(isPresented: $showCredits) {
                TrackCreditsSheet(session: session, track: track, stored: saved?.track)
            }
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
                        sharedRemoval = nil; confirmRemove = true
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
        .alert(sharedRemoval == nil ? "Remove file from DN library?" : "Remove from other people’s libraries?", isPresented: $confirmRemove) {
            Button("Cancel", role: .cancel) {}
            Button(sharedRemoval == nil ? "Move to recycle bin" : "Remove for everyone", role: .destructive) {
                let confirmation = sharedRemoval
                sharedRemoval = nil
                guard !removing else { return }
                removing = true
                removalMessage = ""
                Task {
                    defer { removing = false }
                    do {
                        let receipt = try await session.removeLibraryTrack(track, confirmation: confirmation)
                        removedReceipt = receipt
                        removalMessage = receipt.message
                    } catch let conflict as SharedRemoval {
                        if conflict.canConfirm { sharedRemoval = conflict; confirmRemove = true }
                        else { removalMessage = "Other listeners have this song. Only an administrator can remove it." }
                    } catch {
                        removalMessage = "Couldn’t remove file (it may have changed on DroppedNeedle). Reopen to check."
                    }
                }
            }
        } message: {
            Text((sharedRemoval == nil ? "" : "Other listeners have this music. Removing it also takes it out of their libraries. ") + "Moves “\(track.title)” (\(info.codec ?? track.format ?? "audio")) to DroppedNeedle’s recycle bin for everyone on this server. This is separate from offline downloads on this device, and you can put the file back right after or from DroppedNeedle.")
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
        case .enhanced:
            return colors.statusColors(.warning)?.foreground
                ?? (colors.dark ? Color(red: 0.941, green: 0.706, blue: 0.298) : Color(red: 0.65, green: 0.38, blue: 0.0))
        case .standard: return colors.muted
        }
    }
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
    var interactive: Bool = false
    var onTap: (() -> Void)? = nil
    @ViewBuilder let bodyContent: () -> Body

    @ViewBuilder
    private var rowContent: some View {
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
                    if onTap != nil {
                        Image(systemName: "chevron.right")
                            .font(.system(size: television ? 16 : 11, weight: .semibold))
                            .foregroundStyle(colors.muted.opacity(0.75))
                            .accessibilityHidden(true)
                    }
                }
                bodyContent()
            }
            .padding(.bottom, last ? 2 : (television ? 22 : 14))
        }
        .contentShape(Rectangle())
    }

    var body: some View {
        if let onTap {
            Button(action: onTap) {
                rowContent
            }
            .buttonStyle(.plain)
        } else {
            rowContent
                .accessibilityElement(children: interactive ? .contain : .combine)
                #if os(tvOS)
                .focusable()
                #endif
        }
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
        }
        .padding(television ? 44 : 20)
        .listeningSheetSurface()
        #if os(iOS)
        .presentationDragIndicator(.visible)
        #endif
    }
}

private enum SignalStage: String, Identifiable {
    case file, delivery, processing, smartFades, output
    var id: String { rawValue }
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
    @State private var source: (text: String, fidelity: SignalFidelity)?
    @State private var analysis: TrackAnalysis?
    @State private var selectedStage: SignalStage?
    @State private var showAudioDsp = false
    @State private var pendingOpenAudioDsp = false

    var body: some View {
        let details = analysis?.summary(language) ?? ""
        let sourceText = (source?.text ?? language[.signalChecking]) + (details.isEmpty ? "" : "\n" + details)
        let sourceLossless = source?.fidelity.isLossless == true
        let sourceHiRes = source?.fidelity == .hiRes
        let sourceTone: SignalTone = sourceLossless ? .lossless : .standard
        let sourceBadge: String? = sourceHiRes ? "HI-RES" : (sourceLossless ? "LOSSLESS" : nil)
        let current = track.id == player.current?.id

        let failure = current ? player.playbackFailure : nil
        let stream = current ? (player.streamInfo ?? player.failedAttempt) : nil
        let ready = current && stream != nil && failure == nil
        let format = stream?.format ?? ""
        // “Original after conversion declined” still delivers the original file.
        let converted = stream?.converted == true
        let fidelity = stream?.fidelity ?? .unknown
        let streamLossless = ready && !converted && fidelity.isLossless
        let deliveryTone: SignalTone = streamLossless ? .lossless : .standard
        let deliveryBadge: String? = !ready ? nil : converted ? "CONVERTED"
            : (stream?.local == true ? "LOCAL"
            : (streamLossless && stream?.original == true ? "DIRECT" : nil))
        let sound = current ? player.signalProcessing : nil
        let dspSummary = sound?.signalPathSummary(speed: Double(player.speed))
        let dspActive = dspSummary?.active ?? (abs(player.speed - 1) > 0.01)
        let processingTone: SignalTone = dspActive ? .enhanced : .lossless
        let processingBadge = dspActive ? "ENHANCED" : "BYPASSED"
        let output = prefs.equalizer.output
        let outputTitle = output?.name ?? language[.signalOutput]
        let deliveryTitle = stream.map { language.signalValue($0.source) } ?? language[.signalPlayback]

        VStack(alignment: .leading, spacing: 0) {
            if current {
                let overallTone: SignalTone = !streamLossless ? .standard : (dspActive ? .enhanced : .lossless)
                let overallLabel: String = {
                    if !ready { return language[.signalPlayback] }
                    if converted { return "Converted" }
                    if fidelity == .unknown { return language[.signalPlayback] }
                    if overallTone == .enhanced { return "Enhanced" }
                    if streamLossless { return language[fidelity == .hiRes ? .albumHiRes : .albumLossless] }
                    return "Standard"
                }()
                let summaryDetail: String = {
                    if !ready { return language[failure == nil ? .signalPreparing : .signalFailed] }
                    if converted { return "Server stream" }
                    if fidelity == .unknown { return language[.signalFormat] }
                    if overallTone == .enhanced { return "DSP active" }
                    if stream?.local == true { return language[.pinDeviceOnly] }
                    if stream?.original != true { return language[.signalDN] }
                    return streamLossless ? "Direct lossless" : "Direct stream"
                }()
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
                SignalStageNode(title: language[.signalFile], tone: sourceTone, badge: sourceBadge, last: false,
                                onTap: { selectedStage = .file }) {
                    Text(sourceText).font(.subheadline).foregroundStyle(colors.muted)
                }
                SignalStageNode(title: deliveryTitle, tone: deliveryTone, badge: deliveryBadge, last: false,
                                onTap: { selectedStage = .delivery }) {
                    if let failure {
                        Text(failure).font(.subheadline).foregroundStyle(colors.text)
                    } else {
                        Text(format.isEmpty ? language[.signalFormat] : format).font(.subheadline).foregroundStyle(colors.muted)
                    }
                    if let delivery = stream?.delivery {
                        Text(language[.signalProfile] + " · " + language.signalValue(delivery.profile)).font(.caption).foregroundStyle(colors.muted)
                        Text(language[.signalRequested] + " · " + language.signalValue(delivery.requested)).font(.caption).foregroundStyle(colors.muted)
                        if let response = delivery.response {
                            Text(language[.signalResponse] + " · " + language.signalValue(response)).font(.caption).foregroundStyle(colors.muted)
                        }
                    }
                }
                if let sound {
                    SignalStageNode(title: language[.signalProcessing], tone: processingTone, badge: processingBadge, last: false,
                                    onTap: { selectedStage = .processing }) {
                        Text(language[.speed] + " · " + speedLabel(player.speed)).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalEqualizer] + " · " + (sound.parametric != nil ? language[.peakTitle] : sound.hasActiveEqualizer ? language[.signalEnabled] : language[.signalDisabled])).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalGain] + " · " + language.signalValue(sound.gain.rawValue)).font(.subheadline).foregroundStyle(colors.muted)
                        if let extraStages = dspSummary?.activeStages.filter({ $0.id != "speed" && $0.id != "equalizer" && $0.id != "gain" }) {
                            ForEach(extraStages, id: \.id) { stage in
                                Text("\(stage.name) · \(stage.value)")
                                    .font(.subheadline)
                                    .foregroundStyle(colors.muted)
                            }
                        }
                    }
                }
                if let reason = player.smartFadeStatus {
                    let summary = player.smartFadeSummary
                    let fadeTone: SignalTone = {
                        switch summary?.kind {
                        case .beatMatch, .smoothOverlap, .silenceTrim: return .lossless
                        case .checking, .waiting: return .enhanced
                        default: return .standard
                        }
                    }()
                    let fadeBadge: String? = {
                        guard let summary else { return nil }
                        switch summary.kind {
                        case .beatMatch: return "BEAT"
                        case .smoothOverlap: return SmartFadeSummary.formatMs(summary.overlapMs).uppercased()
                        case .silenceTrim: return "SPLICE"
                        case .noMatch: return "CLEAN CUT"
                        case .excluded: return "PRESERVED"
                        case .failed: return "SKIPPED"
                        case .checking: return "SCANNING"
                        case .waiting: return nil
                        }
                    }()
                    SignalStageNode(title: language[.smartFades], tone: fadeTone, badge: fadeBadge, last: false,
                                    onTap: { selectedStage = .smartFades }) {
                        Text(language[reason]).font(.subheadline).foregroundStyle(colors.muted)
                        if let summary {
                            Text(summary.headline)
                                .font(.subheadline.weight(summary.hasPlan ? .semibold : .medium))
                                .foregroundStyle(summary.hasPlan ? colors.accent : colors.text)
                            if !summary.toTitle.isEmpty {
                                Text("\(language[.fadePlanNext]) · \(summary.toTitle)")
                                    .font(.caption)
                                    .foregroundStyle(colors.muted)
                                    .lineLimit(1)
                            }
                        }
                    }
                }
                SignalStageNode(title: outputTitle, tone: streamLossless ? .lossless : .standard, badge: nil, last: true,
                                onTap: { selectedStage = .output }) {
                    if let output, !output.format.isEmpty {
                        Text(output.format).font(.subheadline).foregroundStyle(colors.muted)
                        Text(language[.signalSystem]).font(.caption).foregroundStyle(colors.muted)
                    } else {
                        Text(output?.external == true ? language[.signalAirplay] : language[.signalOutputFormat])
                            .font(.subheadline).foregroundStyle(colors.muted)
                    }
                }
            } else {
                SignalStageNode(title: language[.signalFile], tone: sourceTone, badge: sourceBadge, last: true,
                                onTap: { selectedStage = .file }) {
                    Text(sourceText).font(.subheadline).foregroundStyle(colors.muted)
                }
            }
        }
        .task(id: track.id) {
            if track.id == player.current?.id { player.refreshOutput() }
            source = nil
            analysis = nil
            let report = try? await session.trackReport(track)
            guard !Task.isCancelled else { return }
            if let report, !report.audio.isEmpty {
                source = (report.audio, report.fidelity)
            } else {
                let saved = player.downloads?.downloaded(ids: [track.id]).first
                let metadata = TrackReport(track, stored: saved)
                let text = metadata.audio.isEmpty ? language[.appUnavailable] : metadata.audio + " · " + language[.signalMetadata]
                source = (text, metadata.fidelity)
            }
            guard !session.offlineOnly else { return }
            let measurements = try? await session.audioAnalysis(track.id)
            if !Task.isCancelled { analysis = measurements }
        }
        .onChange(of: track.id) { _ in selectedStage = nil }
        .sheet(item: $selectedStage, onDismiss: {
            if pendingOpenAudioDsp {
                pendingOpenAudioDsp = false
                showAudioDsp = true
            }
        }) { stage in
            Group {
                if stage == .smartFades {
                    let summary = player.smartFadeSummary ?? SmartFadeSummary(
                        kind: .waiting,
                        fromTitle: track.title,
                        fromArtist: track.artistName,
                        toTitle: "",
                        toArtist: "",
                        limitMs: player.preferences.smartFade,
                        detail: player.smartFadeStatus.map { language[$0] } ?? "Smart Fade status is updating.",
                        criteria: player.smartFadeStatus.map { language[$0] } ?? "Smart Fade status is updating."
                    )
                    SmartFadePlanSheet(
                        summary: summary,
                        openSettings: openSetting.map { open in
                            {
                                selectedStage = nil
                                dismiss?()
                                open(.fades)
                            }
                        }
                    )
                } else {
                    SignalStageDetailSheet(
                        stage: stage,
                        track: track,
                        sourceText: sourceText,
                        sourceTone: sourceTone,
                        sourceBadge: sourceBadge,
                        deliveryTitle: deliveryTitle,
                        deliveryTone: deliveryTone,
                        deliveryBadge: deliveryBadge,
                        stream: stream,
                        failure: failure,
                        converted: converted,
                        sound: sound,
                        dspSummary: dspSummary,
                        dspActive: dspActive,
                        processingTone: processingTone,
                        processingBadge: processingBadge,
                        speed: player.speed,
                        output: output,
                        streamLossless: streamLossless,
                        openAudioDsp: {
                            pendingOpenAudioDsp = true
                            selectedStage = nil
                        }
                    )
                }
            }
            #if os(iOS)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            #endif
        }
        .adaptiveSheet(isPresented: $showAudioDsp) {
            AudioDspSettingsScreen(player: player, prefs: prefs)
        }
    }
}

private struct SignalStageDetailSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    let stage: SignalStage
    let track: Track
    let sourceText: String
    let sourceTone: SignalTone
    let sourceBadge: String?
    let deliveryTitle: String
    let deliveryTone: SignalTone
    let deliveryBadge: String?
    let stream: StreamInfo?
    let failure: String?
    let converted: Bool
    let sound: SoundSettings?
    let dspSummary: SignalPathDSPSummary?
    let dspActive: Bool
    let processingTone: SignalTone
    let processingBadge: String
    let speed: Float
    let output: OutputDevice?
    let streamLossless: Bool
    var openAudioDsp: (() -> Void)? = nil

    private var title: String {
        switch stage {
        case .file: return language[.signalFile]
        case .delivery: return deliveryTitle
        case .processing: return language[.signalProcessing]
        case .smartFades: return language[.smartFades]
        case .output: return output?.name ?? language[.signalOutput]
        }
    }

    private var badge: String? {
        switch stage {
        case .file: return sourceBadge
        case .delivery: return deliveryBadge
        case .processing: return processingBadge
        case .smartFades: return nil
        case .output: return output?.external == true ? "EXTERNAL" : (streamLossless ? "LOSSLESS" : nil)
        }
    }

    private var tone: SignalTone {
        switch stage {
        case .file: return sourceTone
        case .delivery: return deliveryTone
        case .processing: return processingTone
        case .smartFades: return .standard
        case .output: return streamLossless ? .lossless : .standard
        }
    }

    private var explanation: String {
        switch stage {
        case .file:
            return "The master file stored in your DroppedNeedle library before any streaming conversion, DSP, or hardware output resampling."
        case .delivery:
            if let failure {
                return "Playback ran into an issue loading this stream: \(failure)"
            }
            if converted {
                return "DroppedNeedle is transcoding the library file in real time to match your active streaming quality setting."
            }
            if stream?.local == true {
                return "Audio is read directly from a local copy stored on this device without streaming over the network."
            }
            if stream == nil { return language[.signalPreparing] }
            if streamLossless && stream?.original == true {
                return "Streaming the original lossless file directly from DroppedNeedle with no server-side transcoding."
            }
            return "Streaming directly from DroppedNeedle using the active playback source."
        case .processing:
            if dspActive {
                let activeNames = dspSummary?.activeStages.map(\.name).joined(separator: ", ")
                if let activeNames, !activeNames.isEmpty {
                    return "Client-side audio processing is active (\(activeNames)) before the decoded signal reaches the output device."
                }
                return "Client-side audio processing is active. Speed, Equalizer, or ReplayGain adjusts the decoded signal before it reaches the output device."
            }
            return "All client-side DSP (speed at 1.0×, Equalizer off, ReplayGain off, crossfeed/mono/balance neutral) is bypassed so the decoded audio passes through untouched."
        case .smartFades:
            return "Analyzes the outgoing outro and incoming intro to plan silence trimming, smooth crossfades, or beat-matched overlaps."
        case .output:
            if output?.external == true {
                return "Audio is routed to an external AirPlay or receiver output. Smart Fades and local equalizer adjustments may be bypassed for external playback."
            }
            return "The active system audio route (device speaker, wired headphones, USB DAC, or Bluetooth). iOS/tvOS handles final hardware buffering and rate matching."
        }
    }

    @ViewBuilder
    private func detailRow(_ label: String, _ value: String) -> some View {
        HStack(spacing: 8) {
            Text(label).font(.subheadline).foregroundStyle(colors.muted)
            Spacer(minLength: 8)
            Text(value).font(.subheadline.weight(.medium)).foregroundStyle(colors.text)
                .multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 18 : 14) {
            HStack(spacing: 8) {
                Text(title).font(.title3.bold()).foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                if let badge { SignalPill(label: badge, tone: tone) }
                Spacer(minLength: 0)
                #if os(iOS)
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                #else
                Button(language[.close]) { dismiss() }
                #endif
            }

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text(explanation)
                        .font(.subheadline)
                        .foregroundStyle(colors.text)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                        .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(tone.color(colors).opacity(0.32), lineWidth: 1))

                    VStack(spacing: 2) {
                        switch stage {
                        case .file:
                            detailRow("Track", track.title)
                            if !track.artistName.isEmpty { detailRow("Artist", track.artistName) }
                            detailRow("Source format", sourceText)
                        case .delivery:
                            detailRow("Transport", deliveryTitle)
                            if let failure {
                                detailRow("Status", failure)
                            } else {
                                let format = stream?.format ?? ""
                                detailRow("Stream format", format.isEmpty ? language[.signalFormat] : format)
                            }
                            if let delivery = stream?.delivery {
                                detailRow(language[.signalProfile], language.signalValue(delivery.profile))
                                detailRow(language[.signalRequested], language.signalValue(delivery.requested))
                                if let response = delivery.response {
                                    detailRow(language[.signalResponse], language.signalValue(response))
                                }
                            }
                        case .processing:
                            detailRow(language[.speed], speedLabel(speed))
                            if let sound {
                                detailRow(language[.signalEqualizer], sound.parametric != nil ? language[.peakTitle] : sound.hasActiveEqualizer ? language[.signalEnabled] : language[.signalDisabled])
                                detailRow(language[.signalGain], language.signalValue(sound.gain.rawValue))
                                if let stages = dspSummary?.stages {
                                    ForEach(stages.filter { $0.id != "speed" && $0.id != "equalizer" && $0.id != "gain" }, id: \.id) { stage in
                                        detailRow(stage.name, stage.value)
                                    }
                                }
                            }
                            detailRow("Status", dspActive ? "Active DSP" : "Bit-untouched bypass")
                            if let openAudioDsp {
                                Button("Audio processing (DSP)") { openAudioDsp() }
                                    .listeningSecondary()
                                    .frame(maxWidth: .infinity)
                                    .padding(.top, 8)
                            }
                        case .smartFades:
                            EmptyView()
                        case .output:
                            detailRow("Device", output?.name ?? language[.signalOutput])
                            if let output, !output.format.isEmpty {
                                detailRow("Hardware format", output.format)
                                detailRow("Route", language[.signalSystem])
                            } else {
                                detailRow("Route", output?.external == true ? language[.signalAirplay] : language[.signalOutputFormat])
                            }
                        }
                    }
                }
                .padding(.vertical, 4)
            }
        }
        .padding(television ? 44 : 20)
        .listeningSheetSurface()
    }
}

private struct SmartFadePlanSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let summary: SmartFadeSummary
    let openSettings: (() -> Void)?

    private var tone: SignalTone {
        switch summary.kind {
        case .beatMatch, .smoothOverlap, .silenceTrim: return .lossless
        case .checking, .waiting: return .enhanced
        default: return .standard
        }
    }

    private var modeLabel: String {
        switch summary.kind {
        case .beatMatch: return language[.fadeModeBeat]
        case .smoothOverlap: return language[.fadeModeOverlap]
        case .silenceTrim: return language[.fadeModeSplice]
        case .noMatch: return language[.fadeModeClean]
        case .waiting: return language[.fadeModeWaiting]
        case .checking: return language[.fadeModeScanning]
        case .excluded: return language[.fadeModePreserved]
        case .failed: return language[.fadeModeFallback]
        }
    }

    private var pillLabel: String {
        switch summary.kind {
        case .beatMatch: return "BEAT MATCH"
        case .smoothOverlap: return "OVERLAP"
        case .silenceTrim: return "SILENCE TRIM"
        case .noMatch: return "CLEAN CUT"
        case .waiting: return "WAITING"
        case .checking: return "SCANNING"
        case .excluded: return "PRESERVED"
        case .failed: return "SKIPPED"
        }
    }

    private var skyColor: Color {
        colors.statusColors(.info)?.foreground
            ?? (colors.dark ? Color(red: 0.420, green: 0.796, blue: 1.0) : Color(red: 0.0, green: 0.38, blue: 0.66))
    }

    private var amberColor: Color {
        colors.statusColors(.warning)?.foreground
            ?? (colors.dark ? Color(red: 0.941, green: 0.706, blue: 0.298) : Color(red: 0.65, green: 0.38, blue: 0.0))
    }

    private func formatExactMs(_ ms: Int) -> String {
        if ms < 1000 { return "\(ms) ms" }
        return "\(SmartFadeSummary.formatMs(ms)) (\(ms) ms)"
    }

    @ViewBuilder
    private func metricRow(_ label: String, _ value: String) -> some View {
        HStack(spacing: 8) {
            Text(label).font(.subheadline).foregroundStyle(colors.muted)
            Spacer(minLength: 8)
            Text(value).font(.subheadline.weight(.medium)).foregroundStyle(colors.text)
                .multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 18 : 14) {
            HStack(spacing: 8) {
                Text(language[.fadePlanTitle]).font(.title3.bold()).foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                SignalPill(label: pillLabel, tone: tone)
                Spacer(minLength: 0)
                #if os(iOS)
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                #else
                Button(language[.close]) { dismiss() }
                #endif
            }

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    // Outgoing -> Incoming track pair card
                    if !summary.toTitle.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack(spacing: 8) {
                                Circle().fill(colors.accent).frame(width: 8, height: 8)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(language[.fadePlanOutgoing].uppercased())
                                        .font(.system(size: 9, weight: .semibold, design: .monospaced))
                                        .foregroundStyle(colors.muted)
                                    Text(summary.fromTitle).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                                    if !summary.fromArtist.isEmpty {
                                        Text(summary.fromArtist).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 0)
                            }
                            Divider().overlay(colors.line)
                            HStack(spacing: 8) {
                                Circle().fill(skyColor).frame(width: 8, height: 8)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(language[.fadePlanIncoming].uppercased())
                                        .font(.system(size: 9, weight: .semibold, design: .monospaced))
                                        .foregroundStyle(colors.muted)
                                    Text(summary.toTitle).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                                    if !summary.toArtist.isEmpty {
                                        Text(summary.toArtist).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 0)
                            }
                        }
                        .padding(12)
                        .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line, lineWidth: 1))
                    }

                    if !summary.tailBins.isEmpty && !summary.headBins.isEmpty {
                        SmartFadeWaveformPlot(summary: summary, skyColor: skyColor, amberColor: amberColor)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        Text(summary.headline)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(summary.hasPlan ? colors.accent : colors.text)
                        Text(summary.explanation)
                            .font(.caption)
                            .foregroundStyle(colors.muted)
                        if let criteria = summary.criteria, !criteria.isEmpty, criteria != summary.explanation {
                            Divider().overlay(colors.line).padding(.vertical, 2)
                            Text(summary.hasPlan || summary.kind == .noMatch ? "DECISION CRITERIA" : "DIAGNOSTIC")
                                .font(.system(size: 9, weight: .semibold, design: .monospaced))
                                .foregroundStyle(colors.muted)
                            Text(criteria)
                                .font(.caption)
                                .foregroundStyle(colors.text)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(12)
                    .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(tone.color(colors).opacity(0.32), lineWidth: 1))

                    VStack(spacing: 2) {
                        metricRow(language[.fadePlanMode], modeLabel)
                        if summary.hasPlan || summary.kind == .noMatch {
                            metricRow(language[.fadePlanOverlap],
                                      summary.overlapMs > 0 ? formatExactMs(summary.overlapMs) : "0 ms (gapless)")
                            metricRow(language[.fadePlanTailTrim], formatExactMs(summary.tailSilenceMs))
                            metricRow(language[.fadePlanHeadTrim], formatExactMs(summary.headSilenceMs))
                        } else {
                            if summary.overlapMs > 0 {
                                metricRow(language[.fadePlanOverlap], formatExactMs(summary.overlapMs))
                            }
                            if summary.tailSilenceMs > 0 {
                                metricRow(language[.fadePlanTailTrim], formatExactMs(summary.tailSilenceMs))
                            }
                            if summary.headSilenceMs > 0 {
                                metricRow(language[.fadePlanHeadTrim], formatExactMs(summary.headSilenceMs))
                            }
                        }
                        if summary.tailSoftMs > 0 || summary.headSoftMs > 0 {
                            let tailPart = summary.tailSoftMs > 0 ? formatExactMs(summary.tailSoftMs) : "0 ms"
                            let headPart = summary.headSoftMs > 0 ? formatExactMs(summary.headSoftMs) : "0 ms"
                            metricRow(language[.fadePlanSoftEdges], "\(tailPart) / \(headPart)")
                        }
                        if summary.hasPlan && (summary.fadeOutMs > 0 || summary.fadeInMs > 0) {
                            metricRow(language[.fadePlanRamps],
                                      "\(formatExactMs(summary.fadeOutMs)) / \(formatExactMs(summary.fadeInMs))")
                        }
                        metricRow(language[.fadePlanCap], formatExactMs(summary.limitMs))
                        if summary.tailGainDb != nil || summary.headGainDb != nil {
                            let outDb = summary.tailGainDb.map { String(format: "%+.1f dB", $0) } ?? "—"
                            let inDb = summary.headGainDb.map { String(format: "%+.1f dB", $0) } ?? "—"
                            metricRow(language[.fadePlanReplayGain], "\(outDb) → \(inDb)")
                        }
                    }

                    if let openSettings {
                        Button(language[.fadePlanSettings]) { openSettings() }
                            .listeningSecondary()
                            .frame(maxWidth: .infinity)
                    }
                }
                .padding(.vertical, 4)
            }
        }
        .padding(television ? 44 : 20)
        .listeningSheetSurface()
    }
}

private struct SmartFadeWaveformPlot: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let summary: SmartFadeSummary
    let skyColor: Color
    let amberColor: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(language[.fadePlanEnvelope].uppercased())
                    .font(.system(size: 9, weight: .semibold, design: .monospaced))
                    .foregroundStyle(colors.muted)
                Spacer(minLength: 4)
                Text(summary.overlapMs > 0 ? SmartFadeSummary.formatMs(summary.overlapMs) : language[.fadePlanGapless])
                    .font(.system(size: 10, weight: .semibold, design: .monospaced))
                    .foregroundStyle(summary.overlapMs > 0 ? amberColor : colors.muted)
            }
            Canvas { context, size in
                let binMs = max(50, summary.binMs)
                let tailLenMs = summary.tailBins.count * binMs
                let headLenMs = summary.headBins.count * binMs
                let tailEndMs = max(0, tailLenMs - summary.tailSilenceMs)
                let overlapStartMs = max(0, tailEndMs - summary.overlapMs)
                let headOriginMs = overlapStartMs - summary.headSilenceMs
                let minMs = min(0, headOriginMs)
                let maxMs = max(tailLenMs, headOriginMs + headLenMs)
                let totalMs = CGFloat(max(1000, maxMs - minMs))

                func xAt(_ ms: Int) -> CGFloat {
                    (CGFloat(ms - minMs) / totalMs) * size.width
                }

                let midY = size.height / 2
                let laneHeight = midY - 6
                let trimColor = colors.muted.opacity(0.28)
                let overlapLeft = xAt(overlapStartMs)
                let overlapRight = xAt(tailEndMs)

                if summary.overlapMs > 0 && overlapRight > overlapLeft {
                    let band = CGRect(x: overlapLeft, y: 0, width: overlapRight - overlapLeft, height: size.height)
                    context.fill(Path(roundedRect: band, cornerRadius: 4), with: .color(amberColor.opacity(0.16)))
                    var leftLine = Path()
                    leftLine.move(to: CGPoint(x: overlapLeft, y: 0))
                    leftLine.addLine(to: CGPoint(x: overlapLeft, y: size.height))
                    context.stroke(leftLine, with: .color(amberColor.opacity(0.7)), lineWidth: 1)
                    var rightLine = Path()
                    rightLine.move(to: CGPoint(x: overlapRight, y: 0))
                    rightLine.addLine(to: CGPoint(x: overlapRight, y: size.height))
                    context.stroke(rightLine, with: .color(amberColor.opacity(0.7)), lineWidth: 1)
                } else {
                    var cutLine = Path()
                    cutLine.move(to: CGPoint(x: overlapLeft, y: 0))
                    cutLine.addLine(to: CGPoint(x: overlapLeft, y: size.height))
                    context.stroke(cutLine, with: .color(amberColor.opacity(0.7)), lineWidth: 1)
                }

                var divider = Path()
                divider.move(to: CGPoint(x: 0, y: midY))
                divider.addLine(to: CGPoint(x: size.width, y: midY))
                context.stroke(divider, with: .color(colors.line), lineWidth: 1)

                let rawBarW = (CGFloat(binMs) / totalMs) * size.width
                let barW = max(1.5, rawBarW * 0.72)

                for (i, amp) in summary.tailBins.enumerated() {
                    let binStart = i * binMs
                    let x = xAt(binStart)
                    let trimmed = binStart >= tailEndMs
                    let h = max(2, CGFloat(min(1, max(0.05, amp))) * laneHeight)
                    let rect = CGRect(x: x, y: midY - 2 - h, width: barW, height: h)
                    let color = trimmed ? trimColor : colors.accent.opacity(binStart >= overlapStartMs ? 0.9 : 0.75)
                    context.fill(Path(roundedRect: rect, cornerRadius: barW / 2), with: .color(color))
                }

                for (i, amp) in summary.headBins.enumerated() {
                    let binStart = headOriginMs + i * binMs
                    let x = xAt(binStart)
                    let skipped = i * binMs < summary.headSilenceMs
                    let h = max(2, CGFloat(min(1, max(0.05, amp))) * laneHeight)
                    let rect = CGRect(x: x, y: midY + 2, width: barW, height: h)
                    let color = skipped ? trimColor : skyColor.opacity(binStart <= tailEndMs ? 0.9 : 0.75)
                    context.fill(Path(roundedRect: rect, cornerRadius: barW / 2), with: .color(color))
                }

                if summary.overlapMs > 0 {
                    let outFadeStart = max(overlapStartMs, tailEndMs - summary.fadeOutMs)
                    var outPath = Path()
                    outPath.move(to: CGPoint(x: xAt(overlapStartMs), y: 4))
                    outPath.addLine(to: CGPoint(x: xAt(outFadeStart), y: 4))
                    let steps = 16
                    for s in 1...steps {
                        let u = Double(s) / Double(steps)
                        let smooth = u * u * (3 - 2 * u)
                        let gain = cos(smooth * .pi / 2)
                        let px = xAt(outFadeStart + Int(u * Double(tailEndMs - outFadeStart)))
                        let py = (midY - 2) - CGFloat(gain) * (laneHeight - 2)
                        outPath.addLine(to: CGPoint(x: px, y: py))
                    }
                    context.stroke(outPath, with: .color(colors.accent), lineWidth: 1.6)

                    let inFadeEnd = min(tailEndMs, overlapStartMs + summary.fadeInMs)
                    var inPath = Path()
                    inPath.move(to: CGPoint(x: xAt(overlapStartMs), y: midY + 2))
                    for s in 1...steps {
                        let u = Double(s) / Double(steps)
                        let smooth = u * u * (3 - 2 * u)
                        let gain = sin(smooth * .pi / 2)
                        let px = xAt(overlapStartMs + Int(u * Double(inFadeEnd - overlapStartMs)))
                        let py = (midY + 2) + CGFloat(gain) * (laneHeight - 2)
                        inPath.addLine(to: CGPoint(x: px, y: py))
                    }
                    inPath.addLine(to: CGPoint(x: xAt(tailEndMs), y: midY + laneHeight))
                    context.stroke(inPath, with: .color(skyColor), lineWidth: 1.6)
                }
            }
            .frame(height: 104)

            HStack(spacing: 12) {
                HStack(spacing: 4) {
                    Circle().fill(colors.accent).frame(width: 7, height: 7)
                    Text(language[.fadePlanOutgoing]).font(.caption2).foregroundStyle(colors.muted)
                }
                HStack(spacing: 4) {
                    Circle().fill(skyColor).frame(width: 7, height: 7)
                    Text(language[.fadePlanIncoming]).font(.caption2).foregroundStyle(colors.muted)
                }
                if summary.tailSilenceMs > 0 || summary.headSilenceMs > 0 {
                    HStack(spacing: 4) {
                        Circle().fill(colors.muted.opacity(0.35)).frame(width: 7, height: 7)
                        Text(language[.fadePlanTrimmed]).font(.caption2).foregroundStyle(colors.muted)
                    }
                }
            }
        }
        .padding(10)
        .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line, lineWidth: 1))
    }
}
#endif
