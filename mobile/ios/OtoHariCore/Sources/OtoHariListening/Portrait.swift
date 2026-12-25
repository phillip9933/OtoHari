#if os(iOS) || os(tvOS)
import SwiftUI
import ImageIO
import CryptoKit
import UniformTypeIdentifiers
import OtoHariCore
import OtoHariPlayback
#if os(iOS)
import PhotosUI
import CoreTransferable
#endif

struct PortraitScope {
    let owner: String?
    let revisions: [String: Int]
    var sharedCoverRevision = 0
    let changed: (String) -> Void
    var thumbnails: QueueCovers<String, CGImage>? = nil

    func key(_ artist: Pin?, _ tile: String?) -> String? {
        digest(ArtistPortrait.identity(owner: owner, artist: artist, tile: tile))
    }

    func playlist(_ pin: Pin?) -> String? {
        digest(PlaylistArtwork.identity(owner: owner, pin: pin))
    }

    private func digest(_ value: String?) -> String? {
        guard let text = value else { return nil }
        return SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

private enum PortraitKey: EnvironmentKey {
    static let defaultValue = PortraitScope(owner: nil, revisions: [:], changed: { _ in })
}

extension EnvironmentValues {
    var portraitScope: PortraitScope {
        get { self[PortraitKey.self] }
        set { self[PortraitKey.self] = newValue }
    }
}

actor PortraitFiles {
    static let shared = PortraitFiles()

    private func file(_ key: String, create: Bool) throws -> URL {
        guard key.count == 64, key.allSatisfy(\.isHexDigit) else { throw DNError.invalidResponse }
        #if os(tvOS)
        let location = FileManager.SearchPathDirectory.cachesDirectory
        #else
        let location = FileManager.SearchPathDirectory.applicationSupportDirectory
        #endif
        let parent = try FileManager.default.url(for: location, in: .userDomainMask, appropriateFor: nil, create: create)
        var directory = parent.appendingPathComponent("Portraits", isDirectory: true)
        if create {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            #if os(iOS)
            var flags = URLResourceValues()
            flags.isExcludedFromBackup = true
            try directory.setResourceValues(flags)
            #endif
        }
        return directory.appendingPathComponent(key)
    }

    static func limitedData(_ url: URL) throws -> Data {
        guard url.isFileURL, let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              (1...ArtistPortrait.maxBytes).contains(size) else { throw DNError.invalidResponse }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        guard let bytes = try handle.read(upToCount: size + 1), bytes.count == size else { throw DNError.invalidResponse }
        return bytes
    }

    func read(_ key: String) -> Data? {
        try? Self.limitedData(file(key, create: false))
    }

    func save(_ data: Data?, for key: String) throws {
        let url = try file(key, create: data != nil)
        try Task.checkCancellation()
        if let data { try data.write(to: url, options: .atomic) }
        else if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
    }

    // Use only pixels from the first frame. Never persist imported metadata or the source URL.
    func prepare(_ data: Data, square: Bool = false) throws -> Data {
        try Task.checkCancellation()
        guard data.count <= ArtistPortrait.maxBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int,
              ArtistPortrait.valid(width: width, height: height) else { throw DNError.invalidResponse }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: ArtistPortrait.side]
        let result = NSMutableData()
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              let output = CGImageDestinationCreateWithData(result as CFMutableData, UTType.png.identifier as CFString, 1, nil)
        else { throw DNError.invalidResponse }
        if square {
            let side = min(image.width, image.height)
            let rect = CGRect(x: CGFloat((image.width - side) / 2), y: CGFloat((image.height - side) / 2), width: CGFloat(side), height: CGFloat(side))
            guard let cropped = image.cropping(to: rect) else { throw DNError.invalidResponse }
            CGImageDestinationAddImage(output, cropped, nil)
        } else { CGImageDestinationAddImage(output, image, nil) }
        guard CGImageDestinationFinalize(output), result.length <= ArtistPortrait.maxBytes else { throw DNError.invalidResponse }
        return result as Data
    }
}

#if os(iOS)
struct PickedPortrait: Transferable {
    let bytes: Data
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { file in
            PickedPortrait(bytes: try PortraitFiles.limitedData(file.file))
        }
    }
}
#endif

struct ArtistPicture: View {
    let session: DroppedNeedle.LibrarySession
    let name: String
    let side: CGFloat
    let link: PortraitLink?
    var artist: Pin? = nil
    var tile: String? = nil
    var saved: SavedMusic? = nil
    var cachedAlbum: String? = nil
    @State private var show = false

