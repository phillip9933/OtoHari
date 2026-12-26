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
import UIKit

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
@MainActor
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

    var isInteracting: Bool { drag != nil || settling != nil }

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
            if drag.source == .settings, let action {
                // The drag has moved Settings offscreen. Removing it must not
                // play the Back button's transition a second time.
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    self.reset()
                    action()
                }
            } else {
                self.reset()
                action?()
            }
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
    var revealsUnderlay = false
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.phoneAppearance) private var appearance
    @ViewBuilder let preview: (SwipeOrigin, Int) -> Preview
    @StateObject private var slide = SlideState()
    @Environment(\.scenePhase) private var phase
    @Environment(\.listeningColors) private var colors

    func body(content: Content) -> some View {
        let vertical = slide.drag?.source.vertical == true
        let showPreview: Bool = {
            guard let drag = slide.drag else { return false }
            if revealsUnderlay && drag.step < 0 { return false }
            return true
        }()
        content
            .allowsHitTesting(!slide.isInteracting)
            .environment(local ? \.pageSlide : \.routeSlide, Optional(slide))
            .background(GeometryReader { proxy in
                Color.clear.onAppear { slide.size = proxy.size }
                    .onChange(of: proxy.size) { slide.reset(); slide.size = $0 }
            })
            .overlay {
                if showPreview, let drag = slide.drag {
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
            .onChange(of: phase) { if $0 != .active { slide.reset() } }
            .onDisappear { slide.reset() }
    }
}

// Present Settings above the whole library (including the iPad rail) or
// player. Keep the previous view mounted as the edge swipe reveals it.
private struct PhoneSettingsPage<Page: View>: ViewModifier {
    let presented: Bool
    @ViewBuilder let page: () -> Page
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.phoneAppearance) private var appearance

    func body(content: Content) -> some View {
        let duration = appearance.motion.duration
        content
            .disabled(presented)
            .allowsHitTesting(!presented)
            .accessibilityHidden(presented)
            .overlay {
                ZStack {
                    if presented {
                        page()
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .modifier(PhoneSlideLayers(route: "settings", revealsUnderlay: true) { _, _ in EmptyView() })
                            .transition(.move(edge: .trailing))
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .animation(reduced || duration == 0 ? nil : .easeInOut(duration: duration), value: presented)
            }
    }
}

// UIKit-backed pan recognizer that cancels child Button touches as soon as a directional
// swipe begins, preventing Settings/detail swipes from firing accidental row clicks.
@MainActor
private final class PhonePanMarker: UIView, UIGestureRecognizerDelegate {
    var source: SwipeOrigin = .browsing
    var enabled: Bool = false
    var scroll: PlayerScroll = .fits
    var excluded: [CGRect] = []
    var verticalScroll: [CGRect] = []
    var duration: Double = 0.22
    weak var slide: SlideState?
    var move: (Int) -> Void = { _ in }

    private weak var hostView: UIView?
    private var recognizer: UIPanGestureRecognizer?
    private var owner = UUID()
    private var origin: SwipeOrigin?
    private var direction: Int?

    // Only the Settings sheet follows the interface's leading edge. Track and
    // section swipes keep their existing physical directions.
    private var mirrorSettings: Bool {
        source == .settings && effectiveUserInterfaceLayoutDirection == .rightToLeft
    }

    private func horizontal(_ value: CGFloat) -> Double {
        mirrorSettings ? -Double(value) : Double(value)
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { attach() }
        else { detach() }
    }

    func attach() {
        guard recognizer == nil, let target = resolveHost() else { return }
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.cancelsTouchesInView = true
        pan.delaysTouchesBegan = false
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        target.addGestureRecognizer(pan)
        hostView = target
        recognizer = pan
    }

    func detach() {
        if let recognizer, let hostView {
            hostView.removeGestureRecognizer(recognizer)
        }
        recognizer = nil
        hostView = nil
        direction = nil
        origin = nil
    }

    private func resolveHost() -> UIView? {
        var current = superview
        var best: UIView? = superview
        while let view = current {
            if view.next is UIViewController {
                best = view
                break
            }
            best = view
            current = view.superview
        }
        return best
    }

    private var settingsNavigation: UINavigationController? {
        guard source == .settings, let controller = hostView?.next as? UIViewController else { return nil }
        return controller.navigationController
    }

    // Prefer the native interactive pop. If UIKit rejects the start,
    // the same leading-edge swipe as the directory can take one step back.
    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRequireFailureOf otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        guard let nav = settingsNavigation else { return false }
        return otherGestureRecognizer === nav.interactivePopGestureRecognizer
    }

    // In the expanded player the enclosing sheet can claim a vertical drag
    // before the grid gets the upward swipe. Only defer ancestor pans when
    // the grid is at its bottom. Downward motion still fails our direction
    // check and goes to the sheet, and child controls keep their own gestures.
    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        guard enabled, source == .player(.playing), scroll == .bottom,
              otherGestureRecognizer is UIPanGestureRecognizer,
              let host = hostView, let ancestor = otherGestureRecognizer.view,
              ancestor !== host, !(ancestor is UIScrollView) else { return false }
        return host.isDescendant(of: ancestor)
    }

    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard enabled, let pan = gestureRecognizer as? UIPanGestureRecognizer,
              let host = hostView, window != nil else { return false }
        // Child presentations owned by a tile (e.g. Signal Path) can also
        // cover the player without changing its parent route.
        if source == .player(.playing), let controller = host.next as? UIViewController,
           let presented = controller.presentedViewController?.viewIfLoaded,
           !isDescendant(of: presented) { return false }
        let point = pan.location(in: self)
        let displacement = pan.translation(in: self)
        let localStart = CGPoint(x: point.x - displacement.x, y: point.y - displacement.y)
        guard bounds.contains(localStart) else { return false }
        if source == .settings {
            guard settingsNavigation?.transitionCoordinator == nil,
                  SwipeOrigin.leadingEdge(x: Double(localStart.x), width: Double(bounds.width),
                                          rtl: mirrorSettings) else { return false }
        }
        let globalStart = convert(localStart, to: nil)
        // A section pan can coexist with a vertical SwiftUI scroll. Never
        // take a horizontal gesture away from an embedded picker, text field, or horizontal carousel.
        if source.avoidsInteractiveControls {
            var view = window?.hitTest(globalStart, with: nil)
            while let child = view {
                if child is UISlider || child is UITextField || child is UITextView { return false }
                if let scroll = child as? UIScrollView,
                   scroll.alwaysBounceHorizontal || scroll.contentSize.width > scroll.bounds.width + 1 { return false }
                view = child.superview
            }
        }
        let reserved = source.vertical ? verticalScroll : excluded
        if reserved.contains(where: { $0.contains(globalStart) }) { return false }
        let vel = pan.velocity(in: host)
        let trans = pan.translation(in: host)
        let (dx, dy) = SwipeOrigin.vector(x: horizontal(trans.x), y: Double(trans.y),
                                         vx: horizontal(vel.x), vy: Double(vel.y))
        guard let step = source.step(dx: dx, dy: dy), scroll.allows(step) else { return false }
        return true
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        // The system sheet and SwiftUI controls (including the zero-distance
        // seek drag) can otherwise prevent the player from receiving .began.
        // The player already checks direction, bounds, scroll and reserved
        // controls in gestureRecognizerShouldBegin.
        if source == .player(.playing) { return true }
        // A vertical UIScrollView can begin even on a sideways drag.
        // The page recognizer has already locked to the horizontal axis.
        guard !source.vertical, let scrollView = otherGestureRecognizer.view as? UIScrollView,
              otherGestureRecognizer === scrollView.panGestureRecognizer else { return false }
        return !scrollView.alwaysBounceHorizontal && scrollView.contentSize.width <= scrollView.bounds.width + 1
    }

    @objc private func handlePan(_ pan: UIPanGestureRecognizer) {
        guard let host = hostView else { return }
        let trans = pan.translation(in: host)
        let vel = pan.velocity(in: host)
        let delta = CGSize(width: mirrorSettings ? -trans.x : trans.x, height: trans.y)
        switch pan.state {
        case .began:
            if slide?.interruptPage(source) == true {
                pan.state = .cancelled
                return
            }
            owner = UUID()
            origin = source
            let (dx, dy) = SwipeOrigin.vector(x: horizontal(trans.x), y: Double(trans.y),
                                             vx: horizontal(vel.x), vy: Double(vel.y))
            guard enabled, let step = source.step(dx: dx, dy: dy), scroll.allows(step) else {
                direction = nil
                return
            }
            direction = step
            if duration > 0 {
                slide?.update(owner, source: source, step: step, delta: delta)
            }
        case .changed:
            guard enabled, duration > 0, let direction, source.accepts(origin, step: direction) else { return }
            slide?.update(owner, source: source, step: direction, delta: delta)
        case .ended:
            defer { direction = nil; origin = nil }
            guard enabled, let direction, source.accepts(origin, step: direction) else {
                slide?.finish(owner, duration: duration)
                return
            }
            let velocity = source.vertical ? Double(vel.y) : horizontal(vel.x)
            let commit = source.commits(direction, dx: horizontal(trans.x), dy: Double(trans.y), velocity: velocity)
            if let slide, slide.drag != nil {
                slide.finish(owner, duration: duration, commit: commit ? { self.move(direction) } : nil)
            } else if commit {
                move(direction)
            }
        case .cancelled, .failed:
            slide?.finish(owner, duration: duration)
            direction = nil
            origin = nil
        default:
            break
        }
    }
}

