#if os(iOS)
import SwiftUI
import OtoHariCore

@MainActor
struct ReleasePreferencesScreen: View {
    let session: DroppedNeedle.LibrarySession
    let editions: Bool
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var saved: ReleasePreferences?
    @State private var draft: ReleasePreferences?
    @State private var notice = ""
    @State private var work: Task<Void, Never>?
    @State private var prompt: PreferencePrompt?
    @State private var priority = PriorityList.status
    @State private var adding = false

    private enum PreferencePrompt: Int, Identifiable {
        case save, discard, reload
        var id: Int { rawValue }
    }

    private var dirty: Bool { saved != draft }
    private var title: String { editions ? "Edition preferences" : "Release types" }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if work != nil { ProgressView().padding() }
                if !notice.isEmpty {
                    HStack {
                        Text(notice).font(.callout)
                        Spacer()
                        if saved == nil || dirty {
                            Button("Reload") {
                                if dirty { prompt = .reload } else { request(save: false) }
                            }
                        }
                    }.padding()
                }
                if let original = saved, let value = draft {
                    settings(original, value).disabled(work != nil)
                } else {
                    if work != nil { Text("Loading server preferences…") }
                    Spacer()
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toggleStyle(DraftCheckStyle())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") {
                        if dirty { prompt = .discard } else { dismiss() }
                    }.disabled(work != nil && saved != nil)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { prompt = .save }.disabled(!dirty || work != nil)
                }
            }
        }
        .interactiveDismissDisabled(dirty || work != nil)
        .task { if saved == nil { request(save: false) } }
        .onDisappear { work?.cancel() }
        .alert(item: $prompt) { action in
            switch action {
            case .save:
                return Alert(title: Text("Save for everyone?"),
                    message: Text("This changes \(title.lowercased()) for everyone on this DroppedNeedle server."),
                    primaryButton: .default(Text("Save to server")) { request(save: true) }, secondaryButton: .cancel())
            case .discard:
                return Alert(title: Text("Discard changes?"), message: Text("Your unsaved edits will be lost."),
                    primaryButton: .destructive(Text("Discard")) { dismiss() }, secondaryButton: .cancel())
            case .reload:
                return Alert(title: Text("Reload server preferences?"),
                    message: Text("Reloading replaces your edits with the current server settings."),
                    primaryButton: .destructive(Text("Reload")) { request(save: false) }, secondaryButton: .cancel())
            }
        }
        .sheet(isPresented: $adding) {
            if let original = saved, let value = draft {
                let key = priority.key
                PriorityPicker(priority: priority, choices: priority.choices(original, language), selected: value[keyPath: key]) { id in
                    change { $0[keyPath: key].append(id) }
                    adding = false
                }
            }
        }
    }

    private func request(save: Bool) {
        guard work == nil else { return }
        notice = ""
        work = Task {
            defer { work = nil }
            do {
                let next: ReleasePreferences?
                if save {
                    guard let original = saved, let value = draft, original != value else { return }
                    next = try await session.saveReleasePreferences(original, draft: value)
                } else {
                    next = try await session.releasePreferences(editions: editions)
                }
                try Task.checkCancellation()
                if let next {
                    saved = next
                    draft = next
                    if save { notice = "Server preferences saved." }
                } else { notice = "These settings aren’t available on this server." }
            } catch DNError.signedOut {
                notice = "Sign in again to manage these settings."
            } catch is AnswerChanged {
                notice = "Settings changed on the server. Reload to see the latest values."
            } catch {
                if Task.isCancelled { return }
                notice = save ? "Couldn’t confirm the save. Your edits are still here." :
                    "Couldn’t load preferences. Check your connection and administrator access."
            }
        }
    }

    private func change(_ update: (inout ReleasePreferences) -> Void) {
        guard work == nil, var next = draft else { return }
        update(&next)
        draft = next
        notice = ""
    }

    private func settings(_ original: ReleasePreferences, _ value: ReleasePreferences) -> some View {
        Form {
            Text(editions ? "DroppedNeedle uses these priorities for everyone on this server. Put preferred editions first." :
                "Choose which releases appear in searches and on artist pages for everyone on this server.")
                .font(.callout).foregroundStyle(.secondary)
            if editions {
                prioritySection(original, value)
                Section("Edition selection") {
                    selection("Release date", ReleasePreferences.dateOptions, \.date, original, value)
                    selection("Version", ReleasePreferences.versionOptions, \.version, original, value)
                    if let on = value.manageUnconfirmed {
                        Toggle("Apply edition management to unconfirmed matches",
                               isOn: Binding(get: { on }, set: { next in change { $0.manageUnconfirmed = next } }))
                    }
                }
                types("Types to avoid", ReleasePreferences.avoidOptions, \.avoidTypes, original, value, limit: 32)
            } else {
                types("Primary types", ReleasePreferences.primaryOptions, \.primaryTypes, original, value)
                types("Secondary types", ReleasePreferences.secondaryOptions, \.secondaryTypes, original, value)
            }
        }.tint(colors.accent)
    }

    private func selection(_ label: String, _ options: [String], _ key: WritableKeyPath<ReleasePreferences, String>,
                           _ original: ReleasePreferences, _ value: ReleasePreferences) -> some View {
        let values = ordered(options + [original[keyPath: key], value[keyPath: key]])
        return Picker(label, selection: Binding(get: { value[keyPath: key] }, set: { next in
            change { $0[keyPath: key] = next }
        })) {
            ForEach(values, id: \.self) { option in Text(preferenceName(option)).tag(option) }
        }
    }

    private func types(_ title: String, _ options: [String], _ key: WritableKeyPath<ReleasePreferences, [String]>,
                       _ original: ReleasePreferences, _ value: ReleasePreferences, limit: Int = .max) -> some View {
        let initial = original[keyPath: key]
        let selected = value[keyPath: key]
        return Section(title) {
            ForEach(ordered(options + initial + selected), id: \.self) { id in
                let on = selected.contains(id)
                Toggle(preferenceName(id), isOn: Binding(get: { on }, set: { enabled in
                    let next = enabled ? selected + [id] : selected.filter { $0 != id }
                    change { $0[keyPath: key] = Set(next) == Set(initial) ? initial : next }
                })).disabled(!on && selected.count >= limit)
            }
        }
    }

    private func prioritySection(_ original: ReleasePreferences, _ value: ReleasePreferences) -> some View {
        let key = priority.key
        let order = value[keyPath: key]
        let labels = Dictionary(uniqueKeysWithValues: priority.choices(original, language).map { ($0.id, $0.label) })
        return Section {
            Picker("Priority list", selection: $priority) {
                ForEach(PriorityList.allCases, id: \.self) { item in Text(item.title).tag(item) }
            }
            if order.isEmpty {
                Text(priority == .country ? "Store region, then worldwide." : "No preference.").foregroundStyle(.secondary)
            }
            ForEach(Array(order.enumerated()), id: \.offset) { index, id in
                let label = labels[id] ?? id
                HStack(spacing: 4) {
                    Text("\(index + 1)").foregroundStyle(.secondary).monospacedDigit().padding(.trailing, 6)
                    Text(label).frame(maxWidth: .infinity, alignment: .leading)
                    Button { change { if $0[keyPath: key] == order { $0[keyPath: key].swapAt(index, index - 1) } } } label: {
                        Image(systemName: "chevron.up").frame(width: 44, height: 44)
                    }.disabled(index == 0).accessibilityLabel("Move \(label) up")
                    Button { change { if $0[keyPath: key] == order { $0[keyPath: key].swapAt(index, index + 1) } } } label: {
                        Image(systemName: "chevron.down").frame(width: 44, height: 44)
                    }.disabled(index + 1 == order.count).accessibilityLabel("Move \(label) down")
                    Button(role: .destructive) { change { if $0[keyPath: key] == order { $0[keyPath: key].remove(at: index) } } } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44)
                    }.accessibilityLabel("Remove \(label)")
                }.buttonStyle(.borderless)
            }
            Button { adding = true } label: { Label(priority.add, systemImage: "plus") }
                .disabled(priority != .country && order.count >= 32)
        }
    }
}

