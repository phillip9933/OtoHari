#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers
import OtoHariPlayback
import OtoHariCore

private struct DiagnosticFile: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let text: String
    init(_ text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws { throw CocoaError(.fileReadUnsupportedScheme) }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

struct DeviceDiagnostics: View {
    let player: LibraryPlayer
    let offline: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var report: String?
    @State private var saving = false
    @State private var message: String?

    @MainActor private func review() {
        let app = Bundle.main.infoDictionary
        let store = player.downloads
        var storage: DeviceReport.Storage?
        var pending: Int?
        if let store, store.ready {
            var counts = DeviceReport.Storage()
            for row in store.songs { counts.add(bytes: row.bytes, cached: row.cached, automatic: row.automatic) }
            storage = counts
            if !store.busy && !store.recoveryError { pending = store.unfinished.count }
        }
        let history = player.offlineHistory
        report = try? DeviceReport.preview(version: app?["CFBundleShortVersionString"] as? String,
            build: (app?["CFBundleVersion"] as? String).flatMap { Int($0) },
            system: ProcessInfo.processInfo.operatingSystemVersion, network: player.preferences.diagnosticConnection,
            offline: offline, storage: storage, policy: store?.index?.policy,
            pending: pending, failed: store?.lastManualFailures,
            listens: history?.ready == true && history?.failed == false ? history?.pending : nil,
            active: store?.current != nil)
        message = report == nil ? "Couldn’t prepare the report. Try again." : nil
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("Review app and connection details, offline storage and pending activity. Server addresses, account details and song names are excluded.")
                    Text("Nothing is sent automatically.").foregroundStyle(.secondary)
                    Button(report == nil ? "Review report" : "Refresh report", action: review)
                }
                if let report {
                    Section {
                        Text(report).font(.system(.footnote, design: .monospaced))
                        Button("Save file") { message = nil; saving = true }
                        ShareLink("Share report", item: report)
                        if let message { Text(message) }
                    }
                } else if let message { Text(message) }
            }
            .navigationTitle("Device diagnostic report")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { dismiss() } } }
            .fileExporter(isPresented: $saving, document: report.map(DiagnosticFile.init), contentType: .json,
                          defaultFilename: "otohari-diagnostics") { result in
                do { _ = try result.get(); message = "Report saved." }
                catch { message = "Couldn’t save the report. Choose another file." }
            }
        }
    }
}
#endif
