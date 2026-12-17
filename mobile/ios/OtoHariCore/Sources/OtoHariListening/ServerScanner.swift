#if os(iOS)
import SwiftUI
import VisionKit
import AVFoundation
import UniformTypeIdentifiers

struct ServerScanner: View {
    let title: String
    let scanned: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var camera = false
    @State private var opening = false
    @State private var reading = false
    @State private var finished = false
    @State private var error = ""

    var body: some View {
        VStack(spacing: 18) {
            HStack {
                Text(title).font(.headline)
                Spacer()
                Button("Cancel") { finished = true; dismiss() }
            }
            if camera && !opening && !reading {
                QRCamera(found: accept, unavailable: fallback)
            } else {
                Spacer()
                if reading { ProgressView() }
            }
            if !error.isEmpty { Text(error).foregroundStyle(.secondary) }
            Button("Choose QR image") { opening = true }.listeningPrimary().disabled(reading)
        }
        .padding()
        .task {
            guard DataScannerViewController.isSupported,
                  await AVCaptureDevice.requestAccess(for: .video),
                  DataScannerViewController.isAvailable else { fallback(); return }
            camera = !Task.isCancelled
        }
        .fileImporter(isPresented: $opening, allowedContentTypes: [.jpeg, .png]) { result in
            guard let url = try? result.get() else { return }
            reading = true
            Task { @MainActor in
                let text = await Task.detached { readServerQR(url) }.value
                reading = false
                guard let text else { error = "Choose a PNG or JPEG with one clear QR code."; return }
                accept(text)
            }
        }
    }

    private func fallback() {
        camera = false
        error = "Camera unavailable. Choose a QR image from Files."
    }

    private func accept(_ text: String) {
        guard !finished else { return }
        finished = true
        scanned(text)
        dismiss()
    }
}

private struct QRCamera: UIViewControllerRepresentable {
    let found: (String) -> Void
    let unavailable: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(found, unavailable) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                                recognizesMultipleItems: false)
        scanner.delegate = context.coordinator
        Task { @MainActor [weak scanner] in
            guard let scanner, scanner.delegate != nil else { return }
            do { try scanner.startScanning() } catch { unavailable() }
        }
        return scanner
    }
    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {}
    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        scanner.delegate = nil
        scanner.stopScanning()
    }

    @MainActor final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let found: (String) -> Void
        let unavailable: () -> Void
        init(_ found: @escaping (String) -> Void, _ unavailable: @escaping () -> Void) {
            self.found = found
            self.unavailable = unavailable
        }
        func dataScanner(_ scanner: DataScannerViewController, didAdd addedItems: [RecognizedItem],
                         allItems: [RecognizedItem]) {
            guard case .barcode(let code)? = addedItems.first, let value = code.payloadStringValue else { return }
            scanner.stopScanning()
            found(value)
        }
        func dataScanner(_ scanner: DataScannerViewController,
                         becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
            unavailable()
        }
    }
}
#endif
