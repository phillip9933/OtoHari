#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private func curveName(_ sound: SoundSettings) -> String {
    SoundSettings.presets.first { $0.levels == sound.levels }?.name ?? "Custom"
}

struct OutputProfiles: View {
    let player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let offline: Bool
    @Environment(\.listeningColors) private var colors
    @State private var rows: [OutputProfile] = []
    private struct Editor: Identifiable {
        let row: OutputProfile
        let title: String
        var id: String { row.id }
    }
    @State private var editing: Editor?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Output EQ").font(.headline).foregroundStyle(colors.accent)
            Text("Tune the shared sound or save a profile for an output. You can edit saved profiles while disconnected.")
                .font(.footnote).foregroundStyle(colors.muted)
            if prefs.equalizer.output?.external == true {
                Text("The AirPlay receiver controls this output.").font(.footnote)
            }
            ForEach(rows) { row in
                let active = prefs.equalizer.output.flatMap { $0.key == row.id && !$0.external ? $0 : nil }
                let title = row.alias.isEmpty ? (active?.name ?? row.title) : row.title
                Button {
                    editing = Editor(row: row, title: title)
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: row.shared || row.preset ? "slider.horizontal.3" : "hifispeaker")
                            .foregroundStyle(colors.accent).frame(width: 24)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(title).font(.body.weight(.medium))
                            Text(summary(row, active: active != nil)).font(.footnote).foregroundStyle(colors.muted)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").font(.footnote).foregroundStyle(colors.muted)
                    }.frame(minHeight: 48).contentShape(Rectangle())
                }.buttonStyle(.plain)
            }
            if prefs.equalizer.output == nil {
                Text("Play through a device once to give it its own EQ.").foregroundStyle(colors.muted).font(.footnote)
            }
            if prefs.hasListener {
                Button { editing = Editor(row: .create(), title: "New profile") } label: {
                    Label("New profile", systemImage: "plus").frame(minHeight: 44)
                }.buttonStyle(.plain).foregroundStyle(colors.accent)
            }
        }
        .onAppear { player.refreshOutput(); rows = prefs.outputProfiles() }
        .onChange(of: prefs.equalizer) { _ in rows = prefs.outputProfiles() }
        .sheet(item: $editing) { editor in
            OutputProfileSheet(row: editor.row, title: editor.title, defaults: prefs.equalizer.defaults,
                presets: rows.filter { $0.preset && $0.id != editor.id }, listener: prefs.hasListener,
                offline: offline) { value in
                    player.saveOutput(value)
                    rows = prefs.outputProfiles()
                    editing = nil
                }
        }
    }

    private func summary(_ row: OutputProfile, active: Bool) -> String {
        let curve = row.curve ?? prefs.equalizer.defaults
        var parts = [String]()
        if active { parts.append("Current output") }
        if row.preset { parts.append("Saved profile") }
        if row.curve == nil { parts.append("Shared default") }
        parts.append(curve.enabled ? curveName(curve) : "10-band off")
        if let filter = row.correction { parts.append(filter.model) }
        return parts.joined(separator: " · ")
    }
}

