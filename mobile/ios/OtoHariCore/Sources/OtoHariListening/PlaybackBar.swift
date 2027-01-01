import Foundation

/// A fixed-width timeline should still offer useful travel after both thumb
/// insets, even when a long clock or larger type would take the whole row.
struct InlineTimelineFit {
    let rail: CGFloat
    let label: CGFloat

    init(width: CGFloat, idealLabel: CGFloat) {
        let available = width.isFinite ? max(0, width) : 0
        let minimum = min(60, available * 0.45)
        let gap = min(8, available * 0.04)
        label = min(max(0, idealLabel), available - minimum - gap)
        rail = available - label - (label > 0 ? gap : 0)
    }
}

#if os(iOS) || os(tvOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariPlayback

struct TimelineDetails: View {
    @Binding var options: TimelineOptions
    var tile: PlayerTile? = nil
    var body: some View {
        PlaybackBarPreview(options: options, tile: tile)
        if options.style == .waveform {
            Text("Uses saved audio first. Streaming can use extra data to read the song. A line appears if analysis is unavailable.")
                .foregroundStyle(.secondary).font(.caption)
        }
        TimeSettings(options: $options)
    }
}

struct TimeSettings: View {
    @Binding var options: TimelineOptions
    var body: some View {
        Toggle("Elapsed time", isOn: Binding(get: { options.elapsed }, set: { options.showElapsed = $0 }))
        Toggle("Total time", isOn: Binding(get: { options.duration }, set: { options.showDuration = $0 }))
        Toggle("Remaining time", isOn: Binding(get: { options.remaining }, set: { options.showRemaining = $0 }))
    }
}

struct PlaybackBarPreview: View {
    let options: TimelineOptions
    var tile: PlayerTile? = nil
    private static let example: [Float] = (0..<112).map { index in
        let i = Double(index)
        return Float(abs(sin(i * 0.13) * cos(i * 0.39) * 0.71 + sin(i * 0.033) * 0.22))
    }
    var body: some View {
        let sample = Rail(style: options.style, progress: 84.0 / 222.0, buffered: 0.72,
                          peaks: Self.example, animate: true, tile: tile)
        #if os(iOS)
        if tile?.phoneTimesBelow == true {
            PhoneGridTimeline(options: options, position: 84, length: 222, rail: sample)
        } else if tile != nil {
            PhoneInlineTimeline(text: options.stamp(position: 84, length: 222), rail: sample)
        } else {
            HStack { sample; TimeLabel(text: options.stamp(position: 84, length: 222)) }
        }
        #else
        HStack { sample; TimeLabel(text: options.stamp(position: 84, length: 222)) }
        #endif
    }
}

private struct TimeLabel: View {
    let text: String
    var body: some View {
        if !text.isEmpty {
            Text(text).font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.68)
                .fixedSize(horizontal: !television, vertical: false)
                .frame(maxWidth: television ? 300 : nil, alignment: .trailing)
                .layoutPriority(1)
        }
    }
}

struct PlaybackWaveform {
    let occurrence: UUID
    let peaks: [Float]
    let partial: Bool
    let status: String?

    init(occurrence: UUID, peaks: [Float], partial: Bool = false, status: String? = nil) {
        self.occurrence = occurrence
        self.peaks = peaks
        self.partial = partial
        self.status = status
    }

    @MainActor static func request(_ player: LibraryPlayer, active: Bool) -> UUID? {
        guard active, !player.failed, player.current != nil, player.isWaveformReady,
              player.duration > 0, player.duration <= 3600 else { return nil }
        return player.occurrence
    }
}

