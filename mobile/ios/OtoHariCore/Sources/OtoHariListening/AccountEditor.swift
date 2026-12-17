#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct AccountEditor: View {
    let session: DroppedNeedle.LibrarySession
    let rules: AccountRules
    let name: String
    let names: [String: String]
    let expired, close: () -> Void
    let update: (AccountRules, String) -> Void
    let save: () -> Void
    var destination: Destination? = nil
    var pickedArtist: (Pin) -> Void = { _ in }
    @State private var preview = false
    @State private var picking: Int?
    @State private var artists = [String: String]()

    private var playlist: Bool { destination == nil }
    private var tracks: Bool { playlist || destination == .tracks || destination == .favorites }
    private var fields: [RuleField] {
        RuleField.allCases.filter {
            destination == .favorites ? $0 != .favorite : tracks || [.rating, .favorite].contains($0) || (destination == .albums && ![.plays, .last].contains($0))
        }
    }
    private var named: Bool {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return !playlist || !title.isEmpty && title.utf8.count <= 200 && title.rangeOfCharacter(from: .controlCharacters) == nil
    }
    private func change(_ edit: (inout AccountRules) -> Void) {
        var next = rules
        edit(&next)
        update(next, name)
    }

    var body: some View {
        if preview {
            SmartPreview(account: rules, session: session, rules: SmartRules(), expired: expired) { preview = false }
        } else if let index = picking, rules.rules.indices.contains(index) {
            RulePicker(session: session, field: rules.rules[index].field, albums: destination == .albums, expired: expired, close: { picking = nil }) { pin in
                if rules.rules[index].field == .artist {
                    artists[pin.key] = pin.title
                    pickedArtist(pin)
                }
                change { $0.rules[index].value = pin.key }
                picking = nil
            }
        } else {
            VStack(spacing: television ? 26 : 12) {
                HStack {
                    Button("Cancel", action: close)
                    Spacer()
                    if playlist && rules.valid { Button("Preview tracks") { preview = true } }
                    #if os(iOS)
                    if !playlist {
                        Button("Apply", action: save).listeningPrimary().disabled(!rules.valid)
                    } else if named && rules.valid { Button("Save to DN", action: save) }
                    #else
                    if named && rules.valid { Button(playlist ? "Save to DN" : "Apply", action: save) }
                    #endif
                }
                #if os(iOS)
                if let destination {
                    Text(destination == .albums ? "Filter albums" : destination == .artists ? "Filter artists" :
                            destination == .favorites ? "Filter favorites" : "Filter tracks")
                        .font(.title2.bold()).foregroundStyle(.tint)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                #endif
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 36 : 18) {
                        if destination == .favorites { Text("Only favorite tracks").foregroundStyle(.secondary) }
                        if playlist { TextField("Playlist name", text: Binding(get: { name }, set: { update(rules, $0) })).listeningInput() }
                        choices(["Match all", "Match any"], rules.any ? 1 : 0) { index in change { $0.any = index == 1 } }
                        ForEach(Array(rules.rules.enumerated()), id: \.offset) { i, rule in
                            ruleForm(i, rule)
                        }
                        if rules.rules.count < 8 {
                            Button("Add rule") { change { $0.rules.append(destination == .favorites ? RuleField.last.rule() : RuleField.favorite.rule()) } }
                        } else { Text("DN supports up to 8 rules.").foregroundStyle(.secondary) }
                        if tracks { ordering }
                    }.padding(television ? 30 : 6)
                }
            }
            #if os(tvOS)
            .onExitCommand(perform: close)
            #endif
        }
    }

    private func choices(_ labels: [String], _ selected: Int?, _ select: @escaping (Int) -> Void) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 300 : 126), spacing: television ? 30 : 10)],
                  spacing: television ? 28 : 10) {
            ForEach(labels.indices, id: \.self) { index in
                Button { select(index) } label: {
                    HStack {
                        if index == selected { Image(systemName: "checkmark") }
                        Text(labels[index]).lineLimit(2)
                    }
                }.accessibilityAddTraits(index == selected ? .isSelected : [])
            }
        }
    }

    private func number(_ title: String, _ value: String, _ edit: @escaping (String) -> Void) -> some View {
        TextField(title, text: Binding(get: { value }, set: { text in
            if text.count <= 7 && text.allSatisfy({ $0 >= "0" && $0 <= "9" }) { edit(text) }
        })).listeningInput()
        #if os(iOS)
        .keyboardType(.numberPad)
        #endif
    }

    private func ruleForm(_ i: Int, _ rule: AccountRule) -> some View {
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            Text("\(i + 1) · " + rule.field.label).font(.headline).foregroundStyle(.tint)
            choices(fields.map(\.label), fields.firstIndex(of: rule.field)) { index in
                if fields[index] != rule.field { change { $0.rules[i] = fields[index].rule() } }
            }
            let ops = rule.field.operators
            choices(ops.map { $0.replacingOccurrences(of: "_", with: " ").capitalized }, ops.firstIndex(of: rule.op)) { index in
                if ops[index] != rule.op {
                    var new = rule.field.rule(ops[index])
                    if !rule.noValue && !new.noValue { new.value = rule.value }
                    change { $0.rules[i] = new }
                }
            }
            if !rule.noValue { input(i, rule) }
            if !rule.valid { Text("Complete this rule to continue.").foregroundStyle(.secondary) }
            if rules.rules.count > 1 { Button("Remove rule") { change { $0.rules.remove(at: i) } } }
        }
    }

    @ViewBuilder private func input(_ i: Int, _ rule: AccountRule) -> some View {
        switch rule.field {
        case .artist, .genre:
            let label = rule.field == .artist ? artists[rule.value] ?? names[rule.value] ?? rule.value : rule.value
            Button(label.isEmpty ? "Choose " + rule.field.rawValue : label) { picking = i }
        case .rating:
            choices((1...5).map { "\($0) ★" }, (Int(rule.value) ?? 0) - 1) { index in
                change { $0.rules[i].value = String(index + 1) }
            }
        default:
            let plays = rule.op == "at_least" ? "Plays · 1–1,000,000" : "Plays · 0–1,000,000"
            let title = rule.field == .year ? "Year · 1800–2100" : rule.field == .last ? "Days · 1–36,500" : plays
            number(title, rule.value) { text in change { $0.rules[i].value = text } }
            if rule.op == "between" { number("Through", rule.end) { text in change { $0.rules[i].end = text } } }
            if rule.op == "not_in_last" { Text("Includes never played tracks.").foregroundStyle(.secondary) }
        }
    }

    @ViewBuilder private var ordering: some View {
        Text("Sort by").font(.headline)
        choices(AccountRules.sorts.map(\.label), AccountRules.sorts.firstIndex(of: rules.sort)) { i in
            change { $0.sort = AccountRules.sorts[i] }
        }
        Button(rules.descending ? "Descending" : "Ascending") { change { $0.descending.toggle() } }
        if playlist {
            number("Track limit · 1–10,000 (optional)", rules.limit.map(String.init) ?? "") { text in
                change { $0.limit = Int(text) }
            }
        }
    }
}

