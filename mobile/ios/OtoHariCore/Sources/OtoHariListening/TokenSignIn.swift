#if os(iOS)
import SwiftUI
import OtoHariCore

struct TokenSignIn: View {
    let client: DroppedNeedle
    let name: String
    let keep: Bool
    let linked: (DroppedNeedle.LibrarySession, Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var token = ""
    @State private var busy = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Text(client.serverAddress).foregroundStyle(.tint)
                Text("Only use a token issued by this server for this phone. Signing out revokes it.")
                SecureField("Device token", text: $token)
                    .autocorrectionDisabled().textInputAutocapitalization(.never).disabled(busy)
                if let problem { Text(problem).foregroundStyle(.red) }
                Section {
                    Button(busy ? "Verifying…" : "Sign in") { problem = nil; busy = true }
                        .disabled(busy || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                } footer: {
                    Text(keep ? "Stay signed in on this device" : "Sign in for this session")
                }
            }
            .navigationTitle("Use a device token")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .task(id: busy) {
            guard busy else { return }
            let secret = token
            token = ""
            defer { busy = false }
            do {
                let session = try await client.signInWithToken(secret, name: name)
                try Task.checkCancellation()
                linked(session, keep)
            } catch {
                guard !Task.isCancelled else { return }
                problem = "Couldn’t verify the token. Check your server, token and connection."
            }
        }
    }
}
#endif
