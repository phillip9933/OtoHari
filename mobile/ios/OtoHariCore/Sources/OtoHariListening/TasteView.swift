#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct TasteView: View {
    let session: DroppedNeedle.LibrarySession
    let seeds: [TasteArtist]
    let expired: () -> Void
    var first: String? = nil
    let close: () -> Void
    @State private var taste: DiscoverTaste?
    @State private var rows: [Tuning]?
    @State private var selected: TasteArtist?
    @State private var undo: [Tuning]?
    @State private var groupChoice: TasteGroup?
    @State private var exclude = false
    @State private var pending: Task<Void, Never>?
    @State private var writing = false
    @State private var notice: String?

    @Environment(\.appLanguage) private var language
    @State private var artistsOnly: Bool?

    var body: some View {
        if let artistsOnly {
            DiscoverChoicesScreen(session: session, initial: "", expired: expired, artistsOnly: artistsOnly) { self.artistsOnly = nil }
        } else {
            panel
        }
    }

    @ViewBuilder private var tuningControls: some View {
        if let rows {
            if !rows.contains(where: { $0.target == "listenbrainz" }) {
                Button("Exclude ListenBrainz from Discover") { if pending == nil { exclude = true } }.font(.caption)
            }
            if !rows.isEmpty { changes(rows.statements()) }
        }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button("Back", action: back).disabled(writing)
                Text("Your taste").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Refresh") { refresh() }.disabled(pending != nil)
            }.font(.caption)
            if pending != nil { ProgressView() }
            if let notice { Text(notice).font(.caption).foregroundStyle(.tint) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 30 : 16) {
                    Text("Choose which artists influence future Discover picks on your DroppedNeedle account.")
                        .foregroundStyle(.secondary)
                    Button(language[.addDiscoverArtist]) { artistsOnly = true }.disabled(pending != nil)
                    Button(HomeShelf.told.title) { artistsOnly = false }.disabled(pending != nil)
                    if pending == nil && rows == nil { Text("Artist controls unavailable. Check your connection or server version.") }
                    if taste?.updating == true { Text("DroppedNeedle is updating your taste.").foregroundStyle(.tint) }
                    if !seeds.isEmpty {
                        Text("Behind this pick").font(.headline).foregroundStyle(.tint)
                        artists(seeds)
                    }
                    if first == nil { tuningControls }
                    if let taste {
                        if taste.groups.isEmpty { Text("No listening groups yet.") }
                        let groups = taste.ordered(first: first)
                        ForEach(groups.indices, id: \.self) { index in
                            let group = groups[index]
                            Text("\(group.name) · \(group.shareLabel)")
                                .font(.headline).foregroundStyle(.tint)
                            if !taste.updating, let rows, !group.eligible(rows).isEmpty {
                                Button("Tune group") { if pending == nil { groupChoice = group } }.font(.caption)
                            }
                            artists(group.artists)
                        }
                    } else if pending == nil {
                        Text("Taste groups unavailable. Check your connection or server version.")
                    }
                    if first != nil { tuningControls }
                }.padding(television ? 26 : 4)
            }
        }
        .onAppear { refresh() }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .confirmationDialog(selected?.name ?? "Tune artist", isPresented: Binding(
            get: { selected != nil }, set: { if !$0 { selected = nil } }
        ), titleVisibility: .visible, presenting: selected) { artist in
            ForEach(Influence.allCases, id: \.self) { choice in
                Button(choice.label) { refresh { try await session.tune(artist, influence: choice) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("Change this artist’s influence on your DroppedNeedle recommendations.") }
        .confirmationDialog("Exclude ListenBrainz?", isPresented: $exclude, titleVisibility: .visible) {
            Button("Exclude") { refresh { try await session.excludeListenBrainz() } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Future DN recommendations will ignore this source. Your listening history stays intact.") }
        .confirmationDialog("Tune " + (groupChoice?.name ?? "") + " group", isPresented: Binding(
            get: { groupChoice != nil }, set: { if !$0 { groupChoice = nil } }
        ), titleVisibility: .visible, presenting: groupChoice) { group in
            ForEach(Influence.allCases, id: \.self) { choice in
                Button(choice.label) {
                    guard let snapshot = rows else { return }
                    refresh { try await session.tune(group, influence: choice, before: snapshot) }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { group in
            Text("Applies to \(group.eligible(rows ?? []).count) artists on your DN account. Individual choices stay in place.")
        }
        .confirmationDialog("Undo this preference?", isPresented: Binding(
            get: { undo != nil }, set: { if !$0 { undo = nil } }
        ), titleVisibility: .visible, presenting: undo) { row in
            Button("Undo") { refresh { try await session.undoStatement(row) } }
            Button("Cancel", role: .cancel) {}
        } message: { statement in
            if let row = statement.first {
                if row.grouped { Text("Undo the group preference for \(statement.count) artists?") }
                else if row.source { Text("Allow ListenBrainz to influence Discover again?") }
                else { Text(row.name + " · " + (row.influence?.label ?? "")) }
            }
        }
    }

    @ViewBuilder private func changes(_ values: [[Tuning]]) -> some View {
        Text("Your changes").font(.headline).foregroundStyle(.tint)
        ForEach(values.indices, id: \.self) { index in
            let statement = values[index]
            let row = statement[0]
            HStack {
                VStack(alignment: .leading) {
                    Text(row.grouped ? row.groupLabel ?? row.name : row.name).bold()
                    Text(row.source ? "Excluded from Discover" : (row.influence?.label ?? "Managed in DroppedNeedle")
                         + (row.grouped ? " · Group of " + String(statement.count) : ""))
                        .font(.caption).foregroundStyle(.secondary)
                }
                #if os(tvOS)
                .focusable(!row.individual && !row.grouped && !row.source)
                #endif
                Spacer()
                if row.individual || row.grouped || row.source { Button("Undo") { if pending == nil { undo = statement } }.font(.caption) }
            }
        }
    }

    private func artists(_ list: [TasteArtist]) -> some View {
        ForEach(list, id: \.id) { artist in
            let tuning = rows?.first { $0.target.lowercased() == artist.id }
            HStack {
                VStack(alignment: .leading) {
                    Text(artist.name).bold()
                    let counts = artist.listeningSummary
                    if !counts.isEmpty {
                        Text(counts)
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    if let tuning { Text(tuning.influence?.label ?? "Managed in DroppedNeedle").font(.caption).foregroundStyle(.tint) }
                }
                #if os(tvOS)
                .focusable(tuning != nil || rows == nil)
                #endif
                Spacer()
                if rows != nil && tuning == nil { Button("Tune") { if pending == nil { selected = artist } }.font(.caption) }
            }
        }
    }

    private func back() {
        guard !writing else { return }
        pending?.cancel()
        close()
    }

    private func refresh(_ change: (@MainActor () async throws -> Void)? = nil) {
        guard pending == nil else { return }
        writing = change != nil
        notice = nil
        pending = Task { @MainActor in
            defer { pending = nil; writing = false }
            do {
                if let change {
                    rows = nil
                    try await change()
                    notice = "Saved. Future recommendations will reflect this change."
                }
                do { rows = try await session.tunings() }
                catch DNError.signedOut { throw DNError.signedOut }
                catch { rows = nil }
                try Task.checkCancellation()
                do { taste = try await session.discoverTaste() }
                catch DNError.signedOut { throw DNError.signedOut }
                catch { taste = nil }
            } catch DNError.signedOut { expired() }
            catch is AnswerChanged { notice = "These preferences changed elsewhere. Refresh before editing." }
            catch { if !Task.isCancelled { notice = "Couldn’t confirm this change. Refresh to check." } }
        }
    }
}
#endif
