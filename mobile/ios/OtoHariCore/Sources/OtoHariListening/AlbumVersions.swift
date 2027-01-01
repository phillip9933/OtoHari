#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct AlbumVersions: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    var library: [Track] = []
    var libraryComplete = true
    let pin: Pin?
    let profile: AlbumProfile?
    let expired: () -> Void
    let open: (Pin) -> Void
    var item: CatalogItem? = nil
    var weekly: WeeklyAlbum? = nil
    let close: () -> Void
    @State private var flames = [String: Flame]()
    @State private var samples = [Int: CatalogItem]()
    @State private var songReceipts = [String: String]()
    @State private var notes: AlbumNotes?
    @State private var expanded = false
    @State private var confirm = false
    @State private var coverTarget: AlbumCoverTarget?
    @State private var confirmCover = false
    @State private var permissions = LibraryPermissions(role: "user")
    @State private var editionStatus: LibraryEditionStatus?
    @State private var pendingPlan: LibraryEditionPlan?
    @State private var useAnyway = false
    @State private var sharedRemoval: SharedRemoval?
    @State private var confirmDeleteAlbum = false
    @State private var stopWantedOnDelete = true
    @State private var albumRemoval: RemovalReceipt?
    @State private var sending = false
    @State private var receipt = ""

    @State private var copies: [AlbumCopy]?
    @State private var editions: [AlbumEdition]?
    @State private var songs: [EditionSong]?
    @State private var selected: AlbumEdition?
    @State private var copyAttempt = 1
    @State private var editionAttempt = 0
    @State private var songAttempt = 0
    @State private var copyError = false
    @State private var editionError = false
    @State private var songError = false
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @State private var readingAbout = false
    @FocusState private var focused: String?

    private var phoneRemote: Bool { !television && item != nil }

    var body: some View {
        ScrollViewReader { scroll in
            Group {
                #if os(iOS)
                if let item, phoneRemote {
                    phoneRemoteBody(item)
                } else {
                    standardBody(scroll)
                }
                #else
                standardBody(scroll)
                #endif
            }
            #if os(tvOS)
            .onExitCommand { back(scroll) }
            #endif
        }
        .font(television ? .caption : .body)
        .onChange(of: editions?.map(\.release) ?? []) { _ in
            #if os(iOS)
            if phoneRemote, selected == nil, let list = editions, !list.isEmpty {
                selected = list.first(where: { $0.owned }) ?? list.first(where: { $0.pinned }) ?? list.first
                songAttempt += 1
            }
            #endif
        }
        .task(id: pin?.id) {
            coverTarget = nil
            permissions = LibraryPermissions(role: "user")
            editionStatus = nil
            guard let pin else { return }
            if let profile {
                do { coverTarget = try await session.albumCoverTarget(pin, profile: profile) }
                catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { /* Cover refresh is optional. */ }
            }
            if !television && !session.offlineOnly {
                do {
                    permissions = try await session.libraryPermissions()
                    editionStatus = try await session.albumEditionStatus(pin.key)
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { /* Edition management is optional. */ }
            }
        }
        .task(id: copyAttempt) {
            guard let pin else { return }
            copyError = false
            await load({ try await session.albumCopies(pin) }, into: $copies, failed: $copyError)
        }
        .task(id: editionAttempt) {
            guard editionAttempt > 0 || item != nil else { return }
            editionError = false
            if let pin {
                let copy = pin.completeAlbumCopy(library, profile: profile) ?? pin
                await load({ try await session.albumEditions(copy) }, into: $editions, failed: $editionError)
            }
            else if let item { await load({ try await session.albumEditions(item) }, into: $editions, failed: $editionError) }
        }
        .task(id: songAttempt) {
            samples = [:]
            flames = [:]
            guard let selected else { return }
            songError = false
            let copy = pin?.completeAlbumCopy(library, profile: profile)
            if let pin { await load({ try await session.editionSongs(copy ?? pin, edition: selected) }, into: $songs, failed: $songError) }
            else if let item { await load({ try await session.editionSongs(item, edition: selected) }, into: $songs, failed: $songError) }
            guard !Task.isCancelled, self.selected == selected, let songs, !songError else { return }
            if libraryComplete && (pin == nil || copy != nil) {
                let artist = item?.artist ?? profile?.artist?.title ?? library.first?.albumArtistName ?? pin?.detail ?? ""
                let current = profile?.release.map { $0 == selected.release } ?? selected.owned
                samples = selected.songPreviews(songs, library: library, artist: artist,
                                                album: item?.title ?? pin?.title ?? "", currentCopy: current)
            }
            do {
                let result = try await session.editionFlames(songs)
                if !Task.isCancelled && self.selected == selected { flames = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Optional popularity should never block the track list. */ }
        }
        .task {
            guard let group = item?.group else { return }
            do { notes = try await session.albumNotes(group) }
            catch DNError.signedOut { expired() }
            catch { /* Notes are optional. */ }
        }
        .alert("Request " + (item?.title ?? "") + " on DN?", isPresented: $confirm) {
            Button("Cancel", role: .cancel) {}
            Button("Request") { sending = true }
        } message: {
            Text((item?.artist ?? "") + "\n" + (selected?.description ?? "Any edition"))
        }
        .sheet(isPresented: Binding(get: { pendingPlan != nil }, set: { if !$0 && !sending { pendingPlan = nil; useAnyway = false } })) {
            if let plan = pendingPlan {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Change edition on DN?").font(.headline)
                    if !plan.title.isEmpty { Text(plan.title).foregroundStyle(.tint) }
                    Text(plan.summary)
                    Text("Changes the library edition for everyone on this server.").font(.caption).foregroundStyle(.secondary)
                    if plan.overrideNeeded {
                        Toggle("No files matched automatically — use this edition anyway", isOn: $useAnyway)
                    }
                    HStack(spacing: 12) {
                        Button("Cancel", role: .cancel) { pendingPlan = nil; useAnyway = false }
                            .frame(minHeight: 44)
                        Spacer()
                        Button("Apply edition") {
                            guard !sending, !plan.overrideNeeded || useAnyway else { return }
                            let chosen = plan
                            let force = useAnyway
                            pendingPlan = nil
                            useAnyway = false
                            sending = true
                            receipt = ""
                            Task {
                                defer { sending = false }
                                do {
                                    let applied = try await session.applyAlbumEdition(chosen, useAnyway: force)
                                    if let status = applied.status {
                                        editionStatus = status
                                    } else {
                                        editionStatus = try? await session.albumEditionStatus(chosen.status.albumId)
                                    }
                                    receipt = applied.message
                                    copyAttempt += 1
                                    editionAttempt += 1
                                } catch DNError.signedOut { expired() }
                                catch { receipt = "Edition changed elsewhere or couldn’t be saved. Reload to check." }
                            }
                        }
                        .listeningPrimary()
                        .disabled(sending || (plan.overrideNeeded && !useAnyway))
                    }
                }
                .padding(20)
                .listeningSheetSurface()
            }
        }
        .alert(sharedRemoval == nil ? "Remove album from DN library?" : "Remove from other people’s libraries?", isPresented: $confirmDeleteAlbum) {
            Button("Cancel", role: .cancel) {}
            Button(sharedRemoval == nil ? "Move to recycle bin" : "Remove for everyone", role: .destructive) {
                let confirmation = sharedRemoval
                sharedRemoval = nil
                guard let pin, !sending else { return }
                sending = true
                receipt = ""
                Task {
                    defer { sending = false }
                    do {
                        let removed = try await session.removeLibraryAlbum(pin.key, title: pin.title, stopWanted: stopWantedOnDelete, confirmation: confirmation)
                        albumRemoval = removed
                        receipt = removed.message
                        copyAttempt += 1
                    } catch DNError.signedOut { expired() }
                    catch let conflict as SharedRemoval {
                        if conflict.canConfirm { sharedRemoval = conflict; confirmDeleteAlbum = true }
                        else { receipt = "Other listeners have this album. Only an administrator can remove it." }
                    }
                    catch { receipt = "Album changed elsewhere or couldn’t be removed. Reopen to check." }
                }
            }
        } message: {
            Text((sharedRemoval == nil ? "" : "Other listeners have this music. Removing it also takes it out of their libraries. ") + "Moves “\(pin?.title ?? "")” files to DroppedNeedle’s recycle bin for everyone on this server. You can put them back right after or from DroppedNeedle.")
        }
        .task(id: sending) {
            guard sending else { return }
            defer { sending = false }
            do {
                if let item { receipt = try await session.requestAlbum(item, edition: selected) }
                else if let coverTarget { receipt = try await session.refreshAlbumCover(coverTarget) }
            }
            catch DNError.signedOut { expired() }
            catch {
                receipt = item == nil ? "Couldn’t confirm the cover refresh. Reopen the album to check."
                    : "Couldn’t confirm the request. Check Requests before trying again."
            }
        }
    }

    private func standardBody(_ scroll: ScrollViewProxy) -> some View {
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false) { back(scroll) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(pin?.title ?? item?.title ?? "").font(.title3.bold()).foregroundStyle(colors.text)
                        .lineLimit(1).accessibilityAddTraits(.isHeader)
                    Text("Copies & editions").font(.caption).foregroundStyle(colors.muted)
                }
                Spacer(minLength: 0)
            }.padding(.horizontal, 8)
            #else
            HStack {
                Button("Back") { back(scroll) }
                Text(pin?.title ?? item?.title ?? "").foregroundStyle(.tint).lineLimit(2)
                if let item {
                    Spacer()
                    CatalogPinAction(pin: item.homePin)
                }
            }
            #endif
            if !receipt.isEmpty {
                HStack {
                    Text(receipt).foregroundStyle(.tint)
                    Spacer()
                    if let removed = albumRemoval, removed.removalId != nil, !sending {
                        Button("Put back") {
                            sending = true
                            Task {
                                defer { sending = false }
                                do {
                                    receipt = try await session.putBackRemoval(removed)
                                    albumRemoval = nil
                                    copyAttempt += 1
                                } catch DNError.signedOut { expired() }
                                catch { receipt = "Couldn’t restore from recycle bin. Check DroppedNeedle." }
                            }
                        }.listeningSecondary()
                    }
                }
                #if os(iOS)
                .padding(.horizontal, 12)
                #endif
            }
            if sending { ProgressView() }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 22 : 12) {
                    if let pin { library(pin) }
                    if let item { remote(item) }
                    catalog
                }.padding(television ? 28 : 12)
            }
        }
    }

    #if os(iOS)
    private func editionBar(_ item: CatalogItem, pinned: Bool) -> some View {
        return PhoneAlbumBar(pinned: pinned, back: close) {
            CatalogPinAction(pin: item.homePin)
            Menu {
                if canRequest {
                    Button(selected != nil ? "Request this edition" : "Request album") { confirm = true }
                }
                WebDetail(url: session.webAlbum(item.group), label: "Open album in web app")
            } label: {
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                    .foregroundStyle(colors.text)
                    .frame(width: 44, height: 44)
                    .phoneSurface(colors.raised, in: Circle(), role: .control)
            }.accessibilityLabel("More album options")
        }
    }

    private func phoneRemoteBody(_ item: CatalogItem) -> some View {
        let statusText = [
            item.context,
            editions?.contains(where: { $0.owned }) == true ? "In library" : (item.requested ? "Requested" : "")
        ].filter { !$0.isEmpty }.joined(separator: " · ")
        let hasPreview = canPreview && !item.artist.isEmpty && !item.title.isEmpty
        return ScrollView {
            VStack(spacing: 0) {
                Color.clear.aspectRatio(1.22, contentMode: .fit).frame(maxWidth: 520)
                    .overlay {
                        GeometryReader { geo in
                            AlbumThumbnail(session: session, id: "", side: geo.size.width, tile: "group:" + (item.group ?? ""))
                                .position(x: geo.size.width / 2, y: geo.size.height / 2)
                        }.clipped()
                    }
                    .overlay {
                        LinearGradient(stops: [
                            .init(color: .clear, location: 0.52),
                            .init(color: colors.canvas.opacity(0.95), location: 0.92),
                            .init(color: colors.canvas, location: 1)
                        ], startPoint: .top, endPoint: .bottom)
                    }
                    .overlay(alignment: .top) { editionBar(item, pinned: false) }
                    .overlay(alignment: .bottom) {
                        Text(item.title).font(.title2.bold()).multilineTextAlignment(.center)
                            .lineLimit(2).padding(.horizontal, 16).accessibilityAddTraits(.isHeader)
                    }
                VStack(spacing: 6) {
                    if !item.artist.isEmpty {
                        Text(item.artist).font(.body.weight(.medium)).foregroundStyle(colors.accent)
                            .multilineTextAlignment(.center).padding(.top, 8)
                    }
                    if !statusText.isEmpty {
                        Text(statusText).font(.subheadline).foregroundStyle(colors.muted).multilineTextAlignment(.center)
                    }
                    HStack(spacing: 10) {
                        if canRequest {
                            Button { confirm = true } label: {
                                HStack(spacing: 6) {
                                    AppGlyph(name: "download").frame(width: 18, height: 18)
                                    Text("Request album").font(.headline)
                                }.frame(minWidth: 140, minHeight: 44).padding(.horizontal, 14)
                                    .foregroundStyle(colors.onAction)
                                    .phoneSurface(colors.action, in: Capsule(), role: .action)
                            }.buttonStyle(.plain)
                        }
                        if hasPreview {
                            MixSampleButton(session: session, player: player, sample: item, expired: expired,
                                            weekly: weekly, onCard: true)
                                .frame(minHeight: 44)
                        }
                    }.padding(.vertical, 10)
                    if !receipt.isEmpty {
                        Text(receipt).font(.subheadline).foregroundStyle(colors.accent)
                            .multilineTextAlignment(.center).padding(.bottom, 6)
                    } else if sending {
                        ProgressView().padding(.bottom, 6)
                    }
                }.padding(.horizontal, 18)
                Divider().background(colors.line).padding(.horizontal, 18).padding(.vertical, 6)
                VStack(alignment: .leading, spacing: 10) {
                    if editionError {
                        HStack {
                            Text("Couldn’t load editions.").foregroundStyle(colors.muted)
                            Spacer()
                            Button("Retry") { editionAttempt += 1 }.listeningSecondary()
                        }
                    } else if let editions {
                        if editions.isEmpty {
                            Text("No track list available for this album.").foregroundStyle(colors.muted)
                        } else {
                            let activeEdition = selected ?? editions[0]
                            HStack {
                                Text("Tracks").font(.headline)
                                Spacer()
                                if let count = songs?.count, count > 0 {
                                    Text(count == 1 ? "1 track" : "\(count) tracks").font(.subheadline).foregroundStyle(colors.muted)
                                }
                            }
                            if editions.count > 1 {
                                PhoneSettingsChoice(
                                    label: "Edition (\(editions.count))",
                                    options: editions,
                                    selection: Binding(
                                        get: { activeEdition },
                                        set: { picked in
                                            guard !sending, picked != selected else { return }
                                            songs = nil
                                            songError = false
                                            selected = picked
                                            songAttempt += 1
                                        }
                                    ),
                                    name: { $0.description }
                                )
                            } else {
                                Text(activeEdition.description).font(.caption).foregroundStyle(colors.muted)
                            }
                            if let selected {
                                phoneRemoteTrackList(selected)
                            }
                        }
                    } else {
                        HStack(spacing: 8) {
                            ProgressView()
                            Text("Loading track list…").foregroundStyle(colors.muted)
                        }.padding(.vertical, 8)
                    }
                    if let notes, !notes.summary.isEmpty || !notes.tags.isEmpty {
                        if !notes.summary.isEmpty {
                            Divider().background(colors.line).padding(.vertical, 8)
                            Button { readingAbout = true } label: {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text("About this album").font(.headline).foregroundStyle(colors.text)
                                    Text(notes.summary).font(.subheadline).foregroundStyle(colors.muted)
                                        .lineLimit(3).multilineTextAlignment(.leading)
                                }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                        }
                        if !notes.tags.isEmpty {
                            Text("Genres").font(.headline).padding(.top, 6)
                            Text(notes.tags.joined(separator: " · ")).font(.subheadline).foregroundStyle(colors.muted)
                        }
                    }
                }.padding(.horizontal, 18).padding(.bottom, 28)
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) { editionBar(item, pinned: true) }
        .background(colors.canvas.ignoresSafeArea())
        .foregroundStyle(colors.text)
        .sheet(isPresented: $readingAbout) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("About this album").font(.title3.bold()).foregroundStyle(colors.accent)
                    Spacer()
                    Button(language[.close]) { readingAbout = false }.frame(minHeight: 44)
                }
                ScrollView {
                    Text(notes?.summary ?? "").frame(maxWidth: .infinity, alignment: .leading)
                }
            }.padding(20).foregroundStyle(colors.text).background(colors.canvas.ignoresSafeArea())
        }
    }

    @ViewBuilder private func phoneRemoteTrackList(_ edition: AlbumEdition) -> some View {
        if songError {
            HStack {
                Text("Couldn’t load tracks.").foregroundStyle(colors.muted)
                Spacer()
                Button("Retry") { songAttempt += 1 }.listeningSecondary()
            }
        } else if let songs {
            if songs.isEmpty {
                Text("No tracks listed.").foregroundStyle(colors.muted)
            } else {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(songs.indices, id: \.self) { index in
                        let song = songs[index]
                        let sample = canPreview ? samples[index] : nil
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 8) {
                                if !flames.isEmpty { FlameIcon(tier: song.recording.flatMap { flames[$0] }) }
                                Text(song.number).font(.subheadline.monospacedDigit())
                                    .foregroundStyle(colors.muted).frame(minWidth: 24)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(song.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(2)
                                    if !song.duration.isEmpty {
                                        Text(song.duration).font(.caption).foregroundStyle(colors.muted)
                                    }
                                }.frame(maxWidth: .infinity, alignment: .leading)
                                if let sample {
                                    MixSampleButton(session: session, player: player, sample: sample, expired: expired,
                                                    weekly: weekly, onCard: true).frame(width: 44)
                                }
                            }.padding(.vertical, 8)
                            if let recording = sample?.recording {
                                SongRequestButton(session: session, player: player, song: recording,
                                                  receipts: $songReceipts, expired: expired)
                            }
                        }
                        if index + 1 < songs.count { Divider().background(colors.line) }
                    }
                }
            }
        } else {
            ProgressView().padding(.vertical, 8)
        }
    }
    #endif

    private func back(_ scroll: ScrollViewProxy) {
        guard !sending else { return }
        guard let selected else { close(); return }
        self.selected = nil
        songAttempt += 1
        scroll.scrollTo(selected.release, anchor: .center)
        focused = selected.release
    }

    @MainActor
    private func load<T: Sendable>(_ fetch: () async throws -> [T], into rows: Binding<[T]?>, failed: Binding<Bool>) async {
        do {
            let result = try await fetch()
            try Task.checkCancellation()
            rows.wrappedValue = result
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { failed.wrappedValue = true } }
    }

    private var canRequest: Bool {
        guard let item, item.requestable, !item.requested, !item.artist.isEmpty, receipt.isEmpty, !sending,
              editions != nil || editionError else { return false }
        return editions?.contains(where: { $0.owned }) != true
    }

    private func remote(_ item: CatalogItem) -> some View {
        HStack(alignment: .top, spacing: television ? 32 : 14) {
            AlbumThumbnail(session: session, id: "", side: television ? 190 : 94, tile: "group:" + (item.group ?? ""))
            VStack(alignment: .leading, spacing: 12) {
                Text(item.artist).foregroundStyle(.tint)
                if !item.context.isEmpty { Text(item.context).foregroundStyle(.secondary) }
                if item.requested { Text("Requested") }
                else if selected == nil && canRequest { Button("Request album") { confirm = true } }
                WebDetail(url: session.webAlbum(item.group), label: "Open album in web app")
                if let notes {
                    if !notes.tags.isEmpty { Text(notes.tags.joined(separator: " · ")).foregroundStyle(.secondary) }
                    if !notes.summary.isEmpty {
                        Button(expanded ? "Less" : "About") { expanded.toggle() }
                        if expanded {
                            Text(notes.summary)
                            #if os(tvOS)
                            .focusable()
                            #endif
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private func library(_ pin: Pin) -> some View {
        Text("In your library").font(.headline)
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                #if os(iOS)
                AlbumThumbnail(session: session, id: pin.key, side: 60)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                #endif
                VStack(alignment: .leading, spacing: 2) {
                    Text("Current copy").font(.caption.weight(.semibold)).foregroundStyle(.tint)
                    Text(profile.flatMap { $0.copyLabel.isEmpty ? nil : $0.copyLabel } ?? pin.title)
                        .font(.headline).lineLimit(2)
                    if let status = editionStatus {
                        Text("Edition status · \(status.stateLabel)").font(.caption).foregroundStyle(.secondary)
                        if !status.reason.isEmpty { Text(status.reason).font(.caption).foregroundStyle(.secondary) }
                    }
                }
                Spacer(minLength: 0)
            }
            if let status = editionStatus, !television && !session.offlineOnly && permissions.canCurate && !status.busy && !sending {
                HStack(spacing: 8) {
                    if status.canConfirm {
                        Button("Confirm edition") {
                            sending = true
                            receipt = ""
                            Task {
                                defer { sending = false }
                                do {
                                    editionStatus = try await session.confirmAlbumEdition(status)
                                    receipt = "Edition confirmed on DroppedNeedle."
                                } catch DNError.signedOut { expired() }
                                catch { receipt = "Couldn’t confirm edition. Reopen to check." }
                            }
                        }.listeningSecondary()
                    }
                    if status.canUndo {
                        Button("Undo edition change") {
                            sending = true
                            receipt = ""
                            Task {
                                defer { sending = false }
                                do {
                                    editionStatus = try await session.undoAlbumEdition(status)
                                    receipt = "Reverted last edition change."
                                    copyAttempt += 1
                                } catch DNError.signedOut { expired() }
                                catch { receipt = "Couldn’t undo edition change. Reopen to check." }
                            }
                        }.listeningSecondary()
                    }
                    if status.canReset {
                        Button("Let DN choose") {
                            sending = true
                            receipt = ""
                            Task {
                                defer { sending = false }
                                do {
                                    editionStatus = try await session.resetAlbumEdition(status)
                                    receipt = "DroppedNeedle will choose the edition automatically."
                                    copyAttempt += 1
                                } catch DNError.signedOut { expired() }
                                catch { receipt = "Couldn’t reset edition. Reopen to check." }
                            }
                        }.listeningSecondary()
                    }
                }
            }
            if coverTarget != nil && !sending {
                Button("Refresh cover") { confirmCover = true }
                    .listeningSecondary()
                    .alert("Refresh cover on DN?", isPresented: $confirmCover) {
                        Button("Cancel", role: .cancel) {}
                        Button("Refresh") { receipt = ""; sending = true }
                    } message: {
                        Text("Ask DN to fetch new artwork for \(pin.title) from Cover Art Archive for everyone on this server. Local files stay unchanged.")
                    }
            }
            if !television && !session.offlineOnly && permissions.isAdmin && !sending && albumRemoval == nil {
                Divider()
                Text("Library file management").font(.caption).foregroundStyle(.secondary)
                Toggle("Stop Wanted watcher when removing", isOn: $stopWantedOnDelete).font(.caption)
                Button("Remove album from DN library…", role: .destructive) { sharedRemoval = nil; confirmDeleteAlbum = true }
                    .frame(minHeight: 44)
            }
        }
        #if os(iOS)
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #endif
        if copyError { Button("Retry library copies") { copyAttempt += 1 }.listeningSecondary() }
        else if let copies {
            if copies.isEmpty { Text("No other copies found.").font(.caption).foregroundStyle(.secondary) }
            ForEach(copies, id: \.pin.id) { copy in
                HStack(spacing: television ? 24 : 12) {
                    AlbumThumbnail(session: session, id: copy.pin.key, side: television ? 96 : 54)
                        #if os(iOS)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                        #endif
                    Text(copy.description).frame(maxWidth: .infinity, alignment: .leading)
                    Button("Open") { open(copy.pin) }.listeningSecondary()
                }
                #if os(iOS)
                .padding(12)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                #endif
            }
        } else { ProgressView() }
    }

    @ViewBuilder private var catalog: some View {
        Text("Catalog editions").font(.headline)
        if editionAttempt == 0 && item == nil {
            Button("Browse editions") { editionAttempt += 1 }
                #if os(iOS)
                .frame(maxWidth: .infinity)
                #endif
                .listeningSecondary()
        }
        else if editionError { Button("Retry editions") { editionAttempt += 1 }.listeningSecondary() }
        else if let editions {
            if editions.isEmpty {
                Text("No editions found.").foregroundStyle(.secondary)
                albumSample
            }
            else if selected == nil { Text("Select an edition to see its track list.").font(.caption).foregroundStyle(.secondary) }
            ForEach(editions, id: \.release) { edition in
                let active = selected == edition
                #if os(iOS)
                VStack(alignment: .leading, spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        let badges = [
                            profile?.release == edition.release ? "Current copy"
                                : (edition.owned || copies?.contains(where: { $0.release == edition.release }) == true ? "In library" : ""),
                            edition.pinned ? "Pinned" : ""
                        ].filter { !$0.isEmpty }.joined(separator: " · ")
                        if !badges.isEmpty { Text(badges).font(.caption.weight(.semibold)).foregroundStyle(colors.accent) }
                        Text(edition.description).foregroundStyle(colors.text)
                    }
                    HStack(spacing: 8) {
                        if pin != nil, !session.offlineOnly, permissions.canCurate,
                           let status = editionStatus, !status.busy, status.releaseMbid != edition.release {
                            Button("Use edition") {
                                guard !sending else { return }
                                sending = true
                                receipt = ""
                                Task {
                                    defer { sending = false }
                                    do {
                                        useAnyway = false
                                        pendingPlan = try await session.albumEditionPlan(status, releaseMbid: edition.release)
                                    } catch DNError.signedOut { expired() }
                                    catch { receipt = "Couldn’t preview this edition change." }
                                }
                            }.listeningPrimary().disabled(sending)
                        }
                        Button(active ? "Hide" : "Tracks") {
                            songs = nil
                            songError = false
                            selected = active ? nil : edition
                            songAttempt += 1
                        }.listeningSecondary().disabled(sending)
                    }
                }
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(active ? colors.accent.opacity(0.55) : colors.line))
                .id(edition.release)
                #else
                HStack(spacing: 24) {
                    VStack(alignment: .leading) {
                        if profile?.release == edition.release { Text("Current copy").foregroundStyle(.tint) }
                        else if edition.owned || copies?.contains(where: { $0.release == edition.release }) == true {
                            Text("In library").foregroundStyle(.tint)
                        }
                        if edition.pinned { Text("Pinned").foregroundStyle(.tint) }
                        Text(edition.description)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    Button(active ? "Hide" : "Tracks") {
                        songs = nil
                        songError = false
                        selected = active ? nil : edition
                        songAttempt += 1
                    }.disabled(sending).focused($focused, equals: edition.release)
                }.id(edition.release)
                #endif
                if active {
                    if canRequest { Button("Request this edition") { confirm = true }.listeningPrimary() }
                    trackList(edition)
                }
            }
        } else { ProgressView() }
    }

    private var canPreview: Bool {
        !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false && player.listeningAlong == nil
    }

    @ViewBuilder private var albumSample: some View {
        if canPreview, let item, !item.artist.isEmpty, !item.title.isEmpty {
            MixSampleButton(session: session, player: player, sample: item, expired: expired, weekly: weekly, onCard: true)
        }
    }

    @ViewBuilder private func trackList(_ edition: AlbumEdition) -> some View {
        if songError { Button("Retry track list") { songAttempt += 1 } }
        else if let songs {
            if songs.isEmpty {
                Text("No tracks listed.").foregroundStyle(.secondary)
                if !edition.owned { albumSample }
            }
            ForEach(songs.indices, id: \.self) { index in
                let song = songs[index]
                let sample = canPreview ? samples[index] : nil
                HStack {
                    if !flames.isEmpty { FlameIcon(tier: song.recording.flatMap { flames[$0] }) }
                    Text(song.number).foregroundStyle(.secondary)
                    Text(song.title).frame(maxWidth: .infinity, alignment: .leading)
                    Text(song.duration).foregroundStyle(.secondary)
                    if let sample {
                        MixSampleButton(session: session, player: player, sample: sample, expired: expired, weekly: weekly, onCard: true)
                            .frame(width: television ? 220 : 44)
                    }
                }
                #if os(tvOS)
                .focusable(sample == nil)
                #endif
                if let recording = sample?.recording {
                    SongRequestButton(session: session, player: player, song: recording,
                                     receipts: $songReceipts, expired: expired)
                }
            }
        } else { ProgressView() }
    }
}

struct CatalogDetails: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let item: CatalogItem
    let expired: () -> Void
    var weekly: WeeklyAlbum? = nil
    var label = "Details"
    @State private var showing = false

    var body: some View {
        if item.kind == .album && item.group != nil {
            Button(label) {
                showing = true
                if let weekly { Task { await session.reportOpened(weekly) } }
            }
                .adaptiveSheet(isPresented: $showing) {
                    AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: { _ in },
                                  item: item, weekly: weekly, close: { showing = false })
                        .padding(television ? 64 : 0)
                }
        }
    }
}
#endif
