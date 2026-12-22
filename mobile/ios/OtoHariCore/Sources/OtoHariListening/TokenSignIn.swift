#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct TokenSignIn: View {
    @Environment(\.appLanguage) private var language
    let client: DroppedNeedle
    let name: String
    let linked: (DroppedNeedle.LibrarySession) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var token = ""
    @State private var busy = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Text(client.serverAddress).foregroundStyle(.tint)
                Text(language[.tokenHint])
                SecureField(language[.deviceToken], text: $token)
                    .autocorrectionDisabled().textInputAutocapitalization(.never).disabled(busy)
                if let problem { Text(problem).foregroundStyle(.red) }
                Section {
                    Button(busy ? language[.verifyingToken] : language[.signIn]) { problem = nil; busy = true }
                        .disabled(busy || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .navigationTitle(language[.useDeviceToken])
            #if os(iOS)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(language[.cancel]) { dismiss() } } }
            #endif
        }
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
        .task(id: busy) {
            guard busy else { return }
            let secret = token
            token = ""
            defer { busy = false }
            do {
                let session = try await client.signInWithToken(secret, name: name)
                try Task.checkCancellation()
                linked(session)
            } catch {
                guard !Task.isCancelled else { return }
                problem = "Couldn’t verify the token. Check your server, token and connection."
            }
        }
    }
}
#endif
