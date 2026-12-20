#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct ListeningColors: Equatable {
    let canvas, surface, text, muted, accent, raised, onAccent, line, action, onAction: Color
    let dark: Bool
    static func rgb(_ value: Int) -> Color {
        Color(red: Double(value >> 16) / 255, green: Double(value >> 8 & 255) / 255,
              blue: Double(value & 255) / 255)
    }
    init(_ palette: OtoHariCore.Palette) {
        let rgb = Self.rgb
        canvas = rgb(palette.canvas)
        surface = rgb(palette.surface)
        text = rgb(palette.text)
        muted = rgb(palette.muted)
        accent = rgb(palette.accent)
        raised = rgb(palette.raised)
        line = rgb(palette.line)
        onAccent = rgb(palette.onAccent)
        action = rgb(palette.action)
        onAction = rgb(palette.onAction)
        dark = palette.dark
    }
}

extension DeviceTheme {
    func listeningPalette(dark: Bool) -> OtoHariCore.Palette {
        television ? resolve(dark: dark) : phonePalette(dark: dark)
    }
}

#if os(iOS)
struct DraftCheckStyle: ToggleStyle {
    @Environment(\.listeningColors) private var colors

    func makeBody(configuration: Configuration) -> some View {
        Button { configuration.isOn.toggle() } label: {
            HStack {
                configuration.label
                Spacer(minLength: 8)
                Image(systemName: configuration.isOn ? "checkmark.square.fill" : "square")
                    .font(.title2).symbolRenderingMode(.palette)
                    .foregroundStyle(configuration.isOn ? colors.onAction : colors.muted, colors.action)
                    .accessibilityHidden(true)
            }.frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityRepresentation { Toggle(configuration).toggleStyle(.switch) }
    }
}

struct PhoneSwitchStyle: ToggleStyle {
    @Environment(\.listeningColors) private var colors

    func makeBody(configuration: Configuration) -> some View {
        Toggle(configuration).toggleStyle(.switch).tint(colors.action)
    }
}
#endif

extension View {
    func listeningSecondary() -> some View {
        #if os(iOS)
        buttonStyle(PhoneCommandStyle(primary: false))
        #else
        buttonStyle(.bordered)
        #endif
    }

    func listeningPrimary() -> some View {
        #if os(iOS)
        buttonStyle(PhoneCommandStyle(primary: true))
        #else
        buttonStyle(.borderedProminent)
        #endif
    }
}

private enum ListeningColorsKey: EnvironmentKey {
    static let defaultValue = ListeningColors(ThemePreset.dark.resolve(dark: true))
}

extension EnvironmentValues {
    var listeningColors: ListeningColors {
        get { self[ListeningColorsKey.self] }
        set { self[ListeningColorsKey.self] = newValue }
    }
}

struct ThemeSettings: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var prefs: PlaybackPreferences
    let expired: () -> Void
    @Environment(\.colorScheme) private var scheme
    @Environment(\.listeningColors) private var colors
    @State private var previews = false
    @State private var community = false
    @State private var open = false
    @State private var editing = false
    @State private var importing = false
    @State private var notice = ""

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack {
                Text(language[.theme]).font(.largeTitle.bold()).tracking(-1)
                    .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
                Spacer()
                if !community { Button { previews.toggle() } label: {
                    AppGlyph(name: previews ? "list" : "layout_grid").frame(width: 22, height: 22)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(previews ? "Show theme menu" : "Show theme previews") }
            }
            #else
            Button(open ? language[.close] + " · " + language[.theme] : language[.theme] + " · " + prefs.theme.title) { open.toggle() }
            #endif
            if !television || open {
                #if os(iOS)
                themeLibrary
                if !community {
                    PhoneAppIconSettings()
                    artworkMenu
                    phoneAction(importLabel, icon: "download", run: toggleImport)
                    if !notice.isEmpty { Text(notice).font(.caption).foregroundStyle(.secondary) }
                    phoneAction("Edit or share theme", icon: "pencil", run: editTheme)
                }
                #else
                Text("For this listener on this device. Import copies supported profile colors once.")
                    .font(.caption).foregroundStyle(.secondary)
                Text("Album artwork background").font(.headline)
                ForEach(ArtworkScope.allCases, id: \.self) { option in
                    Button { prefs.setArtworkScope(option) } label: {
                        HStack {
                            Text(option.label)
                            Spacer(minLength: 0)
                            if prefs.artworkScope == option { Image(systemName: "checkmark") }
                        }
                    }
                    .accessibilityAddTraits(prefs.artworkScope == option ? .isSelected : [])
                }
                Text("Base theme · also used when artwork is unavailable").font(.caption).foregroundStyle(.secondary)
                themeLibrary
                if !community {
                    Button("Edit or share theme", action: editTheme)
                    Button(importLabel, action: toggleImport)
                    if !notice.isEmpty { Text(notice).font(.caption).foregroundStyle(.secondary) }
                }
                #endif
            }
        }
        .fullScreenCover(isPresented: $editing) {
            ThemeEditor(initial: ThemeDraft(prefs.theme, dark: scheme == .dark, phone: !television)) { prefs.setTheme($0) }
        }
        .task(id: importing) {
            guard importing else { return }
            do {
                let copy = try await session.profileTheme(dark: scheme == .dark)
                try Task.checkCancellation()
                if let copy {
                    prefs.setTheme(copy)
                    notice = "Applied " + copy.title + " on this device."
                } else { notice = "No supported readable colors found. Use a profile theme or hex colors." }
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch {
                if !Task.isCancelled { notice = "Couldn’t load your theme. Check the server and try again." }
            }
            if !Task.isCancelled { importing = false }
        }
        .onChange(of: open) { if !$0 { importing = false; community = false; notice = "" } }
    }

