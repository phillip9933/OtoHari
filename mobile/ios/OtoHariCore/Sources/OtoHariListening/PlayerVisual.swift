#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

struct VisualChoices: View {
    var open: (() -> Void)? = nil
    var phoneTools = false
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @State private var selecting = false
    @AppStorage(Visualizer.spinCDKey) private var spinCD = true
    @State private var speeds = false
    @State private var chosen = false
    @AppStorage(RecordSpeed.preference) private var speedKey = RecordSpeed.normal.key
    @FocusState private var focusedSpeed: String?

    var body: some View {
        Button { selecting = true } label: {
            if open != nil { Label("Playback visualizer", systemImage: "waveform") }
            else if phoneTools {
                Label { Text("Playback visualizer") } icon: {
                    AppGlyph(name: "audio_lines").frame(width: 22, height: 22)
                }
                .labelStyle(.iconOnly).frame(width: 48, height: 48).contentShape(Rectangle())
            } else {
                Label("Playback visualizer", systemImage: "waveform")
                    .labelStyle(.iconOnly).frame(minWidth: 36, minHeight: 44)
            }
        }
        .accessibilityValue(Text(mode.title))
        .sheet(isPresented: $selecting, onDismiss: {
            speeds = false
            if chosen { chosen = false; open?() }
        }) {
            VStack(spacing: television ? 24 : 12) {
                Text(speeds ? "Record speed" : "Playback visualizer").font(.headline)
                if speeds {
                    ScrollViewReader { proxy in
                        ScrollView {
                            VStack(spacing: television ? 22 : 8) {
                                ForEach(RecordSpeed.choices, id: \.key) { speed in
                                    Button((speedKey == speed.key ? "✓  " : "") + speed.title) {
                                        speedKey = speed.key
                                        chosen = true
                                        selecting = false
                                    }.id(speed.key).focused($focusedSpeed, equals: speed.key)
                                }
                            }.padding()
                        }.task {
                            let key = RecordSpeed.restore(speedKey).key
                            proxy.scrollTo(key, anchor: .center)
                            await Task.yield()
                            if television && !Task.isCancelled { focusedSpeed = key }
                        }
                    }
                    Button("Back") { speeds = false }
                } else {
                    ScrollView {
                        VStack(spacing: television ? 22 : 8) {
                            if mode != .none {
                                Text("Overrides the artwork in your player layout.").font(.caption)
                            }
                            if mode.disc {
                                Toggle("Spin CD", isOn: $spinCD).frame(maxWidth: television ? 540 : 280)
                            }
                            if mode.turntable {
                                Button("Record speed · " + RecordSpeed.restore(speedKey).title) { speeds = true }
                            }
                            ForEach(Visualizer.allCases, id: \.self) { style in
                                Button((mode == style ? "✓  " : "") + style.title) {
                                    mode = style
                                    chosen = true
                                    selecting = false
                                }
                            }
                        }.padding()
                    }
                    Button("Close") { selecting = false }
                }
            }.padding(television ? 60 : 20)
            #if os(iOS)
            .listeningSecondary()
            .controlSize(.large)
            #else
            .onExitCommand {
                if speeds { speeds = false } else { selecting = false }
            }
            #endif
        }
    }
}

/// Overlay the current artwork only while the player is visible and playing.
/// Each observer releases its own lease even when a sheet covers Now Playing.
struct PlayerVisual: View {
    @ObservedObject var player: LibraryPlayer
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var strokes = [LightPath]()
    @State private var unavailable = false

    var body: some View {
        if mode.audioReactive && phase == .active && player.rendering && !player.failed {
            ZStack {
                if unavailable {
                    Text("Audio levels unavailable").font(.caption)
                        .padding(8).background(.black.opacity(0.8), in: Capsule())
                } else {
                    Color(red: 0.028, green: 0.044, blue: 0.082)
                    LightCanvas(strokes: strokes)
                    if mode == .stereo {
                        GeometryReader { bounds in
                            Text("L").position(x: bounds.size.width * 0.085, y: bounds.size.height * 0.395)
                            Text("R").position(x: bounds.size.width * 0.085, y: bounds.size.height * 0.605)
                        }.font(.caption.monospaced())
                    }
                    Text(mode.title).font(.caption).foregroundStyle(.white.opacity(0.85))
                        .frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 12)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(unavailable ? "Audio levels unavailable" : mode.title))
            .task { await observe() }
        }
    }

    @MainActor
    private func observe() async {
        var trace = VisualTrace(mode)
        strokes = []
        unavailable = false
        let token = player.observeVisuals()
        defer { player.stopVisuals(token) }
        var waiting = 0
        var occurrence = player.occurrence
        while !Task.isCancelled {
            if occurrence != player.occurrence || trace.mode != mode {
                occurrence = player.occurrence
                trace = VisualTrace(mode)
                waiting = 0
            }
            trace.sample(player.visualSample(bands: trace.mode.bands))
            do {
                if trace.size == 0 {
                    strokes = []
                    waiting += 125
                    unavailable = waiting >= 1600
                    try await Task.sleep(nanoseconds: 125_000_000)
                } else {
                    waiting = 0
                    unavailable = false
                    if !reduced {
                        strokes = trace.paths(blend: 0.6)
                        try await Task.sleep(nanoseconds: 60_000_000)
                    }
                    strokes = trace.paths()
                    try await Task.sleep(nanoseconds: reduced ? 500_000_000 : 65_000_000)
                }
            } catch { return }
        }
    }
}

private struct LightCanvas: View {
    let strokes: [LightPath]
    private static let gradients: [Light: Gradient] = Dictionary(uniqueKeysWithValues: Light.allCases.map { light in
        let colors = light.colors.map { color in
            Color(red: Double(color >> 16) / 255, green: Double((color >> 8) & 255) / 255, blue: Double(color & 255) / 255)
        }
        return (light, Gradient(colors: colors))
    })

    var body: some View {
        Canvas { context, size in
            let unit = min(size.width, size.height) / 1000
            context.scaleBy(x: unit, y: unit)
            for stroke in strokes {
                guard let first = stroke.points.first, let last = stroke.points.last,
                      let gradient = Self.gradients[stroke.light] else { continue }
                let paint = GraphicsContext.Shading.linearGradient(gradient, startPoint: CGPoint(x: 65, y: 0),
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