extension View {
    @MainActor func readWaveform(_ player: LibraryPlayer, request: UUID?, result: Binding<PlaybackWaveform?>) -> some View {
        task(id: request) { @MainActor in
            guard let request else { result.wrappedValue = nil; return }
            if result.wrappedValue?.occurrence != request || result.wrappedValue?.peaks.isEmpty == true {
                result.wrappedValue = PlaybackWaveform(occurrence: request, peaks: [], partial: true, status: "Analyzing waveform…")
            }
            let hadLocalSource = player.hasLocalWaveformSource
            let peaks = await player.waveform(for: request) { prefix in
                guard !Task.isCancelled, player.occurrence == request, result.wrappedValue?.occurrence == request,
                      result.wrappedValue?.partial == true else { return }
                let percent = Int((Double(prefix.count) / Double(WaveformEnvelope.bins) * 100).rounded())
                result.wrappedValue = PlaybackWaveform(
                    occurrence: request,
                    peaks: prefix,
                    partial: true,
                    status: "Analyzing · \(percent)%"
                )
            }
            guard !Task.isCancelled, player.occurrence == request, player.isWaveformReady, !player.failed else { return }
            // Keep a complete DN waveform if the higher-resolution scan times out.
            if !peaks.isEmpty || result.wrappedValue?.peaks.isEmpty != false || result.wrappedValue?.partial == true {
                result.wrappedValue = PlaybackWaveform(occurrence: request, peaks: peaks,
                    status: peaks.isEmpty ? "No waveform" : nil)
            }
            // A first scan may time out before a slow original finishes.
            // Reuse playback ticks while visible and retry once, on disk only.
            guard !hadLocalSource, peaks.isEmpty else { return }
            for await _ in player.$position.values {
                guard !Task.isCancelled, player.occurrence == request, player.isWaveformReady, !player.failed else { return }
                guard player.hasLocalWaveformSource else { continue }
                let local = await player.waveform(for: request, bufferOnly: true)
                guard !Task.isCancelled, player.occurrence == request, !local.isEmpty else { return }
                result.wrappedValue = PlaybackWaveform(occurrence: request, peaks: local)
                return
            }
        }
        .task(id: request) { @MainActor in
            guard let request else { return }
            let peaks = await player.serverWaveform(for: request)
            guard !peaks.isEmpty, !Task.isCancelled, player.occurrence == request else { return }
            // Never replace a completed device measurement with the 80-bin preview.
            if let shown = result.wrappedValue, shown.occurrence == request, !shown.partial, !shown.peaks.isEmpty { return }
            result.wrappedValue = PlaybackWaveform(occurrence: request, peaks: peaks)
        }
    }
}

struct PlaybackBar: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var player: LibraryPlayer
    let options: TimelineOptions
    let values: [Float]
    var partial = false
    var status: String? = nil
    var tile: PlayerTile? = nil
    @State private var drag: RailScrub?
    private var position: Double { drag?.seconds ?? player.position }
    private var length: Double { drag?.length ?? player.duration }

    var body: some View {
        Group {
            #if os(iOS)
            if tile?.phoneTimesBelow == true {
                PhoneGridTimeline(options: options, position: position, length: length, rail: rail)
            } else if tile != nil {
                PhoneInlineTimeline(text: options.stamp(position: position, length: length), rail: rail)
            } else { inline }
            #else
            inline
            #endif
        }
        .onChange(of: player.occurrence) { _ in drag = nil }
        .onChange(of: player.canSeek) { if !$0 { drag = nil } }
    }

    private var inline: some View {
        HStack(spacing: 8) {
            rail
            TimeLabel(text: options.stamp(position: position, length: length))
        }
    }

    @ViewBuilder private var rail: some View {
        if player.canSeek {
            #if os(iOS)
            TouchRail(player: player, options: options, peaks: values, partial: partial, status: status, tile: tile, drag: $drag)
                .id(player.occurrence)
            #else
            TelevisionSeek(player: player, style: options.style, peaks: values, partial: partial, tile: tile)
            #endif
        } else { readOnly }
    }

    private var readOnly: some View {
        Rail(style: options.style, progress: player.progress, buffered: player.bufferedProgress,
             peaks: values, animate: player.rendering, partial: partial, status: status, tile: tile)
            .accessibilityElement().accessibilityLabel("Track position").accessibilityValue(player.elapsed)
    }
}

