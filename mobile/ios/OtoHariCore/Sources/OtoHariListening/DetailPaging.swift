#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

#if os(tvOS)
struct DetailControls: View {
    let run: DetailSequence
    @Binding var refocus: Int
    let move: (Int) -> Void
    let loading: Bool
    let moreLabel: String
    let load: () -> Void
    @FocusState private var focus: Int?

    var body: some View {
        HStack(spacing: 32) {
            if run.previous != nil {
                Button("‹ Previous " + run.current.label.lowercased()) { move(-1) }.focused($focus, equals: -1)
            }
            Text("\(run.position + 1) of \(run.count)" + (run.request == nil ? "" : "+")).foregroundStyle(.secondary)
            if run.next != nil {
                Button("Next " + run.current.label.lowercased() + " ›") { move(1) }.focused($focus, equals: 1)
            } else if run.request != nil {
                if loading { Text("Loading more…").foregroundStyle(.secondary) }
                else { Button(moreLabel, action: load).focused($focus, equals: 1) }
            }
        }.font(.caption).task(id: run.current.id + ":" + String(refocus) + ":" + String(loading)) {
            guard refocus != 0, !(refocus > 0 && run.next == nil && loading) else { return }
            await Task.yield()
            guard !Task.isCancelled else { return }
            let forward = run.next != nil || run.request != nil
            focus = run.previous == nil || (refocus > 0 && forward) ? 1 : -1
            refocus = 0
        }
    }
}
#else
private struct VerticalRegion: PreferenceKey {
    static var defaultValue: [CGRect] { [] }
    static func reduce(value: inout [CGRect], nextValue: () -> [CGRect]) {
        value.append(contentsOf: nextValue())
    }
}

private struct HorizontalRegion: PreferenceKey {
    static var defaultValue: [CGRect] { [] }
    static func reduce(value: inout [CGRect], nextValue: () -> [CGRect]) {
        value.append(contentsOf: nextValue())
    }
}

// Child gesture areas such as a mini-player handle drive their entire route.
// Artwork / track swipes have a separate scope so both axes remain available.
private final class SlideState: ObservableObject {
    struct Drag {
        let owner: UUID
        let source: SwipeOrigin
        let step: Int
    }
    @Published private(set) var drag: Drag?
    @Published private(set) var distance: CGFloat = 0
    private var settling: Task<Void, Never>?
    private var pendingMove: (() -> Void)?
    private var extent: CGFloat = 0
    var size = CGSize.zero

    func update(_ owner: UUID, source: SwipeOrigin, step: Int, delta: CGSize) {
        guard settling == nil else { return }
        if drag == nil {
            extent = source.vertical ? size.height : size.width
            guard extent > 0 else { return }
            drag = Drag(owner: owner, source: source, step: step)
        }
        guard drag?.owner == owner else { return }
        let value = source.vertical ? delta.height : delta.width
        distance = -CGFloat(step) * min(extent, max(0, -CGFloat(step) * value))
    }

    func reset() {
        settling?.cancel()
        settling = nil
        pendingMove = nil
        drag = nil
        distance = 0
    }

    // Don't swallow a quick second turn during the previous ease-out. Finish
    // the first turn now and begin the second on its newly displayed page.
    func interruptPage(_ source: SwipeOrigin) -> Bool {
        guard case .page = source, drag?.source == source, settling != nil else { return false }
        let action = pendingMove
        reset()
        action?()
        return action != nil
    }

    func finish(_ owner: UUID, duration: Double, commit: (() -> Void)? = nil) {
        guard let drag, drag.owner == owner, settling == nil else { return }
        let end: CGFloat = commit == nil ? 0 : -CGFloat(drag.step) * extent
        let seconds = duration * max(0.25, abs(Double(end - distance) / Double(extent)))
        pendingMove = commit
        withAnimation(.easeOut(duration: seconds)) { distance = end }
        settling = Task { @MainActor [weak self] in
            do { try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000)) }
            catch { return }
            guard let self, !Task.isCancelled, self.drag?.owner == owner else { return }
            let action = self.pendingMove
            self.settling = nil
            self.reset()
            action?()
        }
    }
}

