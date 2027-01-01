#if os(iOS)
import SwiftUI
import OtoHariCore

enum PhoneChrome {
    static var supportsGlass: Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) { return true }
        #endif
        return false
    }
}

/// Use SF Symbols for system controls. Keep OtoHari artwork for custom actions.
struct PhoneChromeIcon: View {
    let name: String
    let side: CGFloat

    private static let symbols: [String: String] = [
        "house": "house", "library_big": "books.vertical", "search": "magnifyingglass",
        "folder": "folder",
        "compass": "safari", "list_checks": "checklist", "list_music": "music.note.list",
        "users_round": "person.2", "disc_3": "opticaldisc", "eighth_note": "music.note",
        "tags": "tag", "download": "arrow.down.circle", "menu": "line.3.horizontal",
        "arrow_left": "chevron.backward", "chevron_left": "chevron.backward",
        "chevron_right": "chevron.forward", "ellipsis_vertical": "ellipsis",
        "refresh_cw": "arrow.clockwise", "pencil": "pencil", "x": "xmark",
        "sliders_horizontal": "slider.horizontal.3", "arrow_down_up": "arrow.up.arrow.down",
        "skip_back": "backward.end.fill", "skip_forward": "forward.end.fill"
    ]

    var body: some View {
        Group {
            if let symbol = Self.symbols[name] {
                Image(systemName: symbol).font(.system(size: side * 0.9, weight: .semibold))
                    .imageScale(.medium)
            } else {
                AppGlyph(name: name)
            }
        }
        .frame(width: side, height: side)
        .accessibilityHidden(true)
    }
}

struct PhoneTabHighlight: View {
    let color: Color
    let floating: Bool

    var body: some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), floating {
            // Far from a containing corner SwiftUI may otherwise resolve a
            // square corner, most visibly on the middle tab.
            ConcentricRectangle(uniformTopCorners: .concentric(minimum: 22.0),
                                uniformBottomCorners: .concentric(minimum: 22.0))
                .fill(color)
        } else {
            Capsule(style: .continuous).fill(color)
        }
        #else
        Capsule(style: .continuous).fill(color)
        #endif
    }
}

/// Group the player and tabs without fusing their hit targets as they move.
struct PhoneDockMaterialGroup: ViewModifier {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.accessibilityReduceTransparency) private var reduced

    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), !reduced, appearance.floating, appearance.surface == .glass {
            GlassEffectContainer(spacing: 0) { content }
        } else {
            content
        }
        #else
        content
        #endif
    }
}

struct PhoneDockShadow: ViewModifier {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.accessibilityReduceTransparency) private var reduced
    @Environment(\.colorSchemeContrast) private var contrast
    let floating: Bool

    func body(content: Content) -> some View {
        let glass = PhoneChrome.supportsGlass && appearance.surface == .glass && !reduced && contrast == .standard
        content.shadow(color: floating && !glass ? .black.opacity(0.16) : .clear, radius: 6, y: 3)
    }
}
#endif
