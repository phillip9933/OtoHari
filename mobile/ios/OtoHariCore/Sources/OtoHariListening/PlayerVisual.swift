#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

struct VisualChoices: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    var open: (() -> Void)? = nil
    var menuRow = false
    var fullVisual: ((Visualizer) -> Void)? = nil
    @State private var pendingSignal: Visualizer?
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @State private var selecting = false

    private var value: String { fullVisual != nil ? language[.fullScreen] : mode.playbackMode.label(language) }

    var body: some View {
        Group {
            if menuRow {
                Button { selecting = true } label: {
                    HStack(spacing: 14) {
                        AppGlyph(name: "audio_lines").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(language[.playbackVisual]).foregroundStyle(colors.text)
                            Text(value).font(.caption).foregroundStyle(colors.muted)
                        }
                        .multilineTextAlignment(.leading)
                        Spacer(minLength: 8)
                        AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
                    }
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            } else if open != nil {
                Button { selecting = true } label: {
                    Label(language[.playbackVisual], systemImage: "waveform")
                }
                #if os(iOS)
                .listeningSecondary()
                #endif
            } else {
                Button { selecting = true } label: {
                    Label(language[.playbackVisual], systemImage: "waveform")
                        .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                }
            }
        }
        .accessibilityLabel(Text(language[.playbackVisual]))
        .accessibilityValue(Text(value))
        .sheet(isPresented: $selecting, onDismiss: {
            guard let style = pendingSignal else { return }
            pendingSignal = nil
            if let fullVisual { fullVisual(style) } else { open?() }
        }) {
            VisualStylePicker(current: fullVisual == nil ? mode.playbackMode : nil,
                              fullScreen: fullVisual != nil, selecting: $selecting) { pendingSignal = $0 }
        }
    }
}

