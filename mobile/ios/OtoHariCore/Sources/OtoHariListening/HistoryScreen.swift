#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct HistoryScreen: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let close: (Bool) -> Void
    private enum Action { case refresh, start, forget }
    @Environment(\.scenePhase) private var phase
    @State private var status: HistoryStatus?
    @State private var confirm: Action?
    @State private var busy: Action?
    @State private var work: Task<Void, Never>?
    @State private var message = ""
    @State private var legacy = false
    @State private var consent = false
    @State private var changed = false
    @State private var showLink = false
    private var polling: Bool {
        !showLink && phase == .active && status?.history.state?.active == true && busy == nil && confirm == nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 26 : 14) {
            HStack {
                Button("Back", action: back).disabled(busy == .start || busy == .forget)
                Text("Discover history").font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                if busy != nil { ProgressView() }
            }
            if showLink, let url = session.historyUploadPage {
                HStack(spacing: 60) {
                    if let image = linkQR(url.absoluteString) {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .frame(maxWidth: 540, maxHeight: 540).accessibilityLabel("DN profile")
                    }
                    VStack(alignment: .leading, spacing: 26) {
                        Text("Upload listening history").font(.headline)
                        Text("Scan or open this page on your phone. Sign in to your DN profile to upload the ListenBrainz ZIP.")
                        Text(url.absoluteString).font(.caption).lineLimit(4)
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                historyControls
            }
        }
        .padding(television ? 44 : 18)
        .onAppear { run(.refresh) }
        .onDisappear { work?.cancel() }
        .task(id: polling) {
            guard polling else { return }
            do {
                try await Task.sleep(nanoseconds: 30_000_000_000)
                try Task.checkCancellation()
                run(.refresh)
            } catch {}
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    private var historyControls: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text("Your DroppedNeedle account · all devices").foregroundStyle(.secondary)
                if !message.isEmpty { Text(message) }
                if consent {
                    Text("This server may start a ListenBrainz import when you check history. ListenBrainz may email you about the export.")
                    Button("Continue and check history") { legacy = true; run(.refresh) }
                } else {
                    if let status { details(status) }
                    Button("Refresh status") { run(.refresh) }
                    if status != nil {
                        upload
                        Button("Forget Discover history", role: .destructive) { confirm = .forget }
                    }
                }
            }.disabled(busy != nil)
                .frame(maxWidth: .infinity, alignment: .leading).padding(television ? 28 : 4)
        }
        .confirmationDialog(confirm == .forget ? "Forget Discover history on all devices?" : "Import from ListenBrainz?",
                            isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }),
                            titleVisibility: .visible, presenting: confirm) { action in
            if action == .forget {
                Button("Forget history", role: .destructive) { run(.forget) }
            } else { Button("Start import") { run(.start) } }
            Button("Cancel", role: .cancel) {}
        } message: { action in
            Text(action == .forget ?
                "DN will remove past recommendations, play endings and imported listens. Your music, play counts and explicit feedback stay. Imports pause until you start one again." :
                "DN will request a copy of your listening history. ListenBrainz will email you when the export is ready.")
        }
    }

    @ViewBuilder private func details(_ current: HistoryStatus) -> some View {
        let history = current.history
        Text(history.state?.label ?? "No import yet").font(.headline)
        Text("Plays in DroppedNeedle · \(history.plays)")
        Text("Imported listens · \(history.importedListens)")
        if let account = history.account { Text("ListenBrainz · " + account) }
        if let time = history.lastSyncedAt, (1...253402300799).contains(time) {
            Text("Last checked · " + Date(timeIntervalSince1970: Double(time)).formatted()).foregroundStyle(.secondary)
        }
        if current.canImport {
            Button(history.state == nil ? "Import listening history" : "Import again") { confirm = .start }
        }
    }

    @ViewBuilder private var upload: some View {
        #if os(tvOS)
        if session.historyUploadPage != nil {
            Button("Upload a ListenBrainz ZIP from your phone") { showLink = true }
        }
        #else
        if let url = session.historyUploadPage {
            Link("Upload a ListenBrainz ZIP on DN", destination: url)
        }
        #endif
    }

    private func back() {
        if showLink { showLink = false }
        else if busy == nil || busy == .refresh { close(changed) }
    }

    private func run(_ action: Action) {
        guard busy == nil else { return }
        let old = status
        busy = action
        consent = false
        message = ""
        work = Task { @MainActor in
            defer { busy = nil }
            do {
                let next: HistoryStatus?
                switch action {
                case .refresh:
                    next = try await session.discoverHistory(allowLegacy: legacy)
                case .start, .forget:
                    guard let old else { return }
                    changed = true
                    if action == .start {
                        next = try await session.startHistoryImport(old, allowLegacy: legacy)
                    } else {
                        next = try await session.forgetDiscoverHistory(old, allowLegacy: legacy)
                    }
                }
                try Task.checkCancellation()
                status = next
                if old?.history.state?.active == true && old?.history != next?.history { changed = true }
                if next == nil { message = "This server doesn’t support Discover history controls." }
                else if action == .forget { message = "Discover history forgotten." }
                else if action == .start { message = "Import requested." }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is HistoryConsentRequired { status = nil; consent = true }
            catch is AnswerChanged { status = nil; message = "History or import eligibility changed. Refresh to check." }
            catch {
                guard !Task.isCancelled else { return }
                status = nil
                message = action == .forget ? "Couldn’t verify removal. Some history may remain. Refresh before trying again." :
                    "Couldn’t verify history. Refresh to check."
            }
        }
    }
}
#endif
