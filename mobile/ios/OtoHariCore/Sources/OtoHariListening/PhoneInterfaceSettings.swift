#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

enum PhoneSurfaceRole { case panel, control, action, dock, toolbar }

extension View {
    @ViewBuilder func phoneSurface<S: InsettableShape>(_ color: Color, in shape: S, role: PhoneSurfaceRole = .panel,
                                                       visible: Bool = true, preview: PanelSurface? = nil,
                                                       extendBelow: Bool = false) -> some View {
        #if os(iOS)
        modifier(PhoneSurfaceMaterial(fill: color, shape: shape, role: role, visible: visible,
                                      preview: preview, extendBelow: extendBelow))
        #else
        background(visible ? color : .clear, in: shape)
        #endif
    }
}

#if os(iOS)
import UIKit

private struct PhoneAppearanceKey: EnvironmentKey {
    static let defaultValue = InterfaceAppearance()
}

extension EnvironmentValues {
    var phoneAppearance: InterfaceAppearance {
        get { self[PhoneAppearanceKey.self] }
        set { self[PhoneAppearanceKey.self] = newValue }
    }
}

struct PhoneInterfaceScope: ViewModifier {
    @ObservedObject var prefs: PlaybackPreferences

    func body(content: Content) -> some View {
        content.environment(\.phoneAppearance, prefs.interfaceAppearance)
    }
}

/// Glass belongs on floating controls. Keep content cards, the tablet rail and
/// primary action fills legible without stacking glass surfaces inside them.
private struct PhoneSurfaceMaterial<S: InsettableShape>: ViewModifier {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.listeningColors) private var colors
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let fill: Color
    let shape: S
    let role: PhoneSurfaceRole
    let visible: Bool
    let preview: PanelSurface?
    let extendBelow: Bool

    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *), visible, !reduceTransparency, contrast == .standard,
           (preview ?? appearance.surface) == .glass,
           role == .toolbar || (role == .dock && appearance.floating && !extendBelow) || preview == .glass {
            let glass = Glass.regular.tint(fill.opacity(0.46))
            content.glassEffect(role == .toolbar ? glass.interactive() : glass, in: shape)
                .environment(\.colorScheme, colors.dark ? .dark : .light)
        } else {
            fallback(content)
        }
        #else
        fallback(content)
        #endif
    }

    private func fallback(_ content: Content) -> some View {
        content.background {
            if visible {
                PhoneSurface(fill: fill, shape: shape, role: role, preview: preview)
                    .ignoresSafeArea(.container, edges: extendBelow ? .bottom : [])
                    .allowsHitTesting(false)
            }
        }
    }
}

// System materials survive scene suspension without retaining a paused
// UIViewPropertyAnimator in each scrolling cell.
private struct PhoneBackdrop: View {
    let strength: Int

    private var material: Material {
        switch strength {
        case ...6: return .ultraThinMaterial
        case ...12: return .thinMaterial
        case ...18: return .regularMaterial
        default: return .thickMaterial
        }
    }

    var body: some View {
        Rectangle().fill(material).allowsHitTesting(false).accessibilityHidden(true)
    }
}

private struct PhoneSurface<S: InsettableShape>: View {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.listeningColors) private var colors
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let fill: Color
    let shape: S
    let role: PhoneSurfaceRole
    let preview: PanelSurface?

    var body: some View {
        let style = reduceTransparency || contrast == .increased ? PanelSurface.solid : preview ?? appearance.surface
        if style == .solid {
            shape.fill(fill)
        } else if style == .glass && PhoneChrome.supportsGlass {
            if role == .dock {
                // Edge-attached bars and the tablet rail need a continuous
                // background all the way through the system safe area.
                shape.fill(.regularMaterial).overlay(shape.fill(fill.opacity(0.78)))
            } else {
                shape.fill(fill)
            }
        } else {
            let glass = style == .glass
            let alpha = role == .action ? 0.90 : glass ? 0.82 : 0.77 + Double(appearance.blur) * 0.005
            ZStack {
                if !glass && appearance.blur > 0 { PhoneBackdrop(strength: appearance.blur) }
                fill.opacity(alpha)
                if glass {
                    LinearGradient(stops: [
                        .init(color: .white.opacity(0.12), location: 0),
                        .init(color: .white.opacity(0.06), location: 0.40),
                        .init(color: .clear, location: 0.43),
                        .init(color: colors.accent.opacity(0.11), location: 1)
                    ], startPoint: .topLeading, endPoint: .bottomTrailing)
                    shape.strokeBorder(LinearGradient(colors: [.white.opacity(0.48), colors.text.opacity(0.08),
                                                               colors.accent.opacity(0.32)],
                                                      startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 1)
                } else {
                    LinearGradient(colors: [colors.accent.opacity(0.045), .clear],
                                   startPoint: .top, endPoint: .bottom)
                }
            }
            .clipShape(shape)
            .shadow(color: role == .dock ? .clear : .black.opacity(0.13), radius: glass ? 4 : 7, y: 3)
            .allowsHitTesting(false)
        }
    }
}

