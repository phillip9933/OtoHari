#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

struct VisualChoices: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var textSize
    var open: (() -> Void)? = nil
    var phoneTools = false
    var fullVisual: ((Visualizer) -> Void)? = nil
    @State private var pendingSignal: Visualizer?
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.winampBars
    @AppStorage(Visualizer.artworkPreference) private var previousArtwork = Visualizer.none
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @State private var selecting = false
    @AppStorage(Visualizer.spinCDKey) private var spinCD = true
    @State private var speeds = false
    @State private var chosen = false
    @AppStorage(RecordSpeed.preference) private var speedKey = RecordSpeed.normal.key
    @AppStorage(VisualPalette.preference) private var palette = VisualPalette.auto
    @AppStorage(VisualSpeed.preference) private var motionSpeed = VisualSpeed.normal
    @FocusState private var focusedSpeed: String?

    private var groups: [Visualizer.PickerGroup] {
        fullVisual != nil ? [.vibes, .retro, .modern] : Visualizer.PickerGroup.allCases
    }

    private func styles(in group: Visualizer.PickerGroup) -> [Visualizer] {
        group.styles.filter { fullVisual == nil || $0.audioReactive }
    }

    private func choose(_ style: Visualizer) {
        if fullVisual != nil {
            pendingSignal = style
            lastSignal = style
        } else {
            if style.audioReactive {
                if !mode.audioReactive { previousArtwork = mode }
                lastSignal = style
            } else if mode.audioReactive { lastSignal = mode.upgraded }
            mode = style
            chosen = true
        }
        selecting = false
    }

    var body: some View {
        Group {
            if open != nil {
                Button { selecting = true } label: {
                    Label(language[.playbackVisual], systemImage: "waveform")
                }
                #if os(iOS)
                .listeningSecondary()
                #endif
            } else {
                Button { selecting = true } label: {
                    if phoneTools {
                        Label { Text(language[.playbackVisual]) } icon: {
                            AppGlyph(name: "audio_lines").frame(width: 22, height: 22)
                        }
                        .labelStyle(.iconOnly).frame(width: 48, height: 48).contentShape(Rectangle())
                    } else {
                        Label(language[.playbackVisual], systemImage: "waveform")
                            .labelStyle(.iconOnly).frame(minWidth: 36, minHeight: 44)
                    }
                }
            }
        }
        .accessibilityValue(Text(mode.upgraded.label(language)))
        .sheet(isPresented: $selecting, onDismiss: {
            speeds = false
            if let style = pendingSignal {
                pendingSignal = nil
                fullVisual?(style)
            } else if chosen { chosen = false; open?() }
        }) {
            sheetContent
                .listeningSheetSurface()
                #if os(iOS)
                .presentationDragIndicator(.visible)
                #else
                .onExitCommand {
                    if speeds { speeds = false } else { selecting = false }
                }
                #endif
        }
    }

    private var sheetContent: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            sheetHeader
            if speeds {
                speedPickerBody
            } else {
                pickerBody
            }
        }
        .padding(television ? 60 : 20)
    }

    @ViewBuilder private var sheetHeader: some View {
        if speeds {
            #if os(iOS)
            SubpageHeader(title: language[.visualSpeed], eyebrow: language[.playbackVisual],
                          backLabel: language[.back]) { speeds = false }
            #else
            HStack {
                Button(language[.back]) { speeds = false }
                Text(language[.visualSpeed]).font(.headline)
                Spacer()
            }
            #endif
        } else {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(language[.playbackVisual])
                        .font(.title2.bold())
                        .foregroundStyle(colors.heading)
                        .accessibilityAddTraits(.isHeader)
                    if fullVisual != nil {
                        Text(language[.visualFull]).font(.caption).foregroundStyle(colors.muted)
                    } else if mode != .none {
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
        }
    }

    private var speedPickerBody: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: television ? 16 : 8) {
                    ForEach(RecordSpeed.choices, id: \.key) { speed in
                        let active = speedKey == speed.key
                        Button {
                            speedKey = speed.key
                            chosen = true
                            selecting = false
                        } label: {
                            HStack(spacing: 12) {
                                Text(speed.title)
                                    .font(.body.weight(active ? .semibold : .regular))
                                    .foregroundStyle(active ? colors.accent : colors.text)
                                Spacer()
                                if active {
                                    Image(systemName: "checkmark")
                                        .font(.subheadline.bold())
                                        .foregroundStyle(colors.accent)
                                }
                            }
                            .padding(.horizontal, 14)
                            .frame(minHeight: 48)
                            .background {
                                RoundedRectangle(cornerRadius: 12)
                                    .fill(active ? colors.accent.opacity(0.14) : colors.surface)
                            }
                            .overlay {
                                RoundedRectangle(cornerRadius: 12)
                                    .strokeBorder(active ? colors.accent : (colors.controlEdge ?? colors.line).opacity(0.45),
                                                  lineWidth: active ? 1.5 : 1)
                            }
                            .contentShape(RoundedRectangle(cornerRadius: 12))
                        }
                        .id(speed.key)
                        .focused($focusedSpeed, equals: speed.key)
                        .accessibilityAddTraits(active ? .isSelected : [])
                        #if os(iOS)
                        .buttonStyle(.plain)
                        #else
                        .buttonStyle(.card)
                        #endif
                    }
                }
                .padding(.vertical, 4)
            }
            .task {
                let key = RecordSpeed.restore(speedKey).key
                proxy.scrollTo(key, anchor: .center)
                await Task.yield()
                if television && !Task.isCancelled { focusedSpeed = key }
            }
        }
    }

    private var pickerBody: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 26 : 18) {
                if fullVisual == nil && (mode.disc || mode.turntable) {
                    contextualControlsCard
                }
                paletteAndSpeedCard
                let columns = Array(
                    repeating: GridItem(.flexible(minimum: 0), spacing: television ? 18 : 10, alignment: .top),
                    count: television ? 3 : (textSize.isAccessibilitySize ? 1 : 2)
                )
                ForEach(groups, id: \.self) { group in
                    let items = styles(in: group)
                    if !items.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            Text(group.title)
                                .font(.headline)
                                .foregroundStyle(colors.heading)
                                .accessibilityAddTraits(.isHeader)
                            LazyVGrid(columns: columns, spacing: television ? 18 : 10) {
                                ForEach(items, id: \.self) { style in
                                    let active = fullVisual == nil && mode.upgraded == style
                                    VisualChoiceCard(style: style, label: style.label(language), palette: palette, active: active) {
                                        choose(style)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .padding(.bottom, 12)
        }
    }

    private var contextualControlsCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            if mode.disc {
                Toggle(isOn: $spinCD) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(language[.visualSpin])
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(colors.text)
                        Text(mode.label(language))
                            .font(.caption)
                            .foregroundStyle(colors.muted)
                    }
                }
                #if os(iOS)
                .toggleStyle(PhoneSwitchStyle())
                #endif
                .frame(minHeight: 44)
            }
            if mode.turntable {
                Button { speeds = true } label: {
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(language[.visualSpeed])
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(colors.text)
                            Text(RecordSpeed.restore(speedKey).title)
                                .font(.caption)
                                .foregroundStyle(colors.accent)
                        }
                        Spacer(minLength: 8)
                        AppGlyph(name: "chevron_right")
                            .frame(width: 18, height: 18)
                            .foregroundStyle(colors.muted)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                #if os(iOS)
                .buttonStyle(.plain)
                #else
                .buttonStyle(.card)
                #endif
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay {
            RoundedRectangle(cornerRadius: 14)
                .strokeBorder((colors.controlEdge ?? colors.line).opacity(0.48), lineWidth: 1)
        }
    }

    private var paletteAndSpeedCard: some View {
        VStack(alignment: .leading, spacing: television ? 14 : 10) {
            Text("Palette & Speed")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(colors.heading)
                .accessibilityAddTraits(.isHeader)

            VStack(alignment: .leading, spacing: 6) {
                Text("Color palette")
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
                Text("Motion speed")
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
    let palette: VisualPalette
    let active: Bool
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 14)
        Button(action: action) {
            VStack(alignment: .leading, spacing: 8) {
                VisualPreviewSwatch(style: style, accent: colors.accent, palette: palette)
                    .frame(height: television ? 96 : 56)
                    .frame(maxWidth: .infinity)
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
                VStack(alignment: .leading, spacing: 2) {
                    Text(label)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(active ? colors.accent : colors.text)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(style.tagline)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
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
        .accessibilityLabel(Text(label + ", " + style.tagline))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

private struct VisualPreviewSwatch: View {
    @Environment(\.listeningColors) private var colors
    let style: Visualizer
    let accent: Color
    let palette: VisualPalette

    private var resolvedAccent: Color {
        palette.primaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? accent
    }

    private var resolvedSecondary: Color {
        palette.secondaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? .cyan
    }

    private var resolvedHighlight: Color {
        let hl = palette.highlightRGB
        return Color(red: hl.0, green: hl.1, blue: hl.2)
    }

    var body: some View {
        Canvas { context, size in
            let w = size.width
            let h = size.height
            let rect = CGRect(origin: .zero, size: size)
            let activeAccent = resolvedAccent
            let activeSecondary = resolvedSecondary
            let activeHighlight = resolvedHighlight

            switch style {
            case .none:
                context.fill(Path(rect), with: .linearGradient(
                    Gradient(colors: [colors.raised, colors.surface]),
                    startPoint: .zero, endPoint: CGPoint(x: w, y: h)))
                let card = CGRect(x: w * 0.31, y: h * 0.16, width: w * 0.38, height: h * 0.68)
                context.fill(Path(roundedRect: card, cornerRadius: 5), with: .color(accent.opacity(0.25)))
                context.stroke(Path(roundedRect: card, cornerRadius: 5), with: .color(accent.opacity(0.7)), lineWidth: 1.5)
            case .walnut, .studio, .ivory:
                let deckColor: Color = style == .walnut ? Color(red: 0.42, green: 0.24, blue: 0.14)
                    : style == .studio ? Color(red: 0.18, green: 0.21, blue: 0.24)
                    : Color(red: 0.90, green: 0.88, blue: 0.82)
                context.fill(Path(rect), with: .color(deckColor))
                let d = min(w, h) * 0.78
                let platter = CGRect(x: w * 0.44 - d / 2, y: (h - d) / 2, width: d, height: d)
                context.fill(Path(ellipseIn: platter), with: .color(Color(red: 0.10, green: 0.10, blue: 0.12)))
                let inner = d * 0.36
                context.fill(Path(ellipseIn: CGRect(x: platter.midX - inner / 2, y: platter.midY - inner / 2, width: inner, height: inner)),
                             with: .color(accent.opacity(0.85)))
                var arm = Path()
                arm.move(to: CGPoint(x: w * 0.78, y: h * 0.2))
                arm.addLine(to: CGPoint(x: w * 0.61, y: h * 0.68))
                context.stroke(arm, with: .color(.white.opacity(0.82)), lineWidth: 2)
            case .tape, .portable, .deck:
                let shell: Color = style == .tape ? Color(red: 0.18, green: 0.17, blue: 0.19)
                    : style == .portable ? Color(red: 0.16, green: 0.30, blue: 0.46)
                    : Color(red: 0.52, green: 0.55, blue: 0.58)
                context.fill(Path(rect), with: .color(shell))
                let window = CGRect(x: w * 0.18, y: h * 0.22, width: w * 0.64, height: h * 0.56)
                context.fill(Path(roundedRect: window, cornerRadius: 4), with: .color(.black.opacity(0.55)))
                let r = h * 0.16
                for cx in [w * 0.35, w * 0.65] {
                    context.stroke(Path(ellipseIn: CGRect(x: cx - r, y: h * 0.5 - r, width: r * 2, height: r * 2)),
                                   with: .color(.white.opacity(0.85)), lineWidth: 2)
                }
            case .clearCD, .portableCD:
                context.fill(Path(rect), with: .color(style == .clearCD ? Color(red: 0.16, green: 0.19, blue: 0.24)
                                                      : Color(red: 0.12, green: 0.15, blue: 0.22)))
                let d = min(w, h) * 0.80
                let disc = CGRect(x: (w - d) / 2, y: (h - d) / 2, width: d, height: d)
                context.fill(Path(ellipseIn: disc), with: .linearGradient(
                    Gradient(colors: [.white.opacity(0.85), Color(red: 0.65, green: 0.88, blue: 0.96), Color(red: 0.92, green: 0.78, blue: 0.94)]),
                    startPoint: CGPoint(x: disc.minX, y: disc.minY), endPoint: CGPoint(x: disc.maxX, y: disc.maxY)))
                let hole = d * 0.26
                context.fill(Path(ellipseIn: CGRect(x: disc.midX - hole / 2, y: disc.midY - hole / 2, width: hole, height: hole)),
                             with: .color(.black.opacity(0.75)))
            case .winampBars:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.06, blue: 0.09)))
                let heights = [0.42, 0.72, 0.92, 0.64, 0.82, 0.54, 0.76, 0.48, 0.68, 0.36]
                let peaks = [0.62, 0.86, 0.98, 0.78, 0.90, 0.70, 0.84, 0.64, 0.78, 0.52]
                let cols = heights.count
                let colW = (w - 16) / CGFloat(cols)
                for c in 0..<cols {
                    let x = 8 + CGFloat(c) * colW + colW * 0.14
                    let bw = colW * 0.72
                    for seg in 0..<7 {
                        let frac = Double(seg + 1) / 7.0
                        let y = h - 7 - CGFloat(seg + 1) * ((h - 14) / 7.0) + 1.5
                        let segH = max(2, ((h - 14) / 7.0) - 2.2)
                        let color: Color
                        if palette == .auto {
                            color = seg >= 5 ? .red : seg >= 3 ? .yellow : Color(red: 0.22, green: 0.92, blue: 0.35)
                        } else {
                            color = seg >= 5 ? activeHighlight : seg >= 3 ? activeAccent : activeSecondary
                        }
                        context.fill(Path(roundedRect: CGRect(x: x, y: y, width: bw, height: segH), cornerRadius: 1),
                                     with: .color(color.opacity(frac <= heights[c] ? 0.95 : 0.10)))
                    }
                    let capY = h - 7 - CGFloat(peaks[c]) * (h - 14)
                    context.fill(Path(CGRect(x: x, y: max(4, capY), width: bw, height: 2)), with: .color(palette == .auto ? .white : activeHighlight))
                }
            case .phosphorScope:
                context.fill(Path(rect), with: .color(Color(red: 0.02, green: 0.06, blue: 0.04)))
                var wave = Path()
                for i in 0...40 {
                    let t = Double(i) / 40
                    let x = t * w
                    let y = h * 0.5 + sin(t * .pi * 4.5) * h * 0.28 + cos(t * .pi * 9) * h * 0.10
                    if i == 0 { wave.move(to: CGPoint(x: x, y: y)) }
                    else { wave.addLine(to: CGPoint(x: x, y: y)) }
                }
                let scopeGlow = palette == .auto ? Color(red: 0.22, green: 1.0, blue: 0.53) : activeAccent
                let scopeCore = palette == .auto ? Color(red: 0.85, green: 1.0, blue: 0.92) : activeHighlight
                context.stroke(wave, with: .color(scopeGlow.opacity(0.35)), lineWidth: 5)
                context.stroke(wave, with: .color(scopeCore), lineWidth: 1.8)
            case .plasmaFlow:
                context.fill(Path(rect), with: .linearGradient(
                    Gradient(colors: [Color(red: 0.12, green: 0.05, blue: 0.22), Color(red: 0.04, green: 0.14, blue: 0.25)]),
                    startPoint: .zero, endPoint: CGPoint(x: w, y: h)))
                let flowTints = palette == .auto ? [Color.pink, Color.cyan, accent] : [activeSecondary, activeAccent, activeHighlight]
                for (idx, tint) in flowTints.enumerated() {
                    var ribbon = Path()
                    for i in 0...28 {
                        let t = Double(i) / 28
                        let y = h * (0.35 + 0.14 * Double(idx)) + sin(t * .pi * 2.5 + Double(idx)) * h * 0.20
                        let pt = CGPoint(x: t * w, y: y)
                        if i == 0 { ribbon.move(to: pt) } else { ribbon.addLine(to: pt) }
                    }
                    context.stroke(ribbon, with: .color(tint.opacity(0.75)), lineWidth: 3)
                }
            case .ambientHalo:
                context.fill(Path(rect), with: .color(Color(red: 0.03, green: 0.05, blue: 0.09)))
                let center = CGPoint(x: w / 2, y: h / 2)
                for r in [h * 0.18, h * 0.30, h * 0.42] {
                    let ring = Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2))
                    context.stroke(ring, with: .color(activeAccent.opacity(0.55)), lineWidth: 1.6)
                }
                var petal = Path()
                for i in 0...48 {
                    let t = Double(i) / 48
                    let a = t * .pi * 2
                    let r = h * 0.28 + sin(a * 6) * h * 0.09
                    let pt = CGPoint(x: center.x + cos(a) * r, y: center.y + sin(a) * r)
                    if i == 0 { petal.move(to: pt) } else { petal.addLine(to: pt) }
                }
                petal.closeSubpath()
                context.fill(petal, with: .color(activeAccent.opacity(0.22)))
                context.stroke(petal, with: .color(activeAccent), lineWidth: 1.6)
            case .stereo:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.06, blue: 0.10)))
                let stereoColors = palette == .auto ? [Color.cyan, Color.green, Color.yellow] : [activeSecondary, activeAccent, activeHighlight]
                for (row, fill) in [(0.34, 0.78), (0.64, 0.62)] {
                    let y = h * row
                    context.fill(Path(roundedRect: CGRect(x: 10, y: y - 4, width: (w - 20) * fill, height: 8), cornerRadius: 3),
                                 with: .linearGradient(Gradient(colors: stereoColors),
                                                       startPoint: CGPoint(x: 10, y: y), endPoint: CGPoint(x: w - 10, y: y)))
                }
            case .spectrum, .mirror:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.06, blue: 0.10)))
                let bars = [0.35, 0.7, 0.9, 0.55, 0.85, 0.62, 0.45, 0.78, 0.5, 0.3]
                let step = (w - 16) / CGFloat(bars.count)
                let midY = style == .mirror ? h * 0.5 : h * 0.78
                for (i, val) in bars.enumerated() {
                    let x = 8 + CGFloat(i) * step + 1
                    let barH = CGFloat(val) * (style == .mirror ? h * 0.38 : h * 0.62)
                    let top = midY - barH
                    let totalH = style == .mirror ? barH * 2 : barH
                    let barColor: Color = palette == .auto
                        ? Color(hue: Double(i) / Double(bars.count), saturation: 0.75, brightness: 0.95)
                        : (i % 3 == 0 ? activeHighlight : i % 2 == 0 ? activeAccent : activeSecondary)
                    context.fill(Path(roundedRect: CGRect(x: x, y: top, width: max(2, step - 2.5), height: totalH), cornerRadius: 1.5),
                                 with: .color(barColor))
                }
            case .radial:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.06, blue: 0.10)))
                let center = CGPoint(x: w / 2, y: h / 2)
                for i in 0..<18 {
                    let t = Double(i) / 18
                    let a = t * .pi * 2
                    let r1 = h * 0.16
                    let r2 = h * (0.28 + 0.16 * abs(sin(t * .pi * 4)))
                    var ray = Path()
                    ray.move(to: CGPoint(x: center.x + cos(a) * r1, y: center.y + sin(a) * r1))
                    ray.addLine(to: CGPoint(x: center.x + cos(a) * r2, y: center.y + sin(a) * r2))
                    let rayColor: Color = palette == .auto
                        ? Color(hue: t, saturation: 0.75, brightness: 0.95)
                        : (i % 2 == 0 ? activeAccent : activeSecondary)
                    context.stroke(ray, with: .color(rayColor), lineWidth: 2)
                }
            case .history:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.06, blue: 0.10)))
                let histTints: [(Double, Color)] = palette == .auto
                    ? [(-1.0, Color.cyan), (1.0, Color.pink)]
                    : [(-1.0, activeSecondary), (1.0, activeAccent)]
                for (sign, tint) in histTints {
                    var path = Path()
                    path.move(to: CGPoint(x: 0, y: h / 2))
                    for i in 0...16 {
                        let t = Double(i) / 16
                        let amp = (0.15 + 0.25 * abs(sin(t * .pi * 3))) * h * sign
                        path.addLine(to: CGPoint(x: t * w, y: h / 2 + amp))
                    }
                    path.addLine(to: CGPoint(x: w, y: h / 2))
                    context.fill(path, with: .color(tint.opacity(0.32)))
                    context.stroke(path, with: .color(tint), lineWidth: 1.5)
                }
            case .aurora:
                context.fill(Path(rect), with: .color(Color(red: 0.03, green: 0.05, blue: 0.10)))
                let auroraTints = palette == .auto
                    ? [(0, Color.mint), (1, Color.cyan), (2, Color.purple)]
                    : [(0, activeAccent), (1, activeSecondary), (2, activeHighlight)]
                for (layer, tint) in auroraTints {
                    var wave = Path()
                    for i in 0...24 {
                        let t = Double(i) / 24
                        let y = h * (0.4 + 0.14 * Double(layer)) - sin(t * .pi * 2 + Double(layer)) * h * 0.18
                        let pt = CGPoint(x: t * w, y: y)
                        if i == 0 { wave.move(to: pt) } else { wave.addLine(to: pt) }
                    }
                    context.stroke(wave, with: .color(tint.opacity(0.85)), lineWidth: 2.2)
                }
            case .prism:
                context.fill(Path(rect), with: .color(Color(red: 0.04, green: 0.05, blue: 0.10)))
                let center = CGPoint(x: w / 2, y: h / 2)
                let prismTints = palette == .auto
                    ? [Color.pink, Color.cyan, Color.yellow]
                    : [activeSecondary, activeAccent, activeHighlight]
                for (i, tint) in prismTints.enumerated() {
                    let r = h * (0.18 + 0.11 * Double(i))
                    context.stroke(Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2)),
                                   with: .color(tint.opacity(0.8)), lineWidth: 1.8)
                }
            case .stargate3D, .nebulaWarp, .frequencyPeaks, .silkPhase,
                 .coronaHalo, .kaleidoscope, .galaxyDrift, .spectrogram, .laserGrid,
                 .floatingDiscs3D, .emberFlow, .prismBloom:
                PlayerVisualVibes.drawPreview(style, context: context, size: size, accent: accent, palette: palette)
            }
        }
        .accessibilityHidden(true)
    }
}

