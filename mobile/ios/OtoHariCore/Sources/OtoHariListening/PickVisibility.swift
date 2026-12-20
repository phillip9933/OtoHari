#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

private struct PickAnchor {
    let album: WeeklyAlbum
    let bounds: Anchor<CGRect>
}

private struct PickBounds: PreferenceKey {
    static var defaultValue: [String: PickAnchor] { [:] }
    static func reduce(value: inout [String: PickAnchor], nextValue: () -> [String: PickAnchor]) {
        value.merge(nextValue()) { _, next in next }
    }
}

extension View {
    @ViewBuilder func discoverPick(_ album: WeeklyAlbum?) -> some View {
        if let album, album.weekly, let id = album.group {
            anchorPreference(key: PickBounds.self, value: .bounds) { [id: PickAnchor(album: album, bounds: $0)] }
        } else { self }
    }

    func observePicks(_ session: DroppedNeedle.LibrarySession) -> some View {
        // Report visible picks behind the shelf. A full-size transparent overlay
        // can obscure every row from iOS accessibility despite ignoring taps.
        backgroundPreferenceValue(PickBounds.self) { bounds in
            PickViewport(session: session, bounds: bounds).allowsHitTesting(false).accessibilityHidden(true)
        }
    }
}

private struct PickViewport: View {
    @Environment(\.scenePhase) private var phase
    let session: DroppedNeedle.LibrarySession
    let bounds: [String: PickAnchor]

    var body: some View {
        GeometryReader { proxy in
            let viewport = CGRect(origin: .zero, size: proxy.size)
            ForEach(bounds.keys.sorted(), id: \.self) { id in
                if let entry = bounds[id] {
                    let rect = proxy[entry.bounds]
                    let intersection = rect.intersection(viewport)
                    if !rect.isEmpty && !intersection.isEmpty &&
                        entry.album.isShown(active: phase == .active, area: rect.width * rect.height,
                                            visibleArea: intersection.width * intersection.height) {
                        Color.clear.frame(width: 0, height: 0)
                            .task { await session.reportShown(entry.album) }
                    }
                }
            }
        }
    }
}
#endif
