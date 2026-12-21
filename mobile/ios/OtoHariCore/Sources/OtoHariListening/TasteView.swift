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
    @Environment(\.listeningColors) private var colors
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
                #if os(iOS)
                Button("Exclude ListenBrainz from Discover") { if pending == nil { exclude = true } }
                    .listeningSecondary()
                #else
                Button("Exclude ListenBrainz from Discover") { if pending == nil { exclude = true } }.font(.caption)
                #endif
            }
            if !rows.isEmpty { changes(rows.statements()) }
        }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                    .disabled(writing)
                Text("Your taste").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { refresh() }
                    .disabled(pending != nil)
            }
            #else
            HStack {
                Button("Back", action: back).disabled(writing)
                Text("Your taste").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Refresh") { refresh() }.disabled(pending != nil)
            }.font(.caption)
            #endif
            if pending != nil { ProgressView() }
            if let notice {
                #if os(iOS)
                Text(notice).font(.subheadline).foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                #else
                Text(notice).font(.caption).foregroundStyle(.tint)
                #endif
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
                    Text("Choose which artists influence future Discover picks on your DroppedNeedle account.")
                        .font(television ? .body : .subheadline)
                        .foregroundStyle(television ? AnyShapeStyle(.secondary) : AnyShapeStyle(colors.muted))
                    #if os(iOS)
                    Button(language[.addDiscoverArtist]) { artistsOnly = true }
                        .listeningPrimary()
                        .disabled(pending != nil)
                    Button { artistsOnly = false } label: {
                        HStack {
                            Text(HomeShelf.told.title).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                            Spacer()
                            AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                        }
                        .padding(.horizontal, 14).padding(.vertical, 14)
                        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    }
                    .buttonStyle(.plain)
                    .disabled(pending != nil)
                    #else
                    Button(language[.addDiscoverArtist]) { artistsOnly = true }.disabled(pending != nil)
                    Button(HomeShelf.told.title) { artistsOnly = false }.disabled(pending != nil)
                    #endif
                    if pending == nil && rows == nil {
                        Text("Artist controls unavailable. Check your connection or server version.")
                            .foregroundStyle(television ? AnyShapeStyle(.primary) : AnyShapeStyle(colors.muted))
                    }
                    if taste?.updating == true { Text("DroppedNeedle is updating your taste.").foregroundStyle(.tint) }
                    if !seeds.isEmpty {
                        Text("Behind this pick").font(.headline).foregroundStyle(.tint)
                        artists(seeds)
                    }
                    if first == nil { tuningControls }
                    if let taste {
                        if taste.groups.isEmpty { Text("No listening groups yet.").foregroundStyle(.secondary) }
                        let groups = taste.ordered(first: first)
                        ForEach(groups.indices, id: \.self) { index in
                            let group = groups[index]
                            #if os(iOS)
                            HStack(spacing: 10) {
                                Text("\(group.name) · \(group.shareLabel)")
                                    .font(.headline).foregroundStyle(colors.accent)
                                Spacer()
                                if !taste.updating, let rows, !group.eligible(rows).isEmpty {
                                    Button("Tune group") { if pending == nil { groupChoice = group } }
                                        .listeningSecondary()
                                }
                            }
                            .padding(.top, 4)
                            #else
                            Text("\(group.name) · \(group.shareLabel)")
                                .font(.headline).foregroundStyle(.tint)
                            if !taste.updating, let rows, !group.eligible(rows).isEmpty {
                                Button("Tune group") { if pending == nil { groupChoice = group } }.font(.caption)
                            }
                            #endif
                            artists(group.artists)
                        }
                    } else if pending == nil {
                        Text("Taste groups unavailable. Check your connection or server version.")
                            .foregroundStyle(television ? AnyShapeStyle(.primary) : AnyShapeStyle(colors.muted))
                    }
                    if first != nil { tuningControls }
                }.padding(television ? 26 : 4)
            }
        }
        .onAppear { refresh() }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        .modalDialog(selected?.name ?? "Tune artist", isPresented: Binding(
            get: { selected != nil }, set: { if !$0 { selected = nil } }
        ), presenting: selected) { artist in
            ForEach(Influence.allCases, id: \.self) { choice in
                Button(choice.label) { refresh { try await session.tune(artist, influence: choice) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("Change this artist’s influence on your DroppedNeedle recommendations.") }
        .modalDialog("Tune " + (groupChoice?.name ?? "") + " group", isPresented: Binding(
            get: { groupChoice != nil }, set: { if !$0 { groupChoice = nil } }
        ), presenting: groupChoice) { group in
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
        #else
        .sheet(isPresented: Binding(
            get: { selected != nil || groupChoice != nil },
            set: { if !$0 { selected = nil; groupChoice = nil } }
        )) {
            if let artist = selected {
                PhoneTastePrompt(name: artist.name, members: nil, cancel: { selected = nil }) { choice in
                    selected = nil
                    refresh { try await session.tune(artist, influence: choice) }
                }
            } else if let group = groupChoice, let snapshot = rows {
                let ids = group.eligible(snapshot)
                let members = group.artists.filter { ids.contains($0.id) }.map(\.name)
                PhoneTastePrompt(name: group.name, members: members, cancel: { groupChoice = nil }) { choice in
                    groupChoice = nil
                    refresh { try await session.tune(group, influence: choice, before: snapshot) }
                }
            }
        }
        #endif
        .modalDialog("Exclude ListenBrainz?", isPresented: $exclude) {
            Button("Exclude") { refresh { try await session.excludeListenBrainz() } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Future DN recommendations will ignore this source. Your listening history stays intact.") }
        .modalDialog("Undo this preference?", isPresented: Binding(
            get: { undo != nil }, set: { if !$0 { undo = nil } }
        ), presenting: undo) { row in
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
            #if os(iOS)
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(row.grouped ? row.groupLabel ?? row.name : row.name)
                        .font(.body.weight(.semibold)).foregroundStyle(colors.text)
                    Text(row.source ? "Excluded from Discover" : (row.influence?.label ?? "Managed in DroppedNeedle")
                         + (row.grouped ? " · Group of " + String(statement.count) : ""))
                        .font(.caption).foregroundStyle(colors.muted)
                }
                Spacer(minLength: 8)
                if row.individual || row.grouped || row.source {
                    Button("Undo") { if pending == nil { undo = statement } }
                        .listeningSecondary()
                }
            }
            .padding(.horizontal, 14).padding(.vertical, 12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
            #else
            HStack {
                VStack(alignment: .leading) {
                    Text(row.grouped ? row.groupLabel ?? row.name : row.name).bold()
                    Text(row.source ? "Excluded from Discover" : (row.influence?.label ?? "Managed in DroppedNeedle")
                         + (row.grouped ? " · Group of " + String(statement.count) : ""))
                        .font(.caption).foregroundStyle(.secondary)
                }
                .focusable(!row.individual && !row.grouped && !row.source)
                Spacer()
                if row.individual || row.grouped || row.source { Button("Undo") { if pending == nil { undo = statement } }.font(.caption) }
            }
            #endif
        }
    }

    private func artists(_ list: [TasteArtist]) -> some View {
        ForEach(list, id: \.id) { artist in
            let tuning = rows?.first { $0.target.lowercased() == artist.id }
            #if os(iOS)
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(artist.name).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                    let counts = artist.listeningSummary
                    if !counts.isEmpty {
                        Text(counts).font(.caption).foregroundStyle(colors.muted)
                    }
                    if let tuning {
                        Text(tuning.influence?.label ?? "Managed in DroppedNeedle")
                            .font(.caption.weight(.medium)).foregroundStyle(colors.accent)
                    }
                }
                Spacer(minLength: 8)
                if rows != nil && tuning == nil {
                    Button("Tune") { if pending == nil { selected = artist } }
                        .listeningSecondary()
                }
            }
            .padding(.horizontal, 14).padding(.vertical, 12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
            #else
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
                .focusable(tuning != nil || rows == nil)
                Spacer()
                if rows != nil && tuning == nil { Button("Tune") { if pending == nil { selected = artist } }.font(.caption) }
            }
            #endif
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

#if os(iOS)
private struct PhoneTastePrompt: View {
    let name: String
    let members: [String]?
    let cancel: () -> Void
    let save: (Influence) -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var draft: Influence?

    private func detail(_ choice: Influence) -> String {
        switch choice {
        case .more: return "Use this music more often to find picks."
        case .less: return "Use this music less often to find picks."
        case .phase: return "Ignore plays and imported listens for picks. Your history stays intact."
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(language[.cancel], action: cancel).buttonStyle(.plain)
                Spacer()
                Button(language[.pinSave]) { if let draft { save(draft) } }
                    .listeningPrimary().disabled(draft == nil || members?.isEmpty == true)
            }.padding(.horizontal, 20).padding(.top, 14)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    Text(members == nil ? "Tune artist" : "Tune group")
                        .font(.title.bold()).accessibilityAddTraits(.isHeader)
                    Text(name).font(.headline)
                    if let members {
                        Text(members.count == 1 ? "1 artist" : "\(members.count) artists").foregroundStyle(colors.accent)
                        Text(members.joined(separator: ", "))
                        Text("Individual choices stay in place.").foregroundStyle(colors.muted)
                    }
                    Text("This affects future Discover picks on your DroppedNeedle account.").foregroundStyle(colors.muted)
                    Divider()
                    ForEach(Influence.allCases, id: \.self) { choice in
                        let active = choice == draft
                        Button { draft = choice } label: {
                            HStack(spacing: 12) {
                                Image(systemName: active ? "largecircle.fill.circle" : "circle")
                                    .foregroundStyle(active ? colors.accent : colors.muted).accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(choice.label).font(.headline).foregroundStyle(active ? colors.accent : colors.text)
                                    Text(detail(choice)).font(.subheadline).foregroundStyle(colors.muted)
                                }
                            }
                            .multilineTextAlignment(.leading)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .padding(.vertical, 8).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(20)
            }
        }
        .foregroundStyle(colors.text).background(colors.canvas.ignoresSafeArea())
        .presentationDragIndicator(.visible)
    }
}
#endif
#endif