private struct RouteSlideKey: EnvironmentKey {
    static var defaultValue: SlideState? { nil }
}

private struct PageSlideKey: EnvironmentKey {
    static var defaultValue: SlideState? { nil }
}

private extension EnvironmentValues {
    var routeSlide: SlideState? {
        get { self[RouteSlideKey.self] }
        set { self[RouteSlideKey.self] = newValue }
    }
    var pageSlide: SlideState? {
        get { self[PageSlideKey.self] }
        set { self[PageSlideKey.self] = newValue }
    }
}

struct PhoneSlideLayers<Preview: View>: ViewModifier {
    let route: String
    var local = false
    var collapseRequest = 0
    var collapse: (() -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.phoneAppearance) private var appearance
    @ViewBuilder let preview: (SwipeOrigin, Int) -> Preview
    @StateObject private var slide = SlideState()
    @Environment(\.scenePhase) private var phase
    @Environment(\.listeningColors) private var colors

    func body(content: Content) -> some View {
        let vertical = slide.drag?.source.vertical == true
        content
            .environment(local ? \.pageSlide : \.routeSlide, Optional(slide))
            .background(GeometryReader { proxy in
                Color.clear.onAppear { slide.size = proxy.size }
                    .onChange(of: proxy.size) { slide.reset(); slide.size = $0 }
            })
            .overlay {
                if let drag = slide.drag {
                    GeometryReader { proxy in
                        let sign = CGFloat(drag.step)
                        preview(drag.source, drag.step)
                            .frame(width: proxy.size.width, height: proxy.size.height)
                            .background(colors.canvas).clipped()
                            .offset(x: vertical ? 0 : sign * proxy.size.width,
                                    y: vertical ? sign * proxy.size.height : 0)
                    }.allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .offset(x: vertical ? 0 : slide.distance, y: vertical ? slide.distance : 0)
            .onChange(of: route) { _ in slide.reset() }
            .onChange(of: collapseRequest) { _ in
                guard let collapse, route == "player", slide.drag == nil else { return }
                let duration = reduced ? 0 : appearance.motion.duration
                guard duration > 0, slide.size.height > 0, phase == .active else {
                    collapse()
                    return
                }
                let owner = UUID()
                slide.update(owner, source: .player(.playing), step: -1, delta: .zero)
                slide.finish(owner, duration: duration, commit: collapse)
            }
            .onChange(of: phase) { if $0 != .active { slide.reset() } }
            .onDisappear { slide.reset() }
    }
}

private struct PhoneDrag: ViewModifier {
    let source: SwipeOrigin
    let enabled: Bool
    var scroll: PlayerScroll = .fits
    let move: (Int) -> Void
    @Environment(\.routeSlide) private var routeSlide
    @Environment(\.pageSlide) private var pageSlide
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.phoneAppearance) private var appearance
    @State private var excluded: [CGRect] = []
    @State private var verticalScroll: [CGRect] = []
    @GestureState private var tracking = false
    @State private var start: Date?
    @State private var origin: SwipeOrigin?
    @State private var direction: Int?
    @State private var owner = UUID()

    private var slide: SlideState? {
        if case .page = source { return pageSlide }
        return routeSlide
    }

    private var duration: Double { reduced ? 0 : appearance.motion.duration }

    private func clear() {
        start = nil
        direction = nil
        origin = nil
    }

    private var gesture: some Gesture {
        DragGesture(minimumDistance: CGFloat(SwipeOrigin.threshold), coordinateSpace: .global)
            .updating($tracking) { _, active, _ in active = true }
            .onChanged { value in
                let delta = value.translation
                if start == nil {
                    if slide?.interruptPage(source) == true { return }
                    start = value.time
                    owner = UUID()
                    origin = source
                    let reserved = source.vertical ? verticalScroll : excluded
                    guard enabled, !reserved.contains(where: { $0.contains(value.startLocation) }) else { return }
                    // Decide once. Reaching the end mid-scroll must never open the queue.
                    if let step = source.step(dx: Double(delta.width), dy: Double(delta.height)), scroll.allows(step) {
                        direction = step
                    }
                }
                guard enabled, duration > 0, let direction, source.accepts(origin, step: direction) else { return }
                slide?.update(owner, source: source, step: direction, delta: delta)
            }
            .onEnded { value in
                defer { clear() }
                guard enabled, let start, let direction, source.accepts(origin, step: direction) else {
                    slide?.finish(owner, duration: duration)
                    return
                }
                let delta = value.translation
                let dx = Double(delta.width)
                let commit = source.commits(direction, dx: dx, dy: Double(delta.height),
                                             velocity: dx / max(0.001, value.time.timeIntervalSince(start)))
                if let slide, slide.drag != nil {
                    slide.finish(owner, duration: duration, commit: commit ? { move(direction) } : nil)
                } else if commit { move(direction) }
            }
    }

    func body(content: Content) -> some View {
        content.contentShape(Rectangle())
            .onPreferenceChange(HorizontalRegion.self) { excluded = $0 }
            .onPreferenceChange(VerticalRegion.self) { verticalScroll = $0 }
            .simultaneousGesture(gesture, including: enabled ? .all : .subviews)
            .onChange(of: source) { next in
                if let drag = slide?.drag, drag.owner == owner, !next.accepts(drag.source, step: drag.step) {
                    slide?.reset()
                    clear()
                }
            }
            .onChange(of: enabled) { enabled in
                if !enabled, slide?.drag?.owner == owner { slide?.reset(); clear() }
            }
            .onChange(of: tracking) { active in
                if !active && start != nil {
                    slide?.finish(owner, duration: duration)
                    clear()
                }
            }
    }
}

struct PhonePlayerPreview: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let song: Track

