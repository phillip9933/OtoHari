import Foundation
import OtoHariCore
import OtoHariPlayback
import OtoHariHome

/// Download state shown as a circular progress ring or completed checkmark on media cards.
public enum DownloadBadgeStatus: Equatable, Sendable {
    case none
    case downloading(progress: Double)
    case downloaded
}

/// Computes normalized download progress fractions and card statuses from saved/queued tracks.
public enum DownloadProgressCalculator {
    /// Returns a clamped `0.0 ... 1.0` completion fraction for a batch of tracks.
    public static func fraction(
        downloadedCount: Int,
        totalCount: Int,
        activeTrackProgress: Double = 0,
        isDownloading: Bool
    ) -> Double {
        guard totalCount > 0 else { return 0 }
        let completed = max(0, min(downloadedCount, totalCount))
        let partial: Double
        if isDownloading, completed < totalCount, activeTrackProgress.isFinite {
            partial = max(0, min(1, activeTrackProgress))
        } else {
            partial = 0
        }
        return max(0, min(1, (Double(completed) + partial) / Double(totalCount)))
    }

    /// Computes download ring status for an explicit list of tracks.
    public static func status(
        tracks: [Track],
        savedIDs: Set<String>,
        activeTrackID: String?,
        activeProgress: Double,
        isBusy: Bool,
        unfinishedIDs: Set<String> = []
    ) -> DownloadBadgeStatus {
        guard !tracks.isEmpty else { return .none }
        let ids = tracks.map(\.id)
        let savedCount = ids.filter { savedIDs.contains($0) }.count
        if savedCount == ids.count {
            return .downloaded
        }
        let activeMatches = activeTrackID.map { ids.contains($0) } ?? false
        let queuedMatches = ids.contains { unfinishedIDs.contains($0) }
        if isBusy && (activeMatches || queuedMatches) {
            let progress = fraction(
                downloadedCount: savedCount,
                totalCount: ids.count,
                activeTrackProgress: activeMatches ? activeProgress : 0,
                isDownloading: true
            )
            return .downloading(progress: progress)
        }
        return .none
    }

    /// Resolves download ring status for a `Pin` (album, artist, track, or collection).
    public static func status(
        for pin: Pin?,
        tracks: [Track],
        savedTracks: [Track],
        activeTrack: Track?,
        activeProgress: Double,
        isBusy: Bool,
        unfinishedTracks: [Track]
    ) -> DownloadBadgeStatus {
        if !tracks.isEmpty {
            return status(
                tracks: tracks,
                savedIDs: Set(savedTracks.map(\.id)),
                activeTrackID: activeTrack?.id,
                activeProgress: activeProgress,
                isBusy: isBusy,
                unfinishedIDs: Set(unfinishedTracks.map(\.id))
            )
        }
        guard let pin else { return .none }
        let matchingSaved = savedTracks.filter { matches(track: $0, pin: pin) }
        let matchingUnfinished = unfinishedTracks.filter { matches(track: $0, pin: pin) }
        let activeMatches = activeTrack.map { matches(track: $0, pin: pin) } ?? false
        if isBusy && (activeMatches || !matchingUnfinished.isEmpty) {
            var remainingIDs = Set(matchingUnfinished.map(\.id))
            if let activeTrack, activeMatches { remainingIDs.insert(activeTrack.id) }
            let savedIDs = Set(matchingSaved.map(\.id))
            let total = savedIDs.union(remainingIDs).count
            let progress = fraction(
                downloadedCount: savedIDs.count,
                totalCount: max(1, total),
                activeTrackProgress: activeMatches ? activeProgress : 0,
                isDownloading: true
            )
            return .downloading(progress: progress)
        }
        if !matchingSaved.isEmpty && matchingUnfinished.isEmpty {
            return .downloaded
        }
        return .none
    }

