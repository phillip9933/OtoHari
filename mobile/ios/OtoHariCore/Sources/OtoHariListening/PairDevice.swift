#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import CoreImage
#if os(iOS)
import UIKit
#endif

struct PairDevice: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let clientID: String
    let pendingPages: [URL]
    let retrySignOut: () -> Void
    let linked: (DroppedNeedle.LibrarySession) -> Void
    @State private var proxy: DroppedNeedle?
    @State private var editProxy = false
    @State private var showCheck = false
    @State private var advanced = false
    @State private var more = false
    #if os(tvOS)
    @Environment(\.scenePhase) private var scene
    @State private var setupQR: String?
    @State private var attempt = 0
    @State private var ended = false
    @State private var offer: NearbyOffer?
    @State private var confirmServer = false
    private var emptyTV: Bool {
        step == .idle && address == "https://" && pendingPages.isEmpty && !advanced && scene == .active
    }
    #endif
    @State private var allowHTTP = false
    private var http: Bool { address.lowercased().hasPrefix("http://") }
    private var base: DroppedNeedle? {
        guard allowHTTP == http else { return nil }
        return try? DroppedNeedle(address: ServerAddress.resolved(address), clientID: clientID, allowLocalHTTP: allowHTTP)
    }
    private var client: DroppedNeedle? { proxy ?? base }
    #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
    @State private var address = "https://127.0.0.1:37230/dn"
    #else
    @State private var address = ServerAddress.initial
    #endif
    private struct CredentialForm: Identifiable {
        enum Method { case password, token }
        let id: Method
        let client: DroppedNeedle
    }
    @State private var credentials: CredentialForm?
    #if os(iOS)
    @State private var upgrade = EarlierSignIn.hasLegacyContainer(Bundle.main.bundleIdentifier)
    @State private var scanServer = false
    #endif
    private enum Step { case idle, checking, confirmMethod, browser, waiting }
    private enum PairFocus: Hashable { case address, proceed, cancel, plex, token }
    @FocusState private var remoteFocus: PairFocus?
    @State private var step = Step.idle
    @State private var method: DroppedNeedle.Pairing?
    @State private var approval: Approval?
    @State private var problem: String?
    @AppStorage("tvDeviceName") private var name = ""

    var body: some View {
        if showCheck, let client {
            CheckCodeSignIn(client: client) {
                cancel()
                problem = nil
                showCheck = false
            }
        } else if editProxy, let base {
            ProxySignIn(client: base, configured: proxy != nil, apply: {
                proxy = $0
                editProxy = false
            }, cancel: { editProxy = false })
        } else {
            #if os(iOS)
            if upgrade {
                EarlierSignInForm(name: name, linked: { session in
                    upgrade = false
                    linked(session)
                }, manual: { upgrade = false })
                .onAppear { setDeviceName() }
            } else {
                ScrollView { content.frame(maxWidth: 540) }
                    .scrollDismissesKeyboard(.interactively)
                    .sheet(isPresented: $scanServer) {
                        ServerScanner(title: language[.scanServer]) { text in
                            guard let server = ServerQR.address(text) else {
                                problem = "Scan just the HTTPS address of your DroppedNeedle server."
                                return
                            }
                            proxy = nil
                            advanced = false
                            allowHTTP = false
                            address = server
                            problem = nil
                        }
                    }
                    .sheet(item: $credentials) { form in
                        switch form.id {
                        case .password:
                            if let options = method?.passwords {
                                PasswordSignIn(options: options, name: name, linked: linked)
                            }
                        case .token: TokenSignIn(client: form.client, name: name, linked: linked)
                        }
                    }
            }
            #else
            content
                .sheet(item: $credentials) { form in
                    switch form.id {
                    case .password:
                        if let options = method?.passwords {
                            PasswordSignIn(options: options, name: name, linked: linked)
                        }
                    case .token: TokenSignIn(client: form.client, name: name, linked: linked)
                    }
                }
            #endif
        }
    }

    private func setDeviceName() {
        if name.isEmpty { name = (television ? "Apple TV · " : "iOS · ") + String(UUID().uuidString.prefix(6)) }
    }

    private var content: some View {
        let layout = television ? AnyLayout(HStackLayout(spacing: 96)) : AnyLayout(VStackLayout(spacing: 16))
        return layout {
            VStack(alignment: .leading, spacing: television ? 26 : 18) {
                #if os(iOS)
                AppGlyph(name: "symbol").frame(width: 54, height: 34).foregroundStyle(colors.accent)
                    .accessibilityLabel("OtoHari")
                if step == .idle {
                    Text(language[.connectServer]).font(.largeTitle.bold()).foregroundStyle(colors.accent)
                        .padding(.top, 46)
                    Text(language[.connectInfo]).foregroundStyle(.secondary)
                }
                #else
                Text("OtoHari").font(.largeTitle.bold()).foregroundStyle(colors.accent)
                if step == .idle { Text("Connect to DroppedNeedle").font(.title2) }
                if television { Text(name).foregroundStyle(.secondary) }
                #endif
                if step != .idle {
                    if step == .confirmMethod {
                        #if os(iOS)
                        if let method { phoneSignIn(method) }
                        #else
                        if allowHTTP, let method {
                            Text(language[.signInDN]).font(.title2)
                            Text(method.address).foregroundStyle(colors.accent)
                            httpWarning
                            if let options = method.passwords {
                                let label = options.choices == [.jellyfin] ? language[.jellyfinSignIn] : language[.usePassword]
                                PairAction(label, icon: "key", primary: true) {
                                    withServer { credentials = CredentialForm(id: .password, client: $0) }
                                }.focused($remoteFocus, equals: .plex)
                            } else {
                                Text(language[.noSignInMethods]).foregroundStyle(.secondary)
                            }
                            tokenButton.focused($remoteFocus, equals: method.passwords == nil ? .plex : .token)
                        } else {
                            Text("Sign in with Plex").font(.title2)
                            Text(method?.address ?? "").foregroundStyle(colors.accent)
                            Text("Only approve sign-in if you recognize this server.").font(.callout).foregroundStyle(.secondary)
                            PairAction(language[.continuePlex], icon: "arrow.right", primary: true) { step = .waiting }
                                .focused($remoteFocus, equals: .plex)
                        }
                        #endif
                    } else if step == .browser {
                        ProgressView(language[.waitingBrowser])
                    } else if let approval {
                        if method?.usesPlex == true {
                            Text(television ? "Scan with your phone to approve DroppedNeedle at app.plex.tv."
                                           : language[.plexApproval])
                            Text(approval.address).font(.callout).foregroundStyle(.secondary)
                            Text(language[.waitingPlex]).foregroundStyle(colors.accent)
                        } else {
                            Text(television ? "On your phone, open OtoHari → Settings → General → Devices & services → Scan TV QR code. Or enter the code at" : language[.confirmBrowser])
                            Text(approval.address).font(.callout).foregroundStyle(.secondary)
                            Text(approval.code).font(.largeTitle.monospaced().bold()).foregroundStyle(colors.accent)
                            #if os(iOS)
                            Text(language[.afterApproval]).font(.callout).foregroundStyle(.secondary)
                            #endif
                        }
                    #if os(iOS)
                        if let url = URL(string: approval.qr) { Link(language[.openBrowser], destination: url).listeningSecondary() }
                    #endif
                    } else { ProgressView(language[.contactingServer]) }
                    if !television && step == .confirmMethod {
                        Button(language[.changeServer], action: cancel)
                    } else {
                        PairAction(language[.cancel], icon: "xmark", action: cancel).focused($remoteFocus, equals: .cancel)
                    }
                } else {
                    #if os(iOS)
                    Text(language[.serverAddress]).font(.headline)
                    #endif
                    TextField(language[.serverAddress], text: Binding(get: { address }, set: {
                        let value = ServerAddress.edited($0)
                        if address != value {
                            address = value
                            if !value.lowercased().hasPrefix("http://") { allowHTTP = false }
                            proxy = nil
                            problem = nil
                        }
                    }), prompt: television ? nil : Text("https://music.example.com").foregroundColor(colors.muted))
                        #if os(iOS)
                        .keyboardType(.URL)
                        .submitLabel(.done)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 52)
                        .background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                        .overlay {
                            RoundedRectangle(cornerRadius: 12)
                                .stroke(remoteFocus == .address ? colors.accent : colors.line)
                        }
                        .accessibilityLabel(language[.serverAddress])
                        #endif
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($remoteFocus, equals: .address)
                        .onSubmit {
                            if television { remoteFocus = .proceed }
                            else { withServer { _ in step = .checking } }
                        }
                    if let problem { Text(problem).foregroundStyle(.orange) }
                    localConnection
                    if television { Text("This TV stays signed in until you sign out.").foregroundStyle(.secondary) }
                    PairAction(language[.serverContinue], icon: "arrow.right", primary: true) {
                        withServer { _ in step = .checking }
                    }.focused($remoteFocus, equals: .proceed)
                    #if os(iOS)
                    PairAction(language[.scanServer], icon: "qrcode.viewfinder") { scanServer = true }
                    #endif
                    if television || client != nil {
                        let title = advanced ? language[.hideAdvanced] : (proxy == nil ? language[.advancedSettings] : language[.advancedProxy])
                        Button(title) { advanced.toggle() }
                        if advanced {
                            if !allowHTTP {
                                PairAction(proxy == nil ? language[.proxyAuth] : language[.proxyOn], icon: "lock.shield") {
                                    withServer { _ in editProxy = true }
                                }
                            }
                            if !allowHTTP && client != nil {
                                PairAction(language[.checkCodeSignIn], icon: "qrcode") { showCheck = true }
                            }
                            #if os(iOS)
                            if problem != nil {
                                tokenButton
                            }
                            #endif
                        }
                    }
                    #if os(iOS)
                    if !pendingPages.isEmpty {
                        Text("Signed out here. OtoHari will retry server sign-out while the app is open.")
                        Button("Retry server sign-out", action: retrySignOut)
                        ForEach(Array(Set(pendingPages)).sorted { $0.absoluteString < $1.absoluteString }, id: \.self) { page in
                            Link("Manage server sessions · " + String(page.absoluteString.dropLast("/profile#sessions".count)), destination: page)
                        }
                    }
                    #endif
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            #if os(tvOS)
            Group {
                if let approval, let image = linkQR(approval.qr) {
                    Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                        .accessibilityLabel("Pair this TV")
                } else if approval != nil {
                    Text("Couldn’t display the QR code. Cancel and try again.")
                } else if step == .idle, let page = pendingPages.first {
                    VStack(spacing: 20) {
                        Text("Signed out here. OtoHari will retry server sign-out while the app is open.")
                        Text(page.host ?? "").font(.caption)
                        if let qr = linkQR(page.absoluteString) {
                            Image(uiImage: qr).interpolation(.none).resizable().scaledToFit()
                                .accessibilityLabel("Manage server sessions")
                        }
                        Button("Retry server sign-out") {
                            remoteFocus = .address
                            retrySignOut()
                        }
                    }
                } else if emptyTV, let setupQR, let image = linkQR(setupQR) {
                    VStack(spacing: 16) {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .frame(maxWidth: 360, maxHeight: 360).accessibilityLabel("Set up with phone")
                        Text("On the same network, open OtoHari on your phone, then Settings → General → Devices & services → Scan TV QR code.")
                            .font(.callout).foregroundStyle(.secondary)
                    }
                } else {
                    VStack(spacing: 24) {
                        Text("Pair with your phone.\nOnly save sign-in on a trusted TV.")
                            .font(.title3).foregroundStyle(.secondary)
                        if emptyTV && ended { Button("Retry phone setup") { attempt += 1 } }
                    }
                }
            }.frame(width: 540, height: 540)
            #endif
        }
        .padding(television ? 60 : 20)
        #if os(tvOS)
        .task(id: emptyTV ? attempt : -1) {
            setupQR = nil
            ended = false
            guard emptyTV else { return }
            let generation = attempt
            do {
                let incoming = try await NearbyTV.receive { qr in
                    if emptyTV && generation == attempt && offer == nil && !ended { setupQR = qr }
                }
                guard !Task.isCancelled, emptyTV, generation == attempt else { incoming.cancel(); return }
                setupQR = nil
                offer = incoming
                confirmServer = true
            } catch { if !Task.isCancelled, generation == attempt { setupQR = nil; ended = true } }
        }
        .task(id: offer.map { ObjectIdentifier($0) }) {
            guard let incoming = offer else { return }
            do { try await Task.sleep(nanoseconds: 65_000_000_000) } catch { return }
            guard offer === incoming else { return }
            incoming.cancel()
            offer = nil
            confirmServer = false
            ended = true
        }
        .alert("Connect to this server?", isPresented: $confirmServer, presenting: offer) { incoming in
            Button(language[.serverContinue]) {
                guard offer === incoming else { return }
                address = incoming.address
                proxy = nil
                problem = nil
                step = .checking
            }
            Button(language[.cancel], role: .cancel) { incoming.cancel(); offer = nil; attempt += 1 }
        } message: { incoming in
            Text(incoming.address + "\n\nContinue only if you sent this address from your phone.")
        }
        .onChange(of: scene) { phase in
            if phase != .active {
                offer?.cancel()
                offer = nil
                confirmServer = false
                setupQR = nil
                attempt += 1
            }
        }
        .onDisappear { offer?.cancel(); offer = nil; setupQR = nil }
        .onExitCommand(perform: step == .idle ? nil : cancel)
        .onAppear { remoteFocus = client == nil ? .address : .proceed }
        .onChange(of: step) { next in
            switch next {
            case .idle: remoteFocus = client == nil ? .address : .proceed
            case .confirmMethod: remoteFocus = .plex
            default: remoteFocus = .cancel
            }
        }
        #endif
        .onAppear { setDeviceName() }
        .task(id: step) {
            do {
                switch step {
                case .checking:
                    guard let client else { throw DNError.invalidServer }
                    let choice = try await client.pairing(allowBrowser: !television)
                    guard !Task.isCancelled, step == .checking else { return }
                    #if os(tvOS)
                    if choice.usesPlex || allowHTTP { offer?.cancel(); offer = nil }
                    #endif
                    method = choice
                    step = !television || choice.usesPlex || allowHTTP ? .confirmMethod : .waiting
                case .browser:
                    #if os(iOS)
                    guard let method else { throw DNError.invalidResponse }
                    let account = try await method.browser(name: name) { url in try await PhoneBrowser.approve(url) }
                    guard !Task.isCancelled, step == .browser else { return }
                    cancel()
                    linked(account)
                    #else
                    throw DNError.unsupported
                    #endif
                case .waiting:
                    guard let method else { throw DNError.invalidResponse }
                    let account = try await method.start(name: name, canPoll: {
                        #if os(iOS)
                        UIApplication.shared.applicationState == .active
                        #else
                        true
                        #endif
                    }) { value in
                        guard !Task.isCancelled, step == .waiting else { return }
                        approval = value
                        #if os(tvOS)
                        if let pending = offer {
                            // If local delivery fails the regular DN QR is still visible.
                            Task { @MainActor in
                                try? await pending.reply(value)
                                if offer === pending { offer = nil }
                            }
                        }
                        #endif
                    }
                    guard !Task.isCancelled, step == .waiting else { return }
                    cancel()
                    linked(account)
                case .idle, .confirmMethod: break
                }
            } catch {
                guard !Task.isCancelled, step != .idle else { return }
                if step == .waiting, method?.usesPlex == false, !television {
                    approval = nil
                    if let failure = error as? DNError {
                        problem = failure.errorDescription
                    } else if let failure = error as? URLError {
                        problem = "Connection interrupted (\(failure.errorCode)). Request a new code."
                    } else {
                        problem = "Couldn’t read the sign-in response from DN. Check the server version and try again."
                    }
                    step = .confirmMethod
                    return
                }
                if case DNError.unsupported = error {
                    problem = "Code unavailable. In DN, check Sign in with a code for \(clientID) (Device session) and the HTTPS public address under Security."
                } else {
                    problem = (error as? PlexProblem)?.errorDescription ?? (error as? DNError)?.errorDescription
                        ?? "Check the server address and connection."
                }
                cancel()
            }
        }
    }

    private func withServer(_ proceed: (DroppedNeedle) -> Void) {
        guard let client else {
            if allowHTTP { problem = language[.httpLocal] }
            else if http { problem = language[.httpConsent] }
            else { problem = language[.httpsRequired] }
            remoteFocus = .address
            return
        }
        problem = nil
        proceed(client)
    }

    private func cancel() {
        #if os(tvOS)
        offer?.cancel()
        offer = nil
        confirmServer = false
        #endif
        step = .idle
        approval = nil
        method = nil
        more = false
    }

    private var httpWarning: some View {
        Text(language[.httpWarning])
            .font(.callout).foregroundStyle(.orange)
    }

    @ViewBuilder private var localConnection: some View {
        Toggle(language[.allowHttp], isOn: Binding(get: { allowHTTP }, set: { enabled in
            address = ServerAddress.switching(address, allowHTTP: enabled)
            allowHTTP = enabled
            proxy = nil
            problem = nil
        }))
        #if os(iOS)
        .toggleStyle(PhoneSwitchStyle())
        #endif
        if allowHTTP { httpWarning }
        else if http && problem == nil { Text(language[.httpPrompt]).foregroundStyle(.orange) }
    }

    private var tokenButton: some View {
        PairAction(language[.useDeviceToken], icon: "iphone") {
            withServer { credentials = CredentialForm(id: .token, client: $0) }
        }
    }

    #if os(iOS)

    @ViewBuilder private func phoneSignIn(_ choice: DroppedNeedle.Pairing) -> some View {
        Text(language[.signInDN]).font(.title2)
        Text(choice.address).foregroundStyle(colors.accent)
        if allowHTTP { httpWarning }
        if let problem { Text(problem).foregroundStyle(.orange) }
        if let primary = choice.phoneMethods.first {
            action(primary, for: choice, primary: true)
            Button(more ? language[.hideOtherSignIn] : language[.otherSignIn]) { more.toggle() }
            if more {
                ForEach(Array(choice.phoneMethods.dropFirst()), id: \.self) { option in
                    action(option, for: choice, primary: false)
                }
                tokenButton
            }
        } else {
            Text(language[.noSignInMethods]).foregroundStyle(.secondary)
            tokenButton
        }
    }

    @ViewBuilder private func action(_ option: DroppedNeedle.PhoneMethod, for choice: DroppedNeedle.Pairing,
                                     primary: Bool) -> some View {
        switch option {
        case .code:
            Text(choice.codeSupportsSSO
                 ? language[.browserSso]
                 : language[.browserHint])
                .foregroundStyle(.secondary)
            PairAction(language[.codeSignIn], icon: "qrcode", primary: primary) { problem = nil; step = .waiting }
        case .browser:
            PairAction(language[.continueBrowser], icon: "safari", primary: primary) { step = .browser }
        case .plex:
            PairAction(language[.continuePlex], icon: "arrow.right", primary: primary) {
                guard let plex = try? choice.explicitPlex() else { return }
                method = plex
                step = .waiting
            }
        case .password:
            let label = choice.passwords?.choices == [.jellyfin] ? language[.jellyfinSignIn] : language[.usePassword]
            PairAction(label, icon: "key", primary: primary) {
                withServer { credentials = CredentialForm(id: .password, client: $0) }
            }
        }
    }
    #endif
}