private struct RulePicker: View {
    let session: DroppedNeedle.LibrarySession
    let field: RuleField
    let albums: Bool
    let expired, close: () -> Void
    let choose: (Pin) -> Void
    @State private var term = ""
    @State private var cursor: String?
    @State private var page: BrowsePage?
    @State private var genres: RuleGenres?
    @State private var retry = 0
    @State private var failed = false
    private struct Search: Equatable { let term: String; let cursor: String?; let retry: Int }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 30 : 12) {
            Button("Back to rules", action: close)
            TextField("Find " + field.rawValue, text: Binding(get: { term }, set: { term = $0; cursor = nil; page = nil })).listeningInput()
            if failed { Button("Retry") { retry += 1 } }
            else if let genres {
                let matches = genres.matching(term)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                        if matches.isEmpty { Text("No matches") }
                        ForEach(matches) { pin in
                            Button([pin.title, pin.detail].filter { !$0.isEmpty }.joined(separator: " · ")) { choose(pin) }
                        }
                    }.padding(television ? 30 : 6)
                }
            } else if let page {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                        if page.picks.isEmpty { Text("No matches") }
                        ForEach(page.picks, id: \.pin.id) { item in Button(item.pin.title) { choose(item.pin) } }
                        if let next = page.next { Button("More results") { self.page = nil; cursor = next } }
                    }.padding(television ? 30 : 6)
                }
            } else { ProgressView("Searching…") }
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        #endif
        .task(id: Search(term: field == .genre ? "" : term, cursor: cursor, retry: retry)) {
            failed = false
            do {
                if field == .genre {
                    let index = try await session.ruleGenres(albums: albums)
                    try Task.checkCancellation()
                    genres = index
                    return
                }
                if !term.isEmpty { try await Task.sleep(nanoseconds: 300_000_000) }
                let source = BrowseSource(.artists, query: term, artistScope: .all)
                let result = try await source.load(session, layout: HomeLayout(), cursor: cursor)
                try Task.checkCancellation()
                page = result
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired(); return }
                failed = true
            }
        }
    }
}
#endif
