#if os(iOS)
import SwiftUI
import OtoHariPlayback
import OtoHariCore

@MainActor struct PeakProfile: View {
    @ObservedObject var prefs: PlaybackPreferences
    let player: LibraryPlayer
    @State private var editing = false
    @Environment(\.appLanguage) private var language

    var body: some View {
        Text("Shape a specific range of sound with up to ten filters. Save a profile for all your outputs on this device.")
            .font(.footnote).foregroundStyle(.secondary)
        Button { editing = true } label: {
            Label(language[.peakTitle], systemImage: "slider.horizontal.3")
        }.listeningSecondary()
        .sheet(isPresented: $editing) {
            PeakEditor(saved: prefs.parametric) { player.setParametric($0, enabled: $1) }
        }
        if let saved = prefs.parametric {
            Toggle(language[.peakUse], isOn: Binding(get: { prefs.parametricEnabled },
                set: { player.setParametric(saved, enabled: $0) }))
        }
    }
}

private struct PeakDraft {
    enum Review {
        case invalid(line: Int)
        case oversized
        case ready(ParametricEQ, [ParametricEQ.ResponsePoint])
    }
    let text: String
    let review: Review

    init(_ input: String, previous: String = "") {
        guard ParametricEQ.fitsProfile(input) else {
            text = previous
            review = .oversized
            return
        }
        text = input
        do {
            let profile = try ParametricEQ.importAPO(input)
            review = .ready(profile, profile.filterResponse)
        } catch {
            review = .invalid(line: (error as? ParametricEQ.Problem)?.line ?? 0)
        }
    }
}

private struct PeakEditor: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dismiss) private var dismiss
    @State private var draft: PeakDraft
    @State private var copied = false
    @State private var advanced = false
    @State private var activate = false
    let save: (ParametricEQ, Bool) -> Void

    init(saved: ParametricEQ?, save: @escaping (ParametricEQ, Bool) -> Void) {
        _draft = State(initialValue: PeakDraft(saved?.exportAPO() ?? "Preamp: 0 dB\nFilter 1: ON PK Fc 1000 Hz Gain 0 dB Q 1"))
        self.save = save
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Try a small boost near 80 Hz for bass or 3 kHz for clearer vocals. Changes are a draft until you save.")
                        .font(.subheadline).foregroundStyle(colors.muted)
                    if !advanced {
                        Button("Import or edit Equalizer APO text") { advanced = true }
                    } else {
                        importField
                    }
                    switch draft.review {
                    case .oversized:
                        Text(language[.peakOverflow]).font(.callout.weight(.medium))
                    case .invalid(let line):
                        Text((line > 0 ? language[.peakLine] + " \(line) · " : "") + language[.peakInvalid])
                            .font(.callout.weight(.medium))
                    case .ready(let profile, let response):
                        if advanced {
                            Button("Show filter controls") { advanced = false }
                            FilterCurve(response: response)
                        } else {
                            PeakSliders(profile: profile, response: response) { edited in
                                draft = PeakDraft(edited.exportAPO())
                                copied = false
                            }
                        }

                        VStack(spacing: 8) {
                            LabeledContent(language[.peakActive], value: String(profile.activeFilterCount))
                            LabeledContent(language[.peakPreamp], value: decibels(profile.preampDB))
                            if profile.headroomDB > 0 {
                                LabeledContent(language[.peakHeadroom], value: decibels(profile.headroomDB))
                            }
                        }.font(.subheadline.monospacedDigit())
                        Text(language[.peakScope]).font(.footnote).foregroundStyle(colors.muted)
                        Toggle("Use this profile after saving", isOn: $activate)
                        Button { save(profile, activate); dismiss() } label: {
                            Text(language[.peakSave]).frame(maxWidth: .infinity)
                        }.listeningPrimary()
                        Button {
                            UIPasteboard.general.string = profile.exportAPO()
                            copied = true
                        } label: {
                            Text(language[copied ? .peakCopied : .peakCopy]).frame(maxWidth: .infinity)
                        }.listeningSecondary()
                    }
                }.padding()
            }
            .scrollDismissesKeyboard(.interactively)
            .foregroundStyle(colors.text).background(colors.canvas)
            .navigationTitle(language[.peakTitle]).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(language[.cancel]) { dismiss() } }
            }
        }
    }

    @ViewBuilder private var importField: some View {
        Text(language[.peakHint]).font(.subheadline)
        TextEditor(text: Binding(get: { draft.text }, set: {
            draft = PeakDraft($0, previous: draft.text)
            copied = false
        }))
        .frame(height: 136).font(.callout.monospaced()).padding(8)
        .textInputAutocapitalization(.never).autocorrectionDisabled()
        .scrollContentBackground(.hidden)
        .background(colors.raised, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityLabel("Equalizer APO")
    }

    private func decibels(_ value: Double) -> String {
        value.formatted(.number.precision(.fractionLength(1))) + " dB"
    }
}

