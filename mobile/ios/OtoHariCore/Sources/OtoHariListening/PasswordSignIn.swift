#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct PasswordSignIn: View {
    @Environment(\.appLanguage) private var language
    let options: DroppedNeedle.PasswordOptions
    let name: String
    let linked: (DroppedNeedle.LibrarySession) -> Void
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
                        Picker(language[.connectAccount], selection: Binding(get: { method }, set: { selected = $0 })) {
                            ForEach(options.choices, id: \.self) { Text($0.rawValue).tag($0) }
                        }
                            #if os(iOS)
                            .pickerStyle(.segmented)
                            #endif
                            .onChange(of: method) { _ in username = ""; password = ""; problem = nil }
                    }
                    TextField(language[.username], text: $username).textContentType(.username)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField(language[.password], text: $password).textContentType(.password)
                }.disabled(busy)
                Section {
                    Button(busy ? language[.signingIn] : language[.signIn]) { problem = nil; busy = true }
                        .disabled(busy || username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
                }
            }
            .navigationTitle(language[.passwordSignIn])
            #if os(iOS)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(language[.cancel]) { dismiss() } } }
            #endif
        }
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
        .task(id: busy) {
            guard busy else { return }
            let secret = password
            password = ""
            defer { busy = false }
            do {
                let session = try await options.signIn(method, username: username, password: secret, name: name)
                try Task.checkCancellation()
                linked(session)
            } catch {
                guard !Task.isCancelled else { return }
                problem = (error as? PasswordProblem)?.errorDescription ?? language[.signInFailed]
            }
        }
    }
}
#endif
