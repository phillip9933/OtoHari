#if os(iOS)
import SwiftUI
import OtoHariCore

enum AdminPage: String, Identifiable, CaseIterable {
    case diagnostics = "Server diagnostics"
    case scans = "Library health and scans"
    case releases = "Release types"
    case editions = "Edition preferences"

    var id: String { rawValue }
    var icon: String {
        switch self {
        case .diagnostics: return "chart_no_axes_combined"
        case .scans: return "library_big"
        case .releases: return "eighth_note"
        case .editions: return "disc_3"
        }
    }
    var keywords: String {
        switch self {
        case .diagnostics: return "work queues jobs provider calls rate limits"
        case .scans: return "scan refresh files スキャン"
        case .releases: return "visibility album single compilation primary secondary"
        case .editions: return "release status date country formats deluxe avoid 版 優先"
        }
    }
}

@MainActor
struct AdminScreen: View {
    let session: DroppedNeedle.LibrarySession
    let page: AdminPage
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scene
    @Environment(\.listeningColors) private var colors
    @State private var scans: LibraryScans?
    @State private var data: ServerDiagnostics?
    @State private var loading = true
    @State private var failed = false
    @State private var refresh = 0
    @State private var notice: String?
    @State private var confirming = false
    @State private var work: Task<Void, Never>?
    private var busy: Bool { loading || work != nil }
    private var polling: Bool { scene == .active && !busy && !confirming && scans?.busy == true }

    @ViewBuilder
    private func adminCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10, content: content)
            .padding(15)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line.opacity(0.5), lineWidth: 1))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            SubpageHeader(title: page.rawValue, eyebrow: "Server", backLabel: "Close",
                          backDisabled: work != nil, back: { if work == nil { dismiss() } })
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let notice {
                        adminCard {
                            HStack(spacing: 10) {
                                AppGlyph(name: "info")
                                    .frame(width: 18, height: 18)
                                    .foregroundStyle(colors.accent)
                                Text(notice)
                                    .font(.subheadline)
                                    .foregroundStyle(colors.text)
                            }
                        }
                    }
                    if failed {
                        adminCard {
                            Text("Couldn’t load server information. Check your connection and administrator access, then refresh.")
                                .font(.subheadline)
                                .foregroundStyle(colors.muted)
                        }
                    }
                    HStack(spacing: 12) {
                        Button(page == .scans ? "Refresh scans" : "Refresh statistics") {
                            notice = nil
                            reload()
                        }
                        .listeningSecondary()
                        .disabled(busy)
                        if busy { ProgressView() }
                        Spacer(minLength: 0)
                    }
                    if let scans { library(scans) }
                    if let data { DiagnosticDetails(data: data) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 24)
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .listeningSheetSurface()
        .interactiveDismissDisabled(work != nil)
        .onDisappear { work?.cancel() }
        .task(id: refresh) { await load() }
        .task(id: polling) {
            guard polling else { return }
            do { try await Task.sleep(nanoseconds: 15_000_000_000) } catch { return }
            if polling && !Task.isCancelled { reload() }
        }
    }

    @ViewBuilder private func library(_ state: LibraryScans) -> some View {
        let stats = state.stats
        Text("Library scans")
            .font(.headline)
            .foregroundStyle(colors.heading)
            .accessibilityAddTraits(.isHeader)
        adminCard {
            Text("\(stats.totalArtists) artists · \(stats.totalAlbums) albums · \(stats.totalTracks) songs")
                .font(.subheadline.weight(.medium))
                .foregroundStyle(colors.text)
            Divider().overlay(colors.line.opacity(0.45))
            if let run = state.active {
                LabeledContent("Current scan", value: display(run.kind) + " · " + display(run.state))
            } else {
                Text("No scan running.")
                    .font(.subheadline)
                    .foregroundStyle(colors.text)
            }
            if let run = state.queued {
                LabeledContent("Next scan", value: display(run.kind) + " · Queued")
            }
            if !state.enabled {
                Text("The library is disabled on this server.")
                    .font(.footnote)
                    .foregroundStyle(colors.muted)
            } else if !state.canScan {
                Text("DN didn’t provide a library settings revision. Refresh before scanning.")
                    .font(.footnote)
                    .foregroundStyle(colors.muted)
            }
            Button("Scan for changes") { confirming = true }
                .listeningPrimary()
                .disabled(busy || !state.canScan)
                .alert("Scan the library?", isPresented: $confirming) {
                    Button("Start scan") { submit(state) }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("DN will check all configured library folders for new and changed files. This affects everyone on the server.")
                }
        }
        Text("Recent scans")
            .font(.headline)
            .foregroundStyle(colors.heading)
            .accessibilityAddTraits(.isHeader)
        adminCard {
            if state.recent.isEmpty {
                Text("No recent scans.")
                    .font(.subheadline)
                    .foregroundStyle(colors.muted)
            }
            ForEach(state.recent.indices, id: \.self) { index in
                if index > 0 { Divider().overlay(colors.line.opacity(0.45)) }
                let run = state.recent[index]
                VStack(alignment: .leading, spacing: 2) {
                    Text(display(run.kind) + " · " + display(run.state))
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(colors.text)
                    Text(Date(timeIntervalSince1970: Double(run.queuedAt)).formatted())
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                }
            }
        }
    }

    private func reload() { loading = true; refresh += 1 }

    private func load() async {
        do {
            if page == .scans {
                let value = try await session.libraryScans()
                guard !Task.isCancelled else { return }
                scans = value
            } else {
                let value = try await session.serverDiagnostics()
                guard !Task.isCancelled else { return }
                data = value
            }
            failed = false
        } catch {
            guard !Task.isCancelled else { return }
            scans = nil
            data = nil
            failed = true
        }
        loading = false
    }

    private func submit(_ reviewed: LibraryScans) {
        guard !busy else { return }
        notice = nil
        work = Task {
            defer { work = nil }
            do {
                let result = try await session.startLibraryScan(reviewed)
                guard !Task.isCancelled else { return }
                notice = result.message
            } catch {
                guard !Task.isCancelled else { return }
                notice = "DN didn’t confirm the scan. Check the status before trying again."
            }
            reload()
        }
    }
}