    static func matches(track: Track, pin: Pin) -> Bool {
        switch pin.kind {
        case .album:
            return !pin.key.isEmpty && track.albumId == pin.key
        case .artist:
            if !pin.key.isEmpty && (track.artistId == pin.key || track.albumArtistId == pin.key) {
                return true
            }
            let name = pin.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return !name.isEmpty && (track.artistName == name || track.albumArtistName == name)
        case .track:
            return !pin.key.isEmpty && track.id == pin.key
        default:
            return false
        }
    }
}

/// Formats crisp codec pills (`FLAC`, `ALAC`, `24-bit`, `MP3`, etc.) from track metadata.
public enum CodecBadgeFormatter {
    public static let preferenceKey = "otohari.library.codec-badges"

    private static let normalizedNames: [String: String] = [
        "flac": "FLAC",
        "alac": "ALAC",
        "mp3": "MP3",
        "aac": "AAC",
        "m4a": "AAC",
        "opus": "Opus",
        "ogg": "OGG",
        "vorbis": "OGG",
        "wav": "WAV",
        "pcm": "PCM",
        "aiff": "AIFF",
        "ape": "APE",
        "dsd": "DSD",
        "dsf": "DSD",
        "dff": "DSD",
        "wv": "WV",
        "wavpack-lossless": "WV"
    ]

    /// Normalizes a raw codec/container label to a short pill display string.
    public static func normalizeCodec(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        let lower = trimmed.lowercased()
        if let mapped = normalizedNames[lower] { return mapped }
        guard trimmed.count <= 12 else { return nil }
        return trimmed.uppercased()
    }

    /// Formats a pill string from codec, bit depth, and sample rate.
    public static func badge(
        codec: String?,
        bitDepth: Int? = nil,
        sampleRate: Int? = nil,
        compact: Bool = true
    ) -> String? {
        let normalized = normalizeCodec(codec)
        if let bitDepth, bitDepth >= 24 {
            if let normalized {
                return compact ? "\(bitDepth)-bit \(normalized)" : "\(normalized) · \(bitDepth)-bit"
            }
            return "\(bitDepth)-bit"
        }
        if let normalized {
            return normalized
        }
        if let sampleRate, sampleRate > 48_000 {
            return "Hi-Res"
        }
        return nil
    }

    /// Resolves a codec pill for a single track via `TrackReport`.
    public static func badge(for track: Track, compact: Bool = true) -> String? {
        let report = TrackReport(track)
        return badge(codec: report.codec ?? track.format, bitDepth: report.depth, sampleRate: report.sampleRate, compact: compact)
    }

    /// Resolves a unified codec pill for a collection of tracks (album/card/header).
    public static func badge(for tracks: [Track], compact: Bool = true) -> String? {
        guard !tracks.isEmpty else { return nil }
        let reports = tracks.map { TrackReport($0) }
        var codecs: [String] = []
        var maxDepth: Int?
        var maxRate: Int?
        for (index, report) in reports.enumerated() {
            if let norm = normalizeCodec(report.codec ?? tracks[index].format), !codecs.contains(norm) {
                codecs.append(norm)
            }
            if let depth = report.depth {
                maxDepth = max(maxDepth ?? depth, depth)
            }
            if let rate = report.sampleRate {
                maxRate = max(maxRate ?? rate, rate)
            }
        }
        let primaryCodec = codecs.count == 1 ? codecs.first : codecs.first
        return badge(codec: primaryCodec, bitDepth: maxDepth, sampleRate: maxRate, compact: compact)
    }
}

#if os(iOS) || os(tvOS)
import SwiftUI
#if os(iOS)
import UIKit
#endif

/// Subtle circular download progress ring + crisp downloaded checkmark badge.
struct DownloadRingBadge: View {
    @Environment(\.listeningColors) private var uiColors
    let status: DownloadBadgeStatus
    var size: CGFloat = television ? 28 : 20

    private var badgeAccent: Color {
        uiColors.dark ? uiColors.accent : (uiColors.action != uiColors.accent ? uiColors.action : uiColors.onAction)
    }

