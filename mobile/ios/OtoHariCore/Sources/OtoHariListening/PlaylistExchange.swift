#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers
import OtoHariCore

private struct ExchangeHeader: View {
    let title: String
    let pin: Pin
    let close: () -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    var body: some View {
        HStack(spacing: 10) {
            PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: close)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.title3.weight(.semibold)).foregroundStyle(colors.text).accessibilityAddTraits(.isHeader)
                Text(pin.title).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }
}

private extension PlaylistFormat {
    var contentType: UTType {
        self == .csv ? .commaSeparatedText : (UTType(filenameExtension: "m3u8") ?? .plainText)
    }
}

private struct PlaylistDocumentFile: FileDocument {
    static var readableContentTypes: [UTType] { PlaylistFormat.allCases.map(\.contentType) }
    let file: PlaylistFile
    init(_ file: PlaylistFile) { self.file = file }
    init(configuration: ReadConfiguration) throws { throw CocoaError(.fileReadUnsupportedScheme) }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: file.data)
    }
}

struct PlaylistExport: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let owner: String?
    let expired: () -> Void
    let close: () -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var prefix = ""
    @State private var format = PlaylistFormat.m3u8
    @State private var pending: Task<Void, Never>?
    @State private var saving = false
    @State private var document: PlaylistDocumentFile?
    @State private var message: String?
    private var preferenceKey: String? { owner.map { "playlistExportPrefix." + $0 } }
    private var valid: String? { try? PlaylistFormat.prefix(prefix) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ExchangeHeader(title: language[.exportPlaylist], pin: pin, close: close)
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    PhoneSettingsChoice(label: language[.fileFormat], options: PlaylistFormat.allCases, selection: $format, name: { language[$0.label] })
                    TextField(language[.pathPrefix], text: $prefix)
                        .textInputAutocapitalization(.never).autocorrectionDisabled().listeningInput()
                    Text(valid == nil ? language[.pathLimit]
                         : language[.prefixHelp])
                        .font(.footnote).foregroundStyle(colors.muted)
                    if let message { Text(message).font(.subheadline).foregroundStyle(colors.text) }
                    if pending != nil {
                        ProgressView(language[.preparingPlaylist])
                    } else {
                        Button(action: prepare) { Label(language[.exportFile], systemImage: "square.and.arrow.down") }
                            .listeningPrimary().disabled(valid == nil)
                    }
                }
                .disabled(pending != nil || saving)
                .padding(.vertical, 6)
            }
        }
        .onAppear { prefix = preferenceKey.flatMap { UserDefaults.standard.string(forKey: $0) } ?? "" }
        .onDisappear { pending?.cancel() }
        .fileExporter(isPresented: $saving, document: document, contentType: format.contentType,
                      defaultFilename: document?.file.filename) { result in
            defer { document = nil }
            guard case let .success(url) = result else {
                message = language[.exportSaveFailed]
                return
            }
            if let preferenceKey { UserDefaults.standard.set(valid, forKey: preferenceKey) }
            message = language.playlistExportReceipt(filename: url.lastPathComponent, skipped: document?.file.skipped)
        }
    }

    private func prepare() {
        guard let valid, pending == nil, !saving else { return }
        message = nil
        document = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                let file = try await session.exportPlaylist(pin, format: format, prefix: valid)
                try Task.checkCancellation()
                document = PlaylistDocumentFile(file)
                saving = true
            } catch DNError.signedOut { expired() }
            catch {
                if !Task.isCancelled { message = language[.exportPrepareFailed] }
            }
        }
    }
}

private struct AccessChange {
    let title, detail: String
    var people: [PlaylistListener]?
}