private func display(_ value: String) -> String {
    value.prefix(1).uppercased() + value.dropFirst().replacingOccurrences(of: "_", with: " ")
}

private struct DiagnosticDetails: View {
    @Environment(\.listeningColors) private var colors
    let data: ServerDiagnostics

    @ViewBuilder
    private func sectionCard<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        Text(title)
            .font(.headline)
            .foregroundStyle(colors.heading)
            .accessibilityAddTraits(.isHeader)
        VStack(alignment: .leading, spacing: 10, content: content)
            .padding(15)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line.opacity(0.5), lineWidth: 1))
    }

    var body: some View {
        sectionCard("Work queues") {
            if data.queues.isEmpty {
                Text("No queued, running or failed jobs.").font(.subheadline).foregroundStyle(colors.muted)
            }
            ForEach(data.queues.indices, id: \.self) { index in
                if index > 0 { Divider().overlay(colors.line.opacity(0.45)) }
                let row = data.queues[index]
                item(row.kind, "\(row.queued) queued · \(row.running) running · \(row.failed) failed")
            }
        }
        sectionCard("Background jobs") {
            if data.jobs.isEmpty {
                Text("No background jobs reported.").font(.subheadline).foregroundStyle(colors.muted)
            }
            ForEach(data.jobs.indices, id: \.self) { index in
                if index > 0 { Divider().overlay(colors.line.opacity(0.45)) }
                let job = data.jobs[index]
                let heartbeat = job.lastHeartbeatAt.map { Date(timeIntervalSince1970: Double($0) / 1000).formatted() }
                item(job.name, [display(job.state), heartbeat, job.lastError].compactMap { $0 }.joined(separator: " · "))
            }
        }
        sectionCard("Provider calls") {
            if data.calls.isEmpty {
                Text("No provider calls recorded.").font(.subheadline).foregroundStyle(colors.muted)
            }
            ForEach(data.calls.indices, id: \.self) { index in
                if index > 0 { Divider().overlay(colors.line.opacity(0.45)) }
                let row = data.calls[index]
                item(row.source, "\(display(row.priority)) · \(display(row.outcome))\n\(row.calls.formatted()) calls · \(row.callsLastMinute.formatted()) in the last minute")
            }
        }
        sectionCard("Rate limits") {
            if data.limiters.isEmpty {
                Text("No rate limits reported.").font(.subheadline).foregroundStyle(colors.muted)
            }
            ForEach(data.limiters.indices, id: \.self) { index in
                if index > 0 { Divider().overlay(colors.line.opacity(0.45)) }
                let row = data.limiters[index]
                item(row.source, "\(row.remaining) of \(row.burst) tokens available · \(row.perSecond.formatted()) per second")
            }
        }
    }

    private func item(_ title: String, _ details: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.headline).foregroundStyle(colors.text)
            Text(details).font(.subheadline).foregroundStyle(colors.muted)
        }
    }
}
#endif