#if os(iOS)
private struct PhoneInlineTimeline<Content: View>: View {
    let text: String
    let rail: Content
    @ScaledMetric(relativeTo: .caption) var captionSize: CGFloat = 12

    var body: some View {
        if text.isEmpty { rail }
        else {
            InlineTimelineLayout {
                rail.frame(maxWidth: .infinity)
                Text(text).font(.caption.monospacedDigit()).lineLimit(1)
                    .allowsTightening(true).minimumScaleFactor(min(1, 10 / max(1, captionSize)))
                    .clipped()
            }
        }
    }
}

private struct InlineTimelineLayout: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        return CGSize(width: width.isFinite ? width : 240, height: min(44, proposal.height ?? 44))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard subviews.count == 2 else { return }
        let label = subviews[1]
        let fit = InlineTimelineFit(width: bounds.width, idealLabel: label.sizeThatFits(.unspecified).width)
        subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading,
                          proposal: ProposedViewSize(width: fit.rail, height: bounds.height))
        label.place(at: CGPoint(x: bounds.maxX, y: bounds.midY), anchor: .trailing,
                    proposal: ProposedViewSize(width: fit.label, height: bounds.height))
    }
}

/// A three-row grid tile can be shorter than the standalone bar plus its labels.
/// Keep the same full-width rail for the sample, live scrubber and read-only state.
struct PhoneGridTimeline<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    let options: TimelineOptions
    let position, length: Double
    let rail: Content

    var body: some View {
        GeometryReader { area in
            let center = area.size.width / 2
            let labels = options.elapsed || options.duration || options.remaining
            let height = min(16, max(0, area.size.height - 12))
            let railY = area.size.height / 2 - (labels ? height / 2 : 0)
            rail.frame(width: area.size.width)
                .position(x: center, y: railY)
            if labels {
                HStack(spacing: 0) {
                    if options.elapsed {
                        Text(TimelineOptions(showDuration: false).stamp(position: position, length: length))
                    }
                    Spacer(minLength: 0)
                    if options.duration || options.remaining {
                        Text(TimelineOptions(showElapsed: false, showDuration: options.duration,
                                             showRemaining: options.remaining).stamp(position: position, length: length))
                    }
                }
                .font(.caption2.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.55)
                .foregroundStyle(colors.muted)
                .padding(.horizontal, CGFloat(RailScrub.inset))
                .frame(width: area.size.width, height: height)
                .position(x: center, y: area.size.height / 2 + 6)
                .allowsHitTesting(false).accessibilityHidden(true)
            }
        }.frame(idealHeight: 44).contentShape(Rectangle())
    }
}

private func waveformDetents(_ peaks: [Float]) -> [Double] {
    guard peaks.count >= 8 else { return (0...10).map { Double($0) / 10.0 } }
    let low = peaks.min() ?? 0
    let high = peaks.max() ?? 0
    let span = high - low
    var marks: [Double] = [0, 0.25, 0.5, 0.75, 1]
    if span >= 0.08 {
        let threshold = low + span * 0.62
        let minGap = max(4, peaks.count / 16)
        var lastPeak = -minGap
        for i in 1..<(peaks.count - 1) {
            let v = peaks[i]
            if v >= threshold && v >= peaks[i - 1] && v > peaks[i + 1] && i - lastPeak >= minGap {
                let frac = Double(i) / Double(peaks.count - 1)
                if !marks.contains(where: { abs($0 - frac) < 0.045 }) {
                    marks.append(frac)
                    lastPeak = i
                }
            }
        }
    }
    return marks.sorted()
}

private func detentIndex(_ fraction: Double, detents: [Double]) -> Int {
    guard !detents.isEmpty else { return -1 }
    var idx = 0
    for (i, mark) in detents.enumerated() {
        if fraction >= mark - 0.008 { idx = i } else { break }
    }
    return idx
}