private func ordered(_ values: [String]) -> [String] {
    var seen = Set<String>()
    return values.filter { seen.insert($0).inserted }
}

private func preferenceName(_ value: String) -> String {
    switch value {
    case "ep": return "EP"
    case "spokenword": return "Spoken word"
    case "dj-mix": return "DJ mix"
    case "promotion": return "Promotional"
    case "cd", "dvd", "sacd", "dat": return value.uppercased()
    case "minidisc": return "MiniDisc"
    default: return value.prefix(1).uppercased() + String(value.dropFirst())
    }
}

private struct PriorityChoice: Identifiable {
    let id, label: String
}

private enum PriorityList: CaseIterable {
    case status, format, country

    var title: String {
        switch self {
        case .status: return "Release statuses"
        case .format: return "Formats"
        case .country: return "Countries"
        }
    }

    var add: String {
        switch self {
        case .status: return "Add release status"
        case .format: return "Add format"
        case .country: return "Add country"
        }
    }

    var key: WritableKeyPath<ReleasePreferences, [String]> {
        switch self {
        case .status: return \.statusOrder
        case .format: return \.formatOrder
        case .country: return \.countries
        }
    }

    func choices(_ original: ReleasePreferences, _ language: AppLanguage) -> [PriorityChoice] {
        let saved = original[keyPath: key]
        if self == .country {
            let names = [PriorityChoice(id: "XW", label: "Worldwide (XW)"),
                         PriorityChoice(id: "XE", label: "Europe (XE)"),
                         PriorityChoice(id: "XU", label: "Unknown country (XU)")]
            let locale = Locale(identifier: language.rawValue)
            let extras = ordered(ReleasePreferences.countryOptions + saved).filter { id in
                !names.contains { $0.id == id }
            }.map { id in
                PriorityChoice(id: id, label: locale.localizedString(forRegionCode: id).map { "\($0) (\(id))" } ?? id)
            }
            return names + extras.sorted { $0.label.localizedCompare($1.label) == .orderedAscending }
        }
        let options = self == .status ? ReleasePreferences.statusOptions : ReleasePreferences.formatOptions
        return ordered(options + saved).map { PriorityChoice(id: $0, label: preferenceName($0)) }
    }
}

