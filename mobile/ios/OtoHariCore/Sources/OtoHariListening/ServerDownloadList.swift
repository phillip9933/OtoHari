#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct ServerDownloadList: View {
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.scenePhase) private var scene
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @State private var held: String?
    let expired: () -> Void
    var group: String? = nil
    let close: () -> Void

    private struct Query: Equatable {
        var page = 1
        var revision = 0
    }

    @State private var query = Query()
    @State private var result: TransferPage?
    @State private var failed = false
    @State private var notice: String?
    @State private var decision: RequestDecision?
    @State private var sending: Task<Void, Never>?
    @State private var searches = [String: TransferReview]()
    @State private var reviewing: (ServerDownload, TransferReview)?
    @FocusState private var focused: String?

    var body: some View {
        VStack {
            if let id = held {
                HeldReviewScreen(session: session, player: player, taskID: id.isEmpty ? nil : id, expired: expired) {
                    held = nil
                    query.revision += 1
                }
            } else if sending != nil { ProgressView("Updating DN downloads…") }
            else if let (row, review) = reviewing {
                MatchReview(session: session, title: row.title, load: { try await session.releaseReview(review) },
                            expired: expired, close: { reviewing = nil }, confirm: { decision = $0 }, submit: submit)
            } else { list }
        }
        .onDisappear { sending?.cancel() }
        .confirmationDialog("Confirm download change", isPresented: Binding(
            get: { decision != nil }, set: { if !$0 { decision = nil } }
        ), titleVisibility: .visible, presenting: decision) { action in
            Button(action.label) { submit(action.send) }
            Button("Back", role: .cancel) {}
        } message: { action in Text(action.explanation) }
    }

    private var downloadHeader: some View {
        HStack {
            Button("Back", action: close)
            Text(group == nil ? "DN downloads" : "Album downloads").font(.headline).foregroundStyle(.tint)
            Spacer()
            Button("Refresh") { notice = nil; query.revision += 1 }
        }
    }

    #if os(iOS)
    private var heldFilesLink: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("These downloads go to your DN library. Find songs saved on this device in Library → Downloads.")
                .font(.subheadline).foregroundStyle(.secondary)
            Button { held = "" } label: {
                HStack(spacing: 12) {
                    AppGlyph(name: "list_checks").frame(width: 24, height: 24).foregroundStyle(uiColors.accent)
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Review held files").font(.headline)
                        Text("Check files DN couldn’t import automatically.").foregroundStyle(.secondary).font(.footnote)
                    }.frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
                    AppGlyph(name: "chevron_right").frame(width: 20, height: 20).foregroundStyle(.secondary)
                }.padding(14).phoneSurface(uiColors.phoneRaised, in: RoundedRectangle(cornerRadius: 14), role: .control)
            }.buttonStyle(.plain)
        }
    }
    #endif

    private var list: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            #if os(iOS)
            if group == nil {
                RequestPhoneHeader(downloads: true, close: close, switchTab: close)
            } else { downloadHeader }
            #else
            downloadHeader
            #endif
            #if os(tvOS)
            if group == nil { Button("Review held files") { held = "" } }
            #endif
            if let notice { Text(notice).font(.caption) }
            if failed { Text("Couldn’t refresh DN downloads. Check your connection or server version.") }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                    #if os(iOS)
                    if group == nil { heldFilesLink }
                    #endif
                    if let result {
                        if result.items.isEmpty {
                            if group != nil && query.page == 1 { Text("No DN downloads for this album.") }
                            else { Text(query.page == 1 ? "No DN downloads yet." : "No downloads on this page.") }
                        }
                        ForEach(TransferStage.allCases, id: \.self) { stage in
                            let rows = result.items.filter { $0.stage == stage }
                            if !rows.isEmpty {
                                HStack {
                                    Text(stage.rawValue).font(.headline).foregroundStyle(.tint)
                                    Spacer()
                                    Text("\(rows.count)").foregroundStyle(.secondary)
                                }.padding(.vertical, 6)
                                if stage == .history && result.canHideHistory && !failed {
                                    Button(result.historyAction) { confirmHistory(result) }
                                }
                                ForEach(rows) { row in
                                    taskRow(row)
                                    Divider()
                                }
                            }
                        }
                    } else if !failed { ProgressView() }
                }.padding(television ? 30 : 6)
            }.id(query.page)
            #if os(iOS)
            .refreshable {
                notice = nil
                query.revision += 1
            }
            #endif
            Spacer(minLength: 0)
            if query.page > 1 || result?.hasMore == true {
                HStack {
                    if query.page > 1 { Button("Previous") { move(-1) } }
                    Text("Page \(query.page)")
                    if result?.hasMore == true { Button("Next") { move(1) } }
                }
            }
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        #endif
        .task(id: scene == .active && decision == nil ? query : nil) { [query] in
            guard scene == .active, decision == nil else { return }
            failed = false
            do {
                while !Task.isCancelled {
                    let response = try await session.serverDownloads(page: query.page, group: group)
                    try Task.checkCancellation()
                    result = response
                    guard response.items.contains(where: \.active) else { return }
                    try await Task.sleep(nanoseconds: 20_000_000_000)
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func taskRow(_ row: ServerDownload) -> some View {
        let manual = searches[row.id].flatMap { $0.belongs(to: row) ? $0 : nil }
        let review = row.review ?? manual
        let actions = row.actions.filter { !$0.isSearch || manual == nil }
        return VStack(alignment: .leading, spacing: 8) {
            Text(row.title).font(.headline)
            Text(row.detail).foregroundStyle(.secondary)
            Text(row.status + (row.progress.map { " · \($0)%" } ?? "")).foregroundStyle(.tint)
            if let progress = row.progress { ProgressView(value: Double(progress), total: 100) }
            if !row.files.isEmpty { Text(row.files).foregroundStyle(.secondary) }
            if !row.reason.isEmpty { Text(row.reason) }
            if let date = row.retryAt { Text("Retry \(date.formatted(date: .abbreviated, time: .shortened))").foregroundStyle(.secondary) }
            if row.held { Button("Review held files") { held = row.id } }
            if let review {
                Button(manual == nil ? "Review matches" : "Review manual search") { reviewing = (row, review) }
            }
            if !actions.isEmpty {
                #if os(iOS)
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(actions, id: \.self) { action in
                        Button(action.rawValue) { confirm(row, action) }.listeningSecondary().frame(minHeight: 44)
                    }
                }
                #else
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: television ? 24 : 12) {
                        ForEach(actions, id: \.self) { action in
                            Button(action.rawValue) { confirm(row, action) }
                        }
                    }.padding(22)
                }
                #endif
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        #if os(tvOS)
        .padding(16)
        .background(focused == row.id ? uiColors.accent.opacity(0.15) : Color.clear)
        .focusable(!row.held && review == nil && actions.isEmpty)
        .focused($focused, equals: row.id)
        #endif
    }

    private func confirm(_ row: ServerDownload, _ action: TransferAction) {
        decision = RequestDecision(label: action.rawValue, explanation: row.title + "\n" + row.detail + "\n\n" + action.effect) {
            let outcome = try await session.changeTransfer(row, action: action)
            try Task.checkCancellation()
            notice = outcome.message
            if let review = outcome.review {
                searches[row.id] = review
                reviewing = (row, review)
            }
        }
    }

    private func move(_ delta: Int) {
        result = nil
        notice = nil
        query.page += delta
    }

    private func confirmHistory(_ page: TransferPage) {
        decision = RequestDecision(label: page.historyAction + " " + page.historyScope, explanation: page.historyPrompt) {
            let count = try await session.hideDownloadHistory(page)
            notice = count == 1 ? "1 download hidden." : "\(count) downloads hidden."
            query.page = 1
            result = nil
        }
    }

    private func submit(_ send: @escaping () async throws -> Void) {
        guard sending == nil else { return }
        decision = nil
        let prior = reviewing
        reviewing = nil
        sending = Task { @MainActor in
            defer { sending = nil }
            do {
                try await send()
                if let prior {
                    searches[prior.0.id] = nil
                    notice = "Search updated."
                }
            } catch DNError.signedOut { expired(); return }
            catch is AlbumDismissalUnavailable { notice = "DN didn’t confirm album-only dismissal. Nothing was hidden." }
            catch is RequestChanged { notice = "Download changed. Check the latest status before trying again." }
            catch { notice = "Couldn’t confirm the change. Check DroppedNeedle before trying again." }
            query.revision += 1
        }
    }
}
#endif
