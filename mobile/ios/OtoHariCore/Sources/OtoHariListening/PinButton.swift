#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome

struct PinButton: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject private var model: HomeModel
    private let pin: Pin
    private let specifyKind: Bool
    private let beforeToggle: () -> Void

    init(_ pin: Pin, model: HomeModel, specifyKind: Bool = false, beforeToggle: @escaping () -> Void = {}) {
        self.beforeToggle = beforeToggle
        self.pin = pin
        self.model = model
        self.specifyKind = specifyKind
    }

    private var label: InterfaceLabel {
        let pinned = model.layout.contains(pin)
        switch specifyKind ? pin.kind : nil {
        case .track: return pinned ? .unpinSongShort : .pinSongShort
        case .album: return pinned ? .unpinAlbumShort : .pinAlbumShort
        default: return pinned ? .unpinShort : .pinShort
        }
    }

    var body: some View {
        if model.canPin {
            #if os(iOS)
            let pinned = model.layout.contains(pin)
            Button {
                beforeToggle()
                model.toggle(pin)
            } label: {
                HStack(spacing: 8) {
                    AppGlyph(name: "pin").frame(width: 15, height: 15)
                    Text(language[label]).font(.subheadline.weight(.medium))
                }
            }
            .listeningSecondary()
            .accessibilityAddTraits(pinned ? .isSelected : [])
            #else
            Button(language[label]) {
                beforeToggle()
                model.toggle(pin)
            }
            .font(.caption)
            #endif
        }
    }
}

private struct CatalogHomeKey: EnvironmentKey {
    static var defaultValue: HomeModel? { nil }
}

extension EnvironmentValues {
    var catalogHome: HomeModel? {
        get { self[CatalogHomeKey.self] }
        set { self[CatalogHomeKey.self] = newValue }
    }
}

struct CatalogPinAction: View {
    @Environment(\.catalogHome) private var home
    let pin: Pin?

    var body: some View {
        if let home, let pin { CatalogPinControl(model: home, pin: pin) }
    }
}

private struct CatalogPinControl: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var model: HomeModel
    let pin: Pin

    var body: some View {
        if model.canPin {
            let pinned = model.layout.contains(pin)
            let label = language[pinned ? .unpinHome : .pinHome]
            #if os(iOS)
            PhoneAlbumButton(label: label, icon: "pin", active: pinned) { model.toggle(pin) }
                .accessibilityAddTraits(pinned ? .isSelected : [])
            #else
            Button(label) { model.toggle(pin) }.font(.caption)
            #endif
        }
    }
}
#endif
