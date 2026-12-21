import Foundation

private let ambientReleaseBase = "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/"
private let smoothReleaseBase = "https://github.com/phillip9933/OtoHari/releases/download/android-v2.0.0-beta.16/"

public enum AmbientScene: String, CaseIterable, Hashable, Sendable {
    case hearthRoom = "hearth_room"
    case winter = "winter"
    case hearthRoom60 = "hearth_room_60"
    case winter60 = "winter_60"

    public var smooth: Bool { self == .hearthRoom60 || self == .winter60 }
    // The 60 fps loops are already encoded at their intended speed.
    public var playbackRate: Float { smooth ? 1 : 0.5 }

    public var title: String {
        switch self {
        case .hearthRoom: return "Hearth Room"
        case .winter: return "Winter Fireplace"
        case .hearthRoom60: return "Hearth Room · 60 fps"
        case .winter60: return "Winter Fireplace · 60 fps"
        }
    }

    public var filename: String {
        switch self {
        case .hearthRoom: return "oh_hearth_room.mp4"
        case .winter: return "oh_winter.mp4"
        case .hearthRoom60: return "oh_hearth_room_60.mp4"
        case .winter60: return "oh_winter_60.mp4"
        }
    }

    public var posterBaseName: String {
        switch self {
        case .hearthRoom, .hearthRoom60: return "oh_hearth_room_poster"
        case .winter, .winter60: return "oh_winter_poster"
        }
    }

    public var expectedBytes: Int64 {
        switch self {
        case .hearthRoom: return 6_546_430
        case .winter: return 6_561_172
        case .hearthRoom60: return 33_737_642
        case .winter60: return 19_468_650
        }
    }

    public var sha256: String {
        switch self {
        case .hearthRoom: return "ead43fcf066c8093affeb59a0e1f90333434b811c92446f0db421e25a9213acd"
        case .winter: return "eba25713bc0764592f225db0a8ddf11ea6b82cb89a227b41a4373461b30be158"
        case .hearthRoom60: return "c35efd7e23358d05d779e6c9b7ce4c26187bae4151e16075479309e5d2b5a523"
        case .winter60: return "da4defd16ba0cf7fc2e7467b30cd943ef31ad40a2d0d73abdc8ad4a544a9a542"
        }
    }

    // These are the exact bundled files from before the move to on-demand media.
    public func archiveURL(for status: Int) -> URL? {
        guard !smooth, status == 404 else { return nil }
        return URL(string: "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + filename)
    }

    public var downloadURL: URL {
        URL(string: (smooth ? smoothReleaseBase : ambientReleaseBase) + filename)!
    }

    public func matchesDigest(bytes: Int64, digestHex: String) -> Bool {
        bytes == expectedBytes && digestHex.lowercased() == sha256
    }

    public static func forFireplace(festive: Bool, downloaded: (AmbientScene) -> Bool = { _ in false }) -> AmbientScene {
        let preferred: AmbientScene = festive ? .winter60 : .hearthRoom60
        if downloaded(preferred) { return preferred }
        return festive ? .winter : .hearthRoom
    }

    public func allowedRedirect(_ location: String) -> URL? {
        guard smooth else { return galleryRedirect(location) }
        // Only the new videos are hosted in OtoHari. Keep gallery downloads scoped to Community.
        guard location.range(of: #"\Ahttps://release-assets\.githubusercontent\.com/github-production-release-asset/1468177428/[a-fA-F0-9-]{36}\?[^#\\\s]+\z"#,
                             options: .regularExpression) != nil else { return nil }
        return URL(string: location)
    }
}

public enum AmbientDownloadState: Equatable, Sendable {
    case notDownloaded
    case downloading(bytes: Int64, total: Int64)
    case downloaded
    case failed(String)

    public var fraction: Double {
        if case let .downloading(bytes, total) = self, total > 0 {
            return min(1, max(0, Double(bytes) / Double(total)))
        }
        return 0
    }
}