    var body: some View {
        Button { show = true } label: {
            AlbumThumbnail(session: session, id: cachedAlbum ?? artist?.key ?? "", side: side, artist: artist, tile: tile, cacheOnly: saved)
                .clipShape(Circle()).contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("View photo of " + name)
        .adaptiveSheet(isPresented: $show) {
            PortraitViewer(session: session, name: name, artist: artist, tile: tile, link: link, saved: saved, cachedAlbum: cachedAlbum) { show = false }
        }
    }
}

private struct PortraitViewer: View {
    let session: DroppedNeedle.LibrarySession
    let name: String
    let artist: Pin?
    let tile: String?
    let link: PortraitLink?
    let saved: SavedMusic?
    let cachedAlbum: String?
    let close: () -> Void
    @Environment(\.portraitScope) private var scope
    @State private var custom = false
    @State private var editing = false
    @State private var pending: Task<Void, Never>?
    @State private var saving = false
    @State private var draft: Data?
    @State private var errorText: String?
    #if os(iOS)
    @State private var picked: PhotosPickerItem?
    #endif
    private var key: String? { scope.key(artist, tile) }

    var body: some View {
        VStack(spacing: television ? 38 : 14) {
            HStack {
                Text(name).font(.headline).lineLimit(1)
                Spacer()
                Button(action: back) { Label(editing ? "Cancel" : "Close", systemImage: "xmark") }
                    .disabled(saving)
            }
            GeometryReader { frame in
                Group {
                    if let draft, let image = UIImage(data: draft) {
                        Image(uiImage: image).resizable().scaledToFit()
                    } else {
                        AlbumThumbnail(session: session, id: cachedAlbum ?? artist?.key ?? "", side: min(frame.size.width, frame.size.height),
                                       artist: artist, tile: tile, cacheOnly: saved, portraitFull: true)
                    }
                }.frame(width: frame.size.width, height: frame.size.height)
            }
            if let errorText { Text(errorText).font(.caption) }
            if pending != nil { ProgressView() }
            else if editing { controls }
            else if key != nil && (!television || link != nil || custom) {
                Button { editing = true } label: { Label("Edit photo", systemImage: "pencil") }
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
        }
        .padding(television ? 64 : 20)
        .task(id: key) {
            guard let key else { return }
            let data = await PortraitFiles.shared.read(key)
            if !Task.isCancelled { custom = data != nil }
        }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand { back() }
        #else
        .listeningSheetSurface()
        .interactiveDismissDisabled(saving)
        #endif
    }

    private var controls: some View {
        VStack(spacing: television ? 32 : 16) {
            Text("Only for this listener on this device.").font(.caption).foregroundStyle(.secondary)
            if let draft {
                Button("Save on this device") { save(draft) }
                Button("Choose another") { self.draft = nil; errorText = nil }
            } else {
                #if os(iOS)
                PhotosPicker(selection: $picked, matching: .images) { Label("Choose photo", systemImage: "photo") }
                    .onChange(of: picked) { item in
                        guard let item else { return }
                        picked = nil
                        preview {
                            guard let file = try await item.loadTransferable(type: PickedPortrait.self) else { throw DNError.invalidResponse }
                            return file.bytes
                        }
                    }
                #endif
                if let link { Button("Preview Wikimedia photo") { preview { try await session.linkedPortrait(link) } } }
                if custom { Button("Use original") { save(nil) } }
            }
        }
    }

    private func back() {
        guard !saving else { return }
        pending?.cancel()
        pending = nil
        if editing { editing = false; draft = nil; errorText = nil }
        else { close() }
    }

    private func preview(_ bytes: @escaping () async throws -> Data) {
        guard pending == nil else { return }
        errorText = nil
        pending = Task { @MainActor in
            do {
                let data = try await bytes()
                let image = try await PortraitFiles.shared.prepare(data)
                try Task.checkCancellation()
                draft = image
            } catch {
                guard !Task.isCancelled else { return }
                errorText = "Couldn’t read the photo. Choose a still image up to 12 MiB and 20 megapixels."
            }
            pending = nil
        }
    }

    private func save(_ data: Data?) {
        guard let key, pending == nil else { return }
        saving = true
        pending = Task { @MainActor in
            defer { saving = false; pending = nil }
            do {
                try await PortraitFiles.shared.save(data, for: key)
                scope.changed(key)
                close()
            } catch { errorText = "Couldn’t save the photo on this device." }
        }
    }
}
#endif
