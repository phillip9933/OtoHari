#if os(iOS)
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import OtoHariCore

@MainActor
final class PhoneLauncher: ObservableObject {
    static let shared = PhoneLauncher()
    enum Mode: String, CaseIterable { case original = "Default", follow = "Follow theme", custom = "Custom" }
    struct Icon: Equatable {
        let name: String
        let ink: Int
        let paper: Int
        var alternate: String? { name == "Original" ? nil : "OH" + name }
    }

    static let icons = [
        Icon(name: "Original", ink: 0xc8fb6c, paper: 0x060807),
        Icon(name: "Snow", ink: 0x151c21, paper: 0xf4f4ee),
        Icon(name: "Ocean", ink: 0x74deff, paper: 0x05283f),
        Icon(name: "Honey", ink: 0x332007, paper: 0xffcd59),
        Icon(name: "Coral", ink: 0x471b21, paper: 0xff907e),
        Icon(name: "Iris", ink: 0xcfbaff, paper: 0x281740),
        Icon(name: "Mint", ink: 0x023630, paper: 0x78ebc6),
        Icon(name: "Rose", ink: 0xffb8d7, paper: 0x43142d)
    ]


    @Published private(set) var mode: Mode
    @Published private(set) var custom: Icon
    @Published private(set) var failed = false
    private var desired: Icon?
    private var changing = false
    private var matched = PhoneLauncher.icons[0]

    private init() {
        let prefs = UserDefaults.standard
        let current = Self.icons.first { $0.alternate == UIApplication.shared.alternateIconName } ?? Self.icons[0]
        mode = Mode(rawValue: prefs.string(forKey: "launcher.mode") ?? "") ?? (current.alternate == nil ? .original : .custom)
        custom = Self.icons.first { $0.name == prefs.string(forKey: "launcher.custom") } ?? current
    }

    // Match the base theme, never the changing album tint. Compare the vivid
    // color of each icon, which can be either the logo or its background.
    static func match(_ palette: OtoHariCore.Palette) -> Icon {
        if !palette.dark { return icons[1] }
        func distance(_ icon: Icon) -> Int {
            let tint = max(icon.paper, icon.ink)
            var sum = 0
            for shift in [16, 8, 0] {
                let delta = ((tint >> shift) & 255) - ((palette.accent >> shift) & 255)
                sum += delta * delta
            }
            return sum
        }
        return icons.filter { $0.name != "Snow" }.min { distance($0) < distance($1) } ?? icons[0]
    }

    func sync(_ palette: OtoHariCore.Palette) {
        matched = Self.match(palette)
        update()
    }

    func select(_ value: Mode) {
        mode = value
        UserDefaults.standard.set(value.rawValue, forKey: "launcher.mode")
        UserDefaults.standard.set(custom.name, forKey: "launcher.custom")
        update()
    }

    func choose(_ icon: Icon) {
        custom = icon
        select(.custom)
    }

    func update() {
        switch mode {
        case .original: desired = Self.icons[0]
        case .follow: desired = matched
        case .custom: desired = custom
        }
        apply()
    }

    // UIKit serializes icon requests and may show an alert. Coalesce rapid theme edits.
    private func apply() {
        let app = UIApplication.shared
        guard !changing, let icon = desired, app.supportsAlternateIcons, app.applicationState == .active else { return }
        failed = false
        guard app.alternateIconName != icon.alternate else { return }
        changing = true
        Task { @MainActor in
            do { try await app.setAlternateIconName(icon.alternate) }
            catch { failed = true }
            changing = false
            if desired != icon { apply() }
        }
    }
}

