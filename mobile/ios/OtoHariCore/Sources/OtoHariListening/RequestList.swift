#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct RequestDecision {
    let label: String
    let explanation: String
    let send: () async throws -> Void
}

#if os(iOS)
// Keep the full artwork tappable while showing only a small headphone badge.
private struct RequestPreviewStyle: ButtonStyle {
    @Environment(\.listeningColors) private var colors

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: 44, height: 44)
            .background(Circle().fill(colors.raised).frame(width: 30, height: 30))
            .frame(width: 56, height: 56, alignment: .bottomTrailing)
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

struct RequestPhoneHeader: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.dynamicTypeSize) private var typeSize
    let downloads: Bool
    let close: () -> Void
    let switchTab: () -> Void

    var body: some View {
        Group {
            if heightClass == .compact {
                HStack(spacing: 4) {
                    back
                    if !typeSize.isAccessibilitySize {
                        PhonePageTitle(language[.requests])
                    }
                    tabs
                }
            } else {
                VStack(spacing: 16) {
                    HStack(spacing: 4) {
                        back
                        PhonePageTitle(language[.requests])
                        Spacer(minLength: 0)
                    }
                    tabs
                }
            }
        }.buttonStyle(.plain)
    }

    private var back: some View {
        Button(action: close) {
            AppGlyph(name: "arrow_left").frame(width: 22, height: 22)
                .foregroundStyle(colors.text)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel(Text(language[.back]))
    }

    private var tabs: some View {
        HStack(spacing: 4) {
            tab(language[.requestActivityTab], selected: !downloads)
            tab(language[.downloads], selected: downloads)
        }
        .padding(4).phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
    }

    private func tab(_ label: String, selected: Bool) -> some View {
        Button { if !selected { switchTab() } } label: {
            Text(label).font(.subheadline.weight(.semibold))
                .lineLimit(2).minimumScaleFactor(0.85).multilineTextAlignment(.center)
                .foregroundStyle(selected ? colors.onAction : colors.text)
                .frame(maxWidth: .infinity, minHeight: 44)
                .phoneSurface(colors.action, in: RoundedRectangle(cornerRadius: 10), role: .action, visible: selected)
                .contentShape(Rectangle())
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Phone pagers travel with the rows, so a short window always has room for content.
struct RequestPages: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let label: String
    let previous: Bool
    let next: Bool
    let identifier: String
    let move: (Int) -> Void

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack { controls }
            VStack(spacing: 8) { controls }.frame(maxWidth: .infinity)
        }
        .listeningSecondary()
        .frame(maxWidth: .infinity, minHeight: 44)
        .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder private var controls: some View {
        Button(language[.previous]) { move(-1) }
            .disabled(!previous).accessibilityIdentifier(identifier + "-previous")
        Spacer(minLength: 0)
        Text(label).font(.subheadline).foregroundStyle(colors.muted).monospacedDigit()
        Spacer(minLength: 0)
        Button(language[.next]) { move(1) }
            .disabled(!next).accessibilityIdentifier(identifier + "-next")
    }
}
#endif

struct RequestList: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let expired: () -> Void
    let close: () -> Void

    private struct Query: Hashable {
        var lane = RequestLane.mine
        var page = 1
        var refresh = 0
    }
    @FocusState private var focused: Int?
    @State private var playlists = false
    @State private var wanted = false
    @State private var downloads = false
    @State private var query = Query()
    @State private var result: RequestActivity?
    @State private var failed = false
    @State private var reviewing: RequestEntry?
    @State private var decision: RequestDecision?
    @State private var sending: Task<Void, Never>?
    @State private var notice: String?
    #if os(iOS)
    private struct HistoryQuery: Hashable {
        var filter = RequestHistoryFilter()
        var page = 1
        var retry = 0
    }
    @State private var historyQuery = HistoryQuery()
    @State private var history: RequestActivity?
    @State private var historyFailed = false
    @State private var filtersOpen = false
    #endif

    var body: some View {
        VStack {
            if downloads {
                ServerDownloadList(session: session, player: player, expired: expired) {
                    downloads = false
                    change(Query(lane: query.lane, page: query.page, refresh: query.refresh + 1))
                }
            } else if sending != nil { ProgressView("Updating request…") }
            else if playlists {
                PlaylistApprovals(session: session, notice: notice, expired: expired, confirm: { decision = $0 },
                                  close: { playlists = false; notice = nil })
            }
            else if wanted {
                WantedScreen(session: session, player: player, suspended: decision != nil, notice: notice, expired: expired,
                             confirm: { decision = $0 }, close: { wanted = false; notice = nil })
            }
            else if let reviewing, let handle = reviewing.request {
                MatchReview(session: session, title: reviewing.title, load: { try await session.releaseReview(handle) }, expired: expired,
                            close: { self.reviewing = nil }, confirm: { decision = $0 }, submit: submit)
            } else { list }
        }
        .onDisappear { sending?.cancel() }
        .modalDialog("Confirm request change", isPresented: Binding(
            get: { decision != nil }, set: { if !$0 { decision = nil } }
        ), presenting: decision) { change in
            Button(change.label) { submit(change.send) }
            Button("Back", role: .cancel) {}
        } message: { change in Text(change.explanation) }
        .task(id: wanted || playlists ? nil : query) { [query] in
            guard !wanted, !playlists else { return }
            do {
                let response = try await session.requestActivity(query.lane, page: query.page)
                try Task.checkCancellation()
                failed = false
                result = response
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private var lanes: [RequestLane] {
        RequestLane.allCases.filter { $0 == .mine || $0 == .history || $0 == query.lane || result?.admin == true }
    }

    private func confirm(_ action: RequestAction, entry: RequestEntry, handle: RequestHandle) {
        decision = RequestDecision(label: action.rawValue, explanation: entry.title + "\n" + entry.detail + "\n\n" + action.effect) {
            try await session.changeRequest(handle, action: action)
        }
    }

    private func statusChip(_ entry: RequestEntry) -> some View {
        let tone = entry.state.tone
        let pair = uiColors.statusColors(tone)
        let tint: Color
        switch tone {
        case .success: tint = uiColors.accent
        case .warning: tint = .orange
        case .error: tint = .red
        case .info: tint = .blue
        case nil: tint = uiColors.muted
        }
        let icon: String
        switch entry.state {
        case .completed, .fulfilled, .imported: icon = "checkmark.circle"
        case .failed, .rejected, .awaitingReview, .awaitingApproval, .incomplete, .partial,
             .heldForReview, .noDownloadSource, .requestQuotaFull, .storageFull, .settingsUnreadable: icon = "exclamationmark.circle"
        case .processing, .downloading, .importing: icon = "arrow.down.to.line"
        case .watching: icon = "eye"
        case .searching: icon = "magnifyingglass"
        case .retrying: icon = "arrow.clockwise"
        case .cancelled, .cancelling, .stopped: icon = "minus"
        case .pending, .queued, .scheduled, .waitingToStart, .unknown: icon = "clock"
        }
        return HStack(spacing: television ? 10 : 5) {
            Image(systemName: icon).foregroundStyle(pair?.foreground ?? tint).accessibilityHidden(true)
            Text(entry.status + (entry.progress.map { " · \($0)%" } ?? ""))
                .foregroundStyle(pair?.foreground ?? uiColors.text)
        }
        .font((television ? Font.callout : .caption).weight(.semibold))
        .padding(.horizontal, television ? 16 : 8).padding(.vertical, television ? 8 : 4)
        .background(pair?.background ?? tint.opacity(0.14), in: RoundedRectangle(cornerRadius: television ? 20 : 12))
        .accessibilityElement(children: .combine)
    }

    #if os(iOS)
    private var list: some View {
        VStack(spacing: 14) {
            RequestPhoneHeader(downloads: false, close: close, switchTab: { downloads = true })
                .background {
                    RequestAlertTarget(session: session, ready: decision == nil && !session.offlineOnly, consume: true) { lane in
                        change(Query(lane: lane, refresh: query.refresh + 1))
                    }
                }
            ScrollViewReader { proxy in
                BrowseScrollView {
                    // Keep headers and pagers in the measured scroll content.
                    // Only the rows in each independent section are lazy.
                    VStack(alignment: .leading, spacing: 10) {
                        RequestAlertSwitch(session: session)
                        link("Wanted watches", icon: "eye") { wanted = true; notice = nil }
                        if query.lane != .mine {
                            link("My active", icon: "list_checks") { change(Query()) }
                        }
                        if query.lane == .approvals {
                            link("Playlist and library approvals", icon: "list_music") { playlists = true; notice = nil }
                        }
                        if let notice { Text(notice).font(.footnote).foregroundStyle(uiColors.muted) }
                        HStack {
                            Text(query.lane == .mine ? "Active" : query.lane.rawValue)
                                .font(.headline).foregroundStyle(uiColors.accent)
                                .accessibilityAddTraits(.isHeader)
                            Spacer()
                            if let result, result.pages == 1 {
                                Text(String(result.items.count)).font(.footnote.weight(.semibold)).foregroundStyle(uiColors.muted)
                            }
                        }.padding(.top, 6)
                        if failed {
                            Text(language[.requestLoadFailed]).foregroundStyle(uiColors.muted)
                            Button(language[.retry]) {
                                change(Query(lane: query.lane, page: query.page, refresh: query.refresh + 1))
                            }.listeningSecondary()
                            if query.page > 1 {
                                Button(language[.firstRequestPage]) { change(Query(lane: query.lane)) }
                            }
                        } else if let result {
                            if result.items.isEmpty {
                                Text(query.lane == .approvals ? "No individual approvals." : "No requests here.")
                                    .font(.subheadline).foregroundStyle(uiColors.muted)
                            }
                            activityRows(result, lane: query.lane)
                            if result.pages > 1 {
                                RequestPages(label: "\(result.page) / \(result.pages)", previous: result.page > 1,
                                             next: result.page < result.pages, identifier: "request-page") { delta in
                                    change(Query(lane: .history, page: result.page + delta))
                                }
                            }
                        } else { ProgressView().frame(maxWidth: .infinity) }
                        if query.lane == .mine {
                            recentHistory(proxy)
                        }
                        ForEach(lanes.filter { $0 != .mine && $0 != query.lane && (query.lane != .mine || $0 != .history) }, id: \.self) { lane in
                            link(lane.rawValue, icon: lane == .history ? "clock_arrow_left" : lane == .all ? "users_round" : "list_checks") {
                                change(Query(lane: lane))
                            }
                        }
                    }.padding(.bottom, 16)
                }
                .accessibilityIdentifier("request-activity-scroll")
                .refreshable {
                    change(Query(lane: query.lane, page: query.page, refresh: query.refresh + 1))
                    while result == nil && !failed && !Task.isCancelled {
                        try? await Task.sleep(nanoseconds: 80_000_000)
                    }
                }
                .task(id: historyQuery) { [historyQuery] in
                    guard query.lane == .mine else { return }
                    history = nil
                    historyFailed = false
                    do {
                        let response = try await session.requestActivity(.history, page: historyQuery.page, filter: historyQuery.filter)
                        try Task.checkCancellation()
                        history = response
                    } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                    catch { if !Task.isCancelled { historyFailed = true } }
                }
            }.id(query)
            .onChange(of: historyQuery.filter) { _ in historyQuery.page = 1 }
        }
    }

    @ViewBuilder private func recentHistory(_ proxy: ScrollViewProxy) -> some View {
        HStack {
            Text("History").font(.headline).foregroundStyle(uiColors.accent).accessibilityAddTraits(.isHeader)
            Spacer()
            if let history, let total = history.total ?? (history.pages == 1 ? history.items.count : nil) {
                Text(String(total)).font(.footnote.weight(.semibold)).foregroundStyle(uiColors.muted)
            }
        }.padding(.top, 6).id("history")
        link("Filter and sort history", icon: "filter", disclosure: filtersOpen) { filtersOpen.toggle() }
        if filtersOpen {
            let statusOptions = RequestHistoryStatus.allCases.filter {
                $0 != .reimportable || result?.admin == true || history?.admin == true || historyQuery.filter.status == $0
            }
            #if os(iOS)
            VStack(alignment: .leading, spacing: 6) {
                Text("History status").font(.subheadline.weight(.medium))
                PhoneSettingsChoice(
                    label: "History status",
                    options: statusOptions,
                    selection: $historyQuery.filter.status,
                    name: { $0.rawValue }
                )
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("History order").font(.subheadline.weight(.medium))
                PhoneSettingsChoice(
                    label: "History order",
                    options: RequestHistoryOrder.allCases,
                    selection: $historyQuery.filter.order,
                    name: { $0.rawValue }
                )
            }
            #else
            Picker("History status", selection: $historyQuery.filter.status) {
                ForEach(statusOptions, id: \.self) { Text($0.rawValue).tag($0) }
            }.pickerStyle(.menu).frame(maxWidth: .infinity, alignment: .leading)
            if session.libraryAccess?.admin == true {
                Picker("Requested by", selection: $historyQuery.filter.owner) {
                    ForEach(HistoryOwner.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }
            }
            Picker("History order", selection: $historyQuery.filter.order) {
                ForEach(RequestHistoryOrder.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }.pickerStyle(.menu).frame(maxWidth: .infinity, alignment: .leading)
            #endif
        } else if historyQuery.filter != RequestHistoryFilter() {
            Text([historyQuery.filter.owner == .all ? nil : historyQuery.filter.owner.rawValue,
                  historyQuery.filter.status == .any ? nil : historyQuery.filter.status.rawValue,
                  historyQuery.filter.order == .newest ? nil : historyQuery.filter.order.rawValue]
                .compactMap { $0 }.joined(separator: " · ")).font(.footnote).foregroundStyle(uiColors.muted)
        }
        if historyFailed {
            Text("Couldn’t load request history.").font(.subheadline).foregroundStyle(uiColors.muted)
            if historyQuery.page > 1 { Button("First page") { historyQuery.page = 1 } }
            else { Button("Retry history") { historyQuery.retry += 1 } }
        } else if let history {
            if history.items.isEmpty {
                Text(historyQuery.filter.status == .any ? "No request history yet." : "No requests match this status.")
                    .font(.subheadline).foregroundStyle(uiColors.muted)
            }
            activityRows(history, lane: .history)
            if history.pages > 1 {
                RequestPages(label: "\(history.page) / \(history.pages)", previous: history.page > 1,
                             next: history.page < history.pages, identifier: "request-history") { delta in
                    historyQuery.page = history.page + delta
                    proxy.scrollTo("history", anchor: .top)
                }
            }
        } else { ProgressView().frame(maxWidth: .infinity) }
    }

    private func link(_ label: String, icon: String, disclosure: Bool? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                AppGlyph(name: icon).frame(width: 19, height: 19)
                Text(label).font(.callout.weight(.semibold))
                Spacer()
                AppGlyph(name: disclosure == nil ? "chevron_right" : "chevron_down")
                    .frame(width: 16, height: 16).foregroundStyle(uiColors.muted)
                    .rotationEffect(.degrees(disclosure == true ? 180 : 0))
            }
            .padding(.horizontal, 16).frame(minHeight: 50).foregroundStyle(uiColors.text)
            .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    // History and Active both start at index 0. Some requests have no server
    // handle, so keep each slot specific to its lane and page.
    private struct ActivitySlot: Hashable {
        let lane: RequestLane
        let page, index: Int
    }

    private func activityRows(_ activity: RequestActivity, lane: RequestLane) -> some View {
        let slots = activity.items.indices.map { ActivitySlot(lane: lane, page: activity.page, index: $0) }
        return LazyVStack(alignment: .leading, spacing: 10) {
            ForEach(slots, id: \.self) { slot in
                VStack(alignment: .leading, spacing: 10) {
                    activityRow(activity.items[slot.index], historical: lane == .history)
                    Divider().overlay(uiColors.line)
                }
            }
        }
    }

    private func activityRow(_ entry: RequestEntry, historical: Bool) -> some View {
        HStack(alignment: .top, spacing: 10) {
            ZStack {
                if let group = entry.artworkGroup {
                    CollectionCover(session: session, parts: ["group:" + group], side: 56)
                        .clipShape(RoundedRectangle(cornerRadius: 12)).accessibilityHidden(true)
                } else {
                    AppGlyph(name: "disc_3").frame(width: 24, height: 24).foregroundStyle(uiColors.muted)
                        .frame(width: 56, height: 56).phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityHidden(true)
                }
                if let sample = entry.sample, !session.offlineOnly, player.downloads?.online != false, player.listeningAlong == nil {
                    MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true)
                        .buttonStyle(RequestPreviewStyle())
                }
            }.padding(.top, 4)
            VStack(alignment: .leading, spacing: 4) {
                Text(entry.title).font(.callout.weight(.semibold)).foregroundStyle(uiColors.text)
                let detail = [entry.detail, entry.kind.map { $0 == .track ? "Track" : "Album" } ?? ""]
                    .filter { !$0.isEmpty }.joined(separator: " · ")
                if !detail.isEmpty { Text(detail).font(.footnote).foregroundStyle(uiColors.muted) }
                if !entry.requester.isEmpty { Text("Requested by " + entry.requester).font(.footnote).foregroundStyle(uiColors.muted) }
                statusChip(entry)
                if let progress = entry.progress { ProgressView(value: Double(progress), total: 100) }
                if entry.request?.canReview == true {
                    Button { reviewing = entry } label: {
                        HStack(spacing: 6) {
                            AppGlyph(name: "eye").frame(width: 17, height: 17)
                            Text(language[.reviewQueue])
                        }.font(.subheadline.bold()).padding(.horizontal, 16).frame(minHeight: 44)
                            .foregroundStyle(uiColors.onAction)
                            .phoneSurface(uiColors.action, in: RoundedRectangle(cornerRadius: 12), role: .action)
                    }.buttonStyle(.plain)
                }
                if historical, let date = entry.date {
                    Text((entry.completed ? "Finished " : "Requested ") + date.formatted(date: .abbreviated, time: .omitted))
                        .font(.footnote).foregroundStyle(uiColors.muted)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let handle = entry.request, !handle.actions.isEmpty {
                Menu {
                    ForEach(handle.actions, id: \.self) { action in
                        Button { confirm(action, entry: entry, handle: handle) } label: {
                            Label(action.rawValue, systemImage: action == .searchNow ? "magnifyingglass" :
                                  action == .retry ? "arrow.clockwise" : action == .approve ? "checkmark" : "xmark")
                        }
                    }
                } label: {
                    AppGlyph(name: "ellipsis_vertical").frame(width: 19, height: 19)
                        .foregroundStyle(uiColors.muted).frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel(Text(language[.more] + " · " + entry.title))
            }
        }
    }

    #else
    private var list: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack {
                Button("Back", action: close)
                Text("Requests").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Refresh") { change(Query(lane: query.lane, page: query.page, refresh: query.refresh + 1)) }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 24) {
                    Button("DN downloads") { downloads = true }
                    Button("Wanted") { wanted = true; notice = nil }
                    ForEach(lanes, id: \.self) { lane in
                        Button(lane.rawValue) { change(Query(lane: lane)) }.tint(lane == query.lane ? uiColors.accent : .gray)
                    }
                }.padding(22)
            }
            if query.lane == .approvals {
                Button("Playlist and library approvals") { playlists = true; notice = nil }
            }
            if let notice { Text(notice).font(.caption) }
            if failed {
                Text("Couldn’t load requests. Check your connection, access or server version.")
                if query.page > 1 { Button("First page") { change(Query(lane: .history)) } }
                Spacer()
            } else if let result {
                if result.items.isEmpty { Text(query.lane == .approvals ? "No individual approvals." : "No requests here.") }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                        ForEach(result.items.indices, id: \.self) { index in
                            row(result.items[index], index: index)
                            Divider()
                        }
                    }.padding(television ? 30 : 6)
                }.id(query)
                if result.pages > 1 {
                    HStack {
                        if result.page > 1 { Button("Previous") { change(Query(lane: .history, page: result.page - 1)) } }
                        Text("\(result.page) / \(result.pages)")
                        if result.page < result.pages { Button("Next") { change(Query(lane: .history, page: result.page + 1)) } }
                    }
                }
            } else { ProgressView(); Spacer() }
        }
        .onExitCommand(perform: close)
    }

    private func row(_ entry: RequestEntry, index: Int) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(entry.title).font(.headline)
            if !entry.detail.isEmpty { Text(entry.detail).foregroundStyle(.secondary) }
            if !entry.requester.isEmpty { Text("Requested by " + entry.requester).foregroundStyle(.secondary) }
            statusChip(entry)
            if let progress = entry.progress { ProgressView(value: Double(progress), total: 100) }
            if let handle = entry.request {
                HStack(spacing: television ? 24 : 12) {
                    if handle.canReview { Button("Review") { reviewing = entry } }
                    ForEach(handle.actions, id: \.self) { action in
                        Button(action.rawValue) { confirm(action, entry: entry, handle: handle) }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .background(focused == index ? uiColors.accent.opacity(0.15) : Color.clear)
        .focusable(entry.request?.canReview != true && entry.request?.actions.isEmpty != false)
        .focused($focused, equals: index)
    }

    #endif

    private func change(_ next: Query) {
        guard query != next else { return }
        failed = false
        notice = nil
        result = nil
        query = next
    }

    private func submit(_ send: @escaping () async throws -> Void) {
        guard sending == nil else { return }
        decision = nil
        sending = Task { @MainActor in
            defer { sending = nil }
            let message: String
            do {
                try await send()
                message = "Request updated."
            } catch DNError.signedOut { expired(); return }
            catch is RequestChanged { message = "The request changed. Check the latest status before trying again." }
            catch { message = "Couldn’t confirm the change. Check DroppedNeedle before trying again." }
            guard !Task.isCancelled else { return }
            reviewing = nil
            change(Query(lane: query.lane, page: query.page, refresh: query.refresh + 1))
            notice = message
        }
    }
}

struct MatchReview: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let title: String
    let load: () async throws -> ReleaseReview
    let expired: () -> Void
    let close: () -> Void
    let confirm: (RequestDecision) -> Void
    let submit: (@escaping () async throws -> Void) -> Void
    @State private var refresh = 0
    @State private var review: ReleaseReview?
    @State private var selected: ReleaseMatch?
    @State private var failed = false
    @FocusState private var fileFocus: Int?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                Text(title).font(.title3.weight(.semibold)).foregroundStyle(uiColors.text).lineLimit(2)
                Spacer()
                if selected == nil {
                    PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) {
                        review = nil; failed = false; refresh += 1
                    }
                }
            }
            #else
            HStack {
                Button("Back", action: back)
                Text(title).font(.headline).foregroundStyle(.tint).lineLimit(2)
                Spacer()
                if selected == nil {
                    Button("Refresh") { review = nil; failed = false; refresh += 1 }
                }
            }
            #endif
            if failed { Text("Couldn’t load matches. Refresh requests to check the current status.").foregroundStyle(.secondary) }
            else if let review {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                        if let selected { detail(selected, review) }
                        else { options(review) }
                    }.padding(television ? 30 : 4)
                }.id(selected?.index)
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .task(id: refresh) {
            do {
                let job = try await load()
                try Task.checkCancellation()
                review = job
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func back() {
        if selected != nil { selected = nil } else { close() }
    }

    @ViewBuilder private func options(_ job: ReleaseReview) -> some View {
        if !job.reason.isEmpty { Text(job.reason).foregroundStyle(.secondary) }
        if job.matches.isEmpty {
            Text(["searching": "Search in progress.", "completed": "No matches found.",
                  "matched": "A download already started.", "failed": "The search failed."][job.status] ?? "Search closed.")
                .foregroundStyle(.secondary)
        }
        ForEach(job.matches, id: \.index) { match in
            #if os(iOS)
            VStack(alignment: .leading, spacing: 10) {
                info(match)
                Button("View match") { selected = match }.listeningSecondary()
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
            #else
            info(match)
            Button("View match") { selected = match }
            Divider()
            #endif
        }
        ForEach(job.choices, id: \.self) { choice in
            #if os(iOS)
            Button(choice.rawValue) {
                confirm(RequestDecision(label: choice.rawValue, explanation: title + "\n\n" + choice.effect) {
                    try await session.endSearch(job, choice: choice)
                })
            }.listeningSecondary()
            #else
            Button(choice.rawValue) {
                confirm(RequestDecision(label: choice.rawValue, explanation: title + "\n\n" + choice.effect) {
                    try await session.endSearch(job, choice: choice)
                })
            }
            #endif
        }
    }

    @ViewBuilder private func detail(_ match: ReleaseMatch, _ job: ReleaseReview) -> some View {
        #if os(iOS)
        VStack(alignment: .leading, spacing: 12) {
            info(match)
            if match.canPick {
                Button(match.warnings.isEmpty ? "Start download" : "Download anyway") {
                    submit { try await session.selectRelease(job, match: match, overrideSettings: !match.warnings.isEmpty) }
                }.listeningPrimary()
            } else {
                Text("Check this match in DroppedNeedle before downloading.")
                    .font(.subheadline).foregroundStyle(uiColors.muted)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
        if !match.files.isEmpty {
            Text("Files (\(match.files.count))").font(.headline).foregroundStyle(uiColors.accent).padding(.top, 4)
        }
        ForEach(match.files.indices, id: \.self) { index in
            Text(match.files[index])
                .font(.subheadline).foregroundStyle(uiColors.text)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(uiColors.line))
        }
        #else
        info(match)
        if match.canPick {
            Button(match.warnings.isEmpty ? "Start download" : "Download anyway") {
                submit { try await session.selectRelease(job, match: match, overrideSettings: !match.warnings.isEmpty) }
            }
        } else { Text("Check this match in DroppedNeedle before downloading.") }
        ForEach(match.files.indices, id: \.self) { index in
            Text(match.files[index])
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(10)
                .background(fileFocus == index ? uiColors.accent.opacity(0.15) : Color.clear)
                .focusable().focused($fileFocus, equals: index)
        }
        #endif
    }

    private func info(_ match: ReleaseMatch) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(match.label).foregroundStyle(.tint)
            Text(match.title).font(.headline)
            if !match.source.isEmpty { Text(match.source).foregroundStyle(.secondary) }
            if !match.summary.isEmpty { Text(match.summary).foregroundStyle(.secondary) }
            if !match.note.isEmpty { Text(match.note) }
            if !match.warnings.isEmpty { Text(match.warnings.joined(separator: "\n")).foregroundStyle(.orange) }
        }
    }
}
#endif
