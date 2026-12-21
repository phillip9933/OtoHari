#if os(iOS) || os(tvOS)
import SwiftUI
import CoreImage
import OtoHariCore
#if os(iOS)
import UniformTypeIdentifiers
import ImageIO
#endif

struct EditorBack: View {
    let title: String
    let action: () -> Void

    var body: some View {
        #if os(iOS)
        Button(action: action) {
            AppGlyph(name: "arrow_left").frame(width: 23, height: 23)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(Text(title))
        #else
        Button(title, action: action)
        #endif
    }
}

struct LayoutTransfer: View {
    let grid: PlayerGrid
    let load: (PlayerGrid) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    @State private var input = ""
    @State private var parsed: PlayerGrid?
    @State private var error = ""
    @State private var image: UIImage?
    @State private var code: String?
    #if os(iOS)
    @State private var opening = false
    @State private var scanning = false
    @State private var saving = false
    @State private var busy = false
    #endif

    var body: some View {
        Group {
            if let image {
                VStack(spacing: 16) {
                    #if os(iOS)
                    HStack(spacing: 10) {
                        EditorBack(title: "Back to sharing") { self.image = nil }
                        Text("Layout QR code").font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                        Spacer()
                    }
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .padding(16)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 16))
                        .frame(maxWidth: 320, maxHeight: 320)
                        .accessibilityLabel("Player layout QR code")
                    ShareLink(item: Image(uiImage: image), preview: SharePreview("OtoHari layout", image: Image(uiImage: image))) {
                        Text("Share QR image")
                    }.listeningPrimary()
                    Spacer(minLength: 0)
                    #else
                    EditorBack(title: "Back to sharing") { self.image = nil }
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .accessibilityLabel("Player layout QR code")
                    #endif
                }.padding()
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 30 : 16) {
                        #if os(iOS)
                        HStack(spacing: 10) {
                            EditorBack(title: "Back to editing") { dismiss() }
                            Text("Share & import").font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                            Spacer()
                        }
                        VStack(alignment: .leading, spacing: 12) { share }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                        VStack(alignment: .leading, spacing: 12) { importer }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                        #else
                        EditorBack(title: "Back to editing") { dismiss() }
                        share
                        importer
                        #endif
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 50 : 16)
                }
            }
        }
        #if os(iOS)
        .background(colors.canvas.ignoresSafeArea())
        #endif
        .onAppear { code = PlayerLayoutCode.encode(grid) }
        #if os(tvOS)
        .onExitCommand { if image != nil { image = nil } else { dismiss() } }
        #else
        .sheet(isPresented: $scanning) {
            ServerScanner(title: "Scan layout QR code") { value in
                input = ""
                parsed = PlayerLayoutCode.readScan(value)
                error = parsed == nil ? "Scan an OtoHari player layout code. Your draft is unchanged." : ""
            }.listeningSheetSurface()
        }
        .fileImporter(isPresented: $opening, allowedContentTypes: [.json, .plainText, .png, .jpeg]) { result in
            guard let url = try? result.get() else { return }
            parsed = nil
            input = ""
            busy = true
            Task { @MainActor in
                let value = await Task.detached(priority: .userInitiated) { readLayout(url) }.value
                busy = false
                input = ""
                review(value)
            }
        }
        .fileExporter(isPresented: $saving, document: LayoutDocument(grid), contentType: .json, defaultFilename: "OtoHari-layout") {
            if case .failure = $0 { error = "Could not save the layout." }
        }
        #endif
    }

    @ViewBuilder private var share: some View {
        Text("Share draft").font(.headline)
            .foregroundStyle(television ? AnyShapeStyle(.primary) : AnyShapeStyle(colors.accent))
        if grid.hasDeviceAppearance {
            Text("Deck and tape colors and the knob-only option stay on this device when sharing a file or QR code.")
                .font(television ? .body : .caption).foregroundStyle(.secondary)
        }
        Text("Includes layout settings and custom text.")
            .font(television ? .body : .subheadline).foregroundStyle(.secondary)
        if let code {
            #if os(iOS)
            Button("Show QR code") {
                image = layoutImage(code)
                if image == nil { error = "Unable to display QR code." }
            }.listeningPrimary()
            ShareLink("Share layout code", item: code).listeningSecondary()
            #else
            Button("Show QR code") {
                image = layoutImage(code)
                if image == nil { error = "Unable to display QR code." }
            }
            #endif
        } else {
            Text("This layout is too large for one QR code.").foregroundStyle(.secondary)
        }
        #if os(iOS)
        if let data = try? grid.encode() {
            ShareLink("Share layout text", item: String(decoding: data, as: UTF8.self)).listeningSecondary()
            Button("Save draft as file") { saving = true }.listeningSecondary()
        }
        #endif
    }

    private func review(_ text: String?) {
        parsed = text.flatMap(PlayerLayoutCode.read)
        error = parsed == nil ? "Use a single supported OtoHari layout or QR code. Include the white border on QR images. The draft is unchanged." : ""
    }

    @ViewBuilder private var importer: some View {
        Text("Import layout").font(.headline)
            .foregroundStyle(television ? AnyShapeStyle(.primary) : AnyShapeStyle(colors.accent))
        #if os(iOS)
        Button { scanning = true } label: {
            Label("Scan layout QR code", systemImage: "qrcode.viewfinder")
        }.listeningSecondary().disabled(busy)
        Button(busy ? "Reading layout…" : "Open layout file or QR image") { opening = true }
            .listeningSecondary().disabled(busy)
        #else
        Text("Paste a code using your phone’s Apple TV keyboard.").foregroundStyle(.secondary)
        #endif
        TextField("Paste layout code or JSON", text: Binding(get: { input }, set: { value in
            parsed = nil
            if value.utf8.count <= 65536 { input = value; error = "" }
            else { input = ""; error = "Use a layout up to 64 KiB." }
        })).autocorrectionDisabled()
        #if os(iOS)
        .textInputAutocapitalization(.never).listeningInput().disabled(busy)
        #endif
        if !input.isEmpty {
            #if os(iOS)
            Button("Review layout") { review(input) }.listeningSecondary()
            #else
            Button("Review layout") { review(input) }
            #endif
        }
        if !error.isEmpty { Text(error).font(television ? .body : .caption).foregroundStyle(.orange) }
        if let parsed {
            Text(parsed.tiles.map { $0.editorTitle }.joined(separator: " · "))
                .font(television ? .body : .subheadline)
            if parsed.item(.timeline)?.timeline.style == .waveform {
                Text("Song waveform can use extra data for streamed tracks.").font(television ? .body : .caption).foregroundStyle(.secondary)
            }
            ForEach(parsed.tiles.filter { $0.field == .text }) { text in Text(text.template).font(television ? .body : .caption).foregroundStyle(.secondary) }
            #if os(iOS)
            Button("Load into draft") { load(parsed) }.listeningPrimary()
            #else
            Button("Load into draft") { load(parsed) }
            #endif
        }
    }
}