private struct OutputProfileSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    let row: OutputProfile
    let title: String
    let presets: [OutputProfile]
    let listener, offline: Bool
    let save: (OutputProfile) -> Void
    @State private var name: String
    @State private var sound: SoundSettings
    @State private var custom: Bool
    @State private var filter: HeadphoneEQ?
    @State private var removing = false
    private var device: Bool { !row.preset && !row.shared }

    init(row: OutputProfile, title: String, defaults: SoundSettings, presets: [OutputProfile],
         listener: Bool, offline: Bool, save: @escaping (OutputProfile) -> Void) {
        self.row = row
        self.title = title
        self.presets = presets
        self.listener = listener
        self.offline = offline
        self.save = save
        _name = State(initialValue: row.alias)
        _sound = State(initialValue: row.curve ?? defaults)
        _custom = State(initialValue: row.curve != nil)
        _filter = State(initialValue: row.correction)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(row.shared ? "Used by outputs without a separate curve. The music preset still applies."
                         : row.preset ? "Save a sound to copy to an output later. You can also copy its 10-band curve to Shared default."
                         : "These settings return automatically on this output. The music preset still applies.")
                        .font(.footnote).foregroundStyle(colors.muted)
                    if !row.shared {
                        TextField(device ? "Nickname (optional)" : "Profile name", text: $name)
                            .textFieldStyle(.roundedBorder).onChange(of: name) { value in
                                if value.count > 48 { name = String(value.prefix(48)) }
                            }
                    }
                    if !row.preset && !presets.isEmpty { copyMenu }
                    if device { deviceScope }
                    if custom { bands }
                    if !row.shared && listener {
                        Divider()
                        HeadphoneControls(device: title, correction: filter, offline: offline) { filter = $0; return true }
                    }
                    if row.saved {
                        Button("Remove profile", role: .destructive) { removing = true }
                            .frame(minHeight: 44)
                            .alert("Remove profile?", isPresented: $removing) {
                                Button("Remove", role: .destructive) { save(row.removed) }
                                Button("Cancel", role: .cancel) {}
                            } message: {
                                Text(device ? "This output will use the shared default and lose its custom EQ and correction."
                                     : "Devices that copied this profile keep their settings.")
                            }
                    }
                }.padding()
            }
            .scrollDismissesKeyboard(.interactively)
            .foregroundStyle(colors.text).background(colors.canvas)
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        var value = row
                        value.alias = name
                        value.curve = custom ? sound : nil
                        value.correction = filter
                        save(value)
                    }.disabled(row.preset && name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }

    private var copyMenu: some View {
        Menu(device ? "Copy settings from…" : "Copy 10-band curve from…") {
            ForEach(presets) { profile in
                Button(profile.title) {
                    if let curve = profile.curve { sound = curve }
                    custom = true
                    if device { filter = profile.correction }
                }
            }
        }.frame(minHeight: 44)
    }

    @ViewBuilder private var deviceScope: some View {
        Picker("10-band curve", selection: $custom) {
            Text("Shared default").tag(false)
            Text("This output").tag(true)
        }.pickerStyle(.segmented)
        if !custom {
            Text(row.curve == nil ? "Choose This output to set a separate 10-band curve."
                 : "Saving removes the separate curve and restores the shared default.").font(.footnote).foregroundStyle(colors.muted)
        }
    }

    @ViewBuilder private var bands: some View {
        Toggle("10-band EQ", isOn: $sound.enabled)
        if sound.enabled {
            Text("Output preset")
            PhoneSettingsChoice(label: "Output preset", options: SoundSettings.presets.map { $0.name },
                selection: Binding(get: { curveName(sound) }, set: { selection in
                    if let choice = SoundSettings.presets.first(where: { $0.name == selection }) {
                        sound = SoundSettings(enabled: true, levels: choice.levels)
                    }
                }), name: { $0 })
            GraphicBands(levels: sound.levels) { sound = SoundSettings(enabled: true, levels: $0) }
        } else { Text("Off keeps your curve saved.").font(.footnote).foregroundStyle(colors.muted) }
    }
}

struct GraphicBands: View {
    @Environment(\.listeningColors) private var colors
    let levels: [Int]
    let change: ([Int]) -> Void
    @State private var selected = 5
    @GestureState private var draft: Int? = nil
    private let pad: CGFloat = 16
    private let height: CGFloat = 176
    private var level: Int { draft ?? levels[selected] }
    private func name(_ index: Int) -> String { SoundSettings.bands[index] + " Hz" }

    private func set(_ index: Int, to value: Int) {
        guard (-12...12).contains(value), levels[index] != value else { return }
        var updated = levels
        updated[index] = value
        change(updated)
    }

    private func gain(_ index: Int, _ move: CGFloat) -> Int {
        max(-12, min(12, levels[index] - Int((move * 24 / (height - pad * 2)).rounded())))
    }

