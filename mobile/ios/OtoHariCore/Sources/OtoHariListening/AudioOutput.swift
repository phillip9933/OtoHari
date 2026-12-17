#if os(iOS) || os(tvOS)
import AVFoundation
import AVKit
import SwiftUI
import OtoHariPlayback
import OtoHariCore
#if os(iOS)
import MediaPlayer
#endif

/// Keep route selection in the system picker, including paired speakers and groups.
private struct AirPlayPicker: UIViewRepresentable {
    @Environment(\.listeningColors) private var uiColors
    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = false
        return view
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {
        uiView.tintColor = UIColor(uiColors.text)
        uiView.activeTintColor = UIColor(uiColors.accent)
    }
}

#if os(iOS)
/// The system owns this slider, hardware-key feedback and the fixed-volume
/// receiver fallback. Never search its private view hierarchy or set its value.
struct SystemVolumeSlider: UIViewRepresentable {
    @Environment(\.listeningColors) private var colors

    func makeUIView(context: Context) -> MPVolumeView {
        let view = MPVolumeView(frame: .zero)
        view.showsVolumeSlider = true
        view.setContentHuggingPriority(.defaultLow, for: .horizontal)
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return view
    }

    func updateUIView(_ view: MPVolumeView, context: Context) {
        view.tintColor = UIColor(colors.accent)
    }
}

struct AudioOutput: View {
    @ObservedObject var player: LibraryPlayer
    @ObservedObject private var prefs: PlaybackPreferences
    private let compact, volumeShortcut: Bool
    @State private var open = false
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    init(player: LibraryPlayer, compact: Bool = false, volumeShortcut: Bool = false) {
        self.player = player
        prefs = player.preferences
        self.compact = compact
        self.volumeShortcut = volumeShortcut
    }

    var body: some View {
        Button { open = true } label: {
            HStack(spacing: 6) {
                Image(systemName: volumeShortcut ? "speaker.wave.2.fill" : "airplayaudio")
                    .font(.title3).frame(width: 44, height: 44)
                if !compact {
                    Text(prefs.equalizer.output?.name ?? "Cast audio").font(.subheadline.weight(.medium)).lineLimit(1)
                }
            }.foregroundStyle(player.volumePolicy.receiver ? colors.accent : colors.text)
                .contentShape(Rectangle())
        }
        .accessibilityLabel(Text(volumeShortcut ? language[.speaker] : "Cast audio"))
        .accessibilityValue(Text(prefs.equalizer.output?.name ?? ""))
        .accessibilityIdentifier(volumeShortcut ? "player-speaker-volume" : "player-audio-output")
        .sheet(isPresented: $open) {
            VStack(spacing: 12) {
                HStack {
                    Text("Cast audio").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                    Spacer()
                    PhoneAlbumButton(label: language[.close], icon: "x", raised: false) { open = false }
                }
                ScrollView {
                    PhoneCastControls(player: player, prefs: prefs)
                }
            }
            .padding(16).foregroundStyle(colors.text, colors.muted).tint(colors.accent).buttonStyle(.plain)
            .background(colors.surface.ignoresSafeArea())
            .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        }
    }
}

struct PhoneCastControls: View {
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.scenePhase) private var phase
    @State private var detector: AVRouteDetector?
    @State private var multipleRoutes = false

    private var outputName: String {
        if player.volumePolicy.receiver && prefs.equalizer.output?.external != true { return "AirPlay" }
        guard let output = prefs.equalizer.output, !output.name.isEmpty else { return "No active output" }
        return output.name
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 12) {
                Image(systemName: player.volumePolicy.receiver ? "airplayaudio" : "speaker.wave.2.fill")
                    .font(.title2).foregroundStyle(colors.accent).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(player.volumePolicy.receiver ? "Connected via AirPlay" : "Current output")
                        .font(.caption).foregroundStyle(colors.muted)
                    Text(outputName).font(.headline)
                }
            }.accessibilityElement(children: .combine).accessibilityIdentifier("cast-current-output")

            if player.outputDisconnected {
                Text("The previous output disconnected. Check the current output before resuming playback.")
                    .font(.subheadline).foregroundStyle(colors.muted)
            }
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Choose output").font(.body.weight(.semibold))
                    Text(multipleRoutes ? "Tap AirPlay to see available devices." : "Tap AirPlay to look for speakers or TVs.")
                        .font(.subheadline).foregroundStyle(colors.muted)
                }
                Spacer(minLength: 0)
                AirPlayPicker().frame(width: 52, height: 52)
                    .phoneSurface(colors.phoneRaised, in: Circle(), role: .control)
                    .accessibilityLabel("Choose AirPlay output").accessibilityValue(Text(outputName))
                    .accessibilityIdentifier("cast-airplay-picker")
            }

            if prefs.equalizer.output != nil || player.volumePolicy.receiver {
                VStack(alignment: .leading, spacing: 4) {
                    Text(player.volumePolicy.receiver ? language[.speaker] : "Device volume").font(.headline)
                    SystemVolumeSlider().frame(maxWidth: .infinity, minHeight: 44, maxHeight: 44)
                        .accessibilityIdentifier("cast-system-volume")
                    Text("Use the volume buttons during playback. If there’s no slider, adjust the volume on the receiver.")
                        .font(.footnote).foregroundStyle(colors.muted)
                }
            }
            if player.adjustableVolume {
                VStack(alignment: .leading, spacing: 4) {
                    Text(language[.volume]).font(.headline)
                    PlayerGainSlider(player: player)
                    Text("Adjusts OtoHari only.").font(.footnote).foregroundStyle(colors.muted)
                }
            }
            Divider()
            DisclosureGroup("Can’t find a speaker?") {
                Text("Wake the speaker and connect it to the same Wi-Fi. For Sonos, choose an AirPlay-compatible room. Pair Bluetooth devices in Settings, then try AirPlay again.")
                    .font(.subheadline).foregroundStyle(colors.muted).padding(.top, 8)
            }.frame(minHeight: 44)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onAppear { monitor(phase == .active) }
        .onChange(of: phase) { monitor($0 == .active) }
        .onDisappear { monitor(false) }
        .onReceive(NotificationCenter.default.publisher(for: .AVRouteDetectorMultipleRoutesDetectedDidChange)
            .receive(on: DispatchQueue.main)) { _ in multipleRoutes = detector?.multipleRoutesDetected == true }
    }

    private func monitor(_ active: Bool) {
        if active {
            player.refreshOutput()
            if detector == nil {
                let discovery = AVRouteDetector()
                discovery.isRouteDetectionEnabled = true
                multipleRoutes = discovery.multipleRoutesDetected
                detector = discovery
            }
        } else {
            detector?.isRouteDetectionEnabled = false
            detector = nil
            multipleRoutes = false
        }
    }
}
#else
struct AudioOutput: View {
    let player: LibraryPlayer
    var compact = false
    @State private var route = ""

    private func refresh() {
        route = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portName).joined(separator: ", ")
    }

    var body: some View {
        HStack(spacing: 6) {
            AirPlayPicker()
                .frame(width: television ? 72 : 48, height: television ? 72 : 48)
                .accessibilityLabel("Choose audio output")
                .accessibilityValue(Text(route))
                .accessibilityIdentifier("player-audio-output")
            if !compact {
                Text(route.isEmpty ? "Audio output" : route)
                    .font(.subheadline).lineLimit(1).foregroundStyle(.secondary)
            }
        }
        .onAppear { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
            .receive(on: DispatchQueue.main)) { _ in refresh() }
    }
}
#endif
#endif