struct HomeLayoutTransfer: View {
    let code: String
    let review: (String) -> Void
    @Environment(\.listeningColors) private var colors
    @State private var showing = false
    @State private var image: UIImage?
    @State private var failed = false
    #if os(iOS)
    @State private var opening = false
    @State private var busy = false
    #endif

    var body: some View {
        Button("Show Home QR code") {
            image = layoutImage(HomeSetup.qrPrefix + code)
            failed = image == nil
            showing = image != nil
        }
        .fullScreenCover(isPresented: $showing, onDismiss: { image = nil }) {
            VStack(spacing: 16) {
                #if os(iOS)
                HStack(spacing: 10) {
                    PhoneAlbumButton(label: "Back to Home layout", icon: "arrow_left", raised: false) { showing = false }
                    Text("Home QR code").font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                    Spacer()
                }
                if let image {
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .padding(16)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 16))
                        .frame(maxWidth: 320, maxHeight: 320)
                        .accessibilityLabel("Home layout QR code")
                    ShareLink(item: Image(uiImage: image), preview: SharePreview("OtoHari Home", image: Image(uiImage: image))) {
                        Text("Share Home QR image")
                    }.listeningPrimary()
                }
                Spacer(minLength: 0)
                #else
                Button("Back to Home layout") { showing = false }
                if let image {
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .accessibilityLabel("Home layout QR code")
                }
                #endif
            }
            .padding()
            #if os(iOS)
            .background(colors.canvas.ignoresSafeArea())
            #endif
            #if os(tvOS)
            .onExitCommand { showing = false }
            #endif
        }
        if failed { Text("Unable to display QR code.") }
        #if os(iOS)
        Button(busy ? "Reading layout…" : "Open layout file or QR image") { opening = true }
            .disabled(busy)
            .fileImporter(isPresented: $opening, allowedContentTypes: [.json, .plainText, .png, .jpeg]) { result in
                guard let url = try? result.get() else { return }
                busy = true
                Task { @MainActor in
                    let value = await Task.detached(priority: .userInitiated) {
                        readLayout(url, prefix: HomeSetup.qrPrefix)
                    }.value
                    busy = false
                    review(value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "")
                }
            }
        #endif
    }
}

