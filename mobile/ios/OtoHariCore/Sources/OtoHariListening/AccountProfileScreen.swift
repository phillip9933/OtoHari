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
    @Environment(\.listeningColors) private var colors
    @State private var profile: AccountProfile?
    @State private var connected: ConnectedPlaylists?
    @State private var photo: Data?
    @State private var notice = ""
    @State private var work: Task<Void, Never>?
    @State private var saving = false
    #if os(iOS)
    @State private var field: ProfileField?
    @State private var nameListed: Bool?
    @State private var draft = ""
    @State private var draftPhoto: Data?
    @State private var picked: PhotosPickerItem?
    private var editing: Bool { field != nil || draftPhoto != nil }
    #else
    private var editing: Bool { false }
    #endif

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 16) {
            HStack(spacing: 12) {
                if editing {
                    #if os(iOS)
                    PageAction(label: "Cancel", icon: "arrow_left", action: back).disabled(saving)
                    #else
                    Button("Cancel", action: back).disabled(saving)
                    #endif
                } else {
                    PageAction(label: "Back", icon: "arrow_left", action: back)
                }
                Text("DN profile").font(.title2.bold()).foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                if !editing { PageAction(label: "Refresh", icon: "refresh_cw", action: refresh).disabled(work != nil) }
            }
            if work != nil { ProgressView() }
            if !notice.isEmpty {
                HStack(spacing: 10) {
                    AppGlyph(name: "info").frame(width: 18, height: 18).foregroundStyle(colors.accent)
                    Text(notice).font(.subheadline).foregroundStyle(colors.text)
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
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
                    VStack(alignment: .leading, spacing: 16) {
                        if let field { edit(profile, field) }
                        else if let draftPhoto { preview(profile, draftPhoto) }
                        else { details(profile) }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 24).disabled(work != nil)
                }
            }
            #endif
        }
        .padding(television ? 44 : 18)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        #if os(iOS)
        .listeningSheetSurface()
        #endif
        .onAppear(perform: refresh)
        .onDisappear { work?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    @ViewBuilder private func portrait(_ data: Data?, side: CGFloat? = nil) -> some View {
        if let data, let image = UIImage(data: data) {
            let size = side ?? (television ? 180 : 88)
            Image(uiImage: image).resizable().scaledToFill()
                .frame(width: size, height: size).clipShape(Circle())
                .overlay(Circle().stroke(colors.line.opacity(0.6), lineWidth: 1))
                .accessibilityLabel("Profile photo")
        }
    }

    private func profileCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: television ? 18 : 12, content: content)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(television ? 24 : 16)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 16))
    }

    private func initials(for name: String) -> String {
        name.split(whereSeparator: { $0.isWhitespace }).prefix(2)
            .compactMap(\.first).map { String($0).uppercased() }.joined()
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
            profileCard {
                Text("Playlists in connected apps").font(.headline).foregroundStyle(colors.text)
                Text("Only affects OpenSubsonic and Jellyfin apps on your DN account.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                ForEach(Array(ConnectedPlaylist.allCases.enumerated()), id: \.element) { _, option in
                    if let enabled = connected[option] {
                        Rectangle().fill(colors.line.opacity(0.6)).frame(height: 1)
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
        profileCard {
            HStack(spacing: 14) {
                if photo != nil {
                    portrait(photo, side: 76)
                } else {
                    let letters = initials(for: current.name)
                    Group {
                        if !letters.isEmpty {
                            Text(letters).font(.title2.bold()).foregroundStyle(colors.accent)
                        } else {
                            AppGlyph(name: "user_round").frame(width: 30, height: 30).foregroundStyle(colors.accent)
                        }
                    }
                    .frame(width: 76, height: 76)
                    .background(colors.phoneRaised, in: Circle())
                    .overlay(Circle().stroke(colors.line.opacity(0.6), lineWidth: 1))
                    .accessibilityLabel("Profile photo")
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text(current.name).font(.title3.bold()).foregroundStyle(colors.text)
                    if let username = current.value(.username), !username.isEmpty {
                        Text("@" + username).font(.subheadline).foregroundStyle(colors.muted)
                    } else if let email = current.value(.email), !email.isEmpty {
                        Text(email).font(.subheadline).foregroundStyle(colors.muted)
                    }
                    if current.photoSupported {
                        PhotosPicker(selection: $picked, matching: .images) {
                            Label("Change photo", systemImage: "photo")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(colors.accent)
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .phoneSurface(colors.phoneRaised, in: Capsule(), role: .control)
                        }
                        .frame(minHeight: 44, alignment: .leading)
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
                Spacer(minLength: 4)
            }
            Rectangle().fill(colors.line.opacity(0.6)).frame(height: 1)
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(ProfileField.name.label).font(.caption).foregroundStyle(colors.muted)
                    Text(current.name).font(.body.weight(.medium)).foregroundStyle(colors.text)
                }
                Spacer()
                editIcon(.name, value: current.name)
            }
            ForEach([ProfileField.username, .email], id: \.self) { item in
                if let value = current.value(item) {
                    Rectangle().fill(colors.line.opacity(0.6)).frame(height: 1)
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(item.label).font(.caption).foregroundStyle(colors.muted)
                            Text(value.isEmpty ? "Not set" : value)
                                .font(.body.weight(.medium))
                                .foregroundStyle(value.isEmpty ? colors.muted : colors.text)
                        }
                        Spacer()
                        editIcon(item, value: value)
                    }
                }
            }
        }
        if let access = current.libraryAccess {
            profileCard {
                HStack(spacing: 12) {
                    AppGlyph(name: access.own ? "user_round" : "library_big")
                        .frame(width: 20, height: 20)
                        .foregroundStyle(colors.accent)
                        .frame(width: 38, height: 38)
                        .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 10), role: .control)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Account mode").font(.caption).foregroundStyle(colors.muted)
                        Text(access.own ? "Personal library" : "Whole library")
                            .font(.headline).foregroundStyle(colors.text)
                    }
                    Spacer(minLength: 4)
                    if access.restricted {
                        Text("Approval required")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(colors.accent)
                            .padding(.horizontal, 10).padding(.vertical, 4)
                            .background(colors.phoneRaised, in: Capsule())
                    }
                }
                Text(access.restricted ? "An admin must approve albums you add from this server." :
                        access.own ? "You can add albums from this server without approval." :
                        "New albums appear automatically. Albums you remove stay on the server.")
                    .font(.subheadline).foregroundStyle(colors.muted)
            }
        }
        connectedOptions
        Text("Profile changes apply across your DroppedNeedle devices.")
            .font(.footnote).foregroundStyle(colors.muted).padding(.horizontal, 4)
    }

    private func editIcon(_ item: ProfileField, value: String) -> some View {
        Button { resetDraft(); draft = value; field = item } label: {
            AppGlyph(name: "pencil").frame(width: 18, height: 18)
                .foregroundStyle(colors.accent)
                .frame(width: 44, height: 44)
                .phoneSurface(colors.phoneRaised, in: Circle(), role: .control)
                .contentShape(Circle())
        }.buttonStyle(.plain).accessibilityLabel("Edit " + item.label.lowercased())
    }

    @ViewBuilder private func edit(_ current: AccountProfile, _ item: ProfileField) -> some View {
        let next = item.normalized(draft)
        let shareName = item == .name && nameListed == false && next == current.name
        profileCard {
            Text(item.label).font(.headline).foregroundStyle(colors.text)
            TextField(item.label, text: $draft).listeningInput()
                .keyboardType(item == .email ? .emailAddress : .default)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onChange(of: draft) { _ in notice = "" }
            switch item {
            case .name:
                Text("Everyone on this DN server can see the name you save for Jam invitations and playlist sharing. Use up to 64 characters.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                    .task {
                        do {
                            let visible = try await session.isDisplayNameListed(current)
                            try Task.checkCancellation()
                            nameListed = visible
                        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                        catch { /* Older servers can still change a name. */ }
                    }
                if let nameListed {
                    Text(nameListed ? "Listed in the listener directory" : "Your current name is private.")
                        .font(.caption).foregroundStyle(colors.muted)
                }
            case .username:
                Text("Use 3–32 letters, digits, periods, underscores or hyphens. This changes your DN sign-in name.")
                    .font(.subheadline).foregroundStyle(colors.muted)
            case .email:
                Text("Leave blank to remove your email from DN.")
                    .font(.subheadline).foregroundStyle(colors.muted)
            }
            HStack(spacing: 10) {
                Button("Cancel", action: back).listeningSecondary().disabled(saving)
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
        }
    }

    @ViewBuilder private func preview(_ current: AccountProfile, _ data: Data) -> some View {
        profileCard {
            portrait(data, side: 120)
            Text("This photo will replace your DN profile photo on all devices.")
                .font(.subheadline).foregroundStyle(colors.muted)
            HStack(spacing: 10) {
                Button("Cancel", action: back).listeningSecondary().disabled(saving)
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
        }
    }
    #endif
}
#endif