private struct PhonePanOverlay: UIViewRepresentable {
    let source: SwipeOrigin
    let enabled: Bool
    let scroll: PlayerScroll
    let excluded: [CGRect]
    let verticalScroll: [CGRect]
    let duration: Double
    let slide: SlideState?
    let move: (Int) -> Void

    func makeUIView(context: Context) -> PhonePanMarker {
        let view = PhonePanMarker()
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        update(view)
        return view
    }

    func updateUIView(_ view: PhonePanMarker, context: Context) {
        update(view)
    }

    static func dismantleUIView(_ view: PhonePanMarker, coordinator: ()) {
        view.detach()
    }

    private func update(_ view: PhonePanMarker) {
        view.source = source
        view.enabled = enabled
        view.scroll = scroll
        view.excluded = excluded
        view.verticalScroll = verticalScroll
        view.duration = duration
        view.slide = slide
        view.move = move
    }
}

private struct PhoneDrag: ViewModifier {
    let source: SwipeOrigin
    let enabled: Bool
    var scroll: PlayerScroll = .fits
    var followsSettingsRoot = false
    let move: (Int) -> Void
    @Environment(\.routeSlide) private var routeSlide
    @Environment(\.pageSlide) private var pageSlide
    @Environment(\.isEnabled) private var interactive
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.phoneAppearance) private var appearance
    @State private var excluded: [CGRect] = []
    @State private var verticalScroll: [CGRect] = []

    private var slide: SlideState? {
        if case .page = source { return pageSlide }
        if case .player = source { return nil }
        if source == .settings && !followsSettingsRoot { return nil }
        return routeSlide
    }

    private var duration: Double { reduced ? 0 : appearance.motion.duration }

    func body(content: Content) -> some View {
        content
            .onPreferenceChange(HorizontalRegion.self) { excluded = $0 }
            .onPreferenceChange(VerticalRegion.self) { verticalScroll = $0 }
            .background(
                PhonePanOverlay(
                    source: source,
                    enabled: enabled && interactive,
                    scroll: scroll,
                    excluded: excluded,
                    verticalScroll: verticalScroll,
                    duration: duration,
                    slide: slide,
                    move: move
                )
            )
            .onChange(of: source) { next in
                if let drag = slide?.drag, !next.accepts(drag.source, step: drag.step) {
                    slide?.reset()
                }
            }
            .onChange(of: enabled) { enabled in
                if !enabled, let drag = slide?.drag, drag.source == source {
                    slide?.reset()
                }
            }
    }
}

