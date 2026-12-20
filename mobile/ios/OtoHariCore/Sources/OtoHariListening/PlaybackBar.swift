#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TimelineDetails: View {
    @Binding var options: TimelineOptions
    var body: some View {
        PlaybackBarPreview(options: options)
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
    private static let example: [Float] = (0..<112).map { index in
        let i = Double(index)
        return Float(abs(sin(i * 0.13) * cos(i * 0.39) * 0.71 + sin(i * 0.033) * 0.22))
    }
    var body: some View {
        HStack {
            Rail(style: options.style, progress: 0.38, buffered: 0.72, peaks: Self.example, animate: true)
            TimeLabel(text: options.stamp(position: 84, length: 222))
        }
    }
}

private struct TimeLabel: View {
    let text: String
    var body: some View {
        if !text.isEmpty {
            Text(text).font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.68)
                .frame(maxWidth: television ? 300 : 154, alignment: .trailing)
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
        guard active, !player.failed, player.current != nil, player.duration > 0, player.duration <= 3600 else { return nil }
        return player.occurrence
    }
}

extension View {
    @MainActor func readWaveform(_ player: LibraryPlayer, request: UUID?, result: Binding<PlaybackWaveform?>) -> some View {
        task(id: request) { @MainActor in
            guard let request else { result.wrappedValue = nil; return }
            if result.wrappedValue?.occurrence != request {
                result.wrappedValue = PlaybackWaveform(occurrence: request, peaks: [], partial: true, status: "Analyzing waveform…")
            }
            let peaks = await player.waveform(for: request) { prefix in
                guard player.occurrence == request else { return }
                let percent = Int((Double(prefix.count) / Double(WaveformEnvelope.bins) * 100).rounded())
                result.wrappedValue = PlaybackWaveform(
                    occurrence: request,
                    peaks: prefix,
                    partial: true,
                    status: "Analyzing · \(percent)%"
                )
            }
            guard !Task.isCancelled, player.occurrence == request else { return }
            result.wrappedValue = PlaybackWaveform(
                occurrence: request,
                peaks: peaks,
                partial: false,
                status: peaks.isEmpty ? "No waveform" : nil
            )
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
    var stacked = false
    @State private var drag: RailScrub?
    private var position: Double { drag?.seconds ?? player.position }
    private var length: Double { drag?.length ?? player.duration }

    var body: some View {
        Group {
            #if os(iOS)
            if stacked {
                VStack(spacing: 0) {
                    rail.frame(minHeight: 44)
                    if options.elapsed || options.duration || options.remaining {
                        HStack(spacing: 8) {
                            if options.elapsed {
                                Text(TimelineOptions(showDuration: false).stamp(position: position, length: length))
                            }
                            Spacer(minLength: 0)
                            if options.duration || options.remaining {
                                Text(TimelineOptions(showElapsed: false, showDuration: options.duration,
                                                     showRemaining: options.remaining).stamp(position: position, length: length))
                            }
                        }
                        .font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.68)
                        .foregroundStyle(colors.muted).accessibilityHidden(true)
                    }
                }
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
            TouchRail(player: player, options: options, peaks: values, partial: partial, status: status, drag: $drag)
                .id(player.occurrence)
            #else
            TelevisionSeek(player: player, style: options.style, peaks: values, partial: partial)
            #endif
        } else { readOnly }
    }

    private var readOnly: some View {
        Rail(style: options.style, progress: player.progress, buffered: player.bufferedProgress,
             peaks: values, animate: player.playing, partial: partial, status: status)
            .accessibilityElement().accessibilityLabel("Track position").accessibilityValue(player.elapsed)
    }
}

#if os(iOS)
private struct TouchRail: View {
    @ObservedObject var player: LibraryPlayer
    let options: TimelineOptions
    let peaks: [Float]
    let partial: Bool
    let status: String?
    @Binding var drag: RailScrub?
    @GestureState private var touching = false
    @State private var intent = SeekGesture.undecided

    var body: some View {
        let token = player.occurrence
        let position = drag?.fraction ?? player.progress
        GeometryReader { area in
            Rail(style: options.style, progress: position, buffered: player.bufferedProgress,
                 peaks: peaks, animate: player.playing && !touching, partial: partial, status: status)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
                .simultaneousGesture(DragGesture(minimumDistance: 0, coordinateSpace: .local)
                    .updating($touching) { _, state, _ in state = true }
                    .onChanged { value in
                        guard token == player.occurrence, player.canSeek,
                              let scrub = target(value, in: area, ended: false) else { return }
                        drag = scrub
                    }
                    .onEnded { value in
                        defer { drag = nil; intent = .undecided }
                        guard token == player.occurrence, player.canSeek,
                              let scrub = target(value, in: area, ended: true) else { return }
                        player.seek(to: scrub.seconds, for: token)
                    })
                .onChange(of: touching) { if !$0 { drag = nil; intent = .undecided } }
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

    private func target(_ value: DragGesture.Value, in area: GeometryProxy, ended: Bool) -> RailScrub? {
        guard intent.accepts(dx: Double(value.translation.width), dy: Double(value.translation.height), ended: ended)
        else { return nil }
        return RailScrub(x: Double(value.location.x), width: Double(area.size.width),
                         length: drag?.length ?? player.duration)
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
                    draw(&context, size, phase: moving ? CGFloat(cycle) : 0)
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
        func paint(_ at: CGFloat) -> Color {
            at <= x ? tint : tint.opacity(at <= end ? 0.55 : 0.22)
        }
        func vertical(_ at: CGFloat, _ height: CGFloat, _ thickness: CGFloat, _ color: Color) {
            let rect = CGRect(x: at - thickness / 2, y: mid - height, width: thickness, height: height * 2)
            ctx.fill(Path(rect), with: .color(color))
        }
        func line(_ start: CGFloat, _ finish: CGFloat, _ thickness: CGFloat, _ color: Color) {
            guard finish > start else { return }
            let h = thickness * unit
            let rect = CGRect(x: start, y: mid - h / 2, width: finish - start, height: h)
            ctx.fill(Path(roundedRect: rect, cornerRadius: h / 2), with: .color(color))
        }
        if style == .waveform && !peaks.isEmpty {
            let count = partial ? WaveformEnvelope.bins : peaks.count
            let stride = width / CGFloat(max(1, count))
            if partial {
                let from = CGFloat(peaks.count) * stride
                line(from, width, 3, tint.opacity(0.22))
                line(from, x, 3, tint)
            }
            for (i, peak) in peaks.enumerated() {
                let at = (CGFloat(i) + 0.5) * stride
                let h = (peak <= 0 ? 0.8 : 1.2 + 9.8 * CGFloat(peak)) * unit
                vertical(at, h, max(1, stride * 0.68), paint(at))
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
                vertical(at, h * unit, stride * (lcd ? 0.76 : 0.46), paint(at))
            }
        } else {
            line(x, width, 3, tint.opacity(0.22))
            line(x, end, 3, tint.opacity(0.4))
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
            ctx.fill(Path(roundedRect: rect, cornerRadius: 2 * unit), with: .color(tint))
            vertical(x, 8 * unit, 2 * unit, overrideTint == nil ? uiColors.canvas : .white)
        } else if [.standard, .glow, .animated].contains(style) || (style == .waveform && peaks.isEmpty) {
            let rect = CGRect(x: x - 5 * unit, y: mid - 5 * unit, width: 10 * unit, height: 10 * unit)
            ctx.fill(Path(ellipseIn: rect), with: .color(tint))
        } else {
            vertical(x, 12 * unit, 2 * unit, tint)
        }
    }
}
#endif
