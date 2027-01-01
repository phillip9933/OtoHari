#if os(tvOS) || os(iOS)
import SwiftUI
import ImageIO
import OtoHariCore
import OtoHariPlayback

struct CollectionCover: View {
    let session: DroppedNeedle.LibrarySession
    let parts: [String]
    let side: CGFloat
    var cacheOnly: SavedMusic? = nil

    var pin: Pin? = nil
    var memoryOnly = false
    #if os(iOS)
    var landscape = false
    #endif
    @Environment(\.portraitScope) private var scope
    @Environment(\.listeningColors) private var colors
    @State private var loaded: String?
    @State private var image: UIImage?

    var body: some View {
        if let key = scope.playlist(pin) {
            let pixels = side > 112 ? 512 : 224
            let request = "playlist:\(key):\(scope.revisions[key] ?? 0):\(pixels)"
            let immediate = (loaded == request ? image : nil) ?? scope.thumbnails?.cached(request).map { UIImage(cgImage: $0) }
            Group {
                if let immediate {
                    Image(uiImage: immediate).resizable().scaledToFill().frame(width: side, height: side)
                        .clipShape(RoundedRectangle(cornerRadius: side > 120 ? 12 : 7))
                } else if loaded != request { Color.clear.frame(width: side, height: side) }
                else { automatic }
            }.task(id: request) {
                guard !memoryOnly else { return }
                if let hit = scope.thumbnails?.cached(request) {
                    image = UIImage(cgImage: hit)
                    loaded = request
                    return
                }
                let read: @MainActor () async -> CGImage? = {
                    guard let data = await PortraitFiles.shared.read(key) else { return nil }
                    return await AlbumThumbnail.decode(data, limit: pixels)
                }
                let art: CGImage?
                if let pool = scope.thumbnails { art = await pool.image(request, read: read) }
                else { art = await read() }
                guard !Task.isCancelled else { return }
                image = art.map { UIImage(cgImage: $0) }
                loaded = request
            }
            .onDisappear { image = nil; loaded = nil }
        } else { automatic }
    }

    private var glyph: String {
        switch pin?.kind {
        case .radio: return "radio"
        case .customMix: return "shuffle"
        case .mix: return "audio_lines"
        case .genre: return "tags"
        case .playlist, .smart, .localSmart: return "list_music"
        default: return "eighth_note"
        }
    }

    private var placeholder: some View {
        AppGlyph(name: glyph).foregroundStyle(colors.accent)
            .frame(width: side * 0.46, height: side * 0.46)
            .frame(width: side, height: side)
            .background(LinearGradient(colors: [colors.accent.opacity(0.18), colors.accent.opacity(0.02)],
                                       startPoint: .topLeading, endPoint: .bottomTrailing))
            .background(colors.surface)
            .clipShape(RoundedRectangle(cornerRadius: min(14, side * 0.14)))
    }

    @ViewBuilder private var automatic: some View {
        if parts.isEmpty, pin != nil {
            #if os(iOS)
            if landscape, let pin {
                PlaylistLandscape(key: pin.key).frame(width: side, height: side)
                    .clipShape(RoundedRectangle(cornerRadius: side > 120 ? 12 : 7))
            } else { placeholder }
            #else
            placeholder
            #endif
        } else if !parts.isEmpty {
            let rows = parts.count > 2 ? 2 : 1
            VStack(spacing: 0) {
                ForEach(0..<rows, id: \.self) { row in
                    let count = min(2, parts.count - row * 2)
                    let width = side / CGFloat(count)
                    let height = side / CGFloat(rows)
                    HStack(spacing: 0) {
                        ForEach(0..<count, id: \.self) { column in
                            let part = parts[row * 2 + column]
                            let album = cacheOnly != nil && part.hasPrefix("album:") ? String(part.dropFirst(6)) : ""
                            AlbumThumbnail(session: session, id: album, side: max(width, height), tile: part, cacheOnly: cacheOnly, memoryOnly: memoryOnly)
                                .frame(width: width, height: height).clipped()
                        }
                    }
                }
            }
            .frame(width: side, height: side)
            .clipShape(RoundedRectangle(cornerRadius: side > 120 ? 12 : 7))
        }
    }
}
#endif
