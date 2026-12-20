#if os(iOS)
import SwiftUI
import UIKit

@MainActor
struct PhoneAppIconSettings: View {
    private struct Icon {
        let name: String
        let ink: Int
        let paper: Int
        var alternate: String? { name == "Original" ? nil : "OH" + name }
    }

    private static let icons = [
        Icon(name: "Original", ink: 0xc8fb6c, paper: 0x060807),
        Icon(name: "Snow", ink: 0x151c21, paper: 0xf4f4ee),
        Icon(name: "Ocean", ink: 0x74deff, paper: 0x05283f),
        Icon(name: "Honey", ink: 0x332007, paper: 0xffcd59),
        Icon(name: "Coral", ink: 0x471b21, paper: 0xff907e),
        Icon(name: "Iris", ink: 0xcfbaff, paper: 0x281740),
        Icon(name: "Mint", ink: 0x023630, paper: 0x78ebc6),
        Icon(name: "Rose", ink: 0xffb8d7, paper: 0x43142d)
    ]

    @Environment(\.listeningColors) private var colors
    @State private var selected = UIApplication.shared.alternateIconName
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("App icon").font(.largeTitle.bold()).foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            if UIApplication.shared.supportsAlternateIcons {
                Text("Choose a color for this device. Your in-app theme stays the same.").foregroundStyle(colors.muted)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 8)], spacing: 12) {
                    ForEach(Self.icons, id: \.name) { icon in
                        let chosen = selected == icon.alternate
                        Button { change(to: icon) } label: {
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
                        .disabled(busy)
                    }
                }
                if failed { Text("Couldn’t change the app icon. Try again.").foregroundStyle(colors.text) }
            } else {
                Text("App icon changes are unavailable on this device.").foregroundStyle(colors.muted)
            }
        }
    }

    private func change(to icon: Icon) {
        guard !busy, selected != icon.alternate else { return }
        busy = true
        failed = false
        Task { @MainActor in
            do { try await UIApplication.shared.setAlternateIconName(icon.alternate) }
            catch { failed = true }
            selected = UIApplication.shared.alternateIconName
            busy = false
        }
    }
}
#endif
