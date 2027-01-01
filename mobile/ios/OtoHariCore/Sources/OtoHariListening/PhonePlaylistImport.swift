#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers
import OtoHariCore

struct PhonePlaylistImport: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let imported: () -> Void
    @State private var choosing = false
    @State private var spotify = false
    @State private var queued: SpotifyPlaylistChoice?
    @State private var draft: PlaylistImportFile?
    @State private var name = ""
    @State private var libraryOnly = false
    @State private var work: Task<Void, Never>?
    @State private var message: String?
    @State private var report: PlaylistImportReport?

    private static let types: [UTType] = ["m3u", "m3u8", "csv"].compactMap { UTType(filenameExtension: $0) }

    private var heading: String {
        if let queued { return queued.operation == .sync ? "Sync queued" : "Import queued" }
        return report == nil ? "Import playlist" : "Playlist imported"
    }

    var body: some View {
        VStack {
            HStack {
                Text(heading)
                    .font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                PhoneAlbumButton(label: "Close", icon: "x") { dismiss() }
            }
            if report == nil && queued == nil && !session.offlineOnly {
                Picker("Import from", selection: $spotify) {
                    Text("File").tag(false)
                    Text("Spotify").tag(true)
                }.pickerStyle(.segmented).frame(minHeight: 44)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let report {
                        summary(report)
                    } else if let queued {
                        Label(queued.title, systemImage: "checkmark.circle").font(.headline)
                        Text("DroppedNeedle is processing this playlist. Songs may take a little while to appear.")
                            .foregroundStyle(colors.muted)
                    } else if spotify && !session.offlineOnly {
                        PhoneSpotifyImport(session: session, work: $work, queued: $queued, expired: expired)
                    } else {
                        form
                        if let message { Text(message).foregroundStyle(colors.muted) }
                    }
                    if work != nil { ProgressView() }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            if report != nil || queued != nil {
                Button("Done") { dismiss() }.listeningPrimary()
            } else if !spotify || session.offlineOnly {
                HStack {
                    Button("Cancel") { dismiss() }.listeningSecondary()
                    Spacer()
                    Button("Create from file", action: submit).listeningPrimary()
                        .disabled(draft == nil || !PlaylistImportFile.validName(name) || session.offlineOnly)
                }
            }
        }
        .controlSize(.large).tint(colors.accent)
        .padding(20)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .disabled(work != nil)
        .interactiveDismissDisabled(work != nil)
        .fileImporter(isPresented: $choosing, allowedContentTypes: Self.types) { result in
            switch result {
            case .success(let url): read(url)
            case .failure(let error):
                // Cancelling a replacement keeps the prior selection. A failed
                // replacement must never leave the prior file ready to submit.
                if error is CancellationError || (error as? CocoaError)?.code == .userCancelled { return }
                draft = nil
                name = ""
                message = "Couldn’t open the playlist file."
            }
        }
        .onDisappear {
            work?.cancel()
            // Returning to All playlists can pop the presenting folder. Let the
            // listener review unmatched file entries or a queued sync first.
            if report != nil || queued != nil { imported() }
        }
    }

    @ViewBuilder private var form: some View {
        Button { choosing = true } label: {
            HStack {
                AppGlyph(name: "upload").frame(width: 18, height: 18)
                Text(draft?.filename ?? "Choose playlist file").lineLimit(2)
            }.frame(minHeight: 44)
        }.listeningSecondary()
        Text("Choose an M3U, M3U8 or CSV file up to 2 MiB. Creating the playlist sends its contents to your DN server.")
            .font(.subheadline).foregroundStyle(colors.muted)
        if draft != nil {
            TextField("Playlist name", text: $name)
                .listeningInput()
                .accessibilityLabel("Playlist name")
            if name.utf8.count > 200 && !PlaylistImportFile.validName(name) {
                Text("Use a shorter playlist name (up to 200 UTF-8 bytes).").font(.caption)
            }
        }
        Toggle("Only songs already in the library", isOn: $libraryOnly).toggleStyle(DraftCheckStyle())
        if !libraryOnly {
            Text("Supported servers can keep missing songs with a title and artist for later requests.")
                .font(.subheadline).foregroundStyle(colors.muted)
        }
    }

    @ViewBuilder private func summary(_ result: PlaylistImportReport) -> some View {
        Text(result.name).font(.headline)
        Text(result.matched == 1 ? "1 track added" : "\(result.matched) tracks added")
        if let kept = result.kept, kept > 0 { Text("Songs kept to request: \(kept)") }
        if result.overLimit > 0 { Text("\(result.overLimit) entries exceeded DN’s 10,000-entry import limit.") }
        if !result.unmatched.isEmpty {
            DisclosureGroup("Unmatched entries (\(result.unmatched.count))") {
                ForEach(0..<min(200, result.unmatched.count), id: \.self) { index in
                    let row = result.unmatched[index]
                    VStack(alignment: .leading) {
                        Text(row.title.isEmpty ? "Untitled" : row.title).font(.headline)
                        if !row.artist.isEmpty { Text(row.artist) }
                        Text(reason(row.reason)).foregroundStyle(colors.muted)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6)
                }
                if result.unmatched.count > 200 { Text("Showing the first 200 entries.") }
            }
        }
    }

    private func reason(_ code: String) -> String {
        switch code {
        case "names_nothing": return "No filename"
        case "no_match": return "No matching local file"
        case "duplicate": return "Duplicate entry"
        default: return "Unmatched entry"
        }
    }

    private func read(_ url: URL) {
        guard work == nil else { return }
        draft = nil
        name = ""
        message = nil
        work = Task { @MainActor in
            defer { work = nil }
            do {
                let file = try await PlaylistImportFile.read(url)
                try Task.checkCancellation()
                draft = file
                name = file.suggestedName
            } catch PlaylistImportFile.Failure.tooLarge {
                message = "Choose a file up to 2 MiB."
            } catch PlaylistImportFile.Failure.invalidText {
                message = "Choose a nonempty UTF-8 playlist."
            } catch {
                message = "Couldn’t read that file. Choose an M3U, M3U8 or CSV file."
            }
        }
    }

    private func submit() {
        guard let draft, work == nil, report == nil, !session.offlineOnly else { return }
        message = nil
        work = Task { @MainActor in
            defer { work = nil }
            do {
                let result = try await session.importPlaylist(draft, name: name, libraryOnly: libraryOnly)
                try Task.checkCancellation()
                report = result
                self.draft = nil
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch {
                message = "DN couldn’t confirm the import. Check Playlists before trying again."
            }
        }
    }
}
#endif
