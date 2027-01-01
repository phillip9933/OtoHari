#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct ServerDownloadList: View {
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.appLanguage) private var language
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
        .modalDialog("Confirm download change", isPresented: Binding(
            get: { decision != nil }, set: { if !$0 { decision = nil } }
        ), presenting: decision) { action in
            Button(action.label) { submit(action.send) }
            Button("Back", role: .cancel) {}
        } message: { action in Text(action.explanation) }
    }

    private var downloadHeader: some View {
        #if os(iOS)
        HStack(spacing: 10) {
            PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
            Text(group == nil ? "DN downloads" : "Album downloads")
                .font(.title3.weight(.semibold)).foregroundStyle(uiColors.text).lineLimit(1)
            Spacer()
            PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { notice = nil; query.revision += 1 }
        }
        #else
        HStack {
            Button("Back", action: close)
            Text(group == nil ? "DN downloads" : "Album downloads").font(.headline).foregroundStyle(.tint)
            Spacer()
            Button("Refresh") { notice = nil; query.revision += 1 }
        }
        #endif
    }

    #if os(iOS)
    private var heldFilesLink: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(language[.dnDownloadLocation])
                .font(.subheadline).foregroundStyle(.secondary)
            Button { held = "" } label: {
                HStack(spacing: 12) {
                    AppGlyph(name: "list_checks").frame(width: 24, height: 24).foregroundStyle(uiColors.accent)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(language[.reviewHeldFiles]).font(.headline)
                        Text(language[.heldFilesHint]).foregroundStyle(.secondary).font(.footnote)
                    }.frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
                    AppGlyph(name: "chevron_right").frame(width: 20, height: 20).foregroundStyle(.secondary)
                }.padding(14).phoneSurface(uiColors.phoneRaised, in: RoundedRectangle(cornerRadius: 14), role: .control)
            }.buttonStyle(.plain)
        }
    }
    #endif

    @ViewBuilder
    private func taskStack<Rows: View>(@ViewBuilder rows: () -> Rows) -> some View {
        #if os(iOS)
        // Pagination stays mounted even when the last task is offscreen.
        VStack(alignment: .leading, spacing: 10) {
            LazyVStack(alignment: .leading, spacing: 10, content: rows)
            if query.page > 1 || result?.hasMore == true {
                let label = language[.downloadPageNumber].replacingOccurrences(of: "{n}", with: String(query.page))
                RequestPages(label: label, previous: query.page > 1, next: result?.hasMore == true,
                             identifier: "dn-download", move: move)
            }
        }.padding(4)
        #else
        LazyVStack(alignment: .leading, spacing: 26, content: rows).padding(30)
        #endif
    }

    private var list: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            #if os(iOS)
            if group == nil {
                RequestPhoneHeader(downloads: true, close: close, switchTab: close)
            } else { downloadHeader }
            #else
            downloadHeader
            if group == nil { Button(language[.reviewHeldFiles]) { held = "" } }
            if let notice { Text(notice).font(.caption) }
            if failed { Text(language[.serverDownloadsFailed]).foregroundStyle(.secondary) }
            #endif
            BrowseScrollView {
                taskStack {
                    #if os(iOS)
                    if let notice {
                        Text(notice).font(.subheadline).foregroundStyle(uiColors.accent)
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(uiColors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                    }
                    if failed {
                        Text(language[.serverDownloadsFailed]).foregroundStyle(.secondary)
                        Button(language[.retry]) { query.revision += 1 }.listeningSecondary()
                    }
                    if group == nil { heldFilesLink }
                    #endif
                    if let result {
                        if !failed, let message = result.sourceNotice {
                            Text(message).fixedSize(horizontal: false, vertical: true).padding(.vertical, 8)
                            WebDetail(url: session.downloadSourcesPage(result), label: "Check download sources in DN")
                        }
                        if result.items.isEmpty {
                            if group != nil && query.page == 1 { Text(language[.dnAlbumDownloadsEmpty]).foregroundStyle(.secondary) }
                            else { Text(query.page == 1 ? language[.dnDownloadsEmpty] : language[.downloadPageEmpty]).foregroundStyle(.secondary) }
                        }
                        ForEach(TransferStage.allCases, id: \.self) { stage in
                            let rows = result.items.filter { $0.stage == stage }
                            if !rows.isEmpty {
                                HStack {
                                    Text(stage.rawValue).font(.headline).foregroundStyle(.tint)
                                    Spacer()
                                    Text("\(rows.count)").foregroundStyle(.secondary)
                                }.padding(.top, 6)
                                if stage == .history && result.canHideHistory && !failed {
                                    #if os(iOS)
                                    Button(result.historyAction) { confirmHistory(result) }.listeningSecondary()
                                    #else
                                    Button(result.historyAction) { confirmHistory(result) }
                                    #endif
                                }
                                ForEach(rows) { row in
                                    taskRow(row)
                                    #if os(tvOS)
                                    Divider()
                                    #endif
                                }
                            }
                        }
                    } else if !failed { ProgressView() }
                }
            }.id(query.page)
            #if os(iOS)
            .accessibilityIdentifier("dn-download-scroll")
            .refreshable {
                notice = nil
                query.revision += 1
            }
            #endif
            #if os(tvOS)
            Spacer(minLength: 0)
            if query.page > 1 || result?.hasMore == true {
                HStack {
                    if query.page > 1 { Button("Previous") { move(-1) } }
                    Text("Page \(query.page)")
                    if result?.hasMore == true { Button("Next") { move(1) } }
                }
            }
            #endif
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
        #if os(iOS)
        return VStack(alignment: .leading, spacing: 8) {
            Text(row.title).font(.headline).foregroundStyle(uiColors.text)
            if !row.detail.isEmpty { Text(row.detail).font(.subheadline).foregroundStyle(uiColors.muted) }
            Text(row.status + (row.progress.map { " · \($0)%" } ?? ""))
                .font(.caption.weight(.semibold)).foregroundStyle(uiColors.accent)
                .padding(.horizontal, 8).padding(.vertical, 3)
                .background(uiColors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 10))
            if let progress = row.progress { ProgressView(value: Double(progress), total: 100).tint(uiColors.accent) }
            if !row.files.isEmpty { Text(row.files).font(.caption).foregroundStyle(uiColors.muted) }
            if !row.reason.isEmpty { Text(row.reason).font(.subheadline).foregroundStyle(uiColors.text) }
            if let date = row.retryAt {
                Text("Retry \(date.formatted(date: .abbreviated, time: .shortened))")
                    .font(.caption).foregroundStyle(uiColors.muted)
            }
            if row.held { Button(language[.reviewHeldFiles]) { held = row.id }.listeningSecondary() }
            if let review {
                Button(manual == nil ? "Review matches" : "Review manual search") { reviewing = (row, review) }
                    .listeningPrimary()
            }
            if !actions.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(actions, id: \.self) { action in
                        Button(action.rawValue) { confirm(row, action) }.listeningSecondary().frame(minHeight: 44)
                    }
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
        #else
        return VStack(alignment: .leading, spacing: 8) {
            Text(row.title).font(.headline)
            Text(row.detail).foregroundStyle(.secondary)
            Text(row.status + (row.progress.map { " · \($0)%" } ?? "")).foregroundStyle(.tint)
            if let progress = row.progress { ProgressView(value: Double(progress), total: 100) }
            if !row.files.isEmpty { Text(row.files).foregroundStyle(.secondary) }
            if !row.reason.isEmpty { Text(row.reason) }
            if let date = row.retryAt { Text("Retry \(date.formatted(date: .abbreviated, time: .shortened))").foregroundStyle(.secondary) }
            if row.held { Button(language[.reviewHeldFiles]) { held = row.id } }
            if let review {
                Button(manual == nil ? "Review matches" : "Review manual search") { reviewing = (row, review) }
            }
            if !actions.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: television ? 24 : 12) {
                        ForEach(actions, id: \.self) { action in
                            Button(action.rawValue) { confirm(row, action) }
                        }
                    }.padding(22)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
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
