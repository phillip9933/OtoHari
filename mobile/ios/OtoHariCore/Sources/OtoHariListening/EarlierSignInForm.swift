#if os(iOS)
import SwiftUI
import OtoHariCore

struct EarlierSignInForm: View {
    let name: String
    let linked: (DroppedNeedle.LibrarySession) -> Void
    let manual: () -> Void
    @Environment(\.scenePhase) private var phase
    @Environment(\.listeningColors) private var colors
    private enum StateOfLogin { case checking, offline, failed }
    @State private var state = StateOfLogin.checking
    @State private var server = ""
    @State private var identity: Data?
    @State private var approved: Data?
    @State private var cancelled = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text("OtoHari").font(.largeTitle.bold()).foregroundStyle(colors.accent)
                if state == .checking {
                    if server.isEmpty { ProgressView() } else { ProgressView("Reconnecting…") }
                } else {
                    Text(state == .offline ? "Go online to reconnect to your library?"
                                            : "Couldn’t reconnect. Check your connection or sign in again.")
                    Text(verbatim: server).foregroundStyle(.secondary)
                    PairAction(state == .offline ? "Go online" : "Retry", icon: "arrow.clockwise", primary: true) {
                        if state == .offline { approved = identity }
                        state = .checking
                    }
                }
                if !server.isEmpty {
                    PairAction("Sign in another way", icon: "person.crop.circle") {
                        cancelled = true
                        manual()
                    }
                }
            }.padding(20).frame(maxWidth: 540)
        }.task(id: phase == .active && !name.isEmpty && state == .checking) {
            guard phase == .active, !name.isEmpty, state == .checking, !cancelled else { return }
            guard (try? DeviceVault.canRestoreEarlierPhone()) == true else { manual(); return }
            let prior = await Task.detached {
                try? EarlierSignIn.review(read: EarlierPhoneLogin.read)
            }.value
            guard !Task.isCancelled, !cancelled else { return }
            guard let prior else { manual(); return }
            server = prior.address
            identity = prior.offlineIdentity
            if approved != identity {
                let offline = await Task.detached { (try? EarlierPhoneLogin.offlineOnly(prior)) ?? true }.value
                guard !Task.isCancelled, !cancelled else { return }
                if offline { state = .offline; return }
            }
            do {
                let session = try await prior.confirm(name: name, read: EarlierPhoneLogin.read)
                guard !Task.isCancelled, !cancelled else { return }
                guard try DeviceVault.canRestoreEarlierPhone() else { manual(); return }
                linked(session)
            } catch { if !Task.isCancelled && !cancelled { state = .failed } }
        }
    }
}
#endif
