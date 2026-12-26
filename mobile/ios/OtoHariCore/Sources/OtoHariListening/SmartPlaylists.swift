#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

private struct SmartDraft: Equatable {
    var title = ""
    var rules = SmartRules()
    var local: DeviceList?
    var remote: AccountList?
    var account: AccountRules?
    var importedNames: [String: String]?
    var key = UUID()
}

struct SmartPlaylists: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    @ObservedObject var player: LibraryPlayer
    let initial: SmartRules?
    var newTitle: String? = nil
    var initialDN: AccountRules? = nil
    var initialNames: [String: String] = [:]
    let expired: () -> Void
    let select: (CollectionSelection) -> Void
    let open: (Pin) -> Void
    let target: Pin?
    let changed: (Pin, Bool) -> Void
    let close: () -> Void
    @State private var remote: [AccountList]?
    @State private var draft: SmartDraft?
    @State private var removal: SmartDraft?
    @State private var pending: Task<Void, Never>?
    @State private var revision = 0
    @State private var loading = true
    @State private var failed = false
    @State private var message: String?
    @State private var started = false
    @State private var grouped = false
    @State private var dirty = false

    // tvOS keeps its targeted manager with remote-friendly actions.
    private var directTarget: Pin? {
        #if os(iOS)
        target
        #else
        nil
        #endif
    }

    #if os(iOS)
    func editorSheet() -> some View {
        padding(.horizontal, 16).padding(.top, 18).padding(.bottom, 8)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .listeningSheetSurface()
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
    }
    #endif

    private var localLists: [DeviceList] {
        model.layout.smart.filter { target == nil || $0.pin.id == target?.id }
    }

    private var selectableLists: [Pick] {
        localLists.map { Pick($0.pin, "") } + (loading ? [] : accountLists.map { Pick($0.pin, "") })
    }

    private var accountLists: [AccountList] {
        (remote ?? []).filter { target == nil || $0.pin.id == target?.id }
    }

    var body: some View {
        VStack(spacing: television ? 24 : 12) {
            if let message { Text(message) }
            if pending != nil { ProgressView("Saving to DroppedNeedle…") }
            if let draft, let rules = draft.account {
                AccountEditor(session: session, rules: rules, name: draft.title, names: draft.remote?.artistNames ?? draft.importedNames ?? initialNames,
                              expired: expired, close: back, update: { next, name in
                    guard rules != next || draft.title != name else { return }
                    message = nil
                    self.draft?.account = next
                    self.draft?.title = name
                    self.draft?.key = UUID()
                    dirty = true
                }, save: { saveRemote(draft.title, nil) })
            } else if let draft {
                SmartEditor(draft: draft, creating: newTitle != nil, session: session, expired: expired, local: model.canSaveSmart, remote: remote != nil && !loading,
                            grouped: grouped, extended: session.libraryAccess != nil || remote?.contains(where: { $0.definition?.extended == true }) == true,
                            cancel: back, saveLocal: saveLocal, saveRemote: { saveRemote($0, $1) },
                            review: { self.draft = $0; dirty = true },
                            onEdit: { dirty = true })
                    .disabled(pending != nil)
            } else if let directTarget {
                VStack(spacing: 14) {
                    Text(directTarget.title).font(.headline).lineLimit(2)
                    if loading { ProgressView("Opening smart playlist…") }
                    else if failed { Button("Retry") { revision += 1 }.listeningPrimary() }
                    Button("Cancel", action: close).listeningSecondary()
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if newTitle != nil {
                // Sheet creation never routes through the standalone manager.
                ProgressView()
            } else {
                #if os(iOS)
                HStack(spacing: 8) {
                    PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                    Text("Smart playlists").font(.title3.bold()).foregroundStyle(colors.text)
                        .lineLimit(1).accessibilityAddTraits(.isHeader)
                    Spacer(minLength: 0)
                    if !loading && remote != nil {
                        PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { revision += 1 }
                    }
                }
                if target == nil {
                    Button { message = nil; dirty = false; draft = SmartDraft() } label: {
                        HStack(spacing: 6) {
                            AppGlyph(name: "plus").frame(width: 16, height: 16)
                            Text("New smart playlist").font(.headline)
                        }.frame(maxWidth: .infinity)
                    }.listeningPrimary()
                }
                #else
                HStack {
                    Button("Back", action: close)
                    Spacer()
                    if target == nil { Button("New smart playlist") { message = nil; dirty = false; draft = SmartDraft() } }
                }
                #endif
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 32 : 12) {
                        if television, selectableLists.count > 1, let choices = CollectionSelection(selectableLists) {
                            Button { select(choices) } label: { Label("Select music", systemImage: "checkmark.circle") }
                        }
                        if target?.kind != .smart { Text("On this device").font(.headline).foregroundStyle(.tint) }
                        if target?.kind != .smart && localLists.isEmpty {
                            Group {
                                if model.canSaveSmart && target != nil { Text("This playlist is no longer on this device.") }
                                else if model.canSaveSmart { Text("Save a filter to keep its matches up to date.") }
                                else if model.canEdit { Text("Couldn’t read saved smart playlists. They’re still on this device.") }
                                else { Text("Device storage unavailable.") }
                            }.foregroundStyle(.secondary)
                        }
                        ForEach(localLists) { list in
                            row(list.pin, SmartDraft(title: list.title, rules: list.rules, local: list), model.canSaveSmart)
                            if let store = player.downloads {
                                OfflineSmartButton(store: store, list: list) { player.play($0, at: 0, session: session); close() }
                            }
                        }
                        if target?.kind != .localSmart { account }
                    }.padding(television ? 28 : 4)
                }
            }
        }.font(television ? .caption : .body)
        .disabled(pending != nil)
        #if os(tvOS)
        .onExitCommand(perform: draft == nil ? close : nil)
        #endif
        .onAppear {
            guard directTarget == nil else { return }
            if !started, let initialDN { draft = SmartDraft(account: initialDN) }
            else if !started, let initial { draft = SmartDraft(title: newTitle ?? "", rules: initial) }
            started = true
        }
        .task(id: revision) {
            if let directTarget {
                await loadEditor(directTarget)
                return
            }
            guard target?.kind != .localSmart, initialDN == nil else { loading = false; return }
            loading = true
            failed = false
            do {
                let result = try await session.accountLists()
                try Task.checkCancellation()
                if result?.isEmpty == true {
                    grouped = try await session.supportsRuleGroups()
                } else { grouped = result?.contains { $0.usesRuleGroup } == true }
                try Task.checkCancellation()
                remote = result
                result?.forEach { model.reconcilePlaylist($0.pin, deleted: false) }
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired(); return }
                failed = true
                remote = nil
            }
            loading = false
        }
        .onDisappear { pending?.cancel() }
        #if os(iOS)
        .interactiveDismissDisabled(dirty || pending != nil)
        #endif
        .modalDialog("Delete smart playlist?", isPresented: Binding(
            get: { removal != nil }, set: { if !$0 { removal = nil } }
        ), presenting: removal) { item in
            Button("Delete", role: .destructive) { remove(item) }
            Button("Cancel", role: .cancel) {}
        } message: { item in
            Text(item.remote == nil ? "Remove \(item.title) and its Home pin from this device?" :
                "Remove \(item.title) from your DN account on all devices?")
        }
    }

    private func loadEditor(_ pin: Pin) async {
        loading = true
        failed = false
        message = nil
        do {
            let target = try await session.smartEditTarget(pin, layout: model.layout, canSaveSmart: model.canSaveSmart,
                                                          online: player.downloads?.online != false)
            try Task.checkCancellation()
            switch target {
            case .device(let list):
                dirty = false
                draft = SmartDraft(title: list.title, rules: list.rules, local: list)
            case .account(let list):
                remote = [list]
                dirty = false
                draft = remoteDraft(list)
            case .readOnly:
                message = pin.kind == .smart ? "This smart playlist is read-only in OtoHari." : "Device playlists are read-only right now."
            case .missing:
                message = "This smart playlist is no longer available."
                failed = true
            case .offline:
                message = "Reconnect to DroppedNeedle to edit this playlist."
                failed = true
            }
        } catch {
            guard !Task.isCancelled else { return }
            if case DNError.signedOut = error { expired(); return }
            message = "Couldn’t load the playlist rules from DroppedNeedle."
            failed = true
        }
        loading = false
    }

    @ViewBuilder private var account: some View {
        Text("DroppedNeedle").font(.headline).foregroundStyle(.tint)
        if loading { ProgressView("Checking account…") }
        else if failed { Button("Retry account playlists") { revision += 1 }.listeningSecondary() }
        else if remote != nil {
            if grouped && target == nil {
                Button { message = nil; dirty = false; draft = SmartDraft(account: AccountRules()) } label: {
                    HStack(spacing: 6) {
                        AppGlyph(name: "plus").frame(width: 16, height: 16)
                        Text("New DN smart playlist")
                    }.frame(maxWidth: .infinity)
                }.listeningSecondary()
            }
            #if os(iOS)
            if grouped && target == nil && session.libraryAccess != nil && !session.offlineOnly {
                NspButton(session: session, expired: expired) { report in
                    message = nil
                    dirty = true
                    draft = SmartDraft(title: report.title, account: report.rules, importedNames: report.artists)
                }
            }
            #endif
            if accountLists.isEmpty {
                Text(target == nil ? "No account smart playlists yet." : "This playlist is no longer available.")
                    .foregroundStyle(.secondary)
            }
            #if os(tvOS)
            Button("Refresh") { revision += 1 }
            #endif
            ForEach(accountLists) { list in
                row(list.pin, remoteDraft(list), list.editable)
            }
        } else { Text("This server doesn’t offer account smart playlists.").foregroundStyle(.secondary) }
    }

    private func remoteDraft(_ list: AccountList) -> SmartDraft {
        var filter = TrackFilter()
        filter.rating = list.minimum
        return SmartDraft(title: list.title, rules: SmartRules(filter: filter), remote: list, account: list.definition)
    }

    private func row(_ pin: Pin, _ item: SmartDraft, _ editable: Bool) -> some View {
        #if os(iOS)
        VStack(alignment: .leading, spacing: 10) {
            Button { open(pin) } label: {
                HStack(spacing: 12) {
                    CollectionCover(session: session, parts: model.gallery.art(pin.id).parts, side: 56, pin: pin)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(pin.title).font(.headline).foregroundStyle(colors.text).lineLimit(1)
                        if !pin.detail.isEmpty {
                            Text(pin.detail).font(.caption).foregroundStyle(colors.muted).lineLimit(2)
                        }
                    }
                    Spacer(minLength: 0)
                    AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                }
            }
            .buttonStyle(.plain)
            .selectCollection(selectableLists, pin: pin)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 112), spacing: 8)], spacing: 8) {
                Button("View songs") { open(pin) }.frame(maxWidth: .infinity).listeningSecondary()
                PinButton(pin, model: model).frame(maxWidth: .infinity).listeningSecondary()
                if editable {
                    Button("Edit") { message = nil; dirty = false; draft = item }.frame(maxWidth: .infinity).listeningSecondary()
                    Button("Delete", role: .destructive) { removal = item }.frame(maxWidth: .infinity)
                }
            }
        }
        .padding(12)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
        VStack(alignment: .leading) {
            HStack {
                CollectionCover(session: session, parts: model.gallery.art(pin.id).parts, side: 108, pin: pin)
                VStack(alignment: .leading) {
                    Text(pin.title).font(.headline)
                    Text(pin.detail).foregroundStyle(.secondary)
                }
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 300), spacing: 32)], spacing: 30) {
                Button("View songs") { open(pin) }
                PinButton(pin, model: model)
                if editable {
                    Button("Edit") { message = nil; dirty = false; draft = item }
                    Button("Delete") { removal = item }
                }
            }
        }
        #endif
    }

    private func back() {
        guard pending == nil else { return }
        message = nil
        if directTarget != nil || initial != nil || initialDN != nil { close() } else { draft = nil; dirty = false }
    }

    private func saved(_ pin: Pin, deleted: Bool) {
        #if os(iOS)
        if let owner = model.storageKey, PlaylistActions.shared.links(owner).contains(pin) {
            PlaylistActions.shared.update(pin, owner: owner, remove: deleted)
        }
        #endif
        changed(pin, deleted)
    }

    private func saveLocal(_ list: DeviceList) {
        let previous = draft?.local
        if let previous, !model.canSaveSmart || !model.layout.smart.contains(previous) {
            message = "Playlist changed. Reopen it before editing."
            failed = directTarget != nil
            draft = nil
            dirty = false
            return
        }
        model.saveSmart(list)
        guard model.canSaveSmart, model.layout.smart.contains(list) else {
            message = "Couldn’t save on this device."
            return
        }
        if let previous, previous.rules != list.rules, let store = player.downloads {
            Task { await store.rememberMatches(previous, songs: []) }
        }
        saved(list.pin, deleted: false)
        if directTarget != nil { close() } else { draft = nil; dirty = false }
    }

    private func write(_ action: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        message = nil
        pending = Task { @MainActor in
            defer { if !Task.isCancelled { pending = nil } }
            do {
                try await action()
                if directTarget != nil { close(); return }
                draft = nil
                dirty = false
                if initialDN != nil { close() }
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired(); return }
                if error is PlaylistChanged {
                    message = "Playlist changed. Reopen it before editing."
                    if directTarget != nil {
                        failed = true
                        draft = nil
                        dirty = false
                    } else if draft?.account == nil && newTitle == nil { draft = nil; dirty = false }
                } else { message = "Couldn’t confirm the change. Check DN before retrying." }
                // A network failure leaves the edited draft and its revision intact.
                if directTarget == nil { revision += 1 }
            }
        }
    }

    private func saveRemote(_ name: String, _ rating: Int?) {
        guard let draft else { return }
        write {
            let result: AccountList
            if let rules = draft.account {
                result = try await session.saveAccountList(name, rules: rules, original: draft.remote, createKey: draft.key)
            } else if let rating {
                result = try await session.saveAccountList(name, minimum: rating, original: draft.remote)
            } else { throw DNError.invalidResponse }
            try Task.checkCancellation()
            remote = (remote ?? []).filter { $0.id != result.id } + [result]
            model.reconcilePlaylist(result.pin, deleted: false)
            saved(result.pin, deleted: false)
        }
    }

    private func remove(_ item: SmartDraft) {
        if let local = item.local {
            guard model.canSaveSmart, model.layout.smart.contains(local) else {
                message = "Playlist changed. Reopen it before editing."
                return
            }
            model.removeSmart(local)
            guard !model.layout.smart.contains(where: { $0.id == local.id }) else {
                message = "Couldn’t delete on this device."
                return
            }
            if let store = player.downloads { Task { await store.rememberMatches(local, songs: []) } }
            saved(local.pin, deleted: true)
        }
        if let list = item.remote {
            write {
                try await session.deleteAccountList(list)
                try Task.checkCancellation()
                model.reconcilePlaylist(list.pin, deleted: true)
                remote?.removeAll { $0.id == list.id }
                saved(list.pin, deleted: true)
            }
        }
    }
}

