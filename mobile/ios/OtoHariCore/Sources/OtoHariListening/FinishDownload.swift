#if os(iOS) || os(tvOS)
import SwiftUI
import Foundation
import CryptoKit
import ImageIO
import OtoHariPlayback

// Only complete artwork from a pinned, app-owned URL is decoded. No account cookies,
// request headers, server addresses or paths supplied by downloaded layouts.
private final class NoArtRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private enum FinishFile {
    static let destination = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("CommunityArt", isDirectory: true).appendingPathComponent("player.ohart")
    static func verified(_ data: Data) throws -> Data {
        guard data.count == FinishIndex.size,
              SHA256.hash(data: data).map({ String(format: "%02x", $0) }).joined() == FinishIndex.sha
        else { throw URLError(.cannotDecodeContentData) }
        return data
    }
    static func current() async -> Data? {
        guard (try? destination.resourceValues(forKeys: [.fileSizeKey]))?.fileSize == FinishIndex.size else { return nil }
        return try? verified(Data(contentsOf: destination, options: .mappedIfSafe))
    }
    static func download() async throws -> Data {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 120
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: URLRequest(url: URL(string: FinishIndex.url)!),
                                                        delegate: NoArtRedirect())
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              response.url?.absoluteString == FinishIndex.url,
              response.expectedContentLength == -1 || response.expectedContentLength == Int64(FinishIndex.size)
        else { throw URLError(.badServerResponse) }
        var buffer = Data(capacity: FinishIndex.size)
        for try await byte in bytes {
            guard buffer.count < FinishIndex.size else { throw URLError(.dataLengthExceedsMaximum) }
            if buffer.count & 65535 == 0 { try Task.checkCancellation() }
            buffer.append(byte)
        }
        return try verified(buffer)
    }
    static func install(_ data: Data?) async throws {
        if let data {
            var dir = destination.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            var attributes = URLResourceValues()
            attributes.isExcludedFromBackup = true
            try dir.setResourceValues(attributes)
            try Task.checkCancellation()
            try data.write(to: destination, options: .atomic)
        } else if FileManager.default.fileExists(atPath: destination.path) {
            try FileManager.default.removeItem(at: destination)
        }
    }
}

@MainActor private final class PlayerFinishes: ObservableObject {
    // Enable only after this build's pinned package is available on Community.
    static let published = false
    static let shared = PlayerFinishes()
    @Published private(set) var pack: Data?
    @Published private(set) var pending = true
    @Published private(set) var failed = false
    private var work: Task<Void, Never>?
    fileprivate let cache = NSCache<NSString, UIImage>()
    private init() {
        cache.totalCostLimit = 24 * 1024 * 1024
        Task { pack = await FinishFile.current(); pending = false }
    }
    func cancel() { work?.cancel() }
    func toggle() {
        guard !pending else { return }
        pending = true
        failed = false
        work = Task {
            defer { pending = false; work = nil }
            do {
                let next: Data?
                if pack == nil { next = try await FinishFile.download() } else { next = nil }
                try Task.checkCancellation()
                try await FinishFile.install(next)
                cache.removeAllObjects()
                pack = next
            } catch { failed = !Task.isCancelled }
        }
    }
}

// SwiftUI named image lookup can omit loose PNG layers in a package resource
// bundle. Resolve both the opaque finish and the transparent hardware explicitly.
func compactFinish(_ name: String, format: String = "webp") -> Image {
    if let image = UIImage(named: name + "." + format, in: .module, compatibleWith: nil) {
        return Image(uiImage: image).renderingMode(.original)
    }
    if let url = Bundle.module.url(forResource: name, withExtension: format),
       let source = CGImageSourceCreateWithURL(url as CFURL, nil),
       let cg = CGImageSourceCreateImageAtIndex(source, 0, nil) {
        return Image(uiImage: UIImage(cgImage: cg)).renderingMode(.original)
    }
    return Image(name, bundle: .module)
}

func hardwareLayer(_ name: String) -> Image {
    compactFinish(name, format: "png")
}

@MainActor struct FinishImage: View {
    @ObservedObject private var library = PlayerFinishes.shared
    let name: String
    init(_ name: String) { self.name = name }
    private var image: Image {
        if let range = FinishIndex.slots[name], let pack = library.pack {
            if let cached = library.cache.object(forKey: name as NSString) { return Image(uiImage: cached) }
            if let image = UIImage(data: pack.subdata(in: range)) {
                library.cache.setObject(image, forKey: name as NSString,
                    cost: Int(image.size.width * image.size.height) * 4)
                return Image(uiImage: image)
            }
        }
        return compactFinish(name)
    }
    var body: some View { image.resizable() }
}

@MainActor struct FinishDownload: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var prefs: PlaybackPreferences
    @ObservedObject private var library = PlayerFinishes.shared
    private var has: Bool { library.pack != nil }
    private var detail: String {
        if library.pending { return "Checking artwork…" }
        if library.failed { return "Couldn’t update artwork. Your layouts are safe." }
        if has { return "Available offline · 9.2 MB" }
        return prefs.offlineOnly ? "Compact artwork · Offline" : "Optional · 9.2 MB from Community"
    }
    var body: some View {
        if PlayerFinishes.published || has { downloadRow }
    }
    private var downloadRow: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("HD player artwork").font(.headline)
                Text(detail).font(.caption).foregroundStyle(colors.muted)
            }
            Spacer()
            Button(library.pending ? "Cancel" : has ? "Remove" : library.failed ? "Retry" : "Download") {
                if library.pending { library.cancel() } else { library.toggle() }
            }
            .listeningSecondary()
            .disabled(!has && prefs.offlineOnly)
        }
        .onChange(of: prefs.offlineOnly) { if $0 && !has { library.cancel() } }
        .onDisappear { if !has { library.cancel() } }
    }
}
#endif
