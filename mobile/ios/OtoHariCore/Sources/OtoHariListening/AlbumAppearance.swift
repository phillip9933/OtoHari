#if os(tvOS) || os(iOS)
import SwiftUI
import ImageIO
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

private enum GlassKey: EnvironmentKey {
    static let defaultValue: UIImage? = nil
}

private enum FinishKey: EnvironmentKey {
    static let defaultValue = PlayerFinish.theme
}

extension EnvironmentValues {
    var playerFinish: PlayerFinish {
        get { self[FinishKey.self] }
        set { self[FinishKey.self] = newValue }
    }

    var frostedCover: UIImage? {
        get { self[GlassKey.self] }
        set { self[GlassKey.self] = newValue }
    }
}

struct FinishBackground: View {
    let finish: PlayerFinish
    private static let grain = texture("satin-grain")
    private static let veneer = texture("walnut-veneer")

    private static func texture(_ name: String) -> UIImage? {
        guard let url = Bundle.module.url(forResource: name, withExtension: "webp"),
              let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        return UIImage(cgImage: image)
    }

    var body: some View {
        if let palette = finish.palette {
            ListeningColors.rgb(palette.canvas).overlay {
                switch finish {
                case .graphite:
                    GeometryReader { bounds in
                        RadialGradient(colors: [0x454a4b, 0x292d30, 0x202426].map(ListeningColors.rgb),
                                       center: .center, startRadius: 0,
                                       endRadius: max(bounds.size.width, bounds.size.height) * 0.64)
                    }
                case .silver:
                    LinearGradient(colors: [0xaeb6b7, 0xd5d9d6, 0xadb4b4, 0xc5cbca].map(ListeningColors.rgb),
                                   startPoint: .topLeading, endPoint: .bottomTrailing)
                default: EmptyView()
                }
            }.overlay {
                if let texture = finish == .walnut ? Self.veneer : Self.grain {
                    Image(uiImage: texture).resizable().scaledToFill().opacity(finish == .walnut ? 0.65 : 0.10)
                }
                if finish == .walnut {
                    LinearGradient(colors: [ListeningColors.rgb(0xffddb0).opacity(0.06), .black.opacity(0.13)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing)
                }
            }.clipped().allowsHitTesting(false)
        }
    }
}

// Sliding pages need an opaque background above the browser. Resolve it inside
// AlbumAppearance so the canvas and controls always use the same palette.
struct AlbumBackdrop: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.frostedCover) private var glass
    @Environment(\.playerFinish) private var finish

    var body: some View {
        colors.canvas.overlay {
            if let glass { Image(uiImage: glass).resizable().interpolation(.high) }
            else { FinishBackground(finish: finish) }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct AlbumColors {
    let id: String
    let theme: ArtworkTheme
    let image: UIImage?

    init(id: String, theme: ArtworkTheme) {
        self.id = id
        self.theme = theme
        let size = ArtworkTheme.side
        let data = theme.backdrop.withUnsafeBytes { Data($0) }
        let format = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        if let provider = CGDataProvider(data: data as CFData), let space = CGColorSpace(name: CGColorSpace.sRGB),
           let cg = CGImage(width: size, height: size, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: size * 4,
                            space: space, bitmapInfo: CGBitmapInfo(rawValue: format), provider: provider, decode: nil,
                            shouldInterpolate: true, intent: .defaultIntent) {
            image = UIImage(cgImage: cg)
        } else { image = nil }
    }

    // Keep ImageIO and color analysis off the main actor. Normalize orientation before sampling.
    static func sample(_ data: Data) async -> ArtworkTheme? {
        let size = ArtworkTheme.sampleSize
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: size]
        guard !Task.isCancelled, let source = CGImageSourceCreateWithData(data as CFData, nil),
              let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              let space = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        var pixels = [UInt32](repeating: 0, count: size * size)
        let format = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(data: buffer.baseAddress, width: size, height: size, bitsPerComponent: 8,
                                          bytesPerRow: size * 4, space: space, bitmapInfo: format) else { return false }
            context.draw(cg, in: CGRect(x: 0, y: 0, width: CGFloat(size), height: CGFloat(size)))
            return true
        }
        guard drawn, !Task.isCancelled else { return nil }
        for i in pixels.indices {
            let color = pixels[i], alpha = color >> 24
            if alpha == 255 || alpha == 0 { continue }
            var straight = alpha << 24
            for shift in [0, 8, 16] {
                let channel = (color >> shift) & 255
                straight |= min(255, (channel * 255 + alpha / 2) / alpha) << shift
            }
            pixels[i] = straight
        }
        return ArtworkTheme.sample(pixels)
    }
}

struct AlbumAppearance: ViewModifier {
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let target: LayoutTarget
    let expanded, queue: Bool
    @Environment(\.listeningColors) private var base
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @State private var result: AlbumColors?

    func body(content: Content) -> some View {
        let finish = expanded ? (target.resolve(prefs.grids)?.item(.artwork)?.playerFinish ?? .theme) : PlayerFinish.theme
        let scope = finish.scope(prefs.artworkScope)
        let id = scope.active(player: expanded, queue: queue) ? player.current?.artworkKey ?? "" : ""
        let art = result?.id == id ? result : nil
        let colors = finish.palette.map(ListeningColors.init) ?? art.map { ListeningColors(scope.glass ? $0.theme.glass : $0.theme.colors) } ?? base
        let glass = scope.glass && !reduceTransparency ? art?.image : nil
        return content
            .background { AlbumBackdrop() }
            .environment(\.playerFinish, finish)
            .environment(\.frostedCover, glass)
            .environment(\.listeningColors, colors)
            .foregroundStyle(colors.text, colors.muted)
            .tint(colors.accent)
            #if os(iOS)
            .layoutColors(fill: colors.action, ink: colors.onAction, raised: colors.phoneRaised, text: colors.text,
                      muted: colors.muted, edge: colors.controlEdge, actionEdge: colors.actionEdge, focus: colors.focus)
            #endif
            .transformEnvironment(\.colorScheme) { if art != nil || finish.palette != nil { $0 = colors.dark ? .dark : .light } }
            .task(id: phase == .background ? nil : id) {
                guard phase != .background else { return }
                if id.isEmpty { result = nil; return }
                guard result?.id != id else { return }
                result = nil
                guard let data = await player.currentArtwork(id), let theme = await AlbumColors.sample(data),
                      !Task.isCancelled, player.current?.artworkKey == id else { return }
                result = AlbumColors(id: id, theme: theme)
            }
    }
}
#endif