private struct SmartEditor: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @State var draft: SmartDraft
    let creating: Bool
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    @State private var editing: Int?
    @State private var preview = false
    let local, remote, grouped, extended: Bool
    let cancel: () -> Void
    let saveLocal: (DeviceList) -> Void
    let saveRemote: (String, Int) -> Void
    let review: (SmartDraft) -> Void
    var onEdit: () -> Void = {}
    @State private var filtering = false

    private var title: String { draft.title.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var named: Bool { !title.isEmpty && title.utf8.count <= 200 && title.rangeOfCharacter(from: .controlCharacters) == nil }

    var body: some View {
        editorContent.onChange(of: draft) { _ in onEdit() }
    }

    @ViewBuilder private var editorContent: some View {
        if let editing {
            RuleGroupEditor(parent: $draft.rules, index: editing, depth: 0) { self.editing = nil }
        } else if preview {
            SmartPreview(session: session, rules: draft.rules, expired: expired) { preview = false }
        } else if filtering {
            TrackFilters(rules: draft.rules, favorites: draft.rules.scope?.favorites == true, advanced: false,
                         cancel: { filtering = false }) { rules in
                draft.rules = rules
                filtering = false
            }
        } else {
            VStack(spacing: television ? 20 : 10) {
                #if os(iOS)
                HStack(spacing: 8) {
                    PhoneAlbumButton(label: language[.cancel], icon: "arrow_left", raised: false, action: cancel)
                    Text(draft.remote == nil ? language[.smartList] : language[.smartEditDN])
                        .font(.title3.bold()).foregroundStyle(uiColors.text).accessibilityAddTraits(.isHeader)
                    Spacer(minLength: 0)
                }
                #else
                HStack {
                    Button(language[.cancel], action: cancel)
                    Spacer()
                    Text(draft.remote == nil ? language[.smartList] : language[.smartEditDN]).foregroundStyle(.tint)
                }
                #endif
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 30 : 14) {
                        TextField(language[.smartName], text: $draft.title).listeningInput()
                        #if os(iOS)
                        if creating, grouped, remote, draft.rules == SmartRules() {
                            Button("Advanced DN rules") {
                                review(SmartDraft(title: title, account: AccountRules()))
                            }.listeningSecondary()
                            if session.libraryAccess != nil && !session.offlineOnly {
                                NspButton(session: session, expired: expired) { report in
                                    review(SmartDraft(title: report.title.isEmpty ? title : report.title,
                                                      account: report.rules, importedNames: report.artists))
                                }
                            }
                        }
                        #endif
                        if draft.remote == nil { options }
                        ratings
                        if draft.remote == nil { extras }
                    }.padding(television ? 28 : 4)
                }
                #if os(iOS)
                Divider().background(uiColors.line)
                #endif
                save
            }
            #if os(tvOS)
            .onExitCommand(perform: cancel)
            #endif
        }
    }

    private var invalidHint: String {
        draft.rules.count == 0 && draft.rules.limit == nil ? language[.smartWholeHint] : language[.smartSetRule]
    }

    @ViewBuilder private var save: some View {
        if !named { Text(language[.smartSetName]).font(.caption).foregroundStyle(.secondary) }
        else if !draft.rules.valid { Text(invalidHint).font(.caption).foregroundStyle(.secondary) }
        else {
            HStack(spacing: 10) {
                if local && draft.remote == nil {
                    Button(language[.smartLocalSave]) {
                        saveLocal(DeviceList(id: draft.local?.id ?? UUID(), title: title, rules: draft.rules))
                    }.frame(maxWidth: .infinity).listeningPrimary()
                }
                if remote, grouped, draft.remote == nil {
                    if let rules = draft.rules.accountRules(extended: extended) {
                        Button(language[.smartReview]) { var copy = draft; copy.account = rules; review(copy) }
                            .frame(maxWidth: .infinity).listeningSecondary()
                    }
                } else if remote, let rating = draft.rules.accountRating {
                    let label = draft.local == nil ? language[.smartServerSave] : language[.smartServerCopy]
                    if draft.remote != nil || !local {
                        Button(label) { saveRemote(title, rating) }.frame(maxWidth: .infinity).listeningPrimary()
                    } else {
                        Button(label) { saveRemote(title, rating) }.frame(maxWidth: .infinity).listeningSecondary()
                    }
                }
            }
        }
    }

    @ViewBuilder private var options: some View {
        let filter = draft.rules.filter
        if let scope = draft.rules.scope {
            HStack {
                Text("Within " + scope.label).foregroundStyle(.secondary)
                Spacer()
                Button(language[.smartRemoveScope]) { draft.rules.scope = nil }
            }
        }
        Toggle(draft.rules.any ? language[.smartAny] : language[.smartAll], isOn: $draft.rules.any)
        Button(language[.smartChooseFilters]) { filtering = true }.listeningSecondary()
        let summary = [
            filter.favorites ? language[.smartFavorites] : "",
            filter.encoding != .any ? filter.encoding.rawValue : "",
            filter.sort != .standard ? (filter.sort.label + (filter.descending ? " ↓" : " ↑")) : ""
        ].filter { !$0.isEmpty }.joined(separator: " · ")
        if !summary.isEmpty { Text(summary).font(.caption).foregroundStyle(.secondary) }
    }

    @ViewBuilder private var ratings: some View {
        Text(language[.smartRating]).font(.headline)
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 200 : 76), spacing: television ? 32 : 8)],
                  spacing: television ? 30 : 8) {
            ForEach((draft.remote == nil ? 0 : 1)...5, id: \.self) { number in
                let selected = draft.rules.filter.rating == number
                #if os(iOS)
                Button { draft.rules.filter.rating = number } label: {
                    Text(number == 0 ? language[.smartAnyRating] : "\(number) ★")
                        .font(.subheadline.weight(selected ? .semibold : .regular))
                        .foregroundStyle(selected ? uiColors.onAction : uiColors.text)
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .phoneSurface(selected ? uiColors.action : uiColors.surface, in: RoundedRectangle(cornerRadius: 10),
                                      role: selected ? .action : .control)
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(selected ? uiColors.action : uiColors.line))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
                #else
                Button(number == 0 ? language[.smartAnyRating] : "\(number) ★") { draft.rules.filter.rating = number }
                    .foregroundStyle(selected ? uiColors.accent : Color.primary)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                #endif
            }
        }
        if draft.remote != nil { Text(language[.smartMinimum]).font(.caption).foregroundStyle(.secondary) }
        else if draft.rules.filter.rating > 0 {
            Toggle(draft.rules.filter.atMost ? language[.smartAtMost] : language[.smartAtLeast], isOn: $draft.rules.filter.atMost)
        }
    }

    @ViewBuilder private var extras: some View {
        RuleFields(rules: $draft.rules, allowQuery: true, depth: 0) { editing = $0 }
        VStack(alignment: .leading) {
            Text(language[.smartLimitLabel]).font(.subheadline.weight(.medium))
            TextField("1–10,000", text: Binding(get: { draft.rules.limit.map { String($0) } ?? "" }, set: { value in
                if value.count <= 5 && value.allSatisfy({ $0 >= "0" && $0 <= "9" }) { draft.rules.limit = Int(value) }
            })).listeningInput()
            #if os(iOS)
            .keyboardType(.numberPad)
            #endif
        }
        if draft.rules.valid && draft.rules.count == 0 {
            Text(language[.smartWhole]).font(.caption).foregroundStyle(.secondary)
        }
        if draft.rules.valid { Button(language[.smartPreview]) { preview = true }.frame(maxWidth: .infinity).listeningSecondary() }
        if remote && grouped && draft.rules.valid && draft.rules.accountRules(extended: extended) == nil {
            Text(language[.smartOnlyLocal]).font(.caption).foregroundStyle(.secondary)
        } else if remote && !grouped && draft.rules.accountRating == nil {
            Text(language[.smartRatingOnly]).font(.caption).foregroundStyle(.secondary)
        }
    }
}

