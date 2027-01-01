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

    @State private var measurements = false
    @State private var soundEnabled: Bool?
    private var checkSound: Bool { tracks && !session.offlineOnly }
    private var soundTags: Bool { checkSound && soundEnabled == true }
    private var needsSound: Bool { rules.usesSoundTags && !soundTags }
    private var needsMeasurements: Bool { rules.usesMeasurements && !measurements }
    private var canApply: Bool { rules.valid && !needsSound && !needsMeasurements }
    private var playlist: Bool { destination == nil }
    private var tracks: Bool { playlist || destination == .tracks || destination == .favorites }
    // Beta 2 introduced the library profile and extended rules together.
    private var extended: Bool { session.libraryAccess != nil || rules.extended }
    private var fields: [RuleField] {
        RuleField.allCases.filter { $0.available(destination, extendedRules: extended, soundTags: soundTags, measurements: measurements) }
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

    @State private var selected = -1
    private var editingRoot: Bool { !rules.groups.indices.contains(selected) }
    private var editing: RuleGroup {
        editingRoot ? RuleGroup(rules: rules.rules, any: rules.any) : rules.groups[selected]
    }
    private var maximum: Int { tracks && extended ? 16 : 8 }

    private func changeGroup(_ edit: (inout RuleGroup) -> Void) {
        change {
            if editingRoot {
                var root = editing
                edit(&root)
                $0.rules = root.rules
                $0.any = root.any
            } else { edit(&$0.groups[selected]) }
        }
    }

    @ViewBuilder private var groupPicker: some View {
        if !rules.groups.isEmpty {
            let labels = ["Main rules"] + rules.groups.enumerated().map { "Group " + String($0.offset + 1) + " · " + String($0.element.rules.count) }
            choices(labels, editingRoot ? 0 : selected + 1) { selected = $0 - 1 }
            if editingRoot {
                ForEach(rules.groups.indices, id: \.self) { index in
                    Text("Group " + String(index + 1) + " · " + rules.groups[index].label(names: artists.merging(names) { a, _ in a }))
                        .foregroundStyle(.secondary)
                }
            } else if rules.allRules.count > editing.rules.count {
                Button("Remove group", role: .destructive) {
                    change { $0.groups.remove(at: selected) }
                    selected = -1
                }
            }
        }
    }

    var body: some View {
        content.task(id: checkSound ? session.sessionScope : nil) {
            measurements = false
            soundEnabled = nil
            guard checkSound else { return }
            do {
                let status = try await session.soundStatus()
                guard !Task.isCancelled else { return }
                measurements = true
                soundEnabled = status.enabled
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired(); return }
                soundEnabled = false
            }
        }
    }

    @ViewBuilder private var content: some View {
        if preview {
            SmartPreview(account: rules, session: session, rules: SmartRules(), expired: expired) { preview = false }
        } else if let index = picking, editing.rules.indices.contains(index) {
            RulePicker(session: session, field: editing.rules[index].field, albums: destination == .albums, expired: expired, close: { picking = nil }) { pin in
                if editing.rules[index].field.artistID {
                    artists[pin.key] = pin.title
                    pickedArtist(pin)
                }
                changeGroup { $0.rules[index].value = pin.key }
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
                        Button("Apply", action: save).listeningPrimary().disabled(!canApply)
                    }
                }
                #else
                HStack {
                    Button("Cancel", action: close)
                    Spacer()
                    if playlist && canApply { Button("Preview tracks") { preview = true } }
                    if named && canApply { Button(playlist ? "Save to DN" : "Apply", action: save) }
                }
                #endif
                if needsMeasurements && !needsSound {
                    Text(checkSound && soundEnabled == nil ? "Checking audio measurements…" :
                        "Audio measurement rules and sorting require a connection to DN 3.6 or later.").foregroundStyle(.secondary)
                }
                if needsSound {
                    Text(checkSound && soundEnabled == nil ? "Checking sound analysis…" :
                            "Sound tags need a connection to DN with sound analysis enabled.").foregroundStyle(.secondary)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 36 : 14) {
                        if destination == .favorites { Text("Only favorite tracks").foregroundStyle(.secondary) }
                        if playlist { TextField("Playlist name", text: Binding(get: { name }, set: { update(rules, $0) })).listeningInput() }
                        groupPicker
                        if television || tracks || editing.rules.count > 1 {
                            choices(["Match all", "Match any"], editing.any ? 1 : 0) { index in changeGroup { $0.any = index == 1 } }
                        }
                        ForEach(Array(editing.rules.enumerated()), id: \.offset) { i, rule in
                            ruleForm(i, rule)
                        }
                        if rules.allRules.count < maximum {
                            Button("Add rule") { changeGroup { $0.rules.append(destination == .favorites ? RuleField.last.rule() : RuleField.favorite.rule()) } }
                                .listeningSecondary()
                            if tracks && extended && editingRoot {
                                Button("Add group") {
                                    let first = destination == .favorites ? RuleField.last.rule() : RuleField.favorite.rule()
                                    let group = RuleGroup(rules: [first], any: !rules.any)
                                    selected = rules.groups.count
                                    change { $0.groups.append(group) }
                                }.listeningSecondary()
                            }
                        } else { Text("DN supports up to \(maximum) rules.").foregroundStyle(.secondary) }
                        if tracks { ordering }
                    }.padding(television ? 30 : 4)
                }
                #if os(iOS)
                if playlist {
                    Divider().background(colors.line)
                    HStack(spacing: 10) {
                        if canApply {
                            Button("Preview tracks") { preview = true }.frame(maxWidth: .infinity).listeningSecondary()
                        }
                        Button("Save to DN", action: save).frame(maxWidth: .infinity).listeningPrimary()
                            .disabled(!(named && canApply))
                    }
                }
                #endif
            }
            #if os(tvOS)
            .onExitCommand(perform: close)
            #else
            .onChange(of: menuChoice) { choice in
                guard let choice else { return }
                menuChoice = nil
                applyChoice(choice)
            }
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

    private func number(_ title: String, _ value: String, signed: Bool = false, _ edit: @escaping (String) -> Void) -> some View {
        TextField(title, text: Binding(get: { value }, set: { text in
            if text.count <= 7 && text.dropFirst(signed && text.first == "-" ? 1 : 0).allSatisfy({ $0 >= "0" && $0 <= "9" }) { edit(text) }
        })).listeningInput()
        #if os(iOS)
        .keyboardType(signed ? .numbersAndPunctuation : .numberPad)
        #endif
    }

    #if os(iOS)
    // PhoneSettingsChoice reuses equal menus. Apply each selection to the live
    // draft so a cached binding cannot overwrite edits to siblings or the name.
    private enum RuleChoice: Equatable {
        case field(Int, RuleField)
        case comparison(Int, String)
        case soundTag(Int, SoundTag)
    }
    @State private var menuChoice: RuleChoice?

    private func applyChoice(_ choice: RuleChoice) {
        switch choice {
        case let .field(index, field):
            guard fields.contains(field), editing.rules.indices.contains(index), editing.rules[index].field != field else { return }
            changeGroup { $0.rules[index] = field.rule() }
        case let .soundTag(index, tag):
            guard soundTags, editing.rules.indices.contains(index), editing.rules[index].field == .soundTag else { return }
            changeGroup { $0.rules[index].value = tag.rawValue }
        case let .comparison(index, op):
            guard editing.rules.indices.contains(index) else { return }
            let rule = editing.rules[index]
            guard rule.op != op, rule.field.operators.contains(op) else { return }
            var next = rule.field.rule(op)
            if !rule.noValue && !next.noValue { next.value = rule.value }
            changeGroup { $0.rules[index] = next }
        }
    }

    private func comparisonLabel(_ op: String) -> String {
        switch op {
        case "is_unrated": return "Unrated"
        case "in_last": return "In the last"
        case "not_in_last": return "Not in the last"
        default: return op.prefix(1).uppercased() + String(op.dropFirst()).replacingOccurrences(of: "_", with: " ")
        }
    }

    @ViewBuilder private func ruleMenus(_ index: Int, _ rule: AccountRule) -> some View {
        PhoneSettingsChoice(label: "Rule \(index + 1) field", options: fields,
                            selection: Binding(get: { rule.field }, set: { menuChoice = .field(index, $0) }),
                            name: { $0.label })
        PhoneSettingsChoice(label: "Rule \(index + 1) comparison", options: rule.field.operators,
                            selection: Binding(get: { rule.op }, set: { menuChoice = .comparison(index, $0) }),
                            name: comparisonLabel)
    }

    private func ratingStars(_ index: Int, _ rule: AccountRule) -> some View {
        let value = Int(rule.value) ?? 0
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) {
                ForEach(1...5, id: \.self) { stars in
                    Button {
                        changeGroup { $0.rules[index].value = String(stars) }
                    } label: {
                        AppGlyph(name: stars <= value ? "star_filled" : "star")
                            .frame(width: 22, height: 22).foregroundStyle(colors.accent)
                            .frame(width: 44, height: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                        .accessibilityLabel(Text(stars == 1 ? "1 star" : "\(stars) stars"))
                        .accessibilityAddTraits(stars == value ? .isSelected : [])
                }
            }.fixedSize()
            Picker("Rating", selection: Binding(get: { value }, set: { stars in
                changeGroup { $0.rules[index].value = String(stars) }
            })) {
                ForEach(1...5, id: \.self) { Text($0 == 1 ? "1 star" : "\($0) stars").tag($0) }
            }.pickerStyle(.menu).frame(minHeight: 44)
        }.frame(maxWidth: .infinity)
    }
    #endif

    private func ruleForm(_ i: Int, _ rule: AccountRule) -> some View {
        VStack(alignment: .leading, spacing: television ? 28 : 6) {
            #if os(iOS)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { ruleMenus(i, rule) }
                VStack(spacing: 6) { ruleMenus(i, rule) }
            }
            #else
            Text("\(i + 1) · " + rule.field.label).font(.headline).foregroundStyle(.tint)
            choices(fields.map(\.label), fields.firstIndex(of: rule.field)) { index in
                if fields[index] != rule.field { changeGroup { $0.rules[i] = fields[index].rule() } }
            }
            let ops = rule.field.operators
            choices(ops.map { $0.replacingOccurrences(of: "_", with: " ").capitalized }, ops.firstIndex(of: rule.op)) { index in
                if ops[index] != rule.op {
                    var new = rule.field.rule(ops[index])
                    if !rule.noValue && !new.noValue { new.value = rule.value }
                    changeGroup { $0.rules[i] = new }
                }
            }
            #endif
            if !rule.noValue { input(i, rule) }
            if !rule.valid { Text("Complete this rule to continue.").font(.caption).foregroundStyle(.secondary) }
            if editing.rules.count > 1 || editingRoot && !rules.groups.isEmpty {
                Button("Remove rule", role: .destructive) { changeGroup { $0.rules.remove(at: i) } }
            }
        }
        #if os(iOS)
        .padding(10)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #endif
    }

    @ViewBuilder private func input(_ i: Int, _ rule: AccountRule) -> some View {
        switch rule.field {
        case .artist, .albumArtist, .genre:
            let label = rule.field.artistID ? artists[rule.value] ?? names[rule.value] ?? rule.value : rule.value
            Button(label.isEmpty ? "Choose " + rule.field.label.lowercased() : label) { picking = i }.listeningSecondary()
        case .soundTag:
            if soundTags, let tag = SoundTag(rawValue: rule.value) {
                #if os(iOS)
                PhoneSettingsChoice(label: "Rule \(i + 1) sound tag", options: SoundTag.allCases,
                                    selection: Binding(get: { tag }, set: { menuChoice = .soundTag(i, $0) }),
                                    name: { $0.label })
                #else
                choices(SoundTag.allCases.map(\.label), SoundTag.allCases.firstIndex(of: tag)) { index in
                    changeGroup { $0.rules[i].value = SoundTag.allCases[index].rawValue }
                }
                #endif
            } else {
                Text(SoundTag(rawValue: rule.value)?.label ?? rule.value).foregroundStyle(.secondary)
            }
        case .rating:
            #if os(iOS)
            ratingStars(i, rule)
            #else
            choices((1...5).map { "\($0) ★" }, (Int(rule.value) ?? 0) - 1) { index in
                changeGroup { $0.rules[i].value = String(index + 1) }
            }
            #endif
        default:
            let plays = rule.op == "at_least" ? "Plays · 1–1,000,000" : "Plays · 0–1,000,000"
            let title = switch rule.field {
            case .dynamicRange: "Dynamic range · 0–60"
            case .loudnessRange: "Loudness range · 0–100 LU"
            case .truePeak: "True peak · −60 to 12 dBTP"
            case .peakRatio: "Peak-to-loudness ratio · 0–60 dB"
            case .year: "Year · 1800–2100"
            case .last, .added: "Days · 1–36,500"
            case .duration: "Seconds · up to 86,400"
            default: plays
            }
            number(title, rule.value, signed: rule.field == .truePeak) { text in changeGroup { $0.rules[i].value = text } }
            if rule.op == "between" { number("Through", rule.end, signed: rule.field == .truePeak) { text in changeGroup { $0.rules[i].end = text } } }
            if rule.field == .last && rule.op == "not_in_last" { Text("Includes never played tracks.").font(.caption).foregroundStyle(.secondary) }
        }
    }

    @ViewBuilder private var ordering: some View {
        Text("Sort by").font(.headline)
        choices(AccountRules.sorts.map(\.label), rules.playlistOrder == nil ? AccountRules.sorts.firstIndex(of: rules.sort) : nil) { i in
            change { $0.sort = AccountRules.sorts[i]; $0.playlistOrder = nil }
        }
        if playlist && extended {
            let extra = PlaylistOrder.allCases.filter { measurements || $0 != .dynamicRange }
            choices(extra.map(\.label), rules.playlistOrder.flatMap { extra.firstIndex(of: $0) }) { index in
                change { $0.sort = .title; $0.playlistOrder = extra[index] }
            }
            if rules.playlistOrder == .random {
                Text("Preview shuffles matches. The saved playlist can shuffle differently.").foregroundStyle(.secondary)
            } else if rules.playlistOrder != nil {
                Text("Preview shows matching songs by title. DN applies this order to the saved playlist.").foregroundStyle(.secondary)
            }
        }
        if rules.playlistOrder != .random {
            Button(rules.descending ? "Descending" : "Ascending") { change { $0.descending.toggle() } }.listeningSecondary()
        }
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
                Text("Choose " + field.label.lowercased()).font(.title3.bold()).foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
            #else
            Button("Back to rules", action: close)
            #endif
            TextField("Find " + field.label.lowercased(), text: Binding(get: { term }, set: { term = $0; cursor = nil; page = nil })).listeningInput()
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