private struct TouchRail: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var player: LibraryPlayer
    let options: TimelineOptions
    let peaks: [Float]
    let partial: Bool
    let status: String?
    let tile: PlayerTile?
    @Binding var drag: RailScrub?
    @GestureState private var touching = false
    @State private var intent = SeekGesture.undecided
    @State private var feedback = UISelectionFeedbackGenerator()
    @State private var lastDetent = -1
    @State private var lastDragX: Double?
    @State private var scrubRate: Double = 1.0

    var body: some View {
        let token = player.occurrence
        let position = drag?.fraction ?? player.progress
        let detents = options.style == .waveform ? waveformDetents(peaks) : []
        GeometryReader { area in
            Rail(style: options.style, progress: position, buffered: player.bufferedProgress,
                 peaks: peaks, animate: player.rendering && !touching, partial: partial, status: status, tile: tile)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .overlay(alignment: .top) {
                    if touching && scrubRate < 1.0 {
                        Text(scrubRate <= 0.25 ? "0.25× fine" : "0.5× fine")
                            .font(.caption2.weight(.semibold).monospacedDigit())
                            .foregroundStyle(colors.accent)
                            .padding(.horizontal, 8).padding(.vertical, 2)
                            .background(colors.surface.opacity(0.92), in: Capsule())
                            .overlay(Capsule().stroke(colors.accent.opacity(0.35), lineWidth: 1))
                            .offset(y: -14)
                            .allowsHitTesting(false)
                    }
                }
                .contentShape(Rectangle())
                .simultaneousGesture(DragGesture(minimumDistance: 0, coordinateSpace: .local)
                    .updating($touching) { _, state, _ in state = true }
                    .onChanged { value in
                        guard token == player.occurrence, player.canSeek,
                              let scrub = target(value, in: area, ended: false) else { return }
                        if drag == nil { feedback.prepare() }
                        drag = scrub
                        if !detents.isEmpty {
                            let step = detentIndex(scrub.fraction, detents: detents)
                            if lastDetent != -1 && step != lastDetent {
                                feedback.selectionChanged()
                                feedback.prepare()
                            }
                            lastDetent = step
                        }
                    }
                    .onEnded { value in
                        defer { resetDrag() }
                        guard token == player.occurrence, player.canSeek,
                              let scrub = target(value, in: area, ended: true) else { return }
                        player.seek(to: scrub.seconds, for: token)
                    })
                .onChange(of: touching) { if !$0 { resetDrag() } }
        }
        .frame(height: 44)
        .accessibilityElement()
        .accessibilityLabel("Track position")
        .accessibilityIdentifier("player-seek-rail")
        .accessibilityValue(TimelineOptions().stamp(position: drag?.seconds ?? player.position,
                                                     length: drag?.length ?? player.duration))
        .accessibilityAdjustableAction { direction in
            guard token == player.occurrence, player.canSeek else { return }
            switch direction {
            case .increment: player.seek(by: 5)
            case .decrement: player.seek(by: -5)
            @unknown default: break
            }
        }
    }

    private func resetDrag() {
        drag = nil
        intent = .undecided
        lastDetent = -1
        lastDragX = nil
        scrubRate = 1.0
    }

    private func target(_ value: DragGesture.Value, in area: GeometryProxy, ended: Bool) -> RailScrub? {
        let dx = Double(value.translation.width)
        let dy = Double(value.translation.height)
        guard intent.accepts(dx: dx, dy: dy, ended: ended) else { return nil }
        let length = drag?.length ?? player.duration
        let railWidth = Double(area.size.width)
        let effectiveWidth = railWidth - 2 * RailScrub.inset
        let x = Double(value.location.x)
        let nextRate: Double
        if abs(dy) >= 96 { nextRate = 0.25 }
        else if abs(dy) >= 44 { nextRate = 0.5 }
        else { nextRate = 1.0 }
        if nextRate != scrubRate && drag != nil {
            scrubRate = nextRate
            feedback.selectionChanged()
            feedback.prepare()
        } else {
            scrubRate = nextRate
        }
        defer { lastDragX = x }
        if nextRate < 1.0, let previous = drag, let prevX = lastDragX, effectiveWidth > 0 {
            let nextFraction = min(1, max(0, previous.fraction + (x - prevX) * nextRate / effectiveWidth))
            return RailScrub(x: nextFraction * effectiveWidth, width: effectiveWidth, length: length)
        }
        return RailScrub(touch: x, railWidth: railWidth, length: length)
    }
}
#endif