private struct PriorityPicker: View {
    @Environment(\.dismiss) private var dismiss
    let priority: PriorityList
    let choices: [PriorityChoice]
    let selected: [String]
    let add: (String) -> Void
    @State private var filter = ""

    var body: some View {
        let query = filter.trimmingCharacters(in: .whitespacesAndNewlines)
        let country = priority == .country
        let custom = country ? query.uppercased() : query.lowercased()
        let valid = country ? query.range(of: "^[a-zA-Z]{2}$", options: .regularExpression) != nil :
            !custom.isEmpty && custom.utf8.count <= 64 && custom.rangeOfCharacter(from: .controlCharacters) == nil
        let allowCustom = valid && !selected.contains(custom) && !choices.contains {
            $0.id == custom || $0.label.lowercased() == query.lowercased()
        }
        let matches = choices.filter {
            !selected.contains($0.id) && (query.isEmpty || ($0.id + " " + $0.label).localizedCaseInsensitiveContains(query))
        }
        return NavigationStack {
            List {
                if allowCustom { Button("Use custom value “\(custom)”") { add(custom) } }
                ForEach(matches) { choice in
                    Button(choice.label) { add(choice.id) }
                }
                if matches.isEmpty && !allowCustom { Text("No available choices match.").foregroundStyle(.secondary) }
            }
            .searchable(text: $filter, placement: .navigationBarDrawer(displayMode: .always),
                        prompt: country ? "Country or code" : "Search or enter a value")
            .navigationTitle(priority.add)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}
#endif
