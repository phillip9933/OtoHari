#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct SavedQueueList: View {
    @ObservedObject var player: LibraryPlayer
    let store: SavedQueues
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let playlist: (([Track], UUID, Bool) -> Void)?
    let downloadsOnly: Bool
    var initialReview: UUID? = nil
    var loaded: (() -> Void)? = nil
    private var didLoad: () -> Void { loaded ?? close }
    let close: () -> Void
    @State private var earlier = [EarlierQueue]()
    @State private var candidates = [QueueName]()
    @State private var selected: EarlierNamedQueue?
    @State private var rows = [QueueName]()
    @State private var name = ""
    @State private var editing: QueueName?
    @State private var creating = false
    private var naming: Bool { creating || editing != nil }
    @State private var deleting: QueueName?
    @State private var review: SavedQueueReview?
    @Environment(\.appLanguage) private var language
    @State private var onlyDownloads: Bool?
    @FocusState private var reviewFocus: UUID?
    @State private var returning: UUID?
    private var localOnly: Bool { session.offlineOnly || (onlyDownloads ?? downloadsOnly) }
    @State private var message: String?
    @State private var pending: Task<Void, Never>?

    #if os(iOS)
    @Environment(\.listeningColors) private var colors
    @FocusState private var nameFocused: Bool
    private var reviewingImport: Bool { selected != nil || !earlier.isEmpty || !candidates.isEmpty }
    #endif

    private func goBack() {
        if pending != nil { close() }
        else if naming { reset() }
        else if selected != nil { selected = nil }
        else if !earlier.isEmpty { earlier = [] }
        else if !candidates.isEmpty { candidates = [] }
        else { close() }
    }

    var body: some View {
        VStack {
            HStack {
                #if os(tvOS)
                Button(language[.back], action: goBack)
                Spacer()
                Text(language[.savedQueues]).foregroundStyle(.tint).font(.headline)
                #else
                Text(language[.savedQueues]).font(.headline).foregroundStyle(colors.text).accessibilityAddTraits(.isHeader)
                #endif
                Spacer()
                if !session.offlineOnly && earlier.isEmpty {
                    AccountQueueButton(session: session, player: player, expired: expired, loaded: didLoad)
                        .disabled(naming || pending != nil)
                }
                #if os(iOS)
                PhoneAlbumButton(label: naming || reviewingImport ? language[.back] : language[.close],
                                 icon: naming || reviewingImport ? "chevron_left" : "x", action: goBack)
                #endif
            }
            #if os(tvOS)
            Text(language[.queueEviction])
                .font(.caption).foregroundStyle(.secondary)
            #endif
            if let message { Text(message).foregroundStyle(.secondary) }
            ScrollViewReader { proxy in
                queueList.task(id: pending == nil) {
                    guard television, pending == nil, reviewFocus == nil, let first = rows.first else { return }
                    let row = rows.first { $0.id == initialReview } ?? first
                    if row.id != first.id { proxy.scrollTo(row.id, anchor: .center) }
                    await Task.yield()
                    if !Task.isCancelled { reviewFocus = row.id }
                }
                #if os(iOS)
                .onChange(of: naming) { active in
                    if active { proxy.scrollTo("queue-name", anchor: .top) }
                }
                #endif
            }
        }
        .sheet(item: $review, onDismiss: {
            if television { reviewFocus = returning }
            returning = nil
        }) { preview in
            QueueReview(preview: preview, player: player, session: session, cacheOnly: localOnly, close: { review = nil },
                        playlist: session.offlineOnly || playlist == nil ? nil : {
                            review = nil
                            playlist?(preview.state.tracks, preview.row.id, localOnly)
                        }, enqueue: { placement in
                            review = nil
                            let songs = preview.state.tracks
                            if localOnly && !Set(songs.map(\.id)).isSubset(of: available() ?? []) {
                                message = language[.queueLocalChanged]
                            } else if player.enqueueQuick(origin: preview.origin, tracks: songs, placement: placement) {
                                close()
                            } else { message = language[.queuePlayChanged] }
                        }) { hit in
                review = nil
                let ids = localOnly ? available() ?? Set<String>() : nil
                guard let state = preview.state.savedStart(hit, downloads: ids) else {
                    message = language[.queueLocalChanged]
                    return
                }
                player.load(preview.row, state: state, session: session)
                didLoad()
            }
        }
        .modalDialog(language[.queueDeletePrompt], isPresented: Binding(
            get: { deleting != nil }, set: { if !$0 { deleting = nil } }
        ), presenting: deleting) { row in
            Button(language[.deleteQueue], role: .destructive) {
                run {
                    try await store.remove(row.id)
                    player.updateName(row, updated: nil)
                }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { row in Text(row.name) }
        #if os(tvOS)
        .onExitCommand(perform: goBack)
        #else
        .interactiveDismissDisabled(naming || pending != nil)
        #endif
        .onAppear { run {} }
        .onDisappear { pending?.cancel(); pending = nil }
    }

    private var submitLabel: String {
        if editing != nil { return language[.saveName] }
        if player.partialQueue { return language[.saveLoaded] }
        return language[television ? .saveQueue : .pinSave]
    }

    private var queueList: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text(language[.localQueues]).font(television ? .caption : .body).foregroundStyle(.secondary)
                    .id("queue-name")
                #if os(iOS)
                if !naming && !reviewingImport {
                    if pending == nil && rows.isEmpty && message == nil {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(language[.emptyQueues]).font(.headline).foregroundStyle(colors.text)
                            if player.current == nil {
                                Text(language[.emptyQueueHint]).foregroundStyle(colors.muted)
                            }
                        }
                    }
                    if player.current != nil {
                        Button {
                            message = nil
                            creating = true
                        } label: {
                            Label(language[.saveQueue], systemImage: "bookmark")
                        }.listeningSecondary().controlSize(.large)
                    }
                }
                #endif
                if earlier.isEmpty && (naming || television && player.current != nil) {
                    if editing == nil && player.partialQueue {
                        let notice = language[player.windowStart > 0 ? .queuePageOffset : .queuePage]
                        Text(notice.replacingOccurrences(of: "{n}", with: String(player.queue.count))
                            .replacingOccurrences(of: "{first}", with: String(player.windowStart + 1)))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    #if os(iOS)
                    let fieldLabel = editing == nil ? language[.queueName] : language[.newName]
                    VStack(alignment: .leading, spacing: 8) {
                        Text(fieldLabel).foregroundStyle(colors.text)
                        TextField("", text: $name)
                            .accessibilityLabel(Text(fieldLabel))
                            .textFieldStyle(.plain).foregroundStyle(colors.text)
                            .focused($nameFocused)
                            .onAppear { nameFocused = true }
                            .padding(.horizontal, 12).frame(minHeight: 48)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .disabled(player.current == nil && editing == nil)
                    }
                    #else
                    TextField(editing == nil ? language[.queueName] : language[.newName], text: $name)
                    #endif
                    HStack {
                        Button(submitLabel, action: save)
                            #if os(iOS)
                            .listeningPrimary().controlSize(.large)
                            #endif
                            .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || name.utf16.count > 100 ||
                                      (player.current == nil && editing == nil))
                        if naming { Button(language[.cancel], action: reset) }
                    }
                    if name.utf16.count > 100 { Text(language[.queueNameLimit]) }
                }
                if session.offlineOnly {
                    Text(language[.queueOffline]).foregroundStyle(.secondary)
                } else if !naming && player.downloads != nil && !rows.isEmpty {
                    Toggle(language[.queueLoadLocal], isOn: Binding(get: { localOnly }, set: { onlyDownloads = $0 }))
                        .onChange(of: onlyDownloads) { _ in message = nil }
                }
                if earlier.isEmpty, candidates.isEmpty, !naming, !localOnly, let previous = player.previousTitle {
                    VStack(alignment: .leading, spacing: television ? 20 : 6) {
                        Button(language[.restoreQueue]) {
                            player.restorePrevious()
                            didLoad()
                        }
                        Text(previous).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                    }
                }
                if pending != nil { ProgressView() }
                #if os(tvOS)
                if pending == nil && rows.isEmpty && earlier.isEmpty && candidates.isEmpty { Text(language[.emptyQueues]).foregroundStyle(.secondary) }
                #endif
                if !naming && earlier.isEmpty && candidates.isEmpty {
                    ForEach(rows) { row in
                        VStack(alignment: .leading) {
                            if player.queueName?.id == row.id {
                                Text(language[.currentQueue]).font(.caption).foregroundStyle(.tint)
                            }
                            Text(row.name).font(.headline).lineLimit(2)
                            Text(language.trackCount(row.count)).foregroundStyle(.secondary)
                            if television {
                                HStack(spacing: 28) { controls(row) }
                            }
                            #if os(iOS)
                            HStack {
                                Button(language[.loadPaused]) { open(row, preview: false) }
                                    .listeningSecondary().controlSize(.large)
                                    .accessibilityLabel(Text(language[.loadPaused] + " · " + row.name))
                                Spacer()
                                Menu {
                                    Button(language[.reviewQueue]) { open(row, preview: true) }
                                    Button(language[.renameQueue]) { message = nil; editing = row; name = row.name }
                                    Button(language[.deleteQueue], role: .destructive) { deleting = row }
                                } label: {
                                    AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                                        .foregroundStyle(colors.text).frame(width: 44, height: 44)
                                        .contentShape(Rectangle())
                                }.accessibilityLabel(Text(language[.more] + " · " + row.name))
                            }
                            Divider()
                            #endif
                        }
                    }
                }
                #if os(iOS)
                if !naming && !session.offlineOnly {
                    if store.hasEarlierQueue && candidates.isEmpty { earlierControls }
                    if EarlierSignIn.canReadEarlierWebStorage && earlier.isEmpty { namedControls }
                }
                #endif
            }.padding(television ? 32 : 8).padding(.bottom, 48).disabled(pending != nil)
        }.font(.body)
    }

    #if os(iOS)
    private var reader: EarlierNamedReader {
        { scope, selected in try await EarlierPhoneStorage.savedQueues(scope, id: selected) }
    }

    @ViewBuilder private var namedControls: some View {
        if let entry = selected {
            Text(entry.item.name).font(.headline)
            Text(entry.snapshot.accountSummary)
            Text(language[.queueOriginal]).foregroundStyle(.secondary)
            Button(language[.queueCopy]) {
                run {
                    selected = nil
                    candidates = []
                    let copy = try await store.importNamed(entry, session: session, reader: reader)
                    message = language[.queueSavedAs].replacingOccurrences(of: "{name}", with: copy.name)
                }
            }
            Button(language[.cancel]) { selected = nil }
        } else if candidates.isEmpty {
            Button(language[.queueImport]) {
                run {
                    let found = try await store.earlierNames(session, reader: reader)
                    try Task.checkCancellation()
                    candidates = found
                    if found.isEmpty { message = language[.queueNoOther] }
                }
            }
        } else {
            Text(language[.queueEarlier]).font(.headline)
            Button(language[.cancel]) { candidates = [] }
            ForEach(candidates) { item in
                HStack {
                    VStack(alignment: .leading) {
                        Text(item.name).lineLimit(2)
                        Text(language.trackCount(item.count)).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button(language[.reviewQueue]) {
                        run {
                            let entry = try await store.reviewNamed(item, session: session, reader: reader)
                            try Task.checkCancellation()
                            selected = entry
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private var earlierControls: some View {
        if earlier.isEmpty {
            Button(language[.queueCheckEarlier]) {
                run {
                    let found = try await store.earlierQueues(session)
                    try Task.checkCancellation()
                    earlier = found
                    if found.isEmpty { message = language[.queueNoEarlier] }
                }
            }
        } else {
            Text(localOnly ? language[.queueCopyLocal] :
                language[.queueReplace])
                .foregroundStyle(.secondary)
            ForEach(earlier, id: \.previous) { entry in
                Text(entry.name).font(.headline)
                Text(entry.snapshot.accountSummary)
                if entry.window { Text(language[.queuePartial]).foregroundStyle(.secondary) }
                if !localOnly {
                    Button(language[.loadPaused]) {
                        run {
                            try await player.resumeEarlierQueue(entry, from: store, session: session)
                            didLoad()
                        }
                    }.accessibilityLabel(Text(language[.loadPaused] + " · " + entry.name))
                }
                Button(language[.queueCopy]) {
                    run {
                        earlier = []
                        let copy = try await store.importEarlier(entry, session: session)
                        message = language[.queueSavedAs].replacingOccurrences(of: "{name}", with: copy.name)
                    }
                }
            }
            Button(language[.cancel]) { earlier = [] }
        }
    }
    #endif

    @ViewBuilder private func controls(_ row: QueueName) -> some View {
        Button(language[.loadPaused]) { open(row, preview: false) }
        Button(language[.reviewQueue]) { open(row, preview: true) }
            .focused($reviewFocus, equals: row.id)
        Button(language[.renameQueue]) { editing = row; name = row.name }
        Button(language[.deleteQueue], role: .destructive) { deleting = row }
    }

    private func available() -> Set<String>? {
        guard let store = player.downloads, store.ready else { return nil }
        return Set(store.songs.map { $0.track.id })
    }

    private func open(_ row: QueueName, preview: Bool) {
        run {
            var state = try await store.load(row.id)
            try Task.checkCancellation()
            if localOnly {
                guard let ids = available() else {
                    message = language[.queueChecking]
                    return
                }
                guard let filtered = state.downloaded(ids, restoringSavedQueue: true) else {
                    message = language[.queueNoneLocal]
                    return
                }
                state = filtered
            }
            if preview || state.tracks.count < row.count {
                returning = row.id
                review = SavedQueueReview(row: row, state: state, origin: player.queueID)
            } else {
                player.load(row, state: state, session: session)
                didLoad()
            }
        }
    }

    private func reset() { name = ""; creating = false; editing = nil; message = nil }

    private func save() {
        let value = name
        if let editing {
            run {
                let item = try await store.rename(editing.id, name: value)
                player.updateName(editing, updated: item)
                reset()
            }
        } else if let captured = player.loadedSnapshot() {
            let partial = player.partialQueue
            let revision = player.queueRevision
            run {
                let item = try await store.save(value, queue: captured)
                if !partial { player.nameIfCurrent(item, revision: revision) }
                reset()
            }
        } else { message = language[.queueLimit] }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        message = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                try await action()
                try Task.checkCancellation()
                rows = try await store.list(currentID: player.queueName?.id)
            } catch AccountQueueError.changed {
                if !Task.isCancelled {
                    earlier = []
                    message = language[.queueRecheck]
                }
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch {
                if !Task.isCancelled { message = language[.queueStorageError] }
            }
        }
    }
}

private struct SavedQueueReview: Identifiable {
    let row: QueueName
    let state: QueueSnapshot
    let origin: UUID
    var id: UUID { row.id }
}

private struct QueueReview: View {
    @Environment(\.appLanguage) private var language
    let preview: SavedQueueReview
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let cacheOnly: Bool
    let close: () -> Void
    let playlist: (() -> Void)?
    let enqueue: (QueuePlacement) -> Void
    @State private var options = false
    @FocusState private var focusBack: Bool
    @State private var finding = false
    @State private var found: QueueHit?
    let load: (QueueHit) -> Void
    @State private var selected: QueueHit?

    var body: some View {
        let state = preview.state
        let tracks = state.tracks
        let skipped = preview.row.count - tracks.count
        let seconds = state.offsetMs / 1000
        let time = String(seconds / 60) + ":" + String(format: "%02d", Int(seconds % 60))
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button(language[.back], action: close)
                    .focused($focusBack)
                Text(preview.row.name).font(.headline).foregroundStyle(.tint).lineLimit(1)
                Spacer()
                Button(language[.loadPaused]) { load(QueueHit(state.index, tracks[state.index])) }
                Button(language[.queueMenu]) { options = true }
                    .modalDialog(language.trackCount(tracks.count), isPresented: $options) {
                        Button(language[.findInQueue]) { finding = true }
                        if player.current != nil && player.stationStatus == nil {
                            Button(language[.albumNext]) { enqueue(.next) }
                            Button(language[.addToUpNext]) { enqueue(.upNext) }
                            Button(language[.albumQueueEnd]) { enqueue(.end) }
                        }
                        if let playlist { Button(language[.queueToPlaylist], action: playlist) }
                        Button(language[.cancel], role: .cancel) {}
                    }
            }.font(.caption)
            if skipped > 0 {
                let notice = language[skipped == 1 ? .queueSkipOne : .queueSkipMany]
                Text(notice.replacingOccurrences(of: "{n}", with: String(skipped))).foregroundStyle(.tint)
            }
            Text(language[.queueStartAt].replacingOccurrences(of: "{time}", with: time) + " · " + tracks[state.index].title).lineLimit(1)
            Text(language[.queuePickStart]).font(.caption).foregroundStyle(.secondary)
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: television ? 28 : 12) {
                        ForEach(tracks.indices, id: \.self) { index in
                            let song = tracks[index]
                            Button { selected = QueueHit(index, song) } label: {
                                HStack {
                                    Text(String(index + 1)).monospacedDigit()
                                    QueueCover(track: song, session: session, player: player, cacheOnly: cacheOnly)
                                    VStack(alignment: .leading) {
                                        Text(song.title).font(.headline)
                                        Text(song.artistName).font(.caption)
                                    }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                                    if index == state.index { Image(systemName: "bookmark.fill") }
                                }.frame(minHeight: 44)
                            }
                        }
                    }.padding(television ? 32 : 4)
                }
                .onAppear { proxy.scrollTo(state.index, anchor: .top) }
            }
        }.padding(television ? 48 : 16)
        .fullScreenCover(isPresented: $finding, onDismiss: {
            defer { found = nil }
            if let found, found.matches(tracks) { selected = found }
        }) {
            QueueFinder(player: player, saved: state) { hit in
                found = hit
                finding = false
            }
        }
        .modalDialog(language[.queueHere], isPresented: Binding(
            get: { selected != nil }, set: { if !$0 { selected = nil } }
        ), presenting: selected) { hit in
            Button(language[.loadPaused]) { load(hit) }
            Button(language[.cancel], role: .cancel) {}
        } message: { hit in
            Text(String(hit.position + 1) + " · " + tracks[hit.position].title + " · " + (hit.position == state.index ? time : "0:00"))
        }
        #if os(tvOS)
        .task {
            await Task.yield()
            if !Task.isCancelled { focusBack = true }
        }
        .onExitCommand(perform: close)
        #endif
    }
}
#endif
