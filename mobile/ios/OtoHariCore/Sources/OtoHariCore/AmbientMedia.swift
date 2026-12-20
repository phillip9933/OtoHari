import Foundation

private let ambientReleaseBase = "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/"

public enum AmbientScene: String, CaseIterable, Hashable, Sendable {
    case hearthRoom = "hearth_room"
    case winter = "winter"

    public var title: String {
        switch self {
        case .hearthRoom: return "Hearth Room"
        case .winter: return "Winter Fireplace"
        }
    }

    public var filename: String {
        switch self {
        case .hearthRoom: return "oh_hearth_room.mp4"
        case .winter: return "oh_winter.mp4"
        }
    }

    public var posterBaseName: String {
        switch self {
        case .hearthRoom: return "oh_hearth_room_poster"
        case .winter: return "oh_winter_poster"
        }
    }

    public var expectedBytes: Int64 {
        switch self {
        case .hearthRoom: return 6_546_430
        case .winter: return 6_561_172
        }
    }

    public var sha256: String {
        switch self {
        case .hearthRoom: return "ead43fcf066c8093affeb59a0e1f90333434b811c92446f0db421e25a9213acd"
        case .winter: return "eba25713bc0764592f225db0a8ddf11ea6b82cb89a227b41a4373461b30be158"
        }
    }

    // These are the exact bundled files from before the move to on-demand media.
    public func archiveURL(for status: Int) -> URL? {
        guard status == 404 else { return nil }
        return URL(string: "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + filename)
    }

    public var downloadURL: URL {
        URL(string: ambientReleaseBase + filename)!
    }

    public func matchesDigest(bytes: Int64, digestHex: String) -> Bool {
        bytes == expectedBytes && digestHex.lowercased() == sha256
    }

    public static func forFireplace(festive: Bool) -> AmbientScene {
        festive ? .winter : .hearthRoom
    }

    public static func allowedRedirect(_ location: String) -> URL? {
        galleryRedirect(location)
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
