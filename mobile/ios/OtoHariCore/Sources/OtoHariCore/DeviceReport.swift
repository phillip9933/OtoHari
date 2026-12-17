import Foundation

/// This allowlist must never contain file paths, request details, user text or account identifiers.
public struct DeviceReport {
    public enum Connection: String { case wifi, ethernet, cellular, other, offline, unknown }
    public struct Storage {
        fileprivate var downloaded = 0, automatic = 0, cached = 0
        fileprivate var bytes: Int64 = 0
        public init() {}
        public mutating func add(bytes: Int64, cached: Bool, automatic: Bool) {
            self.bytes += bytes
            if cached { self.cached += 1 } else if automatic { self.automatic += 1 } else { downloaded += 1 }
        }
    }

    public static func preview(version: String?, build: Int?, system: OperatingSystemVersion, network: Connection,
                               offline: Bool, storage: Storage?, policy: DownloadPolicy?, pending: Int?,
                               failed: Int?, listens: Int?, active: Bool) throws -> String {
        let pattern = #"\A[0-9]{1,6}(\.[0-9]{1,6}){0,3}(-(private|alpha|beta|rc)\.[0-9]{1,6})?\z"#
        let safe = version.flatMap { $0.range(of: pattern, options: .regularExpression) != nil ? $0 : nil }
        var row: [String: Any] = [
            "reportVersion": 2, "platform": "iOS", "appVersion": safe ?? "unknown",
            "systemVersion": "\(system.majorVersion).\(system.minorVersion).\(system.patchVersion)",
            "connection": network.rawValue, "offlineOnly": offline, "storageAvailable": storage != nil
        ]
        row["versionCode"] = build
        if let storage {
            row["downloadedTracks"] = storage.downloaded
            row["automaticTracks"] = storage.automatic
            row["cachedTracks"] = storage.cached
            row["audioMiB"] = storage.bytes / 1_048_576
            row["downloadActive"] = active
            row["pendingDownloads"] = pending
            row["failedInLastManualBatch"] = failed
        }
        if let policy {
            row["unmeteredOnly"] = policy.unmetered
            row["playbackCacheLimitMiB"] = policy.cacheMiB
            row["readAheadWifiTracks"] = policy.aheadWifi.count
            row["readAheadCellularTracks"] = policy.aheadCellular.count
        }
        row["pendingOfflineListens"] = listens
        let bytes = try JSONSerialization.data(withJSONObject: row, options: [.prettyPrinted, .sortedKeys])
        return String(decoding: bytes, as: UTF8.self)
    }
}