    private func point(_ index: Int, _ db: Int, _ width: CGFloat) -> CGPoint {
        CGPoint(x: pad + (width - 2 * pad) * CGFloat(index) / CGFloat(levels.count - 1),
                y: pad + (height - 2 * pad) * CGFloat(12 - db) / 24)
    }

    private func graph(_ width: CGFloat) -> some View {
        let points = levels.indices.map { point($0, $0 == selected ? level : levels[$0], width) }
        return ZStack(alignment: .topLeading) {
            Canvas { context, _ in
                for db in stride(from: -12, through: 12, by: 6) {
                    var grid = Path()
                    grid.move(to: point(0, db, width))
                    grid.addLine(to: point(points.count - 1, db, width))
                    context.stroke(grid, with: .color(colors.muted.opacity(db == 0 ? 0.54 : 0.17)), lineWidth: 1)
                }
                var path = Path()
                path.move(to: points[0])
                for index in points.indices.dropFirst() {
                    let a = points[index - 1], b = points[index]
                    let x = (a.x + b.x) / 2
                    path.addCurve(to: b, control1: CGPoint(x: x, y: a.y), control2: CGPoint(x: x, y: b.y))
                }
                context.stroke(path, with: .color(colors.accent), lineWidth: 2.5)
            }
            ForEach(levels.indices, id: \.self) { i in
                Circle().fill(colors.accent)
                    .frame(width: i == selected ? 16 : 10, height: i == selected ? 16 : 10)
                    .background {
                        if i == selected { Circle().fill(colors.accent.opacity(0.22)).frame(width: 28, height: 28) }
                    }
                    .frame(width: min(44, max(16, (width - 2 * pad) / CGFloat(points.count - 1))), height: 44)
                    .contentShape(Rectangle())
                    .gesture(DragGesture(minimumDistance: 0, coordinateSpace: .named("equalizer-graph"))
                        .updating($draft) { value, state, _ in state = gain(i, value.translation.height) }
                        .onChanged { _ in selected = i }
                        .onEnded { value in set(i, to: gain(i, value.translation.height)) })
                    .accessibilityLabel(name(i))
                    .accessibilityValue("\(levels[i]) dB")
                    .accessibilityAdjustableAction { direction in
                        selected = i
                        set(i, to: levels[i] + (direction == .increment ? 1 : -1))
                    }
                    .position(points[i])
            }
        }.coordinateSpace(name: "equalizer-graph")
    }

    var body: some View {
        VStack(spacing: 6) {
            HStack(spacing: 4) {
                VStack { Text("+12"); Spacer(); Text("0"); Spacer(); Text("−12") }
                    .font(.caption2).foregroundStyle(colors.muted).padding(.vertical, 8)
                GeometryReader { size in graph(size.size.width) }
            }.frame(height: height)
            HStack { Text("Bass"); Spacer(); Text("Mids"); Spacer(); Text("Treble") }
                .padding(.leading, 20).font(.caption).foregroundStyle(colors.muted)
            HStack(spacing: 4) {
                Picker("Frequency", selection: $selected) {
                    ForEach(levels.indices, id: \.self) { i in Text(name(i)).tag(i) }
                }.pickerStyle(.menu).labelsHidden()
                Spacer(minLength: 0)
                Button { set(selected, to: level - 1) } label: {
                    Image(systemName: "minus").frame(minWidth: 44, minHeight: 44)
                }.accessibilityLabel("Decrease " + name(selected)).disabled(level <= -12)
                Text((level > 0 ? "+" : "") + "\(level) dB")
                    .font(.subheadline.bold()).monospacedDigit().foregroundStyle(colors.accent)
                Button { set(selected, to: level + 1) } label: {
                    Image(systemName: "plus").frame(minWidth: 44, minHeight: 44)
                }.accessibilityLabel("Increase " + name(selected)).disabled(level >= 12)
            }.buttonStyle(.plain)
        }.padding(12)
            .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        Text("Drag a point up or down, or select a frequency and adjust by 1 dB.")
            .font(.footnote).foregroundStyle(.secondary)
    }
}
#endif