@MainActor
private final class PopGestureDelegate: NSObject, UIGestureRecognizerDelegate {
    weak var navigationController: UINavigationController?
    var enabled = true

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard enabled, let nav = navigationController else { return false }
        return nav.viewControllers.count > 1 && nav.transitionCoordinator == nil
    }
}

@MainActor
final class InteractivePopProbeViewController: UIViewController {
    var popEnabled = true
    private let popDelegate = PopGestureDelegate()

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        apply()
    }

    func apply() {
        guard let nav = navigationController,
              let pop = nav.interactivePopGestureRecognizer else { return }
        popDelegate.navigationController = nav
        popDelegate.enabled = popEnabled
        let canPop = popEnabled && nav.viewControllers.count > 1
        pop.isEnabled = canPop
        pop.delegate = popDelegate
    }

    func teardown() {
        guard let nav = navigationController,
              let pop = nav.interactivePopGestureRecognizer else { return }
        if nav.viewControllers.count <= 1 {
            pop.isEnabled = false
        }
    }
}

struct InteractivePopEnabler: UIViewControllerRepresentable {
    var enabled: Bool = true

    func makeUIViewController(context: Context) -> InteractivePopProbeViewController {
        let controller = InteractivePopProbeViewController()
        controller.popEnabled = enabled
        return controller
    }

