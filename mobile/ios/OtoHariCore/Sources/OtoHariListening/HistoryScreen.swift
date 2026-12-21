#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct HistoryBanner: View {
    @Environment(\.appLanguage) private var language
    let prompt: HistoryPrompt
    let open: () -> Void
    let dismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            switch prompt {
            case .offer:
                Text(language[.historyBring]).font(.headline)
                Text(language[.historyStartNote]).foregroundStyle(.secondary)
                #if os(tvOS)
                HStack {
                    Button(language[.historyImport], action: open)
                    Button(language[.pickNotNow], action: dismiss)
                }
                #else
                ViewThatFits(in: .horizontal) {
                    HStack { offerActions }.fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading) { offerActions }
                }
                #endif
            case .progress(let stage):
                Text(language[stage.title]).font(.headline)
                Button(language[.historyDetails], action: open)
            }
        }
    }

    #if os(iOS)
    @ViewBuilder private var offerActions: some View {
        Button(language[.historyImport], action: open).listeningSecondary()
        Button(language[.pickNotNow], action: dismiss).frame(minHeight: 44)
    }
    #endif
}

struct HistoryScreen: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let started: (ImportStage) -> Void
    let close: (Bool) -> Void
    private enum Action { case refresh, start, forget }
    @Environment(\.scenePhase) private var phase
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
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
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                    .disabled(busy == .start || busy == .forget)
                Text(language[.discoverHistory]).font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                if busy != nil { ProgressView() }
            }
            #else
            HStack {
                Button(language[.back], action: back).disabled(busy == .start || busy == .forget)
                Text(language[.discoverHistory]).font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                if busy != nil { ProgressView() }
            }
            #endif
            if showLink, let url = session.historyUploadPage {
                HStack(spacing: 60) {
                    if let image = linkQR(url.absoluteString) {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .frame(maxWidth: 540, maxHeight: 540).accessibilityLabel(language[.historyProfile])
                    }
                    VStack(alignment: .leading, spacing: 26) {
                        Text(language[.historyUpload]).font(.headline)
                        Text(language[.historyUploadHelp])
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
                Text(language[.historyScope])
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
                        Text(language[.historyWarn])
                            .font(.subheadline).foregroundStyle(colors.muted)
                        Button(language[.historyCheck]) { legacy = true; run(.refresh) }
                            .listeningPrimary()
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    Text(language[.historyWarn])
                    Button(language[.historyCheck]) { legacy = true; run(.refresh) }
                    #endif
                } else {
                    if let status { details(status) }
                    #if os(iOS)
                    Button(language[.historyRefresh]) { run(.refresh) }.listeningSecondary()
                    if status != nil {
                        upload
                        Button(role: .destructive) { confirm = .forget } label: {
                            Label(language[.historyRemove], systemImage: "trash")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 46)
                                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.red.opacity(0.4)))
                        }
                    }
                    #else
                    Button(language[.historyRefresh]) { run(.refresh) }
                    if status != nil {
                        upload
                        Button(language[.historyRemove], role: .destructive) { confirm = .forget }
                    }
                    #endif
                }
            }.disabled(busy != nil)
                .frame(maxWidth: .infinity, alignment: .leading).padding(television ? 28 : 4)
        }
        .modalDialog(confirm == .forget ? language[.historyRemoveQuestion] : language[.historyStartQuestion],
                            isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { action in
            if action == .forget {
                Button(language[.historyForget], role: .destructive) { run(.forget) }
            } else { Button(language[.historyStart]) { run(.start) } }
            Button(language[.cancel], role: .cancel) {}
        } message: { action in
            Text(action == .forget ?
                language[.historyRemoveNote] :
                language[.historyStartNote])
        }
    }

    @ViewBuilder private func details(_ current: HistoryStatus) -> some View {
        let history = current.history
        #if os(iOS)
        VStack(alignment: .leading, spacing: 10) {
            Text(language[history.state?.title ?? .historyNoImport]).font(.headline).foregroundStyle(colors.text)
            VStack(alignment: .leading, spacing: 4) {
                Text(language[.historyPlays] + " · \(history.plays)").font(.subheadline).foregroundStyle(colors.text)
                Text(language[.historyListens] + " · \(history.importedListens)").font(.subheadline).foregroundStyle(colors.text)
                if let account = history.account {
                    Text("ListenBrainz · " + account).font(.subheadline).foregroundStyle(colors.text)
                }
                if let time = history.lastSyncedAt, (1...253402300799).contains(time) {
                    Text(language[.historyChecked] + " · " + Date(timeIntervalSince1970: Double(time)).formatted())
                        .font(.caption).foregroundStyle(colors.muted)
                }
            }
            if current.canImport {
                Button(history.state == nil ? language[.historyImport] : language[.historyAgain]) { confirm = .start }
                    .listeningPrimary()
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
        Text(language[history.state?.title ?? .historyNoImport]).font(.headline)
        Text(language[.historyPlays] + " · \(history.plays)")
        Text(language[.historyListens] + " · \(history.importedListens)")
        if let account = history.account { Text("ListenBrainz · " + account) }
        if let time = history.lastSyncedAt, (1...253402300799).contains(time) {
            Text(language[.historyChecked] + " · " + Date(timeIntervalSince1970: Double(time)).formatted()).foregroundStyle(.secondary)
        }
        if current.canImport {
            Button(history.state == nil ? language[.historyImport] : language[.historyAgain]) { confirm = .start }
        }
        #endif
    }

    @ViewBuilder private var upload: some View {
        #if os(tvOS)
        if session.historyUploadPage != nil {
            Button(language[.historyUploadTV]) { showLink = true }
        }
        #else
        if let url = session.historyUploadPage {
            Link(destination: url) {
                HStack {
                    Text(language[.historyUploadPhone]).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text)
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
                if action == .start, let stage = next?.history.state { started(stage) }
                if old?.history.state?.active == true && old?.history != next?.history { changed = true }
                if next == nil { message = language[.historyUnavailable] }
                else if action == .forget { message = language[.historyRemoved] }
                else if action == .start { message = language[.historyRequested] }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is HistoryConsentRequired { status = nil; consent = true }
            catch is AnswerChanged { status = nil; message = language[.historyChanged] }
            catch {
                guard !Task.isCancelled else { return }
                status = nil
                message = action == .forget ? language[.historyRemoveFailed] :
                    language[.historyCheckFailed]
            }
        }
    }
}
#endif
