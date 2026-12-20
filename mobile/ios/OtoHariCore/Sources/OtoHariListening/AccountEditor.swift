#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct AccountEditor: View {
    @Environment(\.listeningColors) private var colors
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
                #if os(iOS)
                HStack(spacing: 8) {
                    PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false, action: close)
                    Text(destination == .albums ? "Filter albums" : destination == .artists ? "Filter artists" :
                            destination == .favorites ? "Filter favorites" : playlist ? "DN smart playlist" : "Filter tracks")
                        .font(.title3.bold()).foregroundStyle(colors.text).lineLimit(1).accessibilityAddTraits(.isHeader)
                    Spacer(minLength: 0)
                    if !playlist {
                        Button("Apply", action: save).listeningPrimary().disabled(!rules.valid)
                    }
                }
                #else
                HStack {
                    Button("Cancel", action: close)
                    Spacer()
                    if playlist && rules.valid { Button("Preview tracks") { preview = true } }
                    if named && rules.valid { Button(playlist ? "Save to DN" : "Apply", action: save) }
                }
                #endif
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 36 : 14) {
                        if destination == .favorites { Text("Only favorite tracks").foregroundStyle(.secondary) }
                        if playlist { TextField("Playlist name", text: Binding(get: { name }, set: { update(rules, $0) })).listeningInput() }
                        choices(["Match all", "Match any"], rules.any ? 1 : 0) { index in change { $0.any = index == 1 } }
                        ForEach(Array(rules.rules.enumerated()), id: \.offset) { i, rule in
                            ruleForm(i, rule)
                        }
                        if rules.rules.count < 8 {
                            Button("Add rule") { change { $0.rules.append(destination == .favorites ? RuleField.last.rule() : RuleField.favorite.rule()) } }
                                .listeningSecondary()
                        } else { Text("DN supports up to 8 rules.").foregroundStyle(.secondary) }
                        if tracks { ordering }
                    }.padding(television ? 30 : 4)
                }
                #if os(iOS)
                if playlist {
                    Divider().background(colors.line)
                    HStack(spacing: 10) {
                        if rules.valid {
                            Button("Preview tracks") { preview = true }.frame(maxWidth: .infinity).listeningSecondary()
                        }
                        Button("Save to DN", action: save).frame(maxWidth: .infinity).listeningPrimary()
                            .disabled(!(named && rules.valid))
                    }
                }
                #endif
            }
            #if os(tvOS)
            .onExitCommand(perform: close)
            #endif
        }
    }

    private func choices(_ labels: [String], _ selected: Int?, _ select: @escaping (Int) -> Void) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 300 : 112), spacing: television ? 30 : 8)],
                  spacing: television ? 28 : 8) {
            ForEach(labels.indices, id: \.self) { index in
                let active = index == selected
                #if os(iOS)
                Button { select(index) } label: {
                    Text(labels[index]).font(.subheadline.weight(active ? .semibold : .regular))
                        .foregroundStyle(active ? colors.onAction : colors.text).lineLimit(2)
                        .frame(maxWidth: .infinity, minHeight: 40).padding(.horizontal, 8)
                        .phoneSurface(active ? colors.action : colors.surface, in: RoundedRectangle(cornerRadius: 10),
                                      role: active ? .action : .control)
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(active ? colors.action : colors.line))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                #else
                Button { select(index) } label: {
                    HStack {
                        if active { Image(systemName: "checkmark") }
                        Text(labels[index]).lineLimit(2)
                    }
                }.accessibilityAddTraits(active ? .isSelected : [])
                #endif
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
        VStack(alignment: .leading, spacing: television ? 28 : 10) {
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
            if !rule.valid { Text("Complete this rule to continue.").font(.caption).foregroundStyle(.secondary) }
            if rules.rules.count > 1 {
                Button("Remove rule", role: .destructive) { change { $0.rules.remove(at: i) } }
            }
        }
        #if os(iOS)
        .padding(14)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #endif
    }

    @ViewBuilder private func input(_ i: Int, _ rule: AccountRule) -> some View {
        switch rule.field {
        case .artist, .genre:
            let label = rule.field == .artist ? artists[rule.value] ?? names[rule.value] ?? rule.value : rule.value
            Button(label.isEmpty ? "Choose " + rule.field.rawValue : label) { picking = i }.listeningSecondary()
        case .rating:
            choices((1...5).map { "\($0) ★" }, (Int(rule.value) ?? 0) - 1) { index in
                change { $0.rules[i].value = String(index + 1) }
            }
        default:
            let plays = rule.op == "at_least" ? "Plays · 1–1,000,000" : "Plays · 0–1,000,000"
            let title = rule.field == .year ? "Year · 1800–2100" : rule.field == .last ? "Days · 1–36,500" : plays
            number(title, rule.value) { text in change { $0.rules[i].value = text } }
            if rule.op == "between" { number("Through", rule.end) { text in change { $0.rules[i].end = text } } }
            if rule.op == "not_in_last" { Text("Includes never played tracks.").font(.caption).foregroundStyle(.secondary) }
        }
    }

    @ViewBuilder private var ordering: some View {
        Text("Sort by").font(.headline)
        choices(AccountRules.sorts.map(\.label), AccountRules.sorts.firstIndex(of: rules.sort)) { i in
            change { $0.sort = AccountRules.sorts[i] }
        }
        Button(rules.descending ? "Descending" : "Ascending") { change { $0.descending.toggle() } }.listeningSecondary()
        if playlist {
            number("Track limit · 1–10,000 (optional)", rules.limit.map(String.init) ?? "") { text in
                change { $0.limit = Int(text) }
            }
        }
    }
}

private struct RulePicker: View {
    @Environment(\.listeningColors) private var colors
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
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: "Back to rules", icon: "arrow_left", raised: false, action: close)
                Text("Choose " + field.rawValue).font(.title3.bold()).foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
            #else
            Button("Back to rules", action: close)
            #endif
            TextField("Find " + field.rawValue, text: Binding(get: { term }, set: { term = $0; cursor = nil; page = nil })).listeningInput()
            if failed { Button("Retry") { retry += 1 }.listeningSecondary() }
            else if let genres {
                let matches = genres.matching(term)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 8) {
                        if matches.isEmpty { Text("No matches").foregroundStyle(.secondary) }
                        ForEach(matches) { pin in
                            let label = [pin.title, pin.detail].filter { !$0.isEmpty }.joined(separator: " · ")
                            #if os(iOS)
                            Button { choose(pin) } label: {
                                HStack {
                                    Text(label).foregroundStyle(colors.text)
                                    Spacer()
                                    AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                                }
                                .padding(.horizontal, 14).padding(.vertical, 12)
                                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
                            }.buttonStyle(.plain)
                            #else
                            Button(label) { choose(pin) }
                            #endif
                        }
                    }.padding(television ? 30 : 4)
                }
            } else if let page {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 8) {
                        if page.picks.isEmpty { Text("No matches").foregroundStyle(.secondary) }
                        ForEach(page.picks, id: \.pin.id) { item in
                            #if os(iOS)
                            Button { choose(item.pin) } label: {
                                HStack {
                                    Text(item.pin.title).foregroundStyle(colors.text)
                                    Spacer()
                                    AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                                }
                                .padding(.horizontal, 14).padding(.vertical, 12)
                                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
                            }.buttonStyle(.plain)
                            #else
                            Button(item.pin.title) { choose(item.pin) }
                            #endif
                        }
                        if let next = page.next {
                            Button("More results") { self.page = nil; cursor = next }.frame(maxWidth: .infinity).listeningSecondary()
                        }
                    }.padding(television ? 30 : 4)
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
