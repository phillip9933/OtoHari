#if os(iOS) || os(tvOS)
import SwiftUI

private struct ListeningInput: ViewModifier {
    @Environment(\.listeningColors) private var colors

    func body(content: Content) -> some View {
        #if os(iOS)
        let shape = RoundedRectangle(cornerRadius: 12)
        content.textFieldStyle(.plain).foregroundStyle(colors.text).tint(colors.accent)
            .padding(.horizontal, 12).frame(minHeight: 48)
            .phoneSurface(colors.surface, in: shape)
            .overlay(shape.stroke(colors.line).allowsHitTesting(false))
        #else
        content
        #endif
    }
}

private struct ListeningSheetSurface: ViewModifier {
    @Environment(\.listeningColors) private var colors

    func body(content: Content) -> some View {
        content.foregroundStyle(colors.text, colors.muted).tint(colors.accent)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(colors.canvas.ignoresSafeArea())
    }
}

extension View {
    func listeningInput() -> some View { modifier(ListeningInput()) }
    func listeningSheetSurface() -> some View { modifier(ListeningSheetSurface()) }
}
#endif
