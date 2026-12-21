#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct ThemeEditor: View {
    let initial: ThemeDraft
    let save: (DeviceTheme) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var draft: ThemeDraft
    @State private var selected = "accent"
    @State private var input = ""
    @State private var error = ""
    @State private var image: UIImage?

    init(initial: ThemeDraft, save: @escaping (DeviceTheme) -> Void) {
        self.initial = initial
        self.save = save
        _draft = State(initialValue: initial)
    }

    var body: some View {
        VStack(spacing: television ? 32 : 12) {
            if let image {
                Button("Close QR") { self.image = nil }
                Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                    .accessibilityLabel("Theme QR code")
            } else {
                HStack {
                    Button("Cancel") { dismiss() }
                    Spacer()
                    #if os(iOS)
                    Button("Save & apply") {
                        if let theme = draft.applied() { save(theme); dismiss() }
                    }.disabled(draft.applied() == nil).listeningPrimary()
                    #else
                    if let theme = draft.applied() {
                        Button("Save & apply") { save(theme); dismiss() }
                    }
                    #endif
                }
                ScrollViewReader { reader in
                    ScrollView {
                        VStack(alignment: .leading, spacing: television ? 32 : 16) {
                            Text("Custom theme").font(.title2.bold()).id("preview")
                            Text("Saving replaces the custom theme for this listener on this device.")
                                .font(.caption).foregroundStyle(.secondary)
                            preview
                            if let issue = draft.issue { Text(issue).font(.callout.bold()) }
                            TextField("Theme name", text: $draft.name).listeningInput()
                            colorPicker
                            #if os(iOS)
                            Text("Typeface").font(.headline)
                            PhoneSettingsChoice(label: "Typeface", options: ThemeDraft.fonts,
                                                selection: $draft.typeface, name: { $0.capitalized })
                            #else
                            HStack {
                                ForEach(ThemeDraft.fonts, id: \.self) { face in
                                    Button((face == draft.typeface ? "✓ " : "") + face.capitalized) { draft.typeface = face }
                                }
                            }
                            #endif
                            step("Corners", $draft.corners, 0...24)
                            step("Spacing", $draft.spacing, 8...24)
                            Button("Reset edits") { draft = initial; error = "" }
                            if let document = draft.json {
                                Button("Show QR") {
                                    image = layoutImage(document)
                                    if image == nil { error = "Couldn’t create QR image." }
                                }
                                #if os(iOS)
                                ShareLink("Share theme", item: document)
                                DisclosureGroup("Theme JSON") {
                                    Text(verbatim: document).textSelection(.enabled).font(.system(.caption, design: .monospaced))
                                        .frame(maxWidth: .infinity, alignment: .leading).padding(12)
                                }
                                #endif
                            }
                            Text("Import a theme").font(.headline)
                            #if os(iOS)
                            TextField("Paste OtoHari theme JSON", text: $input, axis: .vertical)
                                .lineLimit(1...4).textInputAutocapitalization(.never).autocorrectionDisabled()
                                .listeningInput()
                            #else
                            TextField("Paste OtoHari theme JSON", text: $input)
                                .textInputAutocapitalization(.never).autocorrectionDisabled()
                            #endif
                            Button("Preview import") {
                                guard let value = ThemeDraft.read(input) else {
                                    error = "Check the theme. Use OtoHari v1 JSON up to 4,096 characters."
                                    return
                                }
                                draft = value
                                input = ""
                                error = ""
                                reader.scrollTo("preview", anchor: .top)
                            }
                            if !error.isEmpty { Text(error).font(.callout.bold()) }
                        }.padding(television ? 32 : 4)
                    }
                }
            }
        }
        .padding()
        .listeningSheetSurface()
        #if os(iOS)
        .listeningSecondary()
        #else
        .onExitCommand {
            if image == nil { dismiss() } else { image = nil }
        }
        #endif
    }

    @ViewBuilder private var preview: some View {
        if let p = draft.palette {
            let colors = ListeningColors(p)
            let shape = RoundedRectangle(cornerRadius: CGFloat(draft.corners))
            let face: Font.Design = draft.typeface == "serif" ? .serif : .default
            VStack(alignment: .leading, spacing: 6) {
                Text("Now playing").foregroundStyle(colors.muted)
                Text(draft.name).font(.system(.title2, design: face)).foregroundStyle(colors.heading)
                Label("Play", systemImage: "play.fill").padding(8)
                    .foregroundStyle(colors.onAction).background(colors.action, in: shape)
            }
            .font(.system(.body, design: face))
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(CGFloat(draft.spacing)).background(colors.surface, in: shape)
            .overlay(shape.stroke(colors.edge)).padding(CGFloat(draft.spacing)).background(colors.canvas)
        }
    }

    private var colorPicker: some View {
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            #if os(iOS)
            Text("Color").font(.headline)
            PhoneSettingsChoice(label: "Color", options: ThemeDraft.keys, selection: $selected,
                                name: { ThemeDraft.labels[$0] ?? $0 })
            #else
            LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 360 : 136), spacing: television ? 32 : 10)],
                      spacing: television ? 32 : 10) {
                ForEach(ThemeDraft.keys, id: \.self) { key in
                    Button { selected = key } label: {
                        HStack {
                            Circle().fill(ListeningColors.rgb(draft.color(key) ?? 0))
                                .overlay(Circle().stroke(.secondary)).frame(width: 20, height: 20)
                            Text(ThemeDraft.labels[key] ?? key)
                            Spacer(minLength: 0)
                            if key == selected { Image(systemName: "checkmark") }
                        }
                    }.accessibilityAddTraits(key == selected ? .isSelected : [])
                }
            }
            #endif
            Text((ThemeDraft.labels[selected] ?? selected) + " · #RRGGBB").font(.caption)
            TextField("#RRGGBB", text: Binding(
                get: { draft.colors[selected] ?? "" }, set: { draft.colors[selected] = $0 }
            ))
                .textInputAutocapitalization(.never).autocorrectionDisabled().listeningInput()
            if let current = draft.color(selected) {
                ForEach([16, 8, 0], id: \.self) { shift in
                    let level = Binding<Int>(get: { (current >> shift) & 255 },
                                             set: { draft.setChannel(selected, shift: shift, level: $0) })
                    step(shift == 16 ? "Red" : shift == 8 ? "Green" : "Blue", level, 0...255, increment: 8)
                }
            }
        }
    }

    private func step(_ title: String, _ value: Binding<Int>, _ bounds: ClosedRange<Int>, increment: Int = 1) -> some View {
        HStack {
            Text("\(title) · \(value.wrappedValue)")
            Spacer()
            Button("−") { value.wrappedValue = max(bounds.lowerBound, value.wrappedValue - increment) }.disabled(value.wrappedValue <= bounds.lowerBound)
                .accessibilityLabel("Decrease " + title)
            Button("+") { value.wrappedValue = min(bounds.upperBound, value.wrappedValue + increment) }.disabled(value.wrappedValue >= bounds.upperBound)
                .accessibilityLabel("Increase " + title)
        }
    }
}
#endif
