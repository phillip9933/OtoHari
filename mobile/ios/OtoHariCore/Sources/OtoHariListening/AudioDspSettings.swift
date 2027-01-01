#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

enum LoudnessTargetPreset: String, CaseIterable {
    case quiet, soft, normal, loud

    var title: String {
        switch self {
        case .quiet: return "Quiet"
        case .soft: return "Soft"
        case .normal: return "Normal"
        case .loud: return "Loud"
        }
    }

    var lufsLabel: String {
        switch self {
        case .quiet: return "-18 LUFS"
        case .soft: return "-16 LUFS"
        case .normal: return "-14 LUFS"
        case .loud: return "-11 LUFS"
        }
    }

    var taggedPreampDB: Double {
        switch self {
        case .quiet: return -4.0
        case .soft: return -2.0
        case .normal: return 0.0
        case .loud: return 3.0
        }
    }

    var untaggedPreampDB: Double {
        switch self {
        case .quiet: return -6.0
        case .soft: return -4.0
        case .normal: return -2.0
        case .loud: return 0.0
        }
    }

    var preventClipping: Bool { true }

    func matches(_ sound: SoundSettings) -> Bool {
        abs(sound.replayGainPreampDB - taggedPreampDB) < 0.05 &&
        abs(sound.untaggedPreampDB - untaggedPreampDB) < 0.05 &&
        sound.preventClipping == preventClipping
    }
}

@MainActor
struct AudioDspSettingsScreen: View {
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences

    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    @ViewBuilder
    private func sectionPanel<Content: View>(@ViewBuilder content: @escaping () -> Content) -> some View {
        #if os(iOS)
        StoragePanel(content: content)
        #else
        VStack(alignment: .leading, spacing: 18, content: content)
            .padding(24)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
        #endif
    }

    @ViewBuilder
    private func stepRow(title: String, valueText: String, canDecrease: Bool, canIncrease: Bool,
                         decreaseLabel: String, increaseLabel: String,
                         decrease: @escaping () -> Void, increase: @escaping () -> Void) -> some View {
        HStack(spacing: 10) {
            Text(title)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(colors.text)
            Spacer(minLength: 8)
            Button(action: decrease) {
                Image(systemName: "minus")
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .listeningSecondary()
            .disabled(!canDecrease)
            .accessibilityLabel(decreaseLabel)

            Text(valueText)
                .font(.subheadline.weight(.semibold).monospacedDigit())
                .foregroundStyle(colors.accent)
                .frame(minWidth: television ? 110 : 72, alignment: .center)

            Button(action: increase) {
                Image(systemName: "plus")
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .listeningSecondary()
            .disabled(!canIncrease)
            .accessibilityLabel(increaseLabel)
        }
    }

    @ViewBuilder
    private func choiceRow<T: Hashable>(_ label: String, options: [T], selection: T,
                                        title: @escaping (T) -> String, select: @escaping (T) -> Void) -> some View {
        #if os(iOS)
        PhoneSettingsChoice(label: label, options: options,
                            selection: Binding(get: { selection }, set: select), name: title)
        #else
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 24) {
                ForEach(options, id: \.self) { option in
                    Button(title(option)) { select(option) }
                        .frame(minWidth: 44, minHeight: 44)
                        .overlay(alignment: .bottom) {
                            if selection == option { Capsule().fill(.tint).frame(height: 3) }
                        }
                        .accessibilityAddTraits(selection == option ? .isSelected : [])
                }
            }.padding(12)
        }
        #endif
    }

    private func applyLoudnessPreset(_ preset: LoudnessTargetPreset) {
        player.setReplayGainPreamp(preset.taggedPreampDB)
        player.setUntaggedPreamp(preset.untaggedPreampDB)
        player.setPreventClipping(preset.preventClipping)
    }