/// The Audio menu and a long press on a live visual use the same style catalogue.
/// Full-screen playback never changes the layout's artwork override.
private struct VisualStylePicker: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var textSize
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.defaultSignal
    @AppStorage(VisualPalette.preference) private var palette = VisualPalette.auto
    @AppStorage(VisualSpeed.preference) private var motionSpeed = VisualSpeed.normal
    let current: Visualizer?
    let fullScreen: Bool
    @Binding var selecting: Bool
    let selected: (Visualizer) -> Void
    @State private var selectedGroup: Visualizer.PickerGroup?

    private var group: Visualizer.PickerGroup {
        selectedGroup ?? (current?.pickerGroup == .retro ? .retro : .modern)
    }

    private func choose(_ style: Visualizer) {
        selecting = false
        if style.audioReactive { lastSignal = style }
        else if mode.audioReactive { lastSignal = mode.upgraded }
        if !fullScreen { mode = style }
        selected(style)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(language[.playbackVisual])
                        .font(.title2.bold())
                        .foregroundStyle(colors.heading)
                        .accessibilityAddTraits(.isHeader)
                    if fullScreen {
                        Text(language[.visualFull]).font(.caption).foregroundStyle(colors.muted)
                    } else if mode.audioReactive {
                        Text(language[.visualReplace]).font(.caption).foregroundStyle(colors.muted)
                    }
                }
                Spacer(minLength: 8)
                #if os(iOS)
                SubpageIconButton(label: language[.close], icon: "x") { selecting = false }
                #else
                Button(language[.close]) { selecting = false }
                #endif
            }
            Picker(language[.playbackVisual], selection: Binding(get: { group }, set: { selectedGroup = $0 })) {
                ForEach([Visualizer.PickerGroup.modern, .retro], id: \.self) { option in
                    Text(option.label(language)).tag(option)
                }
            }
            .pickerStyle(.segmented)
            .frame(minHeight: 44)
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 26 : 18) {
                    if !fullScreen && mode.audioReactive {
                        Button { choose(.none) } label: {
                            Label(language[.visualNone], systemImage: "photo")
                        }
                        #if os(iOS)
                        .listeningSecondary()
                        #endif
                    }
                    #if os(iOS)
                    DisclosureGroup(language[.visualOptions]) {
                        paletteAndSpeedCard
                    }.font(.subheadline.weight(.semibold)).tint(colors.accent)
                    #else
                    paletteAndSpeedCard
                    #endif
                    let columns = Array(
                        repeating: GridItem(.flexible(minimum: 0), spacing: television ? 18 : 10, alignment: .top),
                        count: television ? 3 : (textSize.isAccessibilitySize ? 1 : 2)
                    )
                    LazyVGrid(columns: columns, spacing: television ? 18 : 10) {
                        ForEach(group.styles) { style in
                            VisualChoiceCard(style: style, label: style.label(language), active: current == style) {
                                choose(style)
                            }
                        }
                    }
                }
                .padding(.bottom, 12)
            }
            .id(group)
        }
        .padding(television ? 60 : 20)
        .listeningSheetSurface()
        #if os(iOS)
        .presentationDragIndicator(.visible)
        #else
        .onExitCommand { selecting = false }
        #endif
    }

    private var paletteAndSpeedCard: some View {
        VStack(alignment: .leading, spacing: television ? 14 : 10) {
            #if os(tvOS)
            Text(language[.visualOptions])
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(colors.heading)
                .accessibilityAddTraits(.isHeader)
            #endif

            VStack(alignment: .leading, spacing: 6) {
                Text(language[.visualPaletteName])
                    .font(.caption.weight(.medium))
                    .foregroundStyle(colors.muted)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: television ? 12 : 8) {
                        ForEach(VisualPalette.allCases, id: \.self) { option in
                            let swatch: Color = option.primaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? colors.accent
                            visualOptionChip(title: option.title, swatch: swatch, active: palette == option) {
                                palette = option
                            }
                        }
                    }
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                Text(language[.visualMotionSpeed])
                    .font(.caption.weight(.medium))
                    .foregroundStyle(colors.muted)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: television ? 12 : 8) {
                        ForEach(VisualSpeed.allCases, id: \.self) { option in
                            visualOptionChip(title: option.title, swatch: nil, active: motionSpeed == option) {
                                motionSpeed = option
                            }
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay {
            RoundedRectangle(cornerRadius: 14)
                .strokeBorder((colors.controlEdge ?? colors.line).opacity(0.48), lineWidth: 1)
        }
    }

    @ViewBuilder
    private func visualOptionChip(title: String, swatch: Color?, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let swatch {
                    Circle()
                        .fill(swatch)
                        .frame(width: 10, height: 10)
                        .overlay(Circle().strokeBorder(colors.text.opacity(0.25), lineWidth: 0.75))
                        .accessibilityHidden(true)
                }
                Text(title)
                    .font(.subheadline.weight(active ? .semibold : .medium))
                    .foregroundStyle(active ? colors.accent : colors.text)
                    .lineLimit(1)
            }
            .padding(.horizontal, television ? 16 : 12)
            .frame(minHeight: television ? 48 : 44)
            .background {
                if active {
                    Capsule().fill(colors.accent.opacity(0.14))
                } else {
                    Color.clear.phoneSurface(colors.phoneRaised, in: Capsule(), role: .control)
                }
            }
            .overlay {
                Capsule().strokeBorder(
                    active ? colors.accent : (colors.controlEdge ?? colors.line).opacity(0.48),
                    lineWidth: active ? 1.5 : 1
                )
            }
            .contentShape(Capsule())
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #else
        .buttonStyle(.card)
        #endif
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

private struct VisualChoiceCard: View {
    @Environment(\.listeningColors) private var colors
    let style: Visualizer
    let label: String
    let active: Bool
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 14)
        Button(action: action) {
            VStack(alignment: .leading, spacing: 8) {
                Color.clear.aspectRatio(1.75, contentMode: .fit)
                    .overlay { SceneArtwork(style: style) }
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay(alignment: .topTrailing) {
                        if active {
                            Image(systemName: "checkmark")
                                .font(.caption2.bold())
                                .foregroundStyle(colors.onAction)
                                .frame(width: 22, height: 22)
                                .background(colors.action, in: Circle())
                                .padding(6)
                        }
                    }
                Text(label)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(active ? colors.accent : colors.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(10)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(active ? colors.accent.opacity(0.11) : colors.surface, in: shape)
            .overlay {
                shape.strokeBorder(active ? colors.accent : (colors.controlEdge ?? colors.line).opacity(0.45),
                                   lineWidth: active ? 2 : 1)
            }
            .contentShape(shape)
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #else
        .buttonStyle(.card)
        #endif
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// Frames rendered from the packaged shaders. The picker never spins up a GPU
/// pipeline or acquires a visual audio observer for each visible choice.
private struct SceneArtwork: View {
    let style: Visualizer

    var body: some View {
        if let index = style.sceneIndex,
           let image = UIImage(named: "VisualScenes/\(index).png", in: .module, compatibleWith: nil) {
            Image(uiImage: image).resizable().scaledToFill().accessibilityHidden(true)
        } else {
            Image(systemName: "waveform").accessibilityHidden(true)
        }
    }
}

struct FullVisual: View {
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let style: Visualizer
    let change: (Visualizer) -> Void
    let close: () -> Void
    @Environment(\.appLanguage) private var language
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.defaultSignal
    @FocusState private var closeFocused: Bool

    var body: some View {
        VStack {
            VStack {
                ZStack {
                    Color.black
                    if (!player.rendering || player.failed), let track = player.current {
                        GeometryReader { bounds in
                            AlbumThumbnail(session: session, id: track.artworkKey,
                                           side: min(bounds.size.width, bounds.size.height), currentPlayer: player)
                        }
                    }
                    PlayerVisual(player: player, overrideMode: style, change: change)
                }.aspectRatio(1, contentMode: .fit)
                if let track = player.current {
                    Text(track.title).font(.title3.bold()).lineLimit(1)
                    Text(track.artistName).foregroundStyle(.secondary).lineLimit(1)
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            HStack {
                Button(language[.close], action: close).focused($closeFocused)
                Spacer()
                Button {
                    let next = style.nextSignal
                    lastSignal = next
                    change(next)
                } label: {
                    Label(language[.visualNext], systemImage: "chevron.right")
                        #if os(iOS)
                        .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                        #endif
                }
                .accessibilityValue(Text(style.upgraded.label(language)))
                Spacer()
                Button(action: player.toggle) {
                    Label(player.playing ? language[.pause] : language[.play],
                          systemImage: player.playing ? "pause.fill" : "play.fill")
                }.labelStyle(.iconOnly)
            }
            #if os(iOS)
            .listeningSecondary().controlSize(.large)
            #endif
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        .onAppear { closeFocused = true }
        #endif
    }
}

final class VisualLiveBuffer: ObservableObject {
    private(set) var revision = 0
    var targetBands = Array(repeating: 0.0, count: 8)
    var smoothedBands = Array(repeating: 0.0, count: 8)
    var peakHold = PeakHoldMeter(count: 20)
    var history = [[Double]]()
    var waterfallHistory = [[Double]]()
    var phase: Double = 0
    private var lastDate: Date?
    private var waterfallTimer: Double = 0

    func reset() {
        revision &+= 1
        targetBands = Array(repeating: 0.0, count: 8)
        smoothedBands = Array(repeating: 0.0, count: 8)
        peakHold = PeakHoldMeter(count: 20)
        history.removeAll()
        waterfallHistory.removeAll()
        phase = 0
        lastDate = nil
        waterfallTimer = 0
    }

    func push(_ sample: [Double]) {
        guard sample.count == 8, sample.allSatisfy({ $0.isFinite && (0...1).contains($0) }) else {
            history.removeAll()
            waterfallHistory.removeAll()
            return
        }
        targetBands = sample
        history.append(sample)
        if history.count > 10 { history.removeFirst() }
    }

    func step(at date: Date, reduced: Bool, speed: VisualSpeed = .normal) {
        let dt = lastDate.map { min(0.05, max(0, date.timeIntervalSince($0))) } ?? (1.0 / 60.0)
        lastDate = date
        let rate = reduced ? 1.0 : speed.multiplier
        for i in 0..<8 {
            if reduced {
                smoothedBands[i] = targetBands[i]
            } else {
                let alpha = targetBands[i] > smoothedBands[i] ? min(1, dt * 26 * rate) : min(1, dt * 13 * rate)
                smoothedBands[i] += (targetBands[i] - smoothedBands[i]) * alpha
            }
        }
        peakHold.update(bands: smoothedBands, dt: dt * rate, reducedMotion: reduced)
        if reduced {
            waterfallHistory = [smoothedBands]
        } else {
            waterfallTimer += dt * rate
            if waterfallHistory.isEmpty || waterfallTimer >= (1.0 / 28.0) {
                waterfallTimer = 0
                waterfallHistory.append(smoothedBands)
                if waterfallHistory.count > 44 { waterfallHistory.removeFirst() }
            }
            let energy = AudioEnergy(bands: smoothedBands)
            phase = (phase + dt * rate * (1.25 + energy.bass * 1.8 + energy.treble * 0.8))
                .truncatingRemainder(dividingBy: 1000 * Double.pi)
        }
    }
}

/// Overlay the current artwork only while the player is visible and playing.
/// Each observer releases its own lease even when a sheet covers Now Playing.
struct PlayerVisual: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ObservedObject var player: LibraryPlayer
    var backdrop = false
    var overrideMode: Visualizer? = nil
    var change: ((Visualizer) -> Void)? = nil
    #if os(iOS)
    @State private var selecting = false
    #endif
    @AppStorage(Visualizer.preference) private var selected = Visualizer.none
    @AppStorage(VisualPalette.preference) private var palette = VisualPalette.auto
    @AppStorage(VisualSpeed.preference) private var speed = VisualSpeed.normal
    private var mode: Visualizer { (overrideMode ?? selected).playbackMode }
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @StateObject private var liveBuffer = VisualLiveBuffer()
    @State private var unavailable = false

    var body: some View {
        if mode.audioReactive && phase == .active {
            let label = player.rendering && unavailable ? language[.visualMissing] : mode.label(language)
            ZStack {
                // Preserve the touch surface when paused, while releasing the audio observer.
                Color.clear
                if player.rendering && !player.failed {
                    canvas.task(id: mode) { await observe() }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(label))
            #if os(iOS)
            .contentShape(Rectangle())
            .onLongPressGesture { selecting = true }
            .accessibilityIdentifier("playback-visualizer")
            .accessibilityAction(named: Text(language[.playbackVisual])) { selecting = true }
            .contextualPopoverOrSheet(isPresented: $selecting) {
                VisualStylePicker(current: mode, fullScreen: overrideMode != nil, selecting: $selecting) { style in
                    change?(style)
                }
            }
            #endif
        }
    }

    private var canvas: some View {
        ZStack {
            if unavailable {
                Text(language[.visualMissing]).font(.caption)
                    .padding(8).background(.black.opacity(0.8), in: Capsule())
            } else if let scene = mode.sceneIndex {
                LiveScene(mode: mode, scene: scene, buffer: liveBuffer, accent: colors.accent, palette: palette,
                          speed: speed, reduced: reduced, backdrop: backdrop)
                    .id(mode)
            }
        }
    }

    @MainActor
    private func observe() async {
        liveBuffer.reset()
        unavailable = false
        let token = player.observeVisuals(bands: true)
        defer { player.stopVisuals(token) }
        var waiting = 0
        var occurrence = player.occurrence
        while !Task.isCancelled {
            if occurrence != player.occurrence {
                occurrence = player.occurrence
                liveBuffer.reset()
                waiting = 0
            }
            do {
                if let sample = player.visualSample(bands: true), sample.count == 8,
                   sample.allSatisfy({ $0.isFinite && (0...1).contains($0) }) {
                    waiting = 0
                    unavailable = false
                    liveBuffer.push(sample)
                    try await Task.sleep(nanoseconds: reduced ? 500_000_000 : (backdrop ? 41_666_667 : 16_666_667))
                } else {
                    if waiting == 0 { liveBuffer.reset() }
                    waiting += 125
                    unavailable = waiting >= 1600
                    try await Task.sleep(nanoseconds: 125_000_000)
                }
            } catch { return }
        }
    }
}

private struct LiveScene: View {
    let mode: Visualizer
    let scene: Int
    let buffer: VisualLiveBuffer
    let accent: Color
    let palette: VisualPalette
    let speed: VisualSpeed
    let reduced: Bool
    let backdrop: Bool
    @State private var failed = false
    @State private var ready = false

    var body: some View {
        if failed || !MetalSceneView.available {
            TimelineView(.animation(minimumInterval: reduced ? 0.5 : 1.0 / (backdrop ? 24 : 60))) { timeline in
                LiveVisualizerCanvas(mode: mode.canvasFallback, buffer: buffer, date: timeline.date,
                                     accent: accent, palette: palette, speed: speed, reduced: reduced)
            }
        } else {
            Color.black.overlay {
                MetalSceneView(scene: scene, buffer: buffer, accent: accent, palette: palette,
                               speed: speed, reduced: reduced, backdrop: backdrop,
                               onReady: { ready = true }, onFailure: { failed = true })
                    .allowsHitTesting(false)
                if !ready { SceneArtwork(style: mode) }
            }.clipped()
        }
    }
}

private struct LiveVisualizerCanvas: View {
    let mode: Visualizer
    let buffer: VisualLiveBuffer
    let date: Date
    let accent: Color
    let palette: VisualPalette
    let speed: VisualSpeed
    let reduced: Bool

    private var resolvedAccent: Color {
        palette.primaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? accent
    }

    private var resolvedSecondary: Color {
        palette.secondaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? Color(red: 0.16, green: 0.78, blue: 0.96)
    }

    private var resolvedHighlight: Color {
        let hl = palette.highlightRGB
        return Color(red: hl.0, green: hl.1, blue: hl.2)
    }

    var body: some View {
        Canvas { context, size in
            buffer.step(at: date, reduced: reduced, speed: speed)
            switch mode {
            case .winampBars: drawWinampBars(context, size: size)
            case .phosphorScope: drawPhosphorScope(context, size: size)
            case .plasmaFlow: drawPlasmaFlow(context, size: size)
            case .ambientHalo: drawAmbientHalo(context, size: size)
            case .stargate3D, .nebulaWarp, .frequencyPeaks, .silkPhase,
                 .coronaHalo, .kaleidoscope, .galaxyDrift, .spectrogram, .laserGrid,
                 .floatingDiscs3D, .emberFlow, .prismBloom:
                PlayerVisualVibes.draw(mode, context: context, size: size, buffer: buffer,
                                       accent: accent, palette: palette, speed: speed, reduced: reduced)
            default: break
            }
        }
    }

    private func drawWinampBars(_ context: GraphicsContext, size: CGSize) {
        let w = size.width
        let h = size.height
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.025, green: 0.038, blue: 0.062)))
        let insetX = w * 0.06
        let topPad = h * 0.11
        let bottomPad = h * 0.14
        let plotH = max(1, h - topPad - bottomPad)
        let plotW = max(1, w - insetX * 2)
        let bars = buffer.peakHold.bars
        let peaks = buffer.peakHold.peaks
        let count = bars.count
        let colStep = plotW / CGFloat(count)
        let barW = max(3, colStep * 0.72)
        let segments = 18
        let segStep = plotH / CGFloat(segments)
        let segH = max(1.5, segStep * 0.70)
        let activeAccent = resolvedAccent
        let activeSecondary = resolvedSecondary
        let activeHighlight = resolvedHighlight

        for i in 0..<count {
            let x = insetX + CGFloat(i) * colStep + (colStep - barW) * 0.5
            let level = bars[i]
            let peak = peaks[i]
            for seg in 0..<segments {
                let threshold = Double(seg + 1) / Double(segments)
                let y = h - bottomPad - CGFloat(seg + 1) * segStep + (segStep - segH) * 0.5
                let color: Color
                if palette == .auto {
                    if threshold > 0.82 {
                        color = Color(red: 1.0, green: 0.24, blue: 0.22)
                    } else if threshold > 0.55 {
                        let mix = (threshold - 0.55) / 0.27
                        color = Color(red: 1.0, green: 0.88 - mix * 0.30, blue: 0.08)
                    } else {
                        let mix = threshold / 0.55
                        color = Color(red: 0.18 + mix * 0.45, green: 0.90 + mix * 0.08, blue: 0.30 - mix * 0.20)
                    }
                } else if threshold > 0.82 {
                    color = activeHighlight
                } else if threshold > 0.55 {
                    color = activeAccent
                } else {
                    color = activeSecondary
                }
                let lit = level >= threshold - (0.5 / Double(segments))
                let segPath = Path(roundedRect: CGRect(x: x, y: y, width: barW, height: segH), cornerRadius: 1.5)
                context.fill(segPath, with: .color(color.opacity(lit ? 0.95 : 0.08)))
            }
            let capY = max(topPad, min(h - bottomPad - 3, h - bottomPad - CGFloat(peak) * plotH - 3))
            let capRect = CGRect(x: x, y: capY, width: barW, height: max(2.5, segH * 0.75))
            context.fill(Path(roundedRect: capRect.insetBy(dx: -1, dy: -1), cornerRadius: 1.5),
                         with: .color(activeAccent.opacity(0.28)))
            context.fill(Path(roundedRect: capRect, cornerRadius: 1),
                         with: .color(palette == .auto ? Color(red: 0.95, green: 1.0, blue: 0.96) : activeHighlight))
        }
    }

    private func drawPhosphorScope(_ context: GraphicsContext, size: CGSize) {
        let w = size.width
        let h = size.height
        let phosphor = palette == .auto ? Color(red: 0.22, green: 1.0, blue: 0.54) : resolvedAccent
        let coreColor = palette == .auto ? Color(red: 0.88, green: 1.0, blue: 0.93) : resolvedHighlight
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.014, green: 0.048, blue: 0.028)))

        // Subtle CRT graticule
        let gridColor = (palette == .auto ? Color(red: 0.22, green: 0.85, blue: 0.48) : phosphor).opacity(0.11)
        for step in 1..<8 {
            let x = w * CGFloat(step) / 8
            var vLine = Path()
            vLine.move(to: CGPoint(x: x, y: h * 0.08))
            vLine.addLine(to: CGPoint(x: x, y: h * 0.92))
            context.stroke(vLine, with: .color(gridColor), lineWidth: step == 4 ? 1.2 : 0.7)
        }
        for step in 1..<6 {
            let y = h * CGFloat(step) / 6
            var hLine = Path()
            hLine.move(to: CGPoint(x: w * 0.06, y: y))
            hLine.addLine(to: CGPoint(x: w * 0.94, y: y))
            context.stroke(hLine, with: .color(gridColor), lineWidth: step == 3 ? 1.2 : 0.7)
        }

        let frames = reduced ? [buffer.smoothedBands] : (buffer.history.isEmpty ? [buffer.smoothedBands] : buffer.history)
        let total = frames.count
        for (idx, frame) in frames.enumerated() {
            let isCurrent = idx == total - 1
            let ageRatio = total > 1 ? Double(idx + 1) / Double(total) : 1.0
            let energy = AudioEnergy(bands: frame)
            let phaseShift = buffer.phase - Double(total - 1 - idx) * 0.14
            var wave = Path()
            let samples = 120
            for i in 0...samples {
                let t = Double(i) / Double(samples)
                let x = w * 0.06 + t * w * 0.88
                var sum = 0.0
                for b in 0..<8 {
                    let freq = Double(b + 1) * 1.5 * Double.pi
                    sum += sin(t * freq * 2.0 + phaseShift * (1.0 + Double(b) * 0.25)) * frame[b]
                }
                let amp = (sum / 4.2) * h * 0.34
                let y = min(h * 0.90, max(h * 0.10, h * 0.50 + amp))
                let pt = CGPoint(x: x, y: y)
                if i == 0 { wave.move(to: pt) } else { wave.addLine(to: pt) }
            }
            if isCurrent {
                // Subtle Lissajous orbital trace driven by bass vs treble energy
                var lissajous = Path()
                let center = CGPoint(x: w / 2, y: h / 2)
                let rx = w * (0.14 + energy.bass * 0.16)
                let ry = h * (0.12 + energy.treble * 0.16)
                for i in 0...96 {
                    let t = Double(i) / 96 * Double.pi * 2
                    let lx = center.x + sin(t * 2 + phaseShift) * rx
                    let ly = center.y + cos(t * 3 + energy.mid * 2.4) * ry
                    let pt = CGPoint(x: lx, y: ly)
                    if i == 0 { lissajous.move(to: pt) } else { lissajous.addLine(to: pt) }
                }
                lissajous.closeSubpath()
                context.stroke(lissajous, with: .color(phosphor.opacity(0.16)), lineWidth: 2.2)
                context.stroke(wave, with: .color(phosphor.opacity(0.14)), lineWidth: 11)
                context.stroke(wave, with: .color(phosphor.opacity(0.36)), lineWidth: 4.5)
                context.stroke(wave, with: .color(coreColor), lineWidth: 1.9)
            } else {
                context.stroke(wave, with: .color(phosphor.opacity(0.05 + 0.22 * ageRatio)), lineWidth: 2.2)
            }
        }
    }

    private func drawPlasmaFlow(_ context: GraphicsContext, size: CGSize) {
        let w = size.width
        let h = size.height
        let energy = AudioEnergy(bands: buffer.smoothedBands)
        let p = reduced ? 0.6 : buffer.phase
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.025, green: 0.028, blue: 0.068)))
        let activeAccent = resolvedAccent
        let activeSecondary = resolvedSecondary
        let activeHighlight = resolvedHighlight

        // Swirling plasma fields driven by bass/mid/treble
        let orbs: [(Color, Double, Double, Double)] = [
            (palette == .auto ? Color(red: 0.85, green: 0.25, blue: 0.72) : activeSecondary,
             0.32 + 0.22 * cos(p * 0.65), 0.38 + 0.18 * sin(p * 0.55), 0.34 + energy.bass * 0.22),
            (palette == .auto ? Color(red: 0.16, green: 0.78, blue: 0.96) : activeHighlight,
             0.68 + 0.20 * sin(p * 0.48), 0.44 + 0.20 * cos(p * 0.62), 0.32 + energy.mid * 0.20),
            (activeAccent, 0.50 + 0.22 * sin(p * 0.75 + 1.4), 0.62 + 0.16 * cos(p * 0.52 + 0.9), 0.30 + energy.treble * 0.22)
        ]
        for (color, nx, ny, nr) in orbs {
            let center = CGPoint(x: w * nx, y: h * ny)
            let radius = min(w, h) * nr
            let grad = Gradient(colors: [color.opacity(0.38), color.opacity(0.10), .clear])
            context.fill(Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)),
                         with: .radialGradient(grad, center: center, startRadius: 0, endRadius: radius))
        }

        // Multi-layered harmonic ribbons
        let ribbonColors: [Color] = palette == .auto ? [
            Color(red: 0.96, green: 0.40, blue: 0.78),
            Color(red: 0.32, green: 0.86, blue: 1.0),
            accent,
            Color(red: 0.66, green: 0.45, blue: 1.0),
            Color(red: 1.0, green: 0.82, blue: 0.42)
        ] : [
            activeAccent,
            activeSecondary,
            activeHighlight,
            activeAccent.opacity(0.85),
            activeSecondary.opacity(0.85)
        ]
        for (idx, color) in ribbonColors.enumerated() {
            let layer = Double(idx)
            var ribbon = Path()
            let steps = 80
            for i in 0...steps {
                let t = Double(i) / Double(steps)
                let x = t * w
                let w1 = sin(t * .pi * (2.2 + layer * 0.45) + p * (0.9 + layer * 0.14)) * h * (0.08 + energy.bass * 0.16)
                let w2 = cos(t * .pi * (4.6 - layer * 0.3) - p * 1.15) * h * (0.04 + energy.mid * 0.11)
                let w3 = sin(t * .pi * 8.0 + p * 1.8 + layer) * h * (0.02 + energy.treble * 0.06)
                let y = h * (0.34 + layer * 0.08) + w1 + w2 + w3
                let pt = CGPoint(x: x, y: min(h * 0.90, max(h * 0.10, y)))
                if i == 0 { ribbon.move(to: pt) } else { ribbon.addLine(to: pt) }
            }
            context.stroke(ribbon, with: .color(color.opacity(0.24)), lineWidth: 9)
            context.stroke(ribbon, with: .color(color.opacity(0.88)), lineWidth: 2.4)
        }
    }

    private func drawAmbientHalo(_ context: GraphicsContext, size: CGSize) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w / 2, y: h / 2)
        let energy = AudioEnergy(bands: buffer.smoothedBands)
        let p = reduced ? 0.0 : buffer.phase * 0.35
        let activeAccent = resolvedAccent
        let activeHighlight = palette == .auto ? Color.white : resolvedHighlight

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.024, green: 0.036, blue: 0.062)))
        let washR = side * (0.44 + energy.bass * 0.10)
        context.fill(Path(ellipseIn: CGRect(x: center.x - washR, y: center.y - washR, width: washR * 2, height: washR * 2)),
                     with: .radialGradient(Gradient(colors: [activeAccent.opacity(0.26 + energy.overall * 0.18), .clear]),
                                           center: center, startRadius: 0, endRadius: washR))

        // Concentric breathing rings
        for ring in 0..<4 {
            let frac = Double(ring) / 3.0
            let r = side * (0.13 + frac * 0.24 + energy.bass * (0.03 + frac * 0.035))
            let circle = Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2))
            context.stroke(circle, with: .color(activeAccent.opacity(0.45 - frac * 0.24)), lineWidth: 1.8 - frac * 0.6)
        }

        // Symmetrical radial audio-reactive petals
        var petal = Path()
        let steps = 96
        for i in 0...steps {
            let t = Double(i) / Double(steps)
            let angle = t * Double.pi * 2 + p
            let mirrored = abs(((t * 2.0).truncatingRemainder(dividingBy: 2.0)) - 1.0)
            let pos = mirrored * 7.0
            let left = Int(pos)
            let u = pos - Double(left)
            let a = buffer.smoothedBands[min(left, 7)]
            let b = buffer.smoothedBands[min(left + 1, 7)]
            let bandVal = a + (b - a) * u * u * (3 - 2 * u)
            let radius = side * (0.18 + bandVal * 0.21 + energy.mid * 0.04)
            let pt = CGPoint(x: center.x + cos(angle) * radius, y: center.y + sin(angle) * radius)
            if i == 0 { petal.move(to: pt) } else { petal.addLine(to: pt) }
        }
        petal.closeSubpath()
        context.fill(petal, with: .color(activeAccent.opacity(0.16 + energy.overall * 0.12)))
        context.stroke(petal, with: .color(activeAccent.opacity(0.32)), lineWidth: 8)
        context.stroke(petal, with: .color(activeAccent.opacity(0.95)), lineWidth: 2.2)

        let coreR = side * (0.085 + energy.treble * 0.03)
        let core = Path(ellipseIn: CGRect(x: center.x - coreR, y: center.y - coreR, width: coreR * 2, height: coreR * 2))
        context.stroke(core, with: .color(activeHighlight.opacity(0.85)), lineWidth: 1.8)
    }
}
#endif
