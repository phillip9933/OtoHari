#if os(iOS)
import SwiftUI
import OtoHariCore

/// Circular translucent or raised surface back button with a 44×44 touch target.
struct SubpageBackButton: View {
    @Environment(\.listeningColors) private var colors
    var label: String = "Back"
    var translucent: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            SubpageIconBadge(icon: "arrow_left", active: false, translucent: translucent)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
    }
}

/// Visual circle indicator shared by icon buttons and Menu labels.
struct SubpageIconBadge: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let icon: String
    var active: Bool = false
    var translucent: Bool = false
    var glyphSize: CGFloat = 20

    private var borderColor: Color {
        if active { return colors.accent.opacity(0.72) }
        return (colors.controlEdge ?? colors.line).opacity(translucent ? 0.5 : 0.48)
    }

    var body: some View {
        let glass = appearance.surface == .glass && PhoneChrome.supportsGlass
            && !reduceTransparency && contrast == .standard
        PhoneChromeIcon(name: icon, side: glyphSize)
            .foregroundStyle(active ? colors.accent : colors.text)
            .frame(width: 44, height: 44)
            .phoneSurface(colors.raised, in: Circle(), role: .toolbar, visible: glass)
            .background {
                if !glass {
                    if translucent && !reduceTransparency && contrast == .standard {
                        Circle()
                            .fill(.ultraThinMaterial)
                            .overlay(Circle().fill(active ? colors.accent.opacity(0.22) : colors.canvas.opacity(0.32)))
                    } else {
                        Circle()
                            .fill(active ? colors.accent.opacity(0.16) : Color.clear)
                            .phoneSurface(colors.phoneRaised, in: Circle(), role: .control, visible: !active)
                    }
                }
            }
            .overlay {
                if active || !glass {
                    Circle().strokeBorder(borderColor, lineWidth: active ? 1.5 : 1).allowsHitTesting(false)
                }
            }
            .contentShape(Circle())
    }
}

/// Circular icon button with a clear surface fill, subtle border, and active accent indicator.
struct SubpageIconButton: View {
    let label: String
    let icon: String
    var active: Bool = false
    var translucent: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            SubpageIconBadge(icon: icon, active: active, translucent: translucent)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// Pill surface indicator for labeled secondary/filter/sort controls.
private struct SubpagePillModifier: ViewModifier {
    @Environment(\.listeningColors) private var colors
    let active: Bool

    private var borderColor: Color {
        active ? colors.accent.opacity(0.7) : (colors.controlEdge ?? colors.line).opacity(0.48)
    }

    func body(content: Content) -> some View {
        content
            .font(.subheadline.weight(active ? .semibold : .medium))
            .foregroundStyle(active ? colors.accent : colors.text)
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .background {
                if active {
                    Capsule().fill(colors.accent.opacity(0.16))
                } else {
                    Color.clear.phoneSurface(colors.phoneRaised, in: Capsule(), role: .control)
                }
            }
            .overlay(Capsule().strokeBorder(borderColor, lineWidth: active ? 1.5 : 1))
            .contentShape(Capsule())
    }
}

extension View {
    func subpagePill(active: Bool = false) -> some View {
        modifier(SubpagePillModifier(active: active))
    }
}

/// Reusable iOS sub-page header with a circular back button, context eyebrow, bold title, and trailing actions.
struct SubpageHeader<Leading: View, Trailing: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    var eyebrow: String? = nil
    var subtitle: String? = nil
    var backLabel: String = "Back"
    var backIdentifier: String? = nil
    var translucent: Bool = false
    var backDisabled: Bool = false
    let back: () -> Void
    @ViewBuilder let leading: () -> Leading
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        HStack(alignment: .center, spacing: 10) {
            backControl
            leading()
            VStack(alignment: .leading, spacing: 2) {
                if let eyebrow, !eyebrow.isEmpty {
                    Text(eyebrow.uppercased())
                        .font(.caption.weight(.semibold))
                        .tracking(0.7)
                        .foregroundStyle(colors.muted)
                        .lineLimit(1)
                }
                Text(title)
                    .font(.title2.bold())
                    .foregroundStyle(colors.heading)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if let subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(colors.muted)
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .multilineTextAlignment(.leading)
            HStack(spacing: 8) {
                trailing()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 4)
    }

    @ViewBuilder private var backControl: some View {
        Group {
            if let backIdentifier {
                SubpageBackButton(label: backLabel, translucent: translucent, action: back)
                    .accessibilityIdentifier(backIdentifier)
            } else {
                SubpageBackButton(label: backLabel, translucent: translucent, action: back)
            }
        }
        .disabled(backDisabled)
        .opacity(backDisabled ? 0.45 : 1)
    }
}

extension SubpageHeader where Leading == EmptyView {
    init(title: String, eyebrow: String? = nil, subtitle: String? = nil, backLabel: String = "Back",
         backIdentifier: String? = nil, translucent: Bool = false, backDisabled: Bool = false, back: @escaping () -> Void,
         @ViewBuilder trailing: @escaping () -> Trailing) {
        self.init(title: title, eyebrow: eyebrow, subtitle: subtitle, backLabel: backLabel,
                  backIdentifier: backIdentifier, translucent: translucent, backDisabled: backDisabled, back: back,
                  leading: { EmptyView() }, trailing: trailing)
    }
}

extension SubpageHeader where Leading == EmptyView, Trailing == EmptyView {
    init(title: String, eyebrow: String? = nil, subtitle: String? = nil, backLabel: String = "Back",
         backIdentifier: String? = nil, translucent: Bool = false, backDisabled: Bool = false, back: @escaping () -> Void) {
        self.init(title: title, eyebrow: eyebrow, subtitle: subtitle, backLabel: backLabel,
                  backIdentifier: backIdentifier, translucent: translucent, backDisabled: backDisabled, back: back,
                  leading: { EmptyView() }, trailing: { EmptyView() })
    }
}
#endif