func layoutImage(_ code: String) -> UIImage? {
    let filter = CIFilter(name: "CIQRCodeGenerator", parameters: ["inputMessage": Data(code.utf8), "inputCorrectionLevel": "H"])
    guard let output = filter?.outputImage else { return nil }
    let area = output.extent.insetBy(dx: -4, dy: -4)
    let scale = max(1, (1080 / area.width).rounded(.down))
    let padded = output.composited(over: CIImage(color: CIColor.white).cropped(to: area))
    let image = padded.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
    guard let cg = CIContext().createCGImage(image, from: image.extent) else { return nil }
    return UIImage(cgImage: cg)
}
#endif

#if os(iOS)
private struct LayoutDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let grid: PlayerGrid
    init(_ value: PlayerGrid) { grid = value }
    init(configuration: ReadConfiguration) throws {
        guard let grid = PlayerGrid.decode(configuration.file.regularFileContents) else { throw CocoaError(.fileReadCorruptFile) }
        self.grid = grid
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: try grid.encode())
    }
}

func readServerQR(_ url: URL) -> String? {
    guard ["png", "jpg", "jpeg"].contains(url.pathExtension.lowercased()) else { return nil }
    return readLayout(url, prefix: "")
}

private func readLayout(_ url: URL, prefix: String = "OTOHARI1:") -> String? {
    guard url.isFileURL else { return nil }
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    guard let file = try? FileHandle(forReadingFrom: url) else { return nil }
    defer { try? file.close() }
    let image = ["png", "jpeg", "jpg"].contains(url.pathExtension.lowercased())
    let limit = image ? 12 * 1024 * 1024 : 65536
    guard let data = try? file.read(upToCount: limit + 1), data.count <= limit else { return nil }
    if !image { return String(data: data, encoding: .utf8) }
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          CGImageSourceGetCount(source) == 1,
          let type = CGImageSourceGetType(source), [UTType.jpeg.identifier, UTType.png.identifier].contains(type as String),
          let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int,
          (1...10000).contains(width), (1...10000).contains(height), width * height <= 40_000_000 else { return nil }
    let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 2048]
    guard let preview = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
          let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]) else { return nil }
    let codes = detector.features(in: CIImage(cgImage: preview)).compactMap { ($0 as? CIQRCodeFeature)?.messageString }
    guard codes.count == 1, let code = codes.first, code.hasPrefix(prefix) else { return nil }
    return code
}
#endif
