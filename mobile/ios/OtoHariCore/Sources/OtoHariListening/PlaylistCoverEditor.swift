#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback
#if os(iOS)
import PhotosUI
#endif

struct PlaylistCoverButton: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let tracks: [Track]
    let expired: () -> Void
    var saved: SavedMusic? = nil
    var pencil = false
    var changed: (Pick) -> Void = { _ in }
    @State private var open = false

    @Environment(\.listeningColors) private var colors
    var body: some View {
        Button { open = true } label: {
            if pencil {
                AppGlyph(name: "pencil").frame(width: 17, height: 17)
                    .foregroundStyle(colors.text).frame(width: 30, height: 30)
                    .background(colors.raised, in: Circle())
                    .frame(width: 44, height: 44, alignment: .bottomTrailing).contentShape(Rectangle())
                    .accessibilityLabel("Edit playlist artwork")
            } else { Label("Artwork", systemImage: "photo") }
        }
            .fullScreenCover(isPresented: $open) {
                PlaylistCoverEditor(session: session, pin: pin, tracks: tracks, saved: saved,
                                    expired: expired, changed: changed) { open = false }
                    .id(pin.id)
            }
    }
}

private enum Publication { case replace, remove }

private struct PlaylistCoverEditor: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let tracks: [Track]
    let saved: SavedMusic?
    let expired: () -> Void
    let changed: (Pick) -> Void
    let close: () -> Void

    @Environment(\.portraitScope) private var scope
    @State private var local: Data?
    @State private var draft: Data?
    @State private var remote: PlaylistArtwork?
    @State private var sharedImage: Data?
    @State private var checking = true
    @State private var revision = 0
    @State private var picking = false
    @State private var pending: Task<Void, Never>?
    @State private var saving = false
    @State private var message: String?
    @State private var confirm: Publication?
    #if os(iOS)
    @State private var picked: PhotosPickerItem?
    #endif

    private var key: String? { scope.playlist(pin) }
    private var online: Bool { saved == nil && pin.kind == .playlist }
    private var albums: [Track] {
        var seen = Set<String>()
        return tracks.filter { !$0.albumId.isEmpty && seen.insert($0.albumId).inserted }
    }

    var body: some View {
        VStack(spacing: television ? 30 : 14) {
            HStack {
                Text(remote?.pin.title ?? pin.title).font(.headline).lineLimit(1)
                Spacer()
                Button(confirm != nil || picking || draft != nil ? "Back" : "Close", action: back).disabled(saving)
            }
            if picking {
                albumChoices
            } else {
                GeometryReader { frame in
                    let size = frame.size
                    if size.width > size.height {
                        HStack(spacing: 20) {
                            artwork(min(size.height, size.width * 0.45))
                            controls
                        }
                    } else {
                        VStack(spacing: 14) {
                            artwork(min(size.width, size.height * 0.46))
                            controls
                        }
                    }
                }
            }
        }
        .padding(television ? 52 : 16)
        .font(television ? .caption : .body)
        .task(id: revision) { await load() }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #else
        .listeningSecondary()
        #endif
    }

    @ViewBuilder private func artwork(_ side: CGFloat) -> some View {
        if confirm != .remove, let data = draft ?? local ?? sharedImage, let image = UIImage(data: data) {
            Image(uiImage: image).resizable().scaledToFit().frame(width: side, height: side)
        } else {
            CollectionCover(session: session, parts: CollectionArt(tracks).parts, side: side, cacheOnly: saved)
                .frame(width: side, height: side)
        }
    }

    private var albumChoices: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 10) {
                Text("Choose album artwork").font(.headline)
                ForEach(albums, id: \.albumId) { song in
                    Button {
                        picking = false
                        preview {
                            if let saved { return await saved.cover(song.albumId) }
                            return try await session.cover(albumId: song.albumId)
                        }
                    } label: {
                        HStack {
                            AlbumThumbnail(session: session, id: song.albumId, cacheOnly: saved)
                            VStack(alignment: .leading) {
                                Text(song.albumTitle.isEmpty ? "Untitled album" : song.albumTitle).lineLimit(1)
                                Text(song.artistName).font(.caption).lineLimit(1)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }.padding(television ? 28 : 4)
        }
    }

    private var controls: some View {
        ScrollView {
            VStack(spacing: television ? 30 : 12) {
                if let message { Text(message) }
                if pending != nil || checking {
                    ProgressView()
                } else if let confirm {
                    if let sharedImage, let image = UIImage(data: sharedImage) {
                        HStack {
                            Image(uiImage: image).resizable().scaledToFit().frame(width: television ? 96 : 54)
                            Text("Current DN artwork").foregroundStyle(.secondary)
                        }
                    }
                    Text("Everyone who can open this playlist will see the change.")
                    if local != nil { Text("This also removes your device override.") }
                    Button(confirm == .replace ? "Save to DN" : "Remove DN artwork") { publish(confirm) }
                    Button("Cancel") { self.confirm = nil }
                } else {
                    if online && remote == nil { Button("Reload DN artwork") { revision += 1 } }
                    if let draft {
                        if key != nil { Button("Save on this device") { device(draft) } }
                        if remote?.owned == true { Button("Share on DN") { confirm = .replace } }
                        Button("Choose another") { self.draft = nil }
                    } else { choices }
                }
            }.frame(maxWidth: .infinity).padding(television ? 26 : 4)
        }
    }

    @ViewBuilder private var choices: some View {
        Text(local != nil ? "Device artwork for this listener" : remote?.photo != nil ? "DN artwork" : "Automatic artwork")
            .foregroundStyle(.secondary)
        if key != nil || remote?.owned == true {
            #if os(iOS)
            PhotosPicker(selection: $picked, matching: .images) { Label("Choose photo", systemImage: "photo") }
                .onChange(of: picked) { item in
                    guard let item else { return }
                    picked = nil
                    preview { try await item.loadTransferable(type: PickedPortrait.self)?.bytes }
                }
            #endif
            if !albums.isEmpty { Button("Choose album artwork") { picking = true } }
        }
        if let local {
            if remote?.owned == true { Button("Share device artwork on DN") { draft = local } }
            Button("Remove device artwork") { device(nil) }
        } else if let sharedImage, key != nil {
            Button("Keep a device copy") { device(sharedImage) }
        }
        if remote?.owned == true && remote?.photo != nil {
            Button("Use automatic artwork on DN") { confirm = .remove }
        }
        if remote?.owned != true { Text("Artwork changes stay on this device.").foregroundStyle(.secondary) }
    }

    private func back() {
        guard !saving else { return }
        if confirm != nil { confirm = nil }
        else if picking { picking = false }
        else if draft != nil { draft = nil }
        else { pending?.cancel(); close() }
    }

    @MainActor private func load() async {
        checking = true
        remote = nil
        sharedImage = nil
        message = nil
        if let key { local = await PortraitFiles.shared.read(key) }
        if online {
            do {
                let current = try await session.playlistArtwork(pin)
                try Task.checkCancellation()
                if let photo = current.photo {
                    sharedImage = try? await PortraitFiles.shared.prepare(photo, square: true)
                    if sharedImage == nil { message = "Couldn’t display the current DN cover." }
                }
                try Task.checkCancellation()
                remote = current
                changed(Pick(current.pin, "", art: current.art.parts.isEmpty ? CollectionArt(tracks) : current.art))
                if let key { scope.changed(key) }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { message = "DN artwork unavailable. Device changes are still available." }
        }
        checking = false
    }

    private func preview(_ read: @escaping @MainActor () async throws -> Data?) {
        guard pending == nil else { return }
        message = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                guard let bytes = try await read() else { throw DNError.invalidResponse }
                let photo = try await PortraitFiles.shared.prepare(bytes, square: true)
                try Task.checkCancellation()
                draft = photo
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { message = "Couldn’t open that image. Choose a still image up to 12 MiB and 20 megapixels." }
        }
    }

    private func device(_ data: Data?) {
        guard let key, pending == nil else { return }
        saving = true
        pending = Task { @MainActor in
            defer { saving = false; pending = nil }
            do {
                try await PortraitFiles.shared.save(data, for: key)
                scope.changed(key)
                close()
            } catch { message = "Couldn’t save artwork on this device." }
        }
    }

    private func publish(_ action: Publication) {
        guard let before = remote, before.owned, pending == nil, action == .remove || draft != nil else { return }
        let data = action == .remove ? nil : draft
        saving = true
        confirm = nil
        pending = Task { @MainActor in
            defer { saving = false; pending = nil }
            do {
                let result = try await session.setPlaylistArtwork(before, png: data)
                try Task.checkCancellation()
                changed(Pick(result.pin, "", art: result.art.parts.isEmpty ? CollectionArt(tracks) : result.art))
                if let key {
                    if local != nil {
                        do { try await PortraitFiles.shared.save(nil, for: key) }
                        catch {
                            draft = nil
                            remote = nil
                            message = "Saved to DN. Remove the device artwork to see the change here."
                            return
                        }
                    }
                    scope.changed(key)
                }
                close()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {
                remote = nil
                message = "Couldn’t confirm the change. Reload DN artwork before trying again."
            }
        }
    }
}
#endif
