#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback
#if os(iOS)
import SafariServices

private struct TVApprovalBrowser: UIViewControllerRepresentable {
    let url: URL
    @Environment(\.dismiss) private var dismiss

    func makeCoordinator() -> Coordinator { Coordinator(dismiss) }
    func makeUIViewController(context: Context) -> SFSafariViewController {
        let browser = SFSafariViewController(url: url)
        browser.delegate = context.coordinator
        return browser
    }
    func updateUIViewController(_ browser: SFSafariViewController, context: Context) {}

    @MainActor final class Coordinator: NSObject, SFSafariViewControllerDelegate {
        private let dismiss: DismissAction
        init(_ dismiss: DismissAction) { self.dismiss = dismiss }
        func safariViewControllerDidFinish(_ controller: SFSafariViewController) { dismiss() }
    }
}
#endif

private extension LoginDevice {
    var title: String {
        label.isEmpty ? (kind == "companion" ? "Companion device" : "DN session") : label
    }
    func timestamp(_ seconds: Int64) -> String {
        Date(timeIntervalSince1970: TimeInterval(seconds)).formatted(date: .abbreviated, time: .shortened)
    }
}

struct AccountPanel<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 18 : 10, content: content)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(television ? 24 : 16)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
    }
}

struct AccountAccess: View {
    let session: DroppedNeedle.LibrarySession
    let handoff: PlayerHandoff
    let expired: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    #if os(iOS)
    @Environment(\.scenePhase) private var scene
    @State private var approval: URL?
    @State private var scanning = false
    @State private var scanned: String?
    @State private var nearby: NearbyTV?
    @State private var review: DeviceConsent?
    @State private var browser: DeviceApprovalLink?
    @State private var browserSheet: DeviceApprovalLink?
    @State private var awaitingBrowserReturn = false
    #endif
    @State private var services = false
    @State private var devices = [LoginDevice]()
    @State private var links = [LinkedService]()
    @State private var confirm: LoginDevice?
    @State private var busy = false
    @State private var message = ""
    @State private var showLink = false
    @State private var work: Task<Void, Never>?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 26 : 14) {
            #if os(iOS)
            SubpageHeader(title: "Devices & services", eyebrow: "Account", backLabel: "Back", back: back) {
                if !showLink {
                    SubpageIconButton(label: "Refresh", icon: "refresh_cw") { load() }
                        .disabled(busy)
                }
            }
            #else
            HStack {
                PageAction(label: "Back", icon: "arrow_left", action: back)
                Text("Devices & services").font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                if !showLink { PageAction(label: "Refresh", icon: "refresh_cw") { load() }.disabled(busy) }
            }
            #endif
            #if os(tvOS)
            if showLink, let url = session.servicesPage {
                HStack(spacing: 60) {
                    if let image = linkQR(url.absoluteString) {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .frame(maxWidth: 540, maxHeight: 540).accessibilityLabel("DN profile")
                    }
                    VStack(alignment: .leading, spacing: 26) {
                        Text("Connected services").font(.headline)
                        Text("Scan or open this page on your phone to manage your services.")
                        Text(url.absoluteString).font(.caption)
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
            } else { lists }
            #else
            lists
            #endif
        }
        .padding(television ? 44 : 18)
        #if os(iOS)
        .listeningSheetSurface()
        #endif
        .onAppear { load() }
        #if os(iOS)
        .task(id: session.connectedAddress) { approval = try? await session.deviceApprovalPage() }
        .sheet(isPresented: $scanning, onDismiss: checkScan) {
            ServerScanner(title: "Scan TV QR code") { scanned = $0 }
        }
        .sheet(item: $browserSheet, onDismiss: returnedFromBrowser) { link in
            TVApprovalBrowser(url: link.url).ignoresSafeArea()
        }
        .onChange(of: scene) { phase in
            if phase == .active && awaitingBrowserReturn {
                awaitingBrowserReturn = false
                returnedFromBrowser()
            }
        }
        .alert("Send server address to TV?", isPresented: Binding(
            get: { nearby != nil }, set: { if !$0 { nearby = nil } }
        ), presenting: nearby) { tv in
            Button("Send address") { sendAddress(tv) }
            Button("Cancel", role: .cancel) {}
        } message: { tv in
            Text("Share \(session.serverQRAddress ?? "") with the TV at \(tv.host). You’ll approve sign-in separately.")
        }
        .alert("Allow this device to sign in?", isPresented: Binding(
            get: { review != nil }, set: { if !$0 { review = nil } }
        ), presenting: review) { item in
            if !item.atLimit { Button("Allow") { decide(item, true) } }
            Button("Deny", role: .destructive) { decide(item, false) }
            Button("Cancel", role: .cancel) {}
        } message: { item in
            Text(consentText(item))
        }
        .alert("Review in DroppedNeedle", isPresented: Binding(
            get: { browser != nil }, set: { if !$0 { browser = nil } }
        ), presenting: browser) { link in
            Button("Open in-app browser") { openApproval(link, external: false) }
            Button("Open default browser") { openApproval(link, external: true) }
            Button("Cancel", role: .cancel) {}
        } message: { link in
            let instruction = link.code.map { "Check that \($0) matches your TV before approving." }
                ?? "Enter the code shown on your TV."
            Text(verbatim: "\(link.server)\n\(instruction)\nCheck the account before approving. Your default browser may already be signed in.")
        }
        #endif
        .onDisappear { work?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .modalDialog("Sign out this device?", isPresented: Binding(
            get: { confirm != nil }, set: { if !$0 { confirm = nil } }
        ), presenting: confirm) { target in
            Button("Sign out device", role: .destructive) { load(target) }
            Button("Cancel", role: .cancel) {}
        } message: { target in
            Text(target.title + "\nSigned in · " + target.timestamp(target.createdAt))
        }
    }

    @ViewBuilder private var lists: some View {
        #if os(iOS)
        Picker("Account access", selection: Binding(get: { services }, set: { next in
            guard !busy, services != next else { return }
            services = next
            load()
        })) {
            Text("Devices").tag(false)
            Text("Services").tag(true)
        }.pickerStyle(.segmented).disabled(busy)
        #else
        HStack(spacing: 40) {
            Button(services ? "Devices" : "✓ Devices") { if services { services = false; load() } }
            Button(services ? "✓ Services" : "Services") { if !services { services = true; load() } }
        }.disabled(busy)
        #endif
        if !message.isEmpty { Text(message).foregroundStyle(.secondary) }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 32 : 18) {
                if !services { PlayerHandoffPanel(link: handoff) }
                #if os(iOS)
                if !services, let approval, let manual = DeviceApprovalLink(session: session, page: approval) {
                    AccountPanel {
                        Text("Connect a TV").font(.headline)
                        Text("Match the code on your TV before allowing access.").font(.subheadline).foregroundStyle(.secondary)
                        Button { scanning = true } label: { Label("Scan TV QR code", systemImage: "qrcode.viewfinder") }
                            .listeningPrimary()
                        Button("Enter code in browser") { browser = manual }.listeningSecondary()
                    }.disabled(busy)
                }
                #endif
                if services, let url = session.servicesPage {
                    #if os(tvOS)
                    Button("Manage services on DN") { showLink = true }
                    #else
                    Text("Manage connections on DroppedNeedle. Changes apply across devices.")
                        .font(.subheadline).foregroundStyle(.secondary)
                    Link(destination: url) { Label("Manage services on DN", systemImage: "arrow.up.right.square") }
                    #endif
                }
                ForEach(links.indices, id: \.self) { index in
                    let link = links[index]
                    AccountPanel {
                        HStack {
                            Text(link.service).font(.headline)
                            Spacer()
                            Text(link.enabled ? "Enabled" : "Disabled").font(.subheadline)
                                .foregroundStyle(link.enabled ? colors.accent : colors.muted)
                        }
                        if !link.username.isEmpty { Text(link.username).foregroundStyle(.secondary) }
                    }
                    #if os(tvOS)
                    .focusable()
                    #endif
                }
                if !devices.isEmpty { Text("Signed-in devices").font(.headline) }
                ForEach(devices.indices, id: \.self) { index in
                    let device = devices[index]
                    AccountPanel {
                        if device.current { Text("This device").foregroundStyle(.tint) }
                        Text(device.title).font(.headline).lineLimit(3)
                        Text("Last used · " + device.timestamp(device.lastSeenAt)).foregroundStyle(.secondary)
                        Text("Expires · " + device.timestamp(device.expiresAt)).foregroundStyle(.secondary)
                        if device.canRevoke {
                            Button(role: .destructive) { confirm = device } label: {
                                Label("Sign out device", systemImage: "rectangle.portrait.and.arrow.right")
                            }.disabled(busy)
                        }
                    }
                    #if os(tvOS)
                    .focusable(!device.canRevoke)
                    #endif
                }
            }.padding(television ? 26 : 4)
        }.id(services)
    }

    private func back() {
        if showLink { showLink = false } else { dismiss() }
    }

    #if os(iOS)
    private func consentText(_ item: DeviceConsent) -> String {
        var lines = [item.code, session.serverQRAddress ?? "", item.app]
        if let name = item.name { lines.append(name) }
        lines.append("Only allow access to your account if this code matches the device in front of you.")
        if item.replaces { lines.append("This replaces an existing sign-in.") }
        if item.atLimit { lines.append("Sign out another device before approving.") }
        return lines.joined(separator: "\n")
    }

    private func checkScan() {
        guard let text = scanned else { return }
        scanned = nil
        if let tv = NearbyTV(scan: text), session.serverQRAddress != nil {
            nearby = tv
            return
        }
        consent { try await reviewCode(text) }
    }

    private func sendAddress(_ tv: NearbyTV) {
        guard let address = session.serverQRAddress, !session.offlineOnly else { return }
        consent {
            message = "Choose Continue on your TV."
            let code: String
            do { code = try await tv.send(address: address) }
            catch {
                if !Task.isCancelled { message = "Couldn’t finish setup. Check both devices are on the same network or enter the address on TV." }
                return
            }
            try Task.checkCancellation()
            try await reviewCode(code)
        }
    }

    @MainActor private func reviewCode(_ text: String) async throws {
        guard let approval, let target = DeviceApprovalLink(session: session, page: approval, scan: text) else {
            message = "Scan the TV approval QR for this DroppedNeedle server."
            return
        }
        let item = try await session.reviewDevice(text)
        try Task.checkCancellation()
        if let item { review = item } else { browser = target }
    }

    private func openApproval(_ link: DeviceApprovalLink, external: Bool) {
        guard !session.offlineOnly, link.server == session.connectedAddress else { return }
        if !external {
            browserSheet = link
            return
        }
        awaitingBrowserReturn = true
        UIApplication.shared.open(link.url, options: [:]) { opened in
            if !opened {
                awaitingBrowserReturn = false
                message = "Couldn’t open the default browser. Try the in-app browser."
            }
        }
    }

    private func returnedFromBrowser() {
        // Closing the browser says nothing about the decision. Read the current list only.
        if !services && !session.offlineOnly { load() }
    }

    private func decide(_ item: DeviceConsent, _ allow: Bool) {
        consent {
            try await session.decideDevice(item, approve: allow)
            try Task.checkCancellation()
            message = allow ? "Approved. Check the other device." : "Sign-in denied."
        }
    }

    private func consent(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        message = ""
        work = Task { @MainActor in
            defer { busy = false }
            do { try await action() }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch DNError.expired { message = "This code expired. Request a new code on the TV." }
            catch DeviceConsentError.throttled { message = "Too many attempts. Wait a moment before scanning again." }
            catch DeviceConsentError.changed { message = "The registration or device limit changed. Review your devices and scan again." }
            catch { if !Task.isCancelled { message = "Couldn’t confirm the request. Check the other device." } }
        }
    }
    #endif

    private func load(_ target: LoginDevice? = nil) {
        guard !busy else { return }
        busy = true
        devices = []
        links = []
        message = target == nil ? "Loading…" : "Signing out device…"
        work = Task { @MainActor in
            defer { busy = false }
            do {
                let unsupported = "This server doesn’t offer this list."
                if services {
                    let rows = try await session.linkedServices()
                    try Task.checkCancellation()
                    links = rows ?? []
                    message = rows == nil ? unsupported : (links.isEmpty ? "No linked services." : "")
                } else {
                    let rows: [LoginDevice]?
                    if let target { rows = try await session.revokeDevice(target) }
                    else { rows = try await session.loginDevices() }
                    try Task.checkCancellation()
                    devices = rows ?? []
                    message = rows == nil ? unsupported : (target == nil ? "" : "Device signed out.")
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {
                guard !Task.isCancelled else { return }
                message = target == nil ? "Couldn’t load the list. Try refreshing."
                                        : "Couldn’t confirm sign-out. Refresh to check."
            }
        }
    }
}
#endif
