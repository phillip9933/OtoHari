#if os(iOS)
import SwiftUI
import OtoHariCore

struct PasswordSignIn: View {
    let options: DroppedNeedle.PasswordOptions
    let name: String
    let keep: Bool
    let linked: (DroppedNeedle.LibrarySession, Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var selected: DroppedNeedle.PasswordMethod?
    private var method: DroppedNeedle.PasswordMethod { selected ?? options.choices[0] }
    @State private var username = ""
    @State private var password = ""
    @State private var problem: String?
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Form {
                if let problem { Text(problem).foregroundStyle(.red) }
                Section {
                    Text(options.address)
                    if options.choices.count == 1 { Text(method.rawValue) }
                    else {
                        Picker("Account", selection: Binding(get: { method }, set: { selected = $0 })) {
                            ForEach(options.choices, id: \.self) { Text($0.rawValue).tag($0) }
                        }.pickerStyle(.segmented)
                            .onChange(of: method) { _ in username = ""; password = ""; problem = nil }
                    }
                    TextField("Username", text: $username).textContentType(.username)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("Password", text: $password).textContentType(.password)
                }.disabled(busy)
                Section {
                    Button(busy ? "Signing in…" : "Sign in") { problem = nil; busy = true }
                        .disabled(busy || username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
                } footer: {
                    Text(keep ? "Stay signed in on this device" : "Sign in for this session")
                }
            }
            .navigationTitle("Password sign-in")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .task(id: busy) {
            guard busy else { return }
            let secret = password
            password = ""
            defer { busy = false }
            do {
                let session = try await options.signIn(method, username: username, password: secret, name: name)
                try Task.checkCancellation()
                linked(session, keep)
            } catch {
                guard !Task.isCancelled else { return }
                problem = (error as? PasswordProblem)?.errorDescription ?? "Couldn’t sign in. Check your connection."
            }
        }
    }
}
#endif