    @ViewBuilder
    private func loudnessPresetRow(sound: SoundSettings) -> some View {
        let activePreset = LoudnessTargetPreset.allCases.first { $0.matches(sound) }
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Text("Loudness target")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(colors.text)
                Spacer(minLength: 8)
                Text(activePreset?.lufsLabel ?? "Custom")
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundStyle(activePreset != nil ? colors.accent : colors.muted)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 14 : 8) {
                    ForEach(LoudnessTargetPreset.allCases, id: \.self) { preset in
                        let active = activePreset == preset
                        Button { applyLoudnessPreset(preset) } label: {
                            VStack(spacing: 2) {
                                Text(preset.title)
                                    .font(.subheadline.weight(active ? .semibold : .medium))
                                    .foregroundStyle(active ? colors.accent : colors.text)
                                    .lineLimit(1)
                                Text(preset.lufsLabel)
                                    .font(.caption2.monospacedDigit())
                                    .foregroundStyle(active ? colors.accent.opacity(0.9) : colors.muted)
                                    .lineLimit(1)
                            }
                            .padding(.horizontal, television ? 18 : 12)
                            .frame(minWidth: television ? 140 : 72, minHeight: television ? 58 : 44)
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
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel("\(preset.title), \(preset.lufsLabel)")
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }
            }
        }
    }

    var body: some View {
        let sound = prefs.sound
        let summary = sound.signalPathSummary(speed: Double(player.speed))
        let external = player.signalProcessing == nil

        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            #if os(iOS)
            SubpageHeader(title: "Audio processing (DSP)", eyebrow: language[.settingsTabAudio], backLabel: language[.back], back: { dismiss() }) {
                Button("Reset") { player.resetAudioDsp() }
                    .listeningSecondary()
                    .disabled(!sound.hasDspEnhancements)
                    .accessibilityLabel("Reset audio DSP settings to defaults")
            }
            #else
            HStack(spacing: 12) {
                PageAction(label: language[.back], icon: "arrow_left") { dismiss() }
                Text("Audio DSP & Headroom")
                    .font(.title2.bold())
                    .foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                Button("Reset") { player.resetAudioDsp() }
                    .listeningSecondary()
                    .disabled(!sound.hasDspEnhancements)
                    .accessibilityLabel("Reset audio DSP settings to defaults")
            }
            #endif

            ScrollView {
                VStack(alignment: .leading, spacing: television ? 22 : 16) {
                    sectionPanel {
                        HStack(spacing: 8) {
                            let activeTint = colors.statusColors(.warning)?.foreground ?? Color.orange
                            Circle()
                                .fill(external ? activeTint : colors.accent)
                                .frame(width: 8, height: 8)
                            Text(external ? "Receiver in control" : summary.active ? "DSP active" : "No effects active")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(colors.text)
                            Spacer(minLength: 8)
                            Text(external ? (prefs.equalizer.output?.name ?? "External output") : summary.headline)
                                .font(.caption)
                                .foregroundStyle(colors.muted)
                                .multilineTextAlignment(.trailing)
                                .lineLimit(2)
                        }
                        if external {
                            Text("AirPlay or the external receiver controls this output. Local processing is bypassed.")
                                .font(.footnote)
                                .foregroundStyle(colors.muted)
                        } else {
                            Text("Balance left and right, blend headphone channels or even out song volumes. Use Equalizer to change bass, vocals or treble.")
                                .font(.footnote)
                                .foregroundStyle(colors.muted)
                        }
                    }

                    sectionPanel {
                        Text("Headphones & channel balance")
                            .font(.headline)
                            .foregroundStyle(colors.accent)

                        Text("Headphone crossfeed")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(colors.text)
                        choiceRow("Headphone crossfeed", options: CrossfeedMode.allCases,
                                  selection: sound.crossfeed, title: { $0.rawValue }) {
                            player.setCrossfeed($0)
                        }
                        .disabled(sound.monoDownmix)
                        Text(sound.monoDownmix
                             ? "Crossfeed is automatically bypassed while mono downmix is enabled."
                             : "Mixes a little of each channel into the other ear. Try this if instruments sound too far apart on headphones.")
                            .font(.footnote)
                            .foregroundStyle(colors.muted)

                        Divider()

                        Toggle("Mono downmix", isOn: Binding(
                            get: { sound.monoDownmix },
                            set: player.setMonoDownmix
                        ))
                        Text("Plays the same mix in both ears so you can hear both channels with one earbud.")
                            .font(.footnote)
                            .foregroundStyle(colors.muted)

                        Divider()

                        HStack {
                            Text("L/R balance")
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(colors.text)
                            Spacer()
                            if sound.hasBalance {
                                Button("Center") { player.setBalance(0) }
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(colors.accent)
                                    .frame(minHeight: 32)
                            }
                        }
                        stepRow(
                            title: "Channel offset",
                            valueText: SoundSettings.balanceLabel(sound.balance),
                            canDecrease: sound.balance > -0.99,
                            canIncrease: sound.balance < 0.99,
                            decreaseLabel: "Shift balance left",
                            increaseLabel: "Shift balance right",
                            decrease: { player.setBalance((sound.balance - 0.05).roundedToStep(0.05)) },
                            increase: { player.setBalance((sound.balance + 0.05).roundedToStep(0.05)) }
                        )
                        #if os(iOS)
                        Slider(value: Binding(
                            get: { sound.balance },
                            set: { player.setBalance($0.roundedToStep(0.05)) }
                        ), in: SoundSettings.balanceRange, step: 0.05)
                        .tint(colors.action)
                        .accessibilityLabel("Stereo left right balance")
                        .accessibilityValue(SoundSettings.balanceLabel(sound.balance))
                        #endif
                    }

                    sectionPanel {
                        Text("ReplayGain & Headroom")
                            .font(.headline)
                            .foregroundStyle(colors.accent)

                        Text(language[.gain])
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(colors.text)
                        choiceRow(language[.gain], options: ReplayGain.allCases,
                                  selection: sound.gain, title: { $0.rawValue }) {
                            player.setReplayGain($0)
                        }
                        if sound.gain == .track { MissingLoudnessSetting(player: player, prefs: prefs) }

                        Divider()

                        loudnessPresetRow(sound: sound)

                        stepRow(
                            title: "Tagged track preamp",
                            valueText: String(format: "%+.1f dB", sound.replayGainPreampDB),
                            canDecrease: sound.replayGainPreampDB > SoundSettings.preampRange.lowerBound,
                            canIncrease: sound.replayGainPreampDB < SoundSettings.preampRange.upperBound,
                            decreaseLabel: "Decrease tagged preamp",
                            increaseLabel: "Increase tagged preamp",
                            decrease: { player.setReplayGainPreamp((sound.replayGainPreampDB - 0.5).roundedToStep(0.5)) },
                            increase: { player.setReplayGainPreamp((sound.replayGainPreampDB + 0.5).roundedToStep(0.5)) }
                        )
                        #if os(iOS)
                        Slider(value: Binding(
                            get: { sound.replayGainPreampDB },
                            set: { player.setReplayGainPreamp($0.roundedToStep(0.5)) }
                        ), in: SoundSettings.preampRange, step: 0.5)
                        .tint(colors.action)
                        .accessibilityLabel("Tagged track preamp")
                        .accessibilityValue(String(format: "%+.1f decibels", sound.replayGainPreampDB))
                        #endif

                        stepRow(
                            title: "Untagged track preamp",
                            valueText: String(format: "%+.1f dB", sound.untaggedPreampDB),
                            canDecrease: sound.untaggedPreampDB > SoundSettings.preampRange.lowerBound,
                            canIncrease: sound.untaggedPreampDB < SoundSettings.preampRange.upperBound,
                            decreaseLabel: "Decrease untagged preamp",
                            increaseLabel: "Increase untagged preamp",
                            decrease: { player.setUntaggedPreamp((sound.untaggedPreampDB - 0.5).roundedToStep(0.5)) },
                            increase: { player.setUntaggedPreamp((sound.untaggedPreampDB + 0.5).roundedToStep(0.5)) }
                        )
                        #if os(iOS)
                        Slider(value: Binding(
                            get: { sound.untaggedPreampDB },
                            set: { player.setUntaggedPreamp($0.roundedToStep(0.5)) }
                        ), in: SoundSettings.preampRange, step: 0.5)
                        .tint(colors.action)
                        .accessibilityLabel("Untagged track preamp")
                        .accessibilityValue(String(format: "%+.1f decibels", sound.untaggedPreampDB))
                        #endif

                        if sound.gain == .off {
                            Text("ReplayGain is off. Choose Track or Album above to hear these volume adjustments.")
                                .font(.footnote)
                                .foregroundStyle(colors.muted)
                        }

                        Divider()

                        Toggle("Prevent clipping", isOn: Binding(
                            get: { sound.preventClipping },
                            set: player.setPreventClipping
                        ))
                        Text("Caps ReplayGain using peak headroom tags and engages a soft-knee output limiter above -1 dBFS.")
                            .font(.footnote)
                            .foregroundStyle(colors.muted)
                    }

                    sectionPanel {
                        Text("Silence Skipping")
                            .font(.headline)
                            .foregroundStyle(colors.accent)

                        Toggle("Skip sustained silence", isOn: Binding(
                            get: { sound.skipSilence },
                            set: player.setSkipSilence
                        ))
                        Text("Seeks or advances smoothly past sustained silence during local playback.")
                            .font(.footnote)
                            .foregroundStyle(colors.muted)

                        if sound.skipSilence {
                            Divider()

                            stepRow(
                                title: "Silence threshold",
                                valueText: "\(Int(sound.silenceThresholdDB.rounded())) dB",
                                canDecrease: sound.silenceThresholdDB > SoundSettings.silenceThresholdRange.lowerBound,
                                canIncrease: sound.silenceThresholdDB < SoundSettings.silenceThresholdRange.upperBound,
                                decreaseLabel: "Lower silence threshold",
                                increaseLabel: "Raise silence threshold",
                                decrease: { player.setSilenceThreshold((sound.silenceThresholdDB - 1).rounded()) },
                                increase: { player.setSilenceThreshold((sound.silenceThresholdDB + 1).rounded()) }
                            )
                            #if os(iOS)
                            Slider(value: Binding(
                                get: { sound.silenceThresholdDB },
                                set: { player.setSilenceThreshold($0.rounded()) }
                            ), in: SoundSettings.silenceThresholdRange, step: 1)
                            .tint(colors.action)
                            .accessibilityLabel("Silence threshold")
                            .accessibilityValue("\(Int(sound.silenceThresholdDB.rounded())) decibels")
                            #endif

                            stepRow(
                                title: "Minimum duration",
                                valueText: "\(sound.silenceMinMs) ms",
                                canDecrease: sound.silenceMinMs > SoundSettings.silenceMinMsRange.lowerBound,
                                canIncrease: sound.silenceMinMs < SoundSettings.silenceMinMsRange.upperBound,
                                decreaseLabel: "Decrease minimum silence duration",
                                increaseLabel: "Increase minimum silence duration",
                                decrease: { player.setSilenceMinMs(sound.silenceMinMs - 50) },
                                increase: { player.setSilenceMinMs(sound.silenceMinMs + 50) }
                            )
                            #if os(iOS)
                            Slider(value: Binding(
                                get: { Double(sound.silenceMinMs) },
                                set: { player.setSilenceMinMs(Int(($0 / 50).rounded() * 50)) }
                            ), in: Double(SoundSettings.silenceMinMsRange.lowerBound)...Double(SoundSettings.silenceMinMsRange.upperBound), step: 50)
                            .tint(colors.action)
                            .accessibilityLabel("Minimum silence duration")
                            .accessibilityValue("\(sound.silenceMinMs) milliseconds")
                            #endif
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 24)
            }
        }
        .padding(television ? 44 : 18)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .listeningSheetSurface()
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
    }
}

private extension Double {
    func roundedToStep(_ step: Double) -> Double {
        guard step > 0, isFinite else { return self }
        let value = (self / step).rounded() * step
        return abs(value) < 1e-9 ? 0 : value
    }
}
#endif