struct SmartPreview: View {
    @Environment(\.listeningColors) private var colors
    var account: AccountRules? = nil
    let session: DroppedNeedle.LibrarySession
    let rules: SmartRules
    let expired, close: () -> Void
    @State private var tracks: [Track]?
    @State private var failed = false
    @State private var revision = 0
    #if os(tvOS)
    @FocusState private var focused: String?
    #endif

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: "Back to editor", icon: "arrow_left", raised: false, action: close)
                Text("Preview").font(.title3.bold()).foregroundStyle(colors.text).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
            #else
            HStack {
                Button("Back to editor", action: close)
                Spacer()
                Text("Preview").font(.headline)
            }
            #endif
            if failed {
                Button("Couldn’t load tracks · Retry") { revision += 1 }.listeningSecondary()
            } else if let tracks {
                Text(tracks.isEmpty ? "No matching tracks." : "First matches · Up to 10 tracks").font(.caption).foregroundStyle(.secondary)
                ScrollView {
                    VStack(spacing: television ? 24 : 10) {
                        ForEach(tracks) { track in
                            HStack(spacing: 12) {
                                AlbumThumbnail(session: session, id: track.albumId)
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(track.title).font(.body.weight(.semibold)).lineLimit(2)
                                    Text(track.artistName).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Spacer()
                            }
                            #if os(tvOS)
                            .padding(8).overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.accentColor.opacity(focused == track.id ? 1 : 0), lineWidth: 3))
                            .focusable().focused($focused, equals: track.id)
                            #endif
                        }
                    }.padding(4)
                }
            } else { ProgressView("Finding matches…") }
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        #endif
        .task(id: revision) {
            failed = false
            do {
                let result: [Track]
                if let account { result = try await session.previewAccount(account) }
                else { result = try await session.previewSmart(rules) }
                try Task.checkCancellation()
                tracks = result
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired(); return }
                failed = true
            }
        }
    }
}
#endif
