#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct ProxySignIn: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let client: DroppedNeedle
    let configured: Bool
    let apply: (DroppedNeedle?) -> Void
    let cancel: () -> Void
    @State private var id = ""
    @State private var secret = ""
    @State private var invalid = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 26 : 18) {
                Text(language[.proxyAuth]).font(.title2.bold())
                Text(client.serverAddress).foregroundStyle(colors.accent)
                Text(language[.proxyHelp])
                    .font(.callout).foregroundStyle(colors.muted)
                SecureField(language[.clientId], text: $id)
                    .autocorrectionDisabled().textInputAutocapitalization(.never).listeningInput()
                SecureField(language[.clientSecret], text: $secret)
                    .autocorrectionDisabled().textInputAutocapitalization(.never).listeningInput()
                if invalid { Text(language[.proxyInvalid]).foregroundStyle(.orange) }
                Text(language[.proxySaved])
                    .font(.callout).foregroundStyle(colors.muted)
                Button(configured ? language[.replaceToken] : language[.useToken]) {
                    guard let next = try? client.withProxy(id: id, secret: secret) else { invalid = true; return }
                    apply(next)
                }.listeningPrimary()
                if configured { Button(language[.removeToken]) { apply(nil) }.listeningSecondary() }
                Button(language[.cancel], action: cancel).listeningSecondary()
            }
            .frame(maxWidth: television ? 1100 : .infinity, alignment: .leading)
            .padding(television ? 60 : 20)
        }
        #if os(tvOS)
        .onExitCommand(perform: cancel)
        #else
        .listeningSheetSurface()
        #endif
    }
}
#endif