private struct PeakSliders: View {
    let profile: ParametricEQ
    let response: [ParametricEQ.ResponsePoint]
    let change: (ParametricEQ) -> Void
    @State private var selected = 1

    private var current: ParametricEQ.Band? {
        profile.bands.first { $0.number == selected } ?? profile.bands.first
    }

    private func apply(_ bands: [ParametricEQ.Band], preamp: Double? = nil) {
        guard let next = try? ParametricEQ(preampDB: preamp ?? profile.preampDB, bands: bands) else { return }
        change(next)
    }

    private func edit(_ band: ParametricEQ.Band, enabled: Bool? = nil, hz: Double? = nil,
                      gain: Double? = nil, q: Double? = nil) {
        guard let edited = try? ParametricEQ.Band(number: band.number, enabled: enabled ?? band.enabled,
            hz: hz ?? band.hz, gainDB: gain ?? band.gainDB, q: q ?? band.q) else { return }
        apply(profile.bands.map { $0.number == band.number ? edited : $0 })
    }

    private func slider(_ title: String, _ label: String, value: Double, range: ClosedRange<Double>,
                        update: @escaping (Double) -> Void) -> some View {
        VStack(spacing: 4) {
            LabeledContent(title, value: label).font(.subheadline.monospacedDigit())
            Slider(value: Binding(get: { value }, set: update), in: range)
                .accessibilityLabel(title).accessibilityValue(label)
        }
    }

    private func number(_ value: Double) -> String {
        value.formatted(.number.precision(.fractionLength(1)))
    }

    var body: some View {
        if let band = current, band.enabled {
            FilterCurve(response: response, profile: profile, selected: band, commit: { updated in
                edit(band, hz: updated.hz, gain: updated.gainDB)
            })
            Text("Drag the point left or right for frequency and up or down for gain. The line shows all active filters.")
                .font(.footnote).foregroundStyle(.secondary)
        } else {
            FilterCurve(response: response)
        }
        if let band = current {
            Picker("Filter", selection: Binding(get: { band.number }, set: { selected = $0 })) {
                ForEach(profile.bands, id: \.number) { item in
                    Text("Filter \(item.number) · \(Int(item.hz.rounded())) Hz" + (item.enabled ? "" : " · Off"))
                        .tag(item.number)
                }
            }.pickerStyle(.menu)
        }
        HStack {
            Button("Add filter") {
                guard let id = (1...10).first(where: { id in !profile.bands.contains { $0.number == id } }),
                      let added = try? ParametricEQ.Band(number: id, enabled: true, hz: 1000, gainDB: 0, q: 1) else { return }
                selected = id
                apply(profile.bands + [added])
            }.disabled(profile.bands.count >= 10)
            Spacer()
            if let band = current {
                Button("Remove filter") {
                    let remaining = profile.bands.filter { $0.number != band.number }
                    selected = remaining.first?.number ?? 1
                    apply(remaining)
                }
            }
        }
        if let band = current {
            Toggle("Use filter \(band.number)", isOn: Binding(get: { band.enabled }, set: { edit(band, enabled: $0) }))
            let zone = band.hz < 250 ? "Bass" : band.hz < 4000 ? "Mids" : "Treble"
            slider("Frequency", "\(zone) · \(Int(band.hz.rounded())) Hz", value: log10(band.hz / 20), range: 0...3) {
                edit(band, hz: (20 * pow(10.0, $0)).rounded())
            }
            slider("Gain", number(band.gainDB) + " dB", value: band.gainDB, range: -12...12) {
                edit(band, gain: ($0 * 10).rounded() / 10)
            }
            slider("Focus (Q)", number(band.q), value: log10(band.q), range: -1...log10(20.0)) {
                edit(band, q: (pow(10.0, $0) * 10).rounded() / 10)
            }
            Text("Gain boosts or cuts the selected frequency. Higher Q affects a narrower range.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        slider("Preamp", number(profile.preampDB) + " dB", value: profile.preampDB, range: -12...12) {
            apply(profile.bands, preamp: ($0 * 10).rounded() / 10)
        }
    }
}

struct FilterCurve: View {
    let response: [ParametricEQ.ResponsePoint]
    var profile: ParametricEQ? = nil
    var selected: ParametricEQ.Band? = nil
    var commit: ((ParametricEQ.Band) -> Void)? = nil
    @GestureState private var moving: ParametricEQ.Band? = nil
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    private func number(_ value: Double) -> String {
        (abs(value) < 0.05 ? 0 : value).formatted(.number.precision(.fractionLength(1)))
    }

