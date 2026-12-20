#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct HistoryScreen: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let close: (Bool) -> Void
    private enum Action { case refresh, start, forget }
    @Environment(\.scenePhase) private var phase
    @Environment(\.listeningColors) private var colors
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
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                    .disabled(busy == .start || busy == .forget)
                Text("Discover history").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                if busy != nil { ProgressView() }
            }
            #else
            HStack {
                Button("Back", action: back).disabled(busy == .start || busy == .forget)
                Text("Discover history").font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                if busy != nil { ProgressView() }
            }
            #endif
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
            VStack(alignment: .leading, spacing: television ? 28 : 14) {
                Text("Your DroppedNeedle account · all devices")
                    .font(television ? .body : .subheadline)
                    .foregroundStyle(.secondary)
                if !message.isEmpty {
                    #if os(iOS)
                    Text(message).font(.subheadline).foregroundStyle(colors.accent)
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                    #else
                    Text(message)
                    #endif
                }
                if consent {
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 12) {
                        Text("This server may start a ListenBrainz import when you check history. ListenBrainz may email you about the export.")
                            .font(.subheadline).foregroundStyle(colors.muted)
                        Button("Continue and check history") { legacy = true; run(.refresh) }
                            .listeningPrimary()
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    Text("This server may start a ListenBrainz import when you check history. ListenBrainz may email you about the export.")
                    Button("Continue and check history") { legacy = true; run(.refresh) }
                    #endif
                } else {
                    if let status { details(status) }
                    #if os(iOS)
                    Button("Refresh status") { run(.refresh) }.listeningSecondary()
                    if status != nil {
                        upload
                        Button(role: .destructive) { confirm = .forget } label: {
                            Label("Forget Discover history", systemImage: "trash")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.red.opacity(0.4)))
                        }
                    }
                    #else
                    Button("Refresh status") { run(.refresh) }
                    if status != nil {
                        upload
                        Button("Forget Discover history", role: .destructive) { confirm = .forget }
                    }
                    #endif
                }
            }.disabled(busy != nil)
                .frame(maxWidth: .infinity, alignment: .leading).padding(television ? 28 : 4)
        }
        .modalDialog(confirm == .forget ? "Forget Discover history on all devices?" : "Import from ListenBrainz?",
                            isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { action in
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
        #if os(iOS)
        VStack(alignment: .leading, spacing: 10) {
            Text(history.state?.label ?? "No import yet").font(.headline).foregroundStyle(colors.text)
            VStack(alignment: .leading, spacing: 4) {
                Text("Plays in DroppedNeedle · \(history.plays)").font(.subheadline).foregroundStyle(colors.text)
                Text("Imported listens · \(history.importedListens)").font(.subheadline).foregroundStyle(colors.text)
                if let account = history.account {
                    Text("ListenBrainz · " + account).font(.subheadline).foregroundStyle(colors.text)
                }
                if let time = history.lastSyncedAt, (1...253402300799).contains(time) {
                    Text("Last checked · " + Date(timeIntervalSince1970: Double(time)).formatted())
                        .font(.caption).foregroundStyle(colors.muted)
                }
            }
            if current.canImport {
                Button(history.state == nil ? "Import listening history" : "Import again") { confirm = .start }
                    .listeningPrimary()
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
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
        #endif
    }

    @ViewBuilder private var upload: some View {
        #if os(tvOS)
        if session.historyUploadPage != nil {
            Button("Upload a ListenBrainz ZIP from your phone") { showLink = true }
        }
        #else
        if let url = session.historyUploadPage {
            Link(destination: url) {
                HStack {
                    Text("Upload a ListenBrainz ZIP on DN").font(.subheadline.weight(.semibold)).foregroundStyle(colors.text)
                    Spacer()
                    AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                }
                .padding(.horizontal, 14).padding(.vertical, 12)
                .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
            }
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
