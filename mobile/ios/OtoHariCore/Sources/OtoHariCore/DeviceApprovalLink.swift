import Foundation

/// Only the public page and optional validated code cross into either browser.
package struct DeviceApprovalLink: Identifiable, Sendable {
    package let id = UUID()
    package let server: String
    package let url: URL
    package let code: String?

    package init?(session: DroppedNeedle.LibrarySession, page: URL, scan: String? = nil) {
        guard !session.offlineOnly, page.absoluteString == session.connectedAddress + "/connect/device"
        else { return nil }
        server = session.connectedAddress
        if let scan {
            guard let target = ServerQR.approval(scan, page: page), let fragment = target.fragment else { return nil }
            url = target
            code = String(fragment.dropFirst("code=".count))
        } else {
            url = page
            code = nil
        }
    }
}