    private var visibleResponse: [ParametricEQ.ResponsePoint] {
        guard let moving, let profile else { return response }
        let bands = profile.bands.map { $0.number == moving.number ? moving : $0 }
        let preview = try? ParametricEQ(preampDB: profile.preampDB, bands: bands)
        return preview?.filterResponse ?? response
    }

    private func point(_ base: ParametricEQ.Band, size: CGSize, span: Double) -> some View {
        let current = moving ?? base
        let width = max(1, size.width - 20)
        let half = max(1, size.height / 2 - 10)
        func moved(_ delta: CGSize) -> ParametricEQ.Band {
            let hz = base.hz * pow(10.0, 3 * Double(delta.width / width))
            let gain = base.gainDB - span * Double(delta.height / half)
            return (try? ParametricEQ.Band(number: base.number, enabled: true,
                hz: min(20000, max(20, hz.rounded())), gainDB: min(12, max(-12, (gain * 10).rounded() / 10)),
                q: base.q)) ?? base
        }
        return Circle().fill(colors.accent).frame(width: 12, height: 12)
            .background(Circle().fill(colors.accent.opacity(0.24)).frame(width: 20, height: 20))
            .frame(width: 48, height: 48).contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 2, coordinateSpace: .global)
                .updating($moving) { value, state, _ in state = moved(value.translation) }
                .onEnded { value in commit?(moved(value.translation)) })
            .position(x: 10 + width * CGFloat(log10(current.hz / 20) / 3),
                      y: size.height / 2 - half * CGFloat(current.gainDB / span))
    }

    var body: some View {
        let samples = visibleResponse
        let low = samples.map(\.db).min() ?? 0
        let high = samples.map(\.db).max() ?? 0
        let peak = response.map { abs($0.db) }.max() ?? 0
        let span = max(selected == nil ? 6.0 : 12.0, ceil(peak / 3) * 3)
        let pad: CGFloat = selected == nil ? 2 : 10
        VStack(alignment: .leading, spacing: 6) {
            Text(language[.peakResponse] + " · 48 kHz").font(.subheadline.weight(.semibold))
            Text(number(low) + " … " + number(high) + " dB").font(.footnote.monospacedDigit()).foregroundStyle(colors.muted)
            if let handle = moving ?? selected {
                Text("Filter \(handle.number) · \(Int(handle.hz.rounded())) Hz · \(number(handle.gainDB)) dB")
                    .font(.subheadline.monospacedDigit())
            }
            Canvas { context, size in
                let mid = size.height / 2
                var grid = Path()
                for index in 0...3 {
                    let x = pad + (size.width - 2 * pad) * CGFloat(index) / 3
                    grid.move(to: CGPoint(x: x, y: 0))
                    grid.addLine(to: CGPoint(x: x, y: size.height))
                }
                context.stroke(grid, with: .color(colors.muted.opacity(0.22)), lineWidth: 1)
                var zero = Path()
                zero.move(to: CGPoint(x: 0, y: mid))
                zero.addLine(to: CGPoint(x: size.width, y: mid))
                context.stroke(zero, with: .color(colors.muted.opacity(0.52)), lineWidth: 1)
                var path = Path()
                for (index, point) in samples.enumerated() {
                    let x = pad + (size.width - 2 * pad) * CGFloat(log10(point.hz / 20) / 3)
                    let y = mid - (mid - pad) * CGFloat(point.db / span)
                    let position = CGPoint(x: x, y: y)
                    if index == 0 { path.move(to: position) } else { path.addLine(to: position) }
                }
                context.stroke(path, with: .color(colors.accent), lineWidth: 2)
            }.frame(height: selected == nil ? 96 : 148).clipped()
                .overlay {
                    if let selected {
                        GeometryReader { geo in point(selected, size: geo.size, span: span) }
                    }
                }.accessibilityHidden(true)
            HStack {
                Text("20 Hz")
                Spacer()
                Text("200")
                Spacer()
                Text("2k")
                Spacer()
                Text("20k")
            }.font(.caption2).foregroundStyle(colors.muted)
        }
        .padding(14).background(colors.raised, in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .combine)
    }
}
#endif