    private var themeLibrary: some View {
        ThemeLibrary(prefs: prefs, community: $community, cancelImport: { importing = false; notice = "" }) { saved in
            #if os(iOS)
            if previews { previewGrid } else { themeMenu(saved) }
            #else
            previewGrid
            #endif
        }
    }

    private var importLabel: String { importing ? "Cancel import" : "Import from DN profile" }

    private func toggleImport() {
        notice = ""
        importing.toggle()
    }

    private func editTheme() {
        importing = false
        editing = true
    }

    private func select(_ option: DeviceTheme) {
        importing = false
        notice = ""
        prefs.setTheme(option)
    }

    #if os(iOS)
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: 12) }

    private var artworkMenu: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                AppGlyph(name: "palette").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                Text("Album artwork background").font(.headline)
            }
            PhoneSettingsChoice(label: "Album artwork background", options: ArtworkScope.allCases,
                                selection: Binding(get: { prefs.artworkScope }, set: prefs.setArtworkScope),
                                name: { $0.label }, filled: false)
            if prefs.artworkScope != .off {
                Text("Your theme also applies when artwork is unavailable.").font(.caption).foregroundStyle(colors.muted)
            }
        }.padding(10).phoneSurface(colors.surface, in: shape)
    }

    private func themeMenu(_ saved: [ThemeCopy]) -> some View {
        let presets = ThemePreset.allCases.map(DeviceTheme.preset)
        let local = [prefs.profileTheme, prefs.customTheme].compactMap { $0 }
        var options = presets + local
        for theme in saved.map(\.theme) + [prefs.theme] where !options.contains(theme) {
            options.append(theme)
        }
        return PhoneSettingsChoice(label: "Base theme", options: options.map(\.key), selection: Binding(
            get: { prefs.theme.key },
            set: { key in
                if let theme = options.first(where: { $0.key == key }) {
                    importing = false
                    notice = ""
                    prefs.selectTheme(theme)
                }
            }
        ), name: { key in
            let theme = options.first { $0.key == key } ?? prefs.theme
            if let copy = saved.first(where: { $0.theme == theme }) { return "Saved · " + copy.name }
            return theme.style == nil ? theme.title : "Custom · " + theme.title
        })
    }

    private func phoneAction(_ label: String, icon: String, run: @escaping () -> Void) -> some View {
        Button(action: run) {
            HStack(spacing: 10) {
                AppGlyph(name: icon).frame(width: 19, height: 19)
                Text(label).font(.body.weight(.semibold)).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if icon == "pencil" { AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted) }
            }.foregroundStyle(colors.text).padding(.horizontal, 14).padding(.vertical, 10).frame(minHeight: 48)
                .phoneSurface(colors.surface, in: shape, role: .control).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }
    #endif

    private var previewGrid: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 340 : 138), spacing: television ? 30 : 12)],
                  spacing: television ? 30 : 12) {
            ForEach(ThemePreset.allCases, id: \.self) { option in
                choice(.preset(option))
            }
            if let saved = prefs.profileTheme { choice(saved) }
            if let custom = prefs.customTheme { choice(custom) }
        }
    }

    private func choice(_ option: DeviceTheme) -> some View {
        let colors = ListeningColors(option.listeningPalette(dark: scheme == .dark))
        let active = prefs.theme == option
        return Button { select(option) } label: {
            VStack(alignment: .leading, spacing: television ? 14 : 6) {
                ThemeScene(colors: colors, style: option.style)
                HStack {
                    Text(option.style == nil ? option.title : "Custom · " + option.title).font(.headline)
                    Spacer(minLength: 0)
                    if active { Image(systemName: "checkmark") }
                }.padding(.horizontal, 4)
            }.padding(television ? 12 : 6)
                .overlay(RoundedRectangle(cornerRadius: 14)
                    .strokeBorder(active ? Color.accentColor : Color.secondary.opacity(0.35), lineWidth: active ? 2 : 1))
        }
        .accessibilityAddTraits(active ? .isSelected : [])
        #if os(iOS)
        .buttonStyle(.plain)
        #else
        .buttonStyle(.card)
        #endif
    }
}

struct ThemeScene: View {
    let colors: ListeningColors
    let style: ThemeDraft?

    var body: some View {
        let face: Font.Design = style?.typeface == "serif" ? .serif : .default
        let shape = RoundedRectangle(cornerRadius: CGFloat(style?.corners ?? 12) / 2)
        let pairs = [[colors.accent, colors.raised], [colors.muted, colors.canvas], [colors.surface, colors.accent]]
        return VStack(alignment: .leading, spacing: CGFloat(style?.spacing ?? 12) / 2) {
            Text("Home").font(.system(.headline, design: face)).foregroundStyle(colors.accent)
            HStack(spacing: 5) {
                ForEach(pairs.indices, id: \.self) { i in
                    shape.fill(LinearGradient(colors: pairs[i], startPoint: .topLeading, endPoint: .bottomTrailing))
                        .frame(height: television ? 80 : 36)
                }
            }
            HStack(spacing: 4) {
                VStack(alignment: .leading) {
                    Text("Daylight").bold().foregroundStyle(colors.text)
                    Text("Mira").foregroundStyle(colors.muted)
                }.lineLimit(1).font(.system(.caption, design: face))
                Spacer(minLength: 0)
                Image(systemName: "play.fill").font(.caption).foregroundStyle(colors.onAction)
                    .padding(5).background(colors.action, in: shape)
            }.padding(6).background(colors.surface, in: shape)
        }.padding(9).background(colors.canvas, in: RoundedRectangle(cornerRadius: 10)).accessibilityHidden(true)
    }
}
#endif