    var body: some View {
        switch status {
        case .none:
            EmptyView()
        case .downloading(let progress):
            let clamped = max(0.06, min(1.0, progress))
            ZStack {
                Circle()
                    .fill(Color.black.opacity(0.68))
                Circle()
                    .stroke(Color.white.opacity(0.22), lineWidth: television ? 2.8 : 2.2)
                    .padding(television ? 3.5 : 2.5)
                Circle()
                    .trim(from: 0, to: CGFloat(clamped))
                    .stroke(
                        badgeAccent,
                        style: StrokeStyle(lineWidth: television ? 2.8 : 2.2, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
                    .padding(television ? 3.5 : 2.5)
                    .animation(.easeInOut(duration: 0.2), value: clamped)
            }
            .frame(width: size, height: size)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Downloading \(Int((progress * 100).rounded())) percent"))
        case .downloaded:
            ZStack {
                Circle()
                    .fill(Color.black.opacity(0.68))
                Circle()
                    .stroke(badgeAccent.opacity(0.55), lineWidth: 1)
                Image(systemName: "checkmark")
                    .font(.system(size: size * 0.48, weight: .bold))
                    .foregroundStyle(badgeAccent)
            }
            .frame(width: size, height: size)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Downloaded"))
        }
    }
}

/// Observes `SavedMusic` only inside the corner overlay so parent shelves stay lightweight.
struct StoreDownloadRingOverlay: View {
    @ObservedObject var store: SavedMusic
    let pin: Pin?
    var tracks: [Track] = []
    var size: CGFloat = television ? 28 : 20

    var body: some View {
        let status = DownloadProgressCalculator.status(
            for: pin,
            tracks: tracks,
            savedTracks: store.songs.map(\.track),
            activeTrack: store.current,
            activeProgress: store.progress,
            isBusy: store.busy,
            unfinishedTracks: store.unfinished
        )
        DownloadRingBadge(status: status, size: size)
    }
}

/// Crisp, subtle codec pill gated by `@AppStorage("otohari.library.codec-badges")`.
struct CodecBadgePill: View {
    @AppStorage(CodecBadgeFormatter.preferenceKey) private var showCodecBadges = false
    @Environment(\.listeningColors) private var colors
    let tracks: [Track]
    var store: SavedMusic? = nil
    var pin: Pin? = nil
    var compact = true

    var body: some View {
        if showCodecBadges, let label = resolvedLabel {
            Text(label)
                .font(.system(size: television ? 14 : 9.5, weight: .semibold, design: .monospaced))
                .foregroundStyle(colors.muted)
                .padding(.horizontal, television ? 10 : 6)
                .padding(.vertical, television ? 4 : 2)
                .background(colors.phoneRaised, in: Capsule())
                .overlay(Capsule().stroke(colors.line.opacity(0.55), lineWidth: 0.75))
                .lineLimit(1)
                .fixedSize()
                .accessibilityLabel(Text("Audio format \(label)"))
        }
    }

    private var resolvedLabel: String? {
        if !tracks.isEmpty {
            return CodecBadgeFormatter.badge(for: tracks, compact: compact)
        }
        guard let store, let pin else { return nil }
        let matched = store.songs.map(\.track).filter { DownloadProgressCalculator.matches(track: $0, pin: pin) }
        return CodecBadgeFormatter.badge(for: matched, compact: compact)
    }
}

#if os(iOS)
enum PadPresentation {
    @MainActor static var isPad: Bool {
        UIDevice.current.userInterfaceIdiom == .pad
    }
}

extension View {
    /// Presents a popover anchored to this view on iPad, while keeping the standard sheet on iPhone.
    @ViewBuilder func contextualPopoverOrSheet<Content: View>(
        isPresented: Binding<Bool>,
        @ViewBuilder content: @escaping () -> Content
    ) -> some View {
        if PadPresentation.isPad {
            popover(isPresented: isPresented, arrowEdge: .trailing) {
                content()
                    .frame(minWidth: 340, idealWidth: 390, minHeight: 380, idealHeight: 540)
            }
        } else {
            sheet(isPresented: isPresented, content: content)
        }
    }

    /// Presents an item-driven popover anchored to this view on iPad, while keeping the standard sheet on iPhone.
    @ViewBuilder func contextualPopoverOrSheet<Item: Identifiable, Content: View>(
        item: Binding<Item?>,
        @ViewBuilder content: @escaping (Item) -> Content
    ) -> some View {
        if PadPresentation.isPad {
            popover(item: item, arrowEdge: .trailing) { entry in
                content(entry)
                    .frame(minWidth: 340, idealWidth: 390, minHeight: 380, idealHeight: 540)
            }
        } else {
            sheet(item: item, content: content)
        }
    }
}

/// Anchors track actions in a `.popover` beside the tapped button on iPad, keeping iPhone `.sheet` unchanged.
struct PadAnchoredTrackMenuButton<PopoverContent: View>: View {
    let label: String
    var icon: String = "ellipsis_vertical"
    var raised = false
    let track: Track
    let onPhoneTap: () -> Void
    @ViewBuilder let popoverContent: (Track, @escaping () -> Void) -> PopoverContent
    @State private var presentedTrack: Track?

    var body: some View {
        PhoneAlbumButton(label: label, icon: icon, raised: raised) {
            if PadPresentation.isPad {
                presentedTrack = track
            } else {
                onPhoneTap()
            }
        }
        .popover(item: $presentedTrack, arrowEdge: .trailing) { selected in
            popoverContent(selected) { presentedTrack = nil }
                .frame(minWidth: 340, idealWidth: 380, minHeight: 420, idealHeight: 540)
        }
    }
}

/// Keep a single trailing action. On iPad the anchored menu already includes Pin.
struct LibraryPickActions: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let pick: Pick
    @ObservedObject var model: HomeModel
    let player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let onOpen: () -> Void
    let onTrackMore: ((Track) -> Void)?

    var body: some View {
        let candidate = player.downloads == nil ? pick.pin : pick.pin.remembering(pick.tracks)
        if PadPresentation.isPad {
            Menu {
                Button { onOpen() } label: {
                    Label("Open", systemImage: "arrow.right.circle")
                }
                if model.canPin {
                    let pinned = model.layout.contains(candidate)
                    Button { model.toggle(candidate) } label: {
                        Label(
                            language[pinned ? .unpinShort : .pinShort],
                            systemImage: pinned ? "pin.slash" : "pin"
                        )
                    }
                }
                if let song = pick.pin.directTrack {
                    Button { player.enqueue([song], placement: .next, session: session) } label: {
                        Label("Play next", systemImage: "text.insert")
                    }
                    Button { player.enqueue([song], placement: .end, session: session) } label: {
                        Label("Add to queue", systemImage: "text.append")
                    }
                    if let onTrackMore {
                        Button { onTrackMore(song) } label: {
                            Label("More options", systemImage: "ellipsis.circle")
                        }
                    }
                } else if !pick.tracks.isEmpty {
                    Button { player.play(pick.tracks, at: 0, session: session) } label: {
                        Label(language[.play], systemImage: "play.fill")
                    }
                    Button { player.playShuffled(pick.tracks, session: session) } label: {
                        Label(language[.shuffle], systemImage: "shuffle")
                    }
                    Button { player.enqueue(pick.tracks, placement: .next, session: session) } label: {
                        Label("Play next", systemImage: "text.insert")
                    }
                    if let store = player.downloads, !session.offlineOnly {
                        Button { store.save(pick.tracks) } label: {
                            Label("Save offline", systemImage: "arrow.down.circle")
                        }
                    }
                }
            } label: {
                AppGlyph(name: "ellipsis_vertical")
                    .frame(width: 18, height: 18)
                    .foregroundStyle(colors.muted)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("More for " + pick.pin.title))
        } else {
            PhoneLibraryPin(model: model, pin: candidate)
        }
    }
}
#endif
#endif