@MainActor
struct PhoneAppIconSettings: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject private var launcher = PhoneLauncher.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("App icon").font(.headline).accessibilityAddTraits(.isHeader)
            if UIApplication.shared.supportsAlternateIcons {
                Picker("App icon", selection: Binding(get: { launcher.mode }, set: launcher.select)) {
                    ForEach(PhoneLauncher.Mode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented)
                if launcher.mode == .custom {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 8)], spacing: 12) {
                        ForEach(PhoneLauncher.icons, id: \.name) { icon in
                            let chosen = launcher.custom == icon
                            Button { launcher.choose(icon) } label: {
                                VStack(spacing: 5) {
                                    AppGlyph(name: "symbol").frame(width: 50, height: 32)
                                        .foregroundStyle(ListeningColors.rgb(icon.ink))
                                        .frame(width: 66, height: 66)
                                        .background(ListeningColors.rgb(icon.paper), in: RoundedRectangle(cornerRadius: 14))
                                        .padding(5)
                                        .overlay(RoundedRectangle(cornerRadius: 18)
                                            .stroke(chosen ? colors.accent : colors.line, lineWidth: chosen ? 2 : 1))
                                    Text(icon.name).font(.subheadline.weight(.medium))
                                        .foregroundStyle(chosen ? colors.accent : colors.text)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(chosen ? .isSelected : [])
                        }
                    }
                    ShortcutIconEditor(initial: launcher.custom)
                } else if launcher.mode == .follow {
                    Text("Uses the closest icon color to your base theme.").font(.caption).foregroundStyle(colors.muted)
                }
                if launcher.failed {
                    Button("Retry icon change", action: launcher.update)
                }
            } else {
                Text("App icon changes are unavailable on this device.").foregroundStyle(colors.muted)
            }
        }.padding(.vertical, 6)
    }
}
private struct IconPNG: FileDocument {
    static var readableContentTypes: [UTType] { [.png] }
    let data: Data

    init(_ data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = bytes
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

// iOS only accepts packaged alternate icons. Keep user-created artwork separate
// so editing a shortcut never triggers an alternate-icon confirmation.
@MainActor
private struct ShortcutIconEditor: View {
    @Environment(\.listeningColors) private var colors
    let initial: PhoneLauncher.Icon
    @AppStorage("launcher.shortcut.logo") private var logo = -1
    @AppStorage("launcher.shortcut.background") private var paper = -1
    @State private var document: IconPNG?
    @State private var exporting = false
    @State private var failed = false

    private func binding(_ value: Binding<Int>, fallback: Int) -> Binding<Color> {
        Binding(get: { ListeningColors.rgb(value.wrappedValue < 0 ? fallback : value.wrappedValue) },
                set: { color in
            var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
            guard UIColor(color).getRed(&red, green: &green, blue: &blue, alpha: nil) else { return }
            func channel(_ c: CGFloat) -> Int { Int((min(1, max(0, c)) * 255).rounded()) }
            value.wrappedValue = (channel(red) << 16) | (channel(green) << 8) | channel(blue)
        })
    }

    private func artwork(_ side: CGFloat) -> some View {
        AppGlyph(name: "symbol")
            .frame(width: side * 0.72, height: side * 0.46)
            .foregroundStyle(ListeningColors.rgb(logo < 0 ? initial.ink : logo))
            .frame(width: side, height: side)
            .background(ListeningColors.rgb(paper < 0 ? initial.paper : paper))
    }

    var body: some View {
        DisclosureGroup("Choose your own colors") {
            VStack(alignment: .leading, spacing: 12) {
                Text("Create a Home Screen shortcut. The app icon above stays selected.")
                    .font(.footnote).foregroundStyle(colors.muted)
                HStack(spacing: 16) {
                    artwork(80).clipShape(RoundedRectangle(cornerRadius: 18))
                    VStack {
                        ColorPicker("Logo", selection: binding($logo, fallback: initial.ink), supportsOpacity: false)
                            .frame(minHeight: 44)
                        ColorPicker("Background", selection: binding($paper, fallback: initial.paper), supportsOpacity: false)
                            .frame(minHeight: 44)
                    }
                }
                Button {
                    let renderer = ImageRenderer(content: artwork(1024))
                    renderer.scale = 1
                    guard let bytes = renderer.uiImage?.pngData() else { failed = true; return }
                    failed = false
                    document = IconPNG(bytes)
                    exporting = true
                } label: {
                    Label("Save icon to Files", systemImage: "square.and.arrow.down")
                }.listeningSecondary()
                .fileExporter(isPresented: $exporting, document: document, contentType: .png,
                              defaultFilename: "OtoHari") { result in
                    if case .failure = result { failed = true }
                    document = nil
                }
                if failed { Text("Couldn’t save this icon. Try again.").foregroundStyle(colors.muted) }
                Text("In Shortcuts, create an Open App shortcut for OtoHari. Select Add to Home Screen, then tap the icon and choose the saved file.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }.padding(.top, 10)
        }
    }
}
#endif