struct FullVisual: View {
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let style: Visualizer
    let change: (Visualizer) -> Void
    let close: () -> Void
    @Environment(\.appLanguage) private var language
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.winampBars
    @FocusState private var closeFocused: Bool

    var body: some View {
        VStack {
            VStack {
                ZStack {
                    Color.black
                    if player.rendering && !player.failed {
                        PlayerVisual(player: player, overrideMode: style)
                    } else if let track = player.current {
                        GeometryReader { bounds in
                            AlbumThumbnail(session: session, id: track.artworkKey,
                                           side: min(bounds.size.width, bounds.size.height), currentPlayer: player)
                        }
                    }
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
                } label: { Label(style.upgraded.label(language), systemImage: "chevron.right") }
                .accessibilityHint(language[.visualNext])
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

private extension Visualizer {
    var usesLiveCanvas: Bool {
        switch self {
        case .winampBars, .phosphorScope, .plasmaFlow, .ambientHalo,
             .stargate3D, .nebulaWarp, .frequencyPeaks, .silkPhase,
             .coronaHalo, .kaleidoscope, .galaxyDrift, .spectrogram, .laserGrid,
             .floatingDiscs3D, .emberFlow, .prismBloom:
            return true
        default:
            return false
        }
    }
}

final class VisualLiveBuffer: ObservableObject {
    var targetBands = Array(repeating: 0.0, count: 8)
    var smoothedBands = Array(repeating: 0.0, count: 8)
    var peakHold = PeakHoldMeter(count: 20)
    var history = [[Double]]()
    var waterfallHistory = [[Double]]()
    var phase: Double = 0
    private var lastDate: Date?
    private var waterfallTimer: Double = 0

    func reset() {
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
    var overrideMode: Visualizer? = nil
    @AppStorage(Visualizer.preference) private var selected = Visualizer.none
    @AppStorage(VisualPalette.preference) private var palette = VisualPalette.auto
    @AppStorage(VisualSpeed.preference) private var speed = VisualSpeed.normal
    private var mode: Visualizer { (overrideMode ?? selected).upgraded }
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var strokes = [LightPath]()
    @StateObject private var liveBuffer = VisualLiveBuffer()
    @State private var unavailable = false

    var body: some View {
        if mode.audioReactive && phase == .active && player.rendering && !player.failed {
            ZStack {
                if unavailable {
                    Text(language[.visualMissing]).font(.caption)
                        .padding(8).background(.black.opacity(0.8), in: Capsule())
                } else if mode.usesLiveCanvas {
                    TimelineView(.animation(minimumInterval: reduced ? 0.5 : 1.0 / 60.0, paused: unavailable)) { timeline in
                        LiveVisualizerCanvas(mode: mode, buffer: liveBuffer, date: timeline.date,
                                             accent: colors.accent, palette: palette, speed: speed, reduced: reduced)
                    }
                    Text(mode.label(language)).font(.caption).foregroundStyle(.white.opacity(0.85))
                        .frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 12)
                } else {
                    Color(red: 0.028, green: 0.044, blue: 0.082)
                    LightCanvas(strokes: strokes, palette: palette)
                    if mode == .stereo {
                        GeometryReader { bounds in
                            Text("L").position(x: bounds.size.width * 0.085, y: bounds.size.height * 0.395)
                            Text("R").position(x: bounds.size.width * 0.085, y: bounds.size.height * 0.605)
                        }.font(.caption.monospaced())
                    }
                    Text(mode.label(language)).font(.caption).foregroundStyle(.white.opacity(0.85))
                        .frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 12)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(unavailable ? language[.visualMissing] : mode.label(language)))
            .task(id: mode) { await observe() }
        }
    }

    @MainActor
    private func observe() async {
        var trace = VisualTrace(mode)
        strokes = []
        liveBuffer.reset()
        unavailable = false
        let token = player.observeVisuals()
        defer { player.stopVisuals(token) }
        var waiting = 0
        var occurrence = player.occurrence
        while !Task.isCancelled {
            if occurrence != player.occurrence || trace.mode != mode {
                occurrence = player.occurrence
                trace = VisualTrace(mode)
                liveBuffer.reset()
                waiting = 0
            }
            let sample = player.visualSample(bands: trace.mode.bands)
            if mode.usesLiveCanvas {
                do {
                    if let sample, sample.count == 8, sample.allSatisfy({ $0.isFinite && (0...1).contains($0) }) {
                        waiting = 0
                        unavailable = false
                        liveBuffer.push(sample)
                        try await Task.sleep(nanoseconds: reduced ? 500_000_000 : 16_666_667)
                    } else {
                        liveBuffer.reset()
                        waiting += 125
                        unavailable = waiting >= 1600
                        try await Task.sleep(nanoseconds: 125_000_000)
                    }
                } catch { return }
            } else {
                trace.sample(sample)
                do {
                    if trace.size == 0 {
                        strokes = []
                        waiting += 125
                        unavailable = waiting >= 1600
                        try await Task.sleep(nanoseconds: 125_000_000)
                    } else {
                        waiting = 0
                        unavailable = false
                        let mult = max(0.5, speed.multiplier)
                        if !reduced {
                            strokes = trace.paths(blend: 0.6)
                            try await Task.sleep(nanoseconds: UInt64((60_000_000.0 / mult).rounded()))
                        }
                        strokes = trace.paths()
                        try await Task.sleep(nanoseconds: reduced ? 500_000_000 : UInt64((65_000_000.0 / mult).rounded()))
                    }
                } catch { return }
            }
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

private struct LightCanvas: View {
    let strokes: [LightPath]
    let palette: VisualPalette
    private static let gradients: [Light: Gradient] = Dictionary(uniqueKeysWithValues: Light.allCases.map { light in
        let colors = light.colors.map(rgbColor)
        return (light, Gradient(colors: colors))
    })

    private static func rgbColor(_ value: Int) -> Color {
        Color(red: Double(value >> 16) / 255, green: Double((value >> 8) & 255) / 255, blue: Double(value & 255) / 255)
    }

    private func gradient(for light: Light) -> Gradient? {
        guard palette != .auto, let custom = palette.lightColors else {
            return Self.gradients[light]
        }
        let primary = palette.primaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? .white
        let secondary = palette.secondaryRGB.map { Color(red: $0.0, green: $0.1, blue: $0.2) } ?? primary
        let hl = palette.highlightRGB
        let highlight = Color(red: hl.0, green: hl.1, blue: hl.2)
        switch light {
        case .white:
            return Gradient(colors: [highlight, highlight])
        case .cool:
            return Gradient(colors: [secondary, primary, highlight])
        case .warm:
            return Gradient(colors: [primary, highlight])
        case .echo:
            return Gradient(colors: [primary, secondary])
        case .rainbow, .meter:
            return Gradient(colors: custom.map(Self.rgbColor))
        }
    }

    var body: some View {
        Canvas { context, size in
            let unit = min(size.width, size.height) / 1000
            context.scaleBy(x: unit, y: unit)
            for stroke in strokes {
                guard let first = stroke.points.first, let last = stroke.points.last,
                      let strokeGradient = gradient(for: stroke.light) else { continue }
                let paint = GraphicsContext.Shading.linearGradient(strokeGradient, startPoint: CGPoint(x: 65, y: 0),
                                                                  endPoint: CGPoint(x: 935, y: 0))
                var path = Path()
                path.addLines(stroke.points)
                if stroke.light != .white {
                    context.opacity = 0.105 * stroke.alpha
                    context.stroke(path, with: paint, lineWidth: stroke.width + 16)
                }
                context.opacity = stroke.alpha
                let dash: [CGFloat] = stroke.dash == 0 ? [] : [CGFloat(stroke.dash * 0.68), CGFloat(stroke.dash * 0.32)]
                context.stroke(path, with: paint, style: StrokeStyle(lineWidth: stroke.width, dash: dash))
                if stroke.fill > 0 {
                    if let y = stroke.base {
                        path.addLine(to: CGPoint(x: last.x, y: y))
                        path.addLine(to: CGPoint(x: first.x, y: y))
                    }
                    path.closeSubpath()
                    context.opacity = stroke.fill
                    context.fill(path, with: paint)
                }
            }
        }
    }
}
#endif
