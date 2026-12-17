import Foundation
import XCTest
@testable import OtoHariCore

final class DeviceReportTests: XCTestCase {
    private let system = OperatingSystemVersion(majorVersion: 18, minorVersion: 3, patchVersion: 0)

    func testOnlyAggregateFieldsAreExported() throws {
        var storage = DeviceReport.Storage()
        storage.add(bytes: 2_147_483_648, cached: false, automatic: false)
        storage.add(bytes: 2_147_483_648, cached: true, automatic: false)
        storage.add(bytes: 2_147_483_648, cached: false, automatic: true)
        let text = try DeviceReport.preview(version: "2.0.0-private.4", build: 37, system: system,
            network: .wifi, offline: true, storage: storage, policy: DownloadPolicy(),
            pending: 7, failed: 2, listens: 5, active: false)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
        XCTAssertEqual(row["appVersion"] as? String, "2.0.0-private.4")
        XCTAssertEqual(row["connection"] as? String, "wifi")
        XCTAssertEqual(row["audioMiB"] as? Int, 6144)
        for key in ["downloadedTracks", "automaticTracks", "cachedTracks"] {
            XCTAssertEqual(row[key] as? Int, 1)
        }
        XCTAssertEqual(row["pendingDownloads"] as? Int, 7)
        XCTAssertEqual(row["failedInLastManualBatch"] as? Int, 2)
        XCTAssertEqual(row["pendingOfflineListens"] as? Int, 5)
        XCTAssertEqual(Set(row.keys), ["reportVersion", "platform", "appVersion", "versionCode", "systemVersion",
            "storageAvailable", "connection", "offlineOnly", "automaticTracks", "cachedTracks", "downloadedTracks",
            "audioMiB", "pendingDownloads", "failedInLastManualBatch", "pendingOfflineListens", "downloadActive",
            "unmeteredOnly", "playbackCacheLimitMiB", "readAheadWifiTracks", "readAheadCellularTracks"])
    }

    func testTemporarySessionOmitsUnavailableCountsAndUntrustedText() throws {
        let text = try DeviceReport.preview(version: "1.8.0\nhttps://example.test", build: nil, system: system,
            network: .unknown, offline: false, storage: nil, policy: nil, pending: nil, failed: nil, listens: nil, active: false)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
        XCTAssertEqual(row["appVersion"] as? String, "unknown")
        XCTAssertEqual(row["storageAvailable"] as? Bool, false)
        XCTAssertNil(row["downloadedTracks"])
        XCTAssertNil(row["pendingOfflineListens"])
        XCTAssertNil(row["versionCode"])
    }
}