// Fade only the incoming content, as in 1.8. Changing routes must not recreate
// the active player, cancel an editor or reset the scroll position of a list.
private struct PhoneRouteMotion<Route: Equatable>: ViewModifier {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.scenePhase) private var phase
    let route: Route
    let skipFadeFrom: Route?
    @State private var opacity = 1.0
    @State private var visit = 0

    func body(content: Content) -> some View {
        content.opacity(opacity)
            .onChange(of: route) { [route] _ in
                // The player has already revealed its destination during the slide.
                if skipFadeFrom == route { visit = 0; opacity = 1 }
                else { visit &+= 1 }
            }
            .task(id: visit) {
                let duration = appearance.motion.duration * 0.7
                guard visit != 0, duration > 0, !reduced, phase == .active else {
                    opacity = 1
                    return
                }
                opacity = 0.8
                do { try await Task.sleep(nanoseconds: 16_000_000) } catch { return }
                withAnimation(.easeOut(duration: duration)) { opacity = 1 }
            }
    }
}

extension View {
    func phoneRouteMotion<Route: Equatable>(_ route: Route, skipFadeFrom: Route? = nil) -> some View {
        modifier(PhoneRouteMotion(route: route, skipFadeFrom: skipFadeFrom))
    }
}

@MainActor
struct PhoneInterfaceSettings: View {
    @ObservedObject var prefs: PlaybackPreferences
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var size
    private static let artwork = Bundle.module.url(forResource: "oh_style_sample", withExtension: "webp")
        .flatMap { UIImage(contentsOfFile: $0.path) }

    private var appearance: InterfaceAppearance { prefs.interfaceAppearance }
    private var radius: CGFloat { CGFloat(prefs.theme.style?.corners ?? 12) }

    private func update(_ change: (inout InterfaceAppearance) -> Void) {
        var next = appearance
        change(&next)
        if next != appearance || prefs.needsInterfaceImport { prefs.setInterface(next) }
    }

    private func title(_ surface: PanelSurface) -> String {
        switch surface {
        case .solid: return language[.solidThemeColor]
        case .glass: return language[.glass]
        case .blur: return language[.blur]
        }
    }

    private func name(_ motion: ScreenMotion) -> String {
        switch motion {
        case .off: return language[.motionOff]
        case .quick: return language[.motionQuick]
        case .gentle: return language[.motionGentle]
        }
    }

    private func sample(_ surface: PanelSurface) -> some View {
        let selected = appearance.surface == surface
        let shape = RoundedRectangle(cornerRadius: radius)
        return Button { update { $0.surface = surface } } label: {
            VStack(alignment: .leading, spacing: 0) {
                Color.clear.frame(height: 72)
                    .overlay {
                        if let image = Self.artwork {
                            Image(uiImage: image).resizable().scaledToFill()
                        }
                    }.clipped()
                    .overlay {
                        HStack(spacing: 5) {
                            Image(systemName: "play.fill").font(.system(size: 13, weight: .semibold))
                            VStack(alignment: .leading, spacing: 3) {
                                Capsule().frame(height: 2)
                                Capsule().frame(height: 2).padding(.trailing, 12).opacity(0.55)
                            }.frame(maxWidth: 48)
                            Spacer(minLength: 0)
                        }.padding(.horizontal, 7).frame(height: 31)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: max(3, radius * 0.55)), preview: surface)
                            .padding(6)
                    }
                    .overlay(alignment: .topTrailing) {
                        if selected {
                            Image(systemName: "checkmark").font(.caption2.bold()).foregroundStyle(colors.onAction)
                                .frame(width: 19, height: 19).background(colors.action, in: Circle()).padding(5)
                        }
                    }
                Text(title(surface)).font(.footnote.weight(.semibold))
                    .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                    .padding(7).frame(minHeight: 47, alignment: .topLeading)
            }.foregroundStyle(colors.text).background(colors.surface).clipShape(shape)
                .contentShape(shape)
        }.buttonStyle(.plain).accessibilityLabel(Text(title(surface)))
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        VStack(alignment: .leading, spacing: 12) {
            Text(language[.panelStyle]).font(.headline).foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8, alignment: .top),
                                     count: size.isAccessibilitySize ? 1 : 3)) {
                ForEach(PanelSurface.allCases, id: \.self) { surface in sample(surface) }
            }
            Text(language[.panelStyleGuide]).font(.footnote).foregroundStyle(colors.muted)
            if appearance.surface == .blur {
                VStack(spacing: 4) {
                    HStack {
                        Text(language[.blurStrength])
                        Spacer()
                        Text("\(appearance.blur)").monospacedDigit()
                    }
                    Slider(value: Binding(get: { Double(appearance.blur) }, set: { value in
                        update { $0.blur = Int(value.rounded()) }
                    }), in: 0...24, step: 1)
                        .accessibilityLabel(Text(language[.blurStrength]))
                        .accessibilityValue(Text("\(appearance.blur)"))
                }
            }
            VStack(alignment: .leading, spacing: 6) {
                Text(language[.screenTransitions])
                PhoneSettingsChoice(label: language[.screenTransitions], options: ScreenMotion.allCases,
                                    selection: Binding(get: { appearance.motion }, set: { motion in
                    update { $0.motion = motion }
                }), name: name, radius: radius, filled: false)
                Text(language[.transitionGuide]).font(.footnote).foregroundStyle(colors.muted)
            }.padding(.horizontal, 16).padding(.vertical, 12)
                .phoneSurface(colors.surface, in: shape)
            Button { update { $0.resetStyle(surface: PhoneChrome.supportsGlass ? .glass : .solid) } } label: {
                Text(language[.restoreStyle]).font(.body.weight(.semibold))
                    .foregroundStyle(colors.text).padding(.horizontal, 16).frame(minHeight: 44)
                    .phoneSurface(colors.raised, in: shape, role: .control)
            }.buttonStyle(.plain)
        }
    }
}
#endif
#endif