    var body: some View {
        GeometryReader { area in
            let side = min(area.size.width, max(100, area.size.height - 250))
            VStack(alignment: .leading, spacing: 15) {
                AlbumThumbnail(session: session, id: song.artworkKey, side: side, currentPlayer: player)
                    .frame(maxWidth: .infinity)
                    .mask(LinearGradient(colors: [.black, .clear], startPoint: UnitPoint(x: 0.5, y: 0.72), endPoint: .bottom))
                VStack(alignment: .leading, spacing: 10) {
                    Text(song.title).font(.title3.bold())
                    Text(song.artistName).foregroundStyle(colors.muted)
                    ProgressView(value: player.progress).tint(colors.accent).padding(.vertical, 16)
                    HStack {
                        ForEach(["repeat", "skip_back", player.playing ? "pause_filled" : "play_filled", "skip_forward", "shuffle"], id: \.self) { icon in
                            let size: CGFloat = icon.hasSuffix("_filled") ? 36 : 22
                            AppGlyph(name: icon).frame(width: size, height: size).frame(maxWidth: .infinity)
                        }
                    }
                }.lineLimit(1).padding(.horizontal, 14)
            }.foregroundStyle(colors.text)
        }
    }
}

private struct PageSwipe: ViewModifier {
    let page: SwipePage
    let session: DroppedNeedle.LibrarySession
    let neighbor: (Int) -> Pin?
    var albumAccount: ListeningAccount? = nil
    var pendingTrack = false
    let move: (Int) -> Void
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    func body(content: Content) -> some View {
        content.modifier(PhoneDrag(source: .page(page), enabled: true, move: move))
            .modifier(PhoneSlideLayers(route: page.id, local: true) { _, step in
                GeometryReader { area in
                    if let pin = neighbor(step), pin.kind == .album, let albumAccount {
                        TurningAlbum(account: albumAccount, pin: pin).id(pin.id)
                    } else if let pin = neighbor(step) {
                        let compact = area.size.height < 120
                        let artist = pin.kind == .artist
                        let side = min(area.size.width, area.size.height, artist ? 140 : 520)
                        let art = AlbumThumbnail(session: session, id: pin.directTrack?.albumId ?? pin.key,
                                                 side: side, artist: artist ? pin : nil)
                        let label = VStack(alignment: .leading, spacing: 5) {
                            Text(pin.title).font(compact ? .headline : .title2.bold()).foregroundStyle(colors.accent)
                            if !pin.detail.isEmpty { Text(pin.detail).foregroundStyle(colors.muted) }
                        }.lineLimit(compact ? 1 : 2)
                        if compact || artist {
                            HStack(spacing: 12) {
                                if side >= 44 { art }
                                label
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        } else {
                            VStack(alignment: .leading, spacing: 12) {
                                art.frame(maxWidth: .infinity)
                                label
                            }
                        }
                    } else if pendingTrack {
                        Text(language[.nextTrack]).foregroundStyle(colors.accent)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                    } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
                }
            })
            .clipped()
            .accessibilityActions {
                if page.previous { Button("Previous " + page.label) { move(-1) } }
                if page.next { Button("Next " + page.label) { move(1) } }
            }
    }
}
#endif

extension View {
    @ViewBuilder func playerSwipe(_ pane: PlayerPane, enabled: Bool = true, scroll: PlayerScroll = .fits,
                                  move: @escaping (PlayerPane) -> Void) -> some View {
        #if os(iOS)
        modifier(PhoneDrag(source: .player(pane), enabled: enabled, scroll: scroll) { step in
            if let target = step > 0 ? pane.up : pane.down { move(target) }
        })
        #else
        self
        #endif
    }