struct PairAction: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let icon: String
    let primary: Bool
    let action: () -> Void

    init(_ title: String, icon: String, primary: Bool = false, action: @escaping () -> Void) {
        self.title = title
        self.icon = icon
        self.primary = primary
        self.action = action
    }

    var body: some View {
        #if os(tvOS)
        Button(title, action: action)
        #else
        Button(action: action) {
            HStack(spacing: 12) {
                if !primary {
                    Image(systemName: icon).frame(width: 20).foregroundStyle(colors.accent).accessibilityHidden(true)
                }
                Text(title).font(primary ? .headline : .body).fixedSize(horizontal: false, vertical: true)
                if primary { Image(systemName: icon).accessibilityHidden(true) }
            }
            .foregroundStyle(primary ? colors.onAction : colors.text)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 48, alignment: primary ? .center : .leading)
            .background(primary ? colors.action : colors.surface, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
        #endif
    }
}

private struct CheckCodeSignIn: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let client: DroppedNeedle
    let close: () -> Void
    @State private var attempt = 0
    @State private var result: CodeSignInCheck?
    @State private var problem: String?
    @FocusState private var backFocused: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text(language[.codeStatus]).font(.title.bold()).foregroundStyle(colors.accent)
                Text(client.serverAddress).foregroundStyle(.secondary)
                if let result {
                    Text(result.phoneStatus)
                    Text(result.tvStatus)
                    Text(result.guidance(television: television)).foregroundStyle(.secondary)
                } else if let problem {
                    Text(problem).foregroundStyle(.orange)
                } else { ProgressView(language[.checkingMethods]) }
                HStack(spacing: television ? 40 : 12) {
                    PairAction(language[.back], icon: "chevron.left", action: close).focused($backFocused)
                    if result != nil || problem != nil {
                        PairAction(language[.checkAgain], icon: "arrow.clockwise") {
                            backFocused = true
                            result = nil
                            problem = nil
                            attempt += 1
                        }
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
                .padding(television ? 60 : 20)
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        .onAppear { backFocused = true }
        #endif
        .task(id: attempt) {
            do {
                let check = try await client.codeSignInCheck()
                if !Task.isCancelled { result = check }
            } catch {
                if !Task.isCancelled {
                    problem = (error as? DNError)?.errorDescription ?? language[.checkMethodsFailed]
                }
            }
        }
    }
}

func linkQR(_ value: String) -> UIImage? {
    let filter = CIFilter(name: "CIQRCodeGenerator", parameters: ["inputMessage": Data(value.utf8)])
    guard let output = filter?.outputImage else { return nil }
    let area = output.extent.insetBy(dx: -4, dy: -4)
    let image = output.composited(over: CIImage(color: CIColor.white).cropped(to: area))
    guard let cg = CIContext().createCGImage(image, from: area) else { return nil }
    return UIImage(cgImage: cg)
}
#endif
