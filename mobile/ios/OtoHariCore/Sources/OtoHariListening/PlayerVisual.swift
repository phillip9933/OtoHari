#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

struct VisualChoices: View {
    @Environment(\.appLanguage) private var language
    var open: (() -> Void)? = nil
    var phoneTools = false
    var fullVisual: ((Visualizer) -> Void)? = nil
    @State private var pendingSignal: Visualizer?
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.spectrum
    @AppStorage(Visualizer.artworkPreference) private var previousArtwork = Visualizer.none
    @AppStorage(Visualizer.preference) private var mode = Visualizer.none
    @State private var selecting = false
    @AppStorage(Visualizer.spinCDKey) private var spinCD = true
    @State private var speeds = false
    @State private var chosen = false
    @AppStorage(RecordSpeed.preference) private var speedKey = RecordSpeed.normal.key
    @FocusState private var focusedSpeed: String?

    private var styles: [Visualizer] {
        let audio = Visualizer.allCases.filter(\.audioReactive)
        if fullVisual != nil { return audio }
        return [.none] + audio + Visualizer.allCases.filter { !$0.audioReactive && $0 != .none }
    }

    private func choose(_ style: Visualizer) {
        if fullVisual != nil {
            pendingSignal = style
            lastSignal = style
        } else {
            if style.audioReactive {
                if !mode.audioReactive { previousArtwork = mode }
                lastSignal = style
            } else if mode.audioReactive { lastSignal = mode }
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
        .accessibilityValue(Text(mode.label(language)))
        .sheet(isPresented: $selecting, onDismiss: {
            speeds = false
            if let style = pendingSignal {
                pendingSignal = nil
                fullVisual?(style)
            } else if chosen { chosen = false; open?() }
        }) {
            VStack(spacing: television ? 24 : 12) {
                Text(speeds ? language[.visualSpeed] : language[.playbackVisual]).font(.headline)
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
                    Button(language[.back]) { speeds = false }
                } else {
                    ScrollView {
                        VStack(spacing: television ? 22 : 8) {
                            if fullVisual != nil {
                                Text(language[.visualFull]).font(.caption)
                            } else if mode != .none {
                                Text(language[.visualReplace]).font(.caption)
                            }
                            if fullVisual == nil && mode.disc {
                                Toggle(language[.visualSpin], isOn: $spinCD).frame(maxWidth: television ? 540 : 280)
                            }
                            if fullVisual == nil && mode.turntable {
                                Button(language[.visualSpeed] + " · " + RecordSpeed.restore(speedKey).title) { speeds = true }
                            }
                            ForEach(styles, id: \.self) { style in
                                if style == .stereo { Text(language[.visualLive]).font(.headline) }
                                if style == .walnut { Text(language[.visualDecks]).font(.headline) }
                                Button((fullVisual == nil && mode == style ? "✓  " : "") + style.label(language)) {
                                    choose(style)
                                }
                            }
                        }.padding()
                    }
                    Button(language[.close]) { selecting = false }
                }
            }.padding(television ? 60 : 20)
            .listeningSheetSurface()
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

struct FullVisual: View {
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let style: Visualizer
    let change: (Visualizer) -> Void
    let close: () -> Void
    @Environment(\.appLanguage) private var language
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.spectrum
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
                } label: { Label(style.label(language), systemImage: "chevron.right") }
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

/// Overlay the current artwork only while the player is visible and playing.
/// Each observer releases its own lease even when a sheet covers Now Playing.
struct PlayerVisual: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    var overrideMode: Visualizer? = nil
    @AppStorage(Visualizer.preference) private var selected = Visualizer.none
    private var mode: Visualizer { overrideMode ?? selected }
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var strokes = [LightPath]()
    @State private var unavailable = false

    var body: some View {
        if mode.audioReactive && phase == .active && player.rendering && !player.failed {
            ZStack {
                if unavailable {
                    Text(language[.visualMissing]).font(.caption)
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
