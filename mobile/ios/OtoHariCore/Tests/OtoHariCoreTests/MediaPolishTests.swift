import XCTest
import Foundation
@testable import OtoHariCore
@testable import OtoHariPlayback
@testable import OtoHariListening

final class MediaPolishTests: XCTestCase {
    func testCodecBadgeFormattingNormalizesCodecsAndBitDepth() {
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "flac"), "FLAC")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "  alac "), "ALAC")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "mp3"), "MP3")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "m4a"), "AAC")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "opus"), "Opus")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "flac", bitDepth: 24, compact: true), "24-bit FLAC")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: "flac", bitDepth: 24, compact: false), "FLAC · 24-bit")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: nil, bitDepth: 24), "24-bit")
        XCTAssertEqual(CodecBadgeFormatter.badge(codec: nil, bitDepth: nil, sampleRate: 96_000), "Hi-Res")
        XCTAssertNil(CodecBadgeFormatter.badge(codec: nil, bitDepth: 16, sampleRate: 44_100))
        XCTAssertNil(CodecBadgeFormatter.badge(codec: "   "))
    }

    func testCodecBadgeFromTracksUsesTrackReportMetadata() {
        var hiResFlac = Track(id: "t1", title: "One", artistName: "Artist", albumId: "a1", albumTitle: "Album")
        hiResFlac.format = "flac"
        hiResFlac.sourceAudio = SourceAudio(rate: 96_000, depth: 24, bitrate: nil, channels: 2, bytes: 32_000_000)

        var standardMp3 = Track(id: "t2", title: "Two", artistName: "Artist", albumId: "a2", albumTitle: "Album 2")
        standardMp3.format = "mp3"
        standardMp3.sourceAudio = SourceAudio(rate: 44_100, depth: nil, bitrate: 320, channels: 2, bytes: 8_000_000)

        XCTAssertEqual(CodecBadgeFormatter.badge(for: hiResFlac, compact: true), "24-bit FLAC")
        XCTAssertEqual(CodecBadgeFormatter.badge(for: [hiResFlac], compact: false), "FLAC · 24-bit")
        XCTAssertEqual(CodecBadgeFormatter.badge(for: [standardMp3], compact: true), "MP3")
        XCTAssertNil(CodecBadgeFormatter.badge(for: [], compact: true))
    }

    func testDownloadProgressFractionClampsAndCombinesActiveProgress() {
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 0, totalCount: 0, activeTrackProgress: 0.5, isDownloading: true), 0, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 0, totalCount: 4, activeTrackProgress: 0.5, isDownloading: true), 0.125, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 2, totalCount: 4, activeTrackProgress: 0.5, isDownloading: true), 0.625, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 4, totalCount: 4, activeTrackProgress: 0.5, isDownloading: true), 1.0, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 1, totalCount: 2, activeTrackProgress: .nan, isDownloading: true), 0.5, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: -3, totalCount: 2, activeTrackProgress: 2.0, isDownloading: true), 0.5, accuracy: 1e-9)
        XCTAssertEqual(DownloadProgressCalculator.fraction(downloadedCount: 2, totalCount: 4, activeTrackProgress: 0.8, isDownloading: false), 0.5, accuracy: 1e-9)
    }

    func testDownloadProgressStatusForTracksAndPins() {
        let t1 = Track(id: "t1", title: "One", artistName: "Artist A", albumId: "alb1", albumTitle: "Album 1")
        let t2 = Track(id: "t2", title: "Two", artistName: "Artist A", albumId: "alb1", albumTitle: "Album 1")
        let t3 = Track(id: "t3", title: "Three", artistName: "Artist B", albumId: "alb2", albumTitle: "Album 2")

        XCTAssertEqual(
            DownloadProgressCalculator.status(tracks: [t1, t2], savedIDs: [], activeTrackID: nil, activeProgress: 0, isBusy: false),
            .none
        )
        XCTAssertEqual(
            DownloadProgressCalculator.status(tracks: [t1, t2], savedIDs: ["t1"], activeTrackID: "t2", activeProgress: 0.5, isBusy: true),
            .downloading(progress: 0.75)
        )
        XCTAssertEqual(
            DownloadProgressCalculator.status(tracks: [t1, t2], savedIDs: ["t1", "t2"], activeTrackID: nil, activeProgress: 0, isBusy: false),
            .downloaded
        )

        let albumPin = Pin(.album, "alb1", "Album 1", "Artist A")
        XCTAssertEqual(
            DownloadProgressCalculator.status(
                for: albumPin,
                tracks: [],
                savedTracks: [t1],
                activeTrack: t2,
                activeProgress: 0.5,
                isBusy: true,
                unfinishedTracks: [t2]
            ),
            .downloading(progress: 0.75)
        )
        XCTAssertEqual(
            DownloadProgressCalculator.status(
                for: albumPin,
                tracks: [],
                savedTracks: [t1, t2],
                activeTrack: nil,
                activeProgress: 0,
                isBusy: false,
                unfinishedTracks: []
            ),
            .downloaded
        )

        let artistPin = Pin(.artist, "artA", "Artist A", "")
        XCTAssertEqual(
            DownloadProgressCalculator.status(
                for: artistPin,
                tracks: [],
                savedTracks: [t1, t3],
                activeTrack: t2,
                activeProgress: 0.25,
                isBusy: true,
                unfinishedTracks: [t2]
            ),
            .downloading(progress: 0.625)
        )
    }

    func testFreshInstallPlaybackCacheDefaultPreservesLegacyBackwardCompatibility() throws {
        // Default init and legacy JSON decode must stay opted-out at 512 MiB for existing tests/migrations.
        let legacyDefault = DownloadPolicy()
        XCTAssertFalse(legacyDefault.cachePlayback)
        XCTAssertEqual(legacyDefault.cacheMiB, 512)
        XCTAssertEqual(legacyDefault.cacheBytes, 512 * 1_048_576)

        let decodedLegacy = try JSONDecoder().decode(
            DownloadPolicy.self,
            from: Data(#"{"sources":[],"unmetered":true,"limitMiB":128}"#.utf8)
        )
        XCTAssertFalse(decodedLegacy.cachePlayback)
        XCTAssertEqual(decodedLegacy.cacheMiB, 512)

        // Fresh install default enables 2 GiB playback cache and round-trips cleanly.
        let fresh = DownloadPolicy.freshInstallDefault
        XCTAssertTrue(fresh.cachePlayback)
        XCTAssertEqual(fresh.cacheMiB, 2048)
        XCTAssertEqual(fresh.cacheBytes, 2048 * 1_048_576)
        XCTAssertTrue(fresh.valid)
        XCTAssertEqual(try JSONDecoder().decode(DownloadPolicy.self, from: JSONEncoder().encode(fresh)), fresh)
    }

    #if canImport(Combine) && canImport(CryptoKit) && canImport(Network)
    @MainActor
    func testSavedMusicApplies2GiBCacheDefaultOnlyOnFreshInstall() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("MediaPolish-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }

        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari-phone", fetch: { _, _ in
            throw URLError(.notConnectedToInternet)
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "token", device: "Phone")
        session.policy.offlineOnly = true
        let prefs = PlaybackPreferences()

        // 1. Fresh install (no collections.json on disk) gets 2 GiB playback cache enabled.
        let freshDir = root.appendingPathComponent("fresh")
        let freshStore = try XCTUnwrap(SavedMusic(session: session, network: prefs, directory: freshDir, inUse: { [] }, queued: { [] }))
        await freshStore.awaitInitialScan()
        XCTAssertEqual(freshStore.index?.policy.cachePlayback, true)
        XCTAssertEqual(freshStore.index?.policy.cacheMiB, 2048)

        // 2. Existing saved collections.json keeps its persisted policy untouched.
        let existingDir = root.appendingPathComponent("existing")
        let disk = OfflineLibrary(directory: existingDir)
        var legacyIndex = DownloadIndex()
        legacyIndex.policy.cachePlayback = false
        legacyIndex.policy.cacheMiB = 512
        try await disk.saveIndex(legacyIndex)

        let existingStore = try XCTUnwrap(SavedMusic(session: session, network: prefs, directory: existingDir, inUse: { [] }, queued: { [] }))
        await existingStore.awaitInitialScan()
        XCTAssertEqual(existingStore.index?.policy.cachePlayback, false)
        XCTAssertEqual(existingStore.index?.policy.cacheMiB, 512)
    }
    #endif
}