    func updateUIViewController(_ uiViewController: InteractivePopProbeViewController, context: Context) {
        uiViewController.popEnabled = enabled
        uiViewController.apply()
    }

    static func dismantleUIViewController(_ uiViewController: InteractivePopProbeViewController, coordinator: ()) {
        uiViewController.teardown()
    }
}

// Prevent UISheetPresentationController's pull-down dismiss pan from hijacking
// vertical fine-scrubbing once a horizontal seek begins on PlaybackBar.
@MainActor
private final class SeekBarSheetMarker: UIView, UIGestureRecognizerDelegate {
    var enabled = true
    private weak var hostView: UIView?
    private var recognizer: UIPanGestureRecognizer?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { attach() }
        else { detach() }
    }

    func attach() {
        guard recognizer == nil, let target = resolveHost() else { return }
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.cancelsTouchesInView = false
        pan.delaysTouchesBegan = false
        pan.maximumNumberOfTouches = 1
        pan.delegate = self
        target.addGestureRecognizer(pan)
        hostView = target
        recognizer = pan
    }

    func detach() {
        if let recognizer, let hostView {
            hostView.removeGestureRecognizer(recognizer)
        }
        recognizer = nil
        hostView = nil
    }

    private func resolveHost() -> UIView? {
        var current = superview
        var best: UIView? = superview
        while let view = current {
            if view.next is UIViewController {
                best = view
                break
            }
            best = view
            current = view.superview
        }
        return best
    }

    private func isInsideHost(_ other: UIGestureRecognizer) -> Bool {
        guard let hostView, let otherView = other.view else { return false }
        return otherView === hostView || otherView.isDescendant(of: hostView)
    }

    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard enabled, let pan = gestureRecognizer as? UIPanGestureRecognizer,
              let host = hostView, window != nil else { return false }
        let point = pan.location(in: self)
        let displacement = pan.translation(in: self)
        let localStart = CGPoint(x: point.x - displacement.x, y: point.y - displacement.y)
        guard bounds.contains(localStart) else { return false }
        let vel = pan.velocity(in: host)
        let trans = pan.translation(in: host)
        let (dx, dy) = SwipeOrigin.vector(x: Double(trans.x), y: Double(trans.y),
                                         vx: Double(vel.x), vy: Double(vel.y))
        return abs(dx) >= abs(dy)
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        isInsideHost(otherGestureRecognizer)
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        otherGestureRecognizer is UIPanGestureRecognizer && !isInsideHost(otherGestureRecognizer)
    }

    @objc private func handlePan(_ pan: UIPanGestureRecognizer) {}
}

private struct SeekBarSheetOverlay: UIViewRepresentable {
    let enabled: Bool

    func makeUIView(context: Context) -> SeekBarSheetMarker {
        let view = SeekBarSheetMarker()
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        view.enabled = enabled
        return view
    }

    func updateUIView(_ view: SeekBarSheetMarker, context: Context) {
        view.enabled = enabled
    }

    static func dismantleUIView(_ view: SeekBarSheetMarker, coordinator: ()) {
        view.detach()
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
    var pendingTrack = false
    let move: (Int) -> Void
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    func body(content: Content) -> some View {
        content.modifier(PhoneDrag(source: .page(page), enabled: true, move: move))
            .modifier(PhoneSlideLayers(route: page.id, local: true) { _, step in
                GeometryReader { area in
                    if let pin = neighbor(step) {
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
    func sectionSwipe(_ page: SwipePage?, move: @escaping (Int) -> Void) -> some View {
        modifier(PhoneDrag(source: .section(page ?? SwipePage(id: "", label: "", previous: false, next: false)),
                           enabled: page != nil, move: move))
    }

    func settingsPage<Page: View>(presented: Bool, @ViewBuilder page: @escaping () -> Page) -> some View {
        modifier(PhoneSettingsPage(presented: presented, page: page))
    }

    func settingsEdgeBack(enabled: Bool, root: Bool = false, back: @escaping () -> Void) -> some View {
        modifier(PhoneDrag(source: .settings, enabled: enabled, followsSettingsRoot: root) { _ in back() })
    }

    func interactivePop(enabled: Bool = true) -> some View {
        background(InteractivePopEnabler(enabled: enabled))
    }

    func seekBarSheetGuard(enabled: Bool = true) -> some View {
        background(SeekBarSheetOverlay(enabled: enabled))
    }
    #endif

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
