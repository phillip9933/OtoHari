#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct ProxySignIn: View {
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
                Text("Proxy authentication").font(.title2.bold())
                Text(client.serverAddress).foregroundStyle(.tint)
                Text("For servers using Cloudflare Access service tokens. Only use a token for this server. Browser approval may need a separate login.")
                    .font(.callout).foregroundStyle(.secondary)
                SecureField("Client ID", text: $id)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                SecureField("Client secret", text: $secret)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                if invalid { Text("Check both values. Spaces and line breaks aren't allowed.").foregroundStyle(.orange) }
                Text("Saved securely on this device with your session. Sign out to stop using this token here.")
                    .font(.callout).foregroundStyle(.secondary)
                Button(configured ? "Replace token" : "Use token") {
                    guard let next = try? client.withProxy(id: id, secret: secret) else { invalid = true; return }
                    apply(next)
                }
                if configured { Button("Remove token") { apply(nil) } }
                Button("Cancel", action: cancel)
            }
            .frame(maxWidth: television ? 1100 : .infinity, alignment: .leading)
            .padding(television ? 60 : 20)
        }
        #if os(tvOS)
        .onExitCommand(perform: cancel)
        #else
        .textFieldStyle(.roundedBorder)
        #endif
    }
}
#endif