    #if os(iOS)
    func settingsSwipe(open: Bool, enabled: Bool, move: @escaping () -> Void) -> some View {
        modifier(PhoneDrag(source: open ? .browsing : .settings, enabled: enabled) { _ in move() })
    }
    #endif

    @ViewBuilder func detailSwipe(_ run: DetailSequence?, session: DroppedNeedle.LibrarySession, albumAccount: ListeningAccount? = nil, move: @escaping (Int) -> Void) -> some View {
        #if os(iOS)
        if let run {
            modifier(PageSwipe(page: SwipePage(id: run.current.id, label: run.current.label.lowercased(),
                                               previous: run.previous != nil, next: run.next != nil),
                               session: session, neighbor: { run.moved($0)?.current }, albumAccount: albumAccount, move: move))
        } else { self }
        #else
        self
        #endif
    }

    @MainActor @ViewBuilder func trackSwipe(_ player: LibraryPlayer, session: DroppedNeedle.LibrarySession) -> some View {
        #if os(iOS)
        if player.queue.count > 1 || player.canPageForward || player.canAutoplayNext || player.canRequestStationNext,
           player.queue.indices.contains(player.index) {
            let token = player.occurrence
            let wrap = player.repeatMode == 2 && player.queue.count > 1
            let page = SwipePage(id: token.uuidString, label: "track", previous: wrap || player.index > 0,
                                 next: wrap || player.canPageForward || player.canAutoplayNext || player.canRequestStationNext || player.index < player.queue.count - 1)
            modifier(PageSwipe(page: page, session: session, neighbor: { step in
                let index = player.index + step
                if player.queue.indices.contains(index) { return player.queue[index].pin }
                if !wrap || step == 1 && player.canPageForward { return nil }
                return (step > 0 ? player.queue.first : player.queue.last)?.pin
            }, pendingTrack: true) { step in
                guard player.occurrence == token else { return }
                if step == 1 { player.next() } else { player.previousTrack() }
            })
        } else { self }
        #else
        self
        #endif
    }

    @ViewBuilder func preserveVerticalScroll() -> some View {
        #if os(iOS)
        background(GeometryReader { proxy in
            Color.clear.preference(key: VerticalRegion.self, value: [proxy.frame(in: .global)])
        })
        #else
        self
        #endif
    }

    @ViewBuilder func preserveHorizontalScroll() -> some View {
        #if os(iOS)
        background(GeometryReader { proxy in
            Color.clear.preference(key: HorizontalRegion.self, value: [proxy.frame(in: .global)])
        })
        #else
        self
        #endif
    }
}
#endif