struct Rail: View {
    @Environment(\.listeningColors) private var uiColors
    let style: SeekStyle
    let progress, buffered: Double
    let peaks: [Float]
    let animate: Bool
    var partial: Bool = false
    var status: String? = nil
    var overrideTint: Color? = nil
    var tile: PlayerTile? = nil
    private var tint: Color { overrideTint ?? uiColors.accent }
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let moving = animate && style == .animated && !reduced && phase == .active
        ZStack(alignment: .topLeading) {
            if style == .waveform, peaks.isEmpty, let status {
                Text(status)
                    .font(.caption2)
                    .foregroundStyle(tint.opacity(0.85))
                    .lineLimit(1)
                    .truncationMode(.tail)
            }
            TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !moving)) { time in
                let cycle = time.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.2) / 1.2
                Canvas { context, size in
                    let volume = tile?.field == .volume && tile?.appearance.controlColorMode != nil
                    let margin = (volume ? 9 : CGFloat(RailScrub.inset)) * (television ? 1.5 : 1)
                    context.translateBy(x: margin, y: 0)
                    draw(&context, CGSize(width: size.width - 2 * margin, height: size.height),
                         phase: moving ? CGFloat(cycle) : 0)
                }
            }
        }.frame(height: television ? 44 : 30)
    }

    private func draw(_ ctx: inout GraphicsContext, _ size: CGSize, phase: CGFloat) {
        let width = size.width, mid = size.height / 2
        guard width >= 2, width.isFinite, mid > 0, progress.isFinite, buffered.isFinite else { return }
        let unit = min(television ? 1.5 : 1, mid / 12)
        let x = CGFloat(min(1, max(0, progress))) * width
        let end = CGFloat(min(1, max(0, buffered))) * width
        let controls = tile?.controlColors(uiColors)
        let tint = controls?.indicator ?? self.tint
        let rail = controls?.face ?? tint.opacity(0.22)
        func paint(_ at: CGFloat) -> Color {
            if at <= x { return tint }
            if controls != nil { return rail }
            return tint.opacity(at <= end ? 0.55 : 0.22)
        }
        func vertical(_ at: CGFloat, _ height: CGFloat, _ thickness: CGFloat, _ color: Color) {
            let rect = CGRect(x: at - thickness / 2, y: mid - height, width: thickness, height: height * 2)
            ctx.fill(Path(rect), with: .color(color))
        }
        func segment(_ at: CGFloat, _ height: CGFloat, _ thickness: CGFloat) {
            // Follow-theme indicators may match the player backdrop.
            if controls != nil && at <= x { vertical(at, height + unit, thickness, rail) }
            vertical(at, height, thickness, paint(at))
            if controls != nil && at > x && at <= end {
                vertical(at, height, thickness, tint.opacity(0.45))
            }
        }
        func line(_ start: CGFloat, _ finish: CGFloat, _ thickness: CGFloat, _ color: Color) {
            guard finish > start else { return }
            let h = thickness * unit
            let rect = CGRect(x: start, y: mid - h / 2, width: finish - start, height: h)
            ctx.fill(Path(roundedRect: rect, cornerRadius: h / 2), with: .color(color))
        }
        if let controls, tile?.field == .volume {
            line(0, width, 6, controls.face)
            let rect = CGRect(x: x - 9 * unit, y: mid - 9 * unit, width: 18 * unit, height: 18 * unit)
            ctx.fill(Path(ellipseIn: rect), with: .color(controls.face))
            ctx.fill(Path(ellipseIn: rect.insetBy(dx: 2 * unit, dy: 2 * unit)), with: .color(tint))
            return
        }
        if style == .waveform && !peaks.isEmpty {
            let count = partial ? WaveformEnvelope.bins : peaks.count
            let stride = width / CGFloat(max(1, count))
            if partial {
                let from = CGFloat(peaks.count) * stride
                line(from, width, 3, rail)
                line(from, x, 3, tint)
            }
            for (i, peak) in peaks.enumerated() {
                let at = (CGFloat(i) + 0.5) * stride
                let h = (peak <= 0 ? 0.8 : 1.2 + 9.8 * CGFloat(peak)) * unit
                segment(at, h, max(1, stride * 0.68))
            }
        } else if style == .meter || style == .lcd {
            let lcd = style == .lcd
            let count = Int(min(128, max(8, (width / (unit * (lcd ? 5 : 7))).rounded())))
            let stride = width / CGFloat(count)
            if lcd {
                ctx.fill(Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 3 * unit),
                         with: .color(tint.opacity(0.09)))
            }
            for i in 0..<count {
                let at = stride * (CGFloat(i) + 0.5)
                let h: CGFloat = lcd ? 7 : (i.isMultiple(of: 5) ? 10 : 5)
                segment(at, h * unit, stride * (lcd ? 0.76 : 0.46))
            }
        } else {
            if controls != nil && style != .animated { line(0, x, style == .fader ? 7 : 5, rail) }
            line(x, width, 3, rail)
            line(x, end, 3, tint.opacity(controls == nil ? 0.4 : 0.45))
            if style == .animated {
                var path = Path()
                var distance: CGFloat = 0
                path.move(to: CGPoint(x: x, y: mid))
                while distance < x {
                    distance = min(x, distance + 1.5 * unit)
                    let t = min(1, max(0, (distance / unit - 2) / 18))
                    let amplitude = 5 * unit * t * t * (3 - 2 * t)
                    let angle = 2 * CGFloat.pi * (distance / unit / 20 + phase)
                    path.addLine(to: CGPoint(x: x - distance, y: mid - amplitude * sin(angle)))
                }
                if controls != nil {
                    ctx.stroke(path, with: .color(rail), style: StrokeStyle(lineWidth: 4.5 * unit, lineCap: .round))
                }
                ctx.stroke(path, with: .color(tint), style: StrokeStyle(lineWidth: 2.5 * unit, lineCap: .round))
            } else {
                if style == .glow {
                    line(0, x, 15, tint.opacity(0.08))
                    line(0, x, 8, tint.opacity(0.22))
                }
                line(0, x, style == .fader ? 5 : 3, tint)
            }
        }
        if style == .fader {
            let rect = CGRect(x: x - 6 * unit, y: mid - 11 * unit, width: 12 * unit, height: 22 * unit)
            if controls != nil {
                ctx.fill(Path(roundedRect: rect.insetBy(dx: -unit, dy: -unit), cornerRadius: 3 * unit), with: .color(rail))
            }
            ctx.fill(Path(roundedRect: rect, cornerRadius: 2 * unit), with: .color(tint))
            vertical(x, 8 * unit, 2 * unit, controls?.face ?? (overrideTint == nil ? uiColors.canvas : .white))
        } else if [.standard, .glow, .animated].contains(style) || (style == .waveform && peaks.isEmpty) {
            let rect = CGRect(x: x - 5 * unit, y: mid - 5 * unit, width: 10 * unit, height: 10 * unit)
            if controls != nil {
                ctx.fill(Path(ellipseIn: rect.insetBy(dx: -unit, dy: -unit)), with: .color(rail))
            }
            ctx.fill(Path(ellipseIn: rect), with: .color(tint))
        } else {
            if controls != nil { vertical(x, 12 * unit, 4 * unit, rail) }
            vertical(x, 12 * unit, 2 * unit, tint)
        }
    }
}
#endif