struct PlaylistAccess: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let leave: Bool
    let expired: () -> Void
    let close: (Bool) -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var access: PlaylistSharing?
    @State private var query = ""
    @State private var confirmation: AccessChange?
    @State private var pending: Task<Void, Never>?
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ExchangeHeader(title: leave ? language[.leavePlaylist] : language[.sharePlaylist], pin: pin) { close(false) }
                .disabled(pending != nil)
            if let message { Text(message).font(.subheadline).foregroundStyle(colors.muted) }
            if pending != nil {
                ProgressView()
            } else if leave {
                Text(language[.leavePlaylistDetail])
                if message == nil {
                    Button(language[.leavePlaylist], role: .destructive) {
                        confirmation = AccessChange(title: language[.leavePlaylistPrompt], detail: pin.title)
                    }.listeningSecondary()
                }
            } else if let access {
                ScrollView { people(access) }
            } else {
                Button(language[.reloadSharing]) { run() }.listeningSecondary()
            }
            Spacer(minLength: 0)
        }
        .onAppear { if !leave && access == nil { run() } }
        .onDisappear { pending?.cancel() }
        .alert(confirmation?.title ?? "", isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }),
               presenting: confirmation) { change in
            Button(leave ? language[.leavePlaylist] : language[.confirm], role: leave ? .destructive : nil) { run(change) }
            Button(language[.cancel], role: .cancel) {}
        } message: { change in Text(change.detail) }
    }

    private func people(_ current: PlaylistSharing) -> some View {
        let matches = current.matches(query)
        return LazyVStack(alignment: .leading, spacing: 12) {
            Text(language[.whoCanListen]).font(.headline)
            PhoneSettingsChoice(label: language[.whoCanListen], options: [false, true], selection: Binding(
                get: { current.everyone }, set: { everyone in
                    guard everyone != current.everyone else { return }
                    confirmation = everyone
                        ? AccessChange(title: language[.shareEveryone], detail: language[.shareEveryoneDetail].replacingOccurrences(of: "{title}", with: pin.title))
                        : AccessChange(title: language[.limitAccess], detail: language[.limitAccessDetail].replacingOccurrences(of: "{title}", with: pin.title))
                }), name: { $0 ? language[.everyoneOnServer] : language[.selectedOnly] })
            TextField(language[.findListener], text: $query).autocorrectionDisabled().listeningInput()
            if !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && matches.isEmpty {
                Text(language[.noListeners]).foregroundStyle(colors.muted)
            }
            ForEach(matches) { person in
                Button {
                    confirmation = AccessChange(title: language[.addListener], detail: language.playlistInvitation(listener: person.name, title: pin.title),
                                                people: current.members + [person])
                } label: {
                    Label(language[.addListenerNamed].replacingOccurrences(of: "{listener}", with: person.name), systemImage: "plus")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }.listeningSecondary()
            }
            Text(language[.selectedListeners]).font(.headline)
            if current.members.isEmpty { Text(language[.noneSelected]).foregroundStyle(colors.muted) }
            ForEach(current.members) { person in
                Text(person.name)
                HStack {
                    PhoneSettingsChoice(label: language[.listenerAccess].replacingOccurrences(of: "{listener}", with: person.name), options: [false, true],
                        selection: Binding(get: { person.editor }, set: { edit in
                            guard edit != person.editor else { return }
                            var next = person
                            next.editor = edit
                            confirmation = AccessChange(title: language[.changeAccess],
                                detail: language[edit ? .listenerCanEdit : .listenerCanListen]
                                    .replacingOccurrences(of: "{listener}", with: person.name),
                                people: current.members.map { $0.id == person.id ? next : $0 })
                        }), name: { $0 ? language[.editTracks] : language[.canListen] })
                    Button {
                        confirmation = AccessChange(title: language[.removeListener],
                            detail: language[current.everyone ? .removePublicListener : .removePrivateListener]
                                .replacingOccurrences(of: "{listener}", with: person.name),
                            people: current.members.filter { $0.id != person.id })
                    } label: {
                        Image(systemName: "trash").frame(width: 44, height: 44)
                    }.accessibilityLabel(language[.removeListenerNamed].replacingOccurrences(of: "{listener}", with: person.name))
                }
            }
        }
    }

    private func run(_ change: AccessChange? = nil) {
        guard pending == nil else { return }
        message = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                if let change {
                    if leave {
                        try await session.leavePlaylist(pin)
                        if !Task.isCancelled { close(true) }
                    } else if let before = access {
                        if let people = change.people {
                            access = try await session.setPlaylistListeners(before, next: people)
                        } else {
                            access = try await session.setPlaylistVisibility(before, everyone: !before.everyone)
                        }
                        query = ""
                        message = language[.sharingUpdated]
                    }
                } else {
                    access = try await session.playlistSharing(pin)
                }
            } catch DNError.signedOut { expired() }
            catch is PlaylistChanged {
                access = nil
                message = language[.sharingChanged]
            } catch {
                access = nil
                if leave { message = language[.leavePlaylistFailed] }
                else if change == nil { message = language[.sharingUnavailable] }
                else { message = language[.sharingSaveFailed] }
            }
        }
    }
}
#endif
