#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
#if os(iOS)
import PhotosUI
#endif

struct AccountProfileScreen: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var profile: AccountProfile?
    @State private var connected: ConnectedPlaylists?
    @State private var photo: Data?
    @State private var notice = ""
    @State private var work: Task<Void, Never>?
    @State private var saving = false
    #if os(iOS)
    @State private var flames: AlbumFlameSetting?
    @State private var field: ProfileField?
    @State private var nameListed: Bool?
    @State private var draft = ""
    @State private var draftPhoto: Data?
    @State private var showServer = false
    @State private var picked: PhotosPickerItem?
    private var editing: Bool { field != nil || draftPhoto != nil }
    #else
    private var editing: Bool { false }
    #endif

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 16) {
            HStack {
                if editing { Button("Cancel", action: back).disabled(saving) }
                else { PageAction(label: "Back", icon: "arrow_left", action: back) }
                Text("DN profile").font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                if !editing { PageAction(label: "Refresh", icon: "refresh_cw", action: refresh).disabled(work != nil) }
            }
            if work != nil { ProgressView() }
            if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
            #if os(tvOS)
            HStack(spacing: 60) {
                VStack(alignment: .leading, spacing: 22) {
                    portrait(photo)
                    if let profile { Text(profile.name).font(.title2).lineLimit(2) }
                    Text("Scan to edit your DN profile on your phone.")
                    if let url = session.accountPage { Text(url.absoluteString).font(.caption) }
                }
                if let url = session.accountPage, let qr = linkQR(url.absoluteString) {
                    Image(uiImage: qr).interpolation(.none).resizable().scaledToFit()
                        .frame(maxWidth: 540, maxHeight: 540).accessibilityLabel("Edit DN profile")
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            connectedOptions.disabled(work != nil)
            #else
            if let profile {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        if let field { edit(profile, field) }
                        else if let draftPhoto { preview(profile, draftPhoto) }
                        else { details(profile) }
                    }.frame(maxWidth: .infinity, alignment: .leading).disabled(work != nil)
                }
            }
            #endif
        }
        .padding(television ? 44 : 18)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .onAppear(perform: refresh)
        .onDisappear { work?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    @ViewBuilder private func portrait(_ data: Data?) -> some View {
        if let data, let image = UIImage(data: data) {
            let side: CGFloat = television ? 180 : 104
            Image(uiImage: image).resizable().scaledToFill()
                .frame(width: side, height: side).clipShape(Circle()).accessibilityLabel("Profile photo")
        }
    }

    private func back() {
        guard !saving else { return }
        #if os(iOS)
        if editing { resetDraft(); return }
        #endif
        dismiss()
    }

    private func runChange(write: Bool = false, _ action: @escaping @MainActor () async throws -> Void) {
        guard work == nil else { return }
        saving = write
        notice = ""
        work = Task { @MainActor in
            defer { work = nil; saving = false }
            do { try await action() }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is CancellationError {}
            catch let problem as ProfileProblem { notice = problem.localizedDescription }
            catch {
                notice = write ? "Couldn’t confirm the change. Refresh to check your DN profile."
                    : "Couldn’t load the profile. Try refreshing."
            }
        }
    }

    private func refresh() {
        runChange {
            let current = try await session.accountProfile()
            try Task.checkCancellation()
            profile = current
            photo = nil
            #if os(iOS)
            flames = nil
            do { flames = try await session.albumFlameSetting() }
            catch DNError.signedOut { throw DNError.signedOut }
            catch is CancellationError { throw CancellationError() }
            catch { notice = "Couldn’t load popular track flames. Refresh to try again." }
            #endif
            connected = nil
            do { connected = try await session.connectedPlaylists() }
            catch DNError.signedOut { throw DNError.signedOut }
            catch is CancellationError { throw CancellationError() }
            catch { notice = "Couldn’t load connected app playlists. Refresh to try again." }
            if current.hasPhoto {
                do {
                    if let data = try await session.profilePhoto(current) {
                        photo = try await PortraitFiles.shared.prepare(data, square: true)
                    }
                } catch DNError.signedOut { throw DNError.signedOut }
                catch { notice = "Couldn’t display your photo. Refresh to try again." }
            }
        }
    }

    @ViewBuilder private var connectedOptions: some View {
        if let connected {
            AccountPanel {
                Text("Playlists in connected apps").font(.headline)
                Text("Only affects OpenSubsonic and Jellyfin apps on your DN account.")
                    .font(.subheadline).foregroundStyle(.secondary)
                ForEach(ConnectedPlaylist.allCases, id: \.self) { option in
                    if let enabled = connected[option] {
                        Toggle(option.title, isOn: Binding(get: { enabled }, set: { value in
                            runChange(write: true) {
                                self.connected = try await session.setConnectedPlaylist(connected, option: option, enabled: value)
                            }
                        }))
                    }
                }
            }
        }
    }

    #if os(iOS)
    private func resetDraft() {
        field = nil
        nameListed = nil
        draft = ""
        draftPhoto = nil
        notice = ""
    }

    @ViewBuilder private func details(_ current: AccountProfile) -> some View {
        AccountPanel {
            HStack(spacing: 14) {
                if photo != nil { portrait(photo) }
                else {
                    Image(systemName: "person.fill").font(.title).foregroundStyle(.tint)
                        .frame(width: 72, height: 72).background(.tint.opacity(0.12), in: Circle())
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text(current.name).font(.title3.bold())
                    if current.photoSupported {
                        PhotosPicker(selection: $picked, matching: .images) { Label("Change photo", systemImage: "photo") }
                            .onChange(of: picked) { item in
                                guard let item else { return }
                                picked = nil
                                runChange {
                                    do {
                                        guard let image = try await item.loadTransferable(type: PickedPortrait.self)
                                        else { throw DNError.invalidResponse }
                                        draftPhoto = try await PortraitFiles.shared.prepare(image.bytes, square: true)
                                    } catch { notice = "Choose a still image up to 12 MiB and 20 megapixels." }
                                }
                            }
                    }
                }
                Spacer()
                editIcon(.name, value: current.name)
            }
            ForEach([ProfileField.username, .email], id: \.self) { item in
                if let value = current.value(item) {
                    Divider()
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(item.label).font(.caption).foregroundStyle(.secondary)
                            Text(value.isEmpty ? "Not set" : value)
                        }
                        Spacer()
                        editIcon(item, value: value)
                    }
                }
            }
        }
        if let access = current.libraryAccess {
            AccountPanel {
                Text(access.own ? "Personal library" : "Whole library").font(.headline)
                Text(access.restricted ? "An admin must approve albums you add from this server." :
                        access.own ? "You can add albums from this server without approval." :
                        "New albums appear automatically. Albums you remove stay on the server.")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
        }
        connectedOptions
        RatingSharing(session: session, expired: expired)
        Text("Profile changes apply across your DroppedNeedle devices.").font(.footnote).foregroundStyle(.secondary)
        if let address = session.serverQRAddress {
            Button { showServer = true } label: { Label("Show server QR code", systemImage: "qrcode") }
                .listeningSecondary()
                .sheet(isPresented: $showServer) {
                    VStack(spacing: 18) {
                        Text("Server address").font(.headline)
                        if let image = linkQR(address) {
                            Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                                .padding(20).background(.white).frame(maxWidth: 380)
                                .accessibilityLabel("Server address QR code")
                        }
                        Text(address)
                        Text("Only the address is shared. Sign in on the other device.")
                        Button("Close") { showServer = false }.listeningSecondary()
                    }.padding().listeningSheetSurface()
                }
        }
        if let mode = flames {
            Divider()
            Text("Popular track flames").font(.headline)
            Text("Use ListenBrainz play counts to highlight tracks in OtoHari and DN web.").font(.subheadline)
                .foregroundStyle(.secondary)
            PhoneSettingsChoice(label: "Popular track flames", options: AlbumFlameSetting.allCases,
                selection: Binding(get: { mode }, set: { next in
                    guard mode != next else { return }
                    runChange(write: true) {
                        do {
                            try await session.saveAlbumFlameSetting(mode, next: next)
                            flames = next
                        } catch is AnswerChanged {
                            flames = nil
                            notice = "Flames changed on another device. Refresh to see the latest setting."
                        }
                    }
                }), name: { $0.title })
        }
    }

    private func editIcon(_ item: ProfileField, value: String) -> some View {
        Button { resetDraft(); draft = value; field = item } label: {
            Image(systemName: "pencil").frame(width: 44, height: 44)
        }.accessibilityLabel("Edit " + item.label.lowercased())
    }

    @ViewBuilder private func edit(_ current: AccountProfile, _ item: ProfileField) -> some View {
        let next = item.normalized(draft)
        let shareName = item == .name && nameListed == false && next == current.name
        Text(item.label).font(.headline)
        TextField(item.label, text: $draft).listeningInput()
            .keyboardType(item == .email ? .emailAddress : .default)
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .onChange(of: draft) { _ in notice = "" }
        switch item {
        case .name:
            Text("Everyone on this DN server can see the name you save for Jam invitations and playlist sharing. Use up to 64 characters.")
                .task {
                    do {
                        let visible = try await session.isDisplayNameListed(current)
                        try Task.checkCancellation()
                        nameListed = visible
                    } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                    catch { /* Older servers can still change a name. */ }
                }
            if let nameListed {
                Text(nameListed ? "Listed in the listener directory" : "Your current name is private.").foregroundStyle(.secondary)
            }
        case .username: Text("Use 3–32 letters, digits, periods, underscores or hyphens. This changes your DN sign-in name.")
        case .email: Text("Leave blank to remove your email from DN.")
        }
        Button(shareName ? "Show this name to listeners" : (next == "" ? "Remove email from DN" : "Save to DN")) {
            runChange(write: true) {
                let updated = try await session.updateProfile(current, field: item, raw: draft, shareCurrentName: shareName)
                try Task.checkCancellation()
                if updated.avatarChanged(from: current) { photo = nil }
                profile = updated
                resetDraft()
                notice = "Profile saved to DN."
            }
        }.listeningPrimary().disabled(next == nil || (next == current.value(item) && !shareName))
    }

    @ViewBuilder private func preview(_ current: AccountProfile, _ data: Data) -> some View {
        portrait(data)
        Text("This photo will replace your DN profile photo on all devices.")
        Button("Save photo to DN") {
            runChange(write: true) {
                let updated = try await session.setProfilePhoto(current, png: data)
                try Task.checkCancellation()
                profile = updated
                photo = data
                resetDraft()
                notice = "Profile photo saved to DN."
            }
        }.listeningPrimary()
    }
    #endif
}
#endif
