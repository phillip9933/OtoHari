#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct JamButton: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let expired: () -> Void
    var song: Track? = nil
    var library: JamLibrary? = nil
    var menuRow = false
    @State private var open = false
    @Environment(\.listeningColors) private var colors
    var body: some View {
        Group {
            #if os(iOS)
            if menuRow {
                Button { open = true } label: {
                    HStack(spacing: 14) {
                        AppGlyph(name: "users_round").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                        Text(song == nil ? "Jams" : "Add to Jam")
                    }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.plain)
            } else {
                Button { open = true } label: {
                    HStack(spacing: 8) {
                        AppGlyph(name: "users_round").frame(width: 16, height: 16)
                        Text(song == nil ? "Jams" : "Add to Jam")
                    }
                }.listeningSecondary()
            }
            #else
            Button(song == nil ? "Jams" : "Add to Jam") { open = true }
                .font(song == nil ? .caption : .body)
            #endif
        }
            .sheet(isPresented: $open) {
                JamPanel(session: session, player: player, expired: expired, song: song, library: library)
            }
    }
}

private extension JamSong {
    var credit: String? { requester.map { $0.isMe ? "Added by you" : "Added by " + $0.name } }
    var label: String { track.map { $0.title + " · " + $0.artistName } ?? "Unavailable song" }
}

#if os(iOS)
private struct JamPortrait: View {
    let session: DroppedNeedle.LibrarySession
    let profile: AccountProfile?
    let name: String
    let expired: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var photo: UIImage?

    var body: some View {
        ZStack {
            if let photo, profile?.hasPhoto == true {
                Image(uiImage: photo).resizable().scaledToFill()
            } else if let first = name.first, first.isLetter || first.isNumber {
                Text(String(first).uppercased()).font(.headline).foregroundStyle(colors.accent)
            } else {
                AppGlyph(name: "user_round").frame(width: 20, height: 20).foregroundStyle(colors.accent)
            }
        }
        .frame(width: 44, height: 44).background(colors.phoneRaised, in: Circle())
        .clipShape(Circle()).accessibilityHidden(true)
        .task(id: profile?.hasPhoto) {
            photo = nil
            guard let profile, profile.hasPhoto else { return }
            do {
                guard let bytes = try await session.profilePhoto(profile) else { return }
                let data = try await PortraitFiles.shared.prepare(bytes, square: true)
                try Task.checkCancellation()
                photo = UIImage(data: data)
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Missing photos use the listener's initial. */ }
        }
    }
}

extension Jam {
    func localStatus(paused: Bool) -> String {
        if host { return paused ? "Jam paused" : "Hosting here" }
        return paused ? "Paused here" : (playing ? "Listening along" : "Host paused")
    }
}

struct PhoneJamTransport: View {
    @ObservedObject var player: LibraryPlayer
    let host: Bool
    @Environment(\.appLanguage) private var language

    var body: some View {
        HStack(spacing: 12) {
            if host {
                PhoneAlbumButton(label: language[.previous], icon: "skip_back") { player.previous() }
                    .disabled(player.jamPaused).opacity(player.jamPaused ? 0.45 : 1)
                Button { player.pauseJam(!player.jamPaused) } label: {
                    AppGlyph(name: player.jamPaused ? "play_filled" : "pause_filled").frame(width: 24, height: 24)
                }.listeningPrimary().accessibilityLabel(player.jamPaused ? "Resume Jam" : "Pause Jam")
                PhoneAlbumButton(label: language[.next], icon: "skip_forward") { player.next() }
                    .disabled(player.jamPaused).opacity(player.jamPaused ? 0.45 : 1)
            } else {
                Button { player.pauseJam(!player.jamPaused) } label: {
                    Label(player.jamPaused ? "Rejoin live" : "Pause here", systemImage: player.jamPaused ? "play.fill" : "pause.fill")
                }.listeningPrimary()
            }
        }.frame(maxWidth: .infinity)
    }
}
#else
struct JamHostKeys: View {
    @ObservedObject var player: LibraryPlayer
    var body: some View {
        Button(player.jamPaused ? "Resume Jam" : "Pause Jam") { player.pauseJam(!player.jamPaused) }
        if !player.jamPaused {
            HStack {
                Button("Previous") { player.previous() }
                Button("Next") { player.next() }
            }
        }
    }
}
#endif

struct JamPanel: View {
    private enum SectionTab: String, CaseIterable {
        case queue = "Queue", people = "People", settings = "Settings"
    }

    struct Review {
        let title, detail: String
        let action: JamAction
        var queueID: UUID? = nil
        var destructive: Bool {
            switch action {
            case .leave, .clearUpcoming, .remove, .decline, .manage(_, admit: false): return true
            default: return false
            }
        }
    }

    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let expired: () -> Void
    let song: Track?
    let library: JamLibrary?
    @Environment(\.appLanguage) private var language
    @State private var choosing: JamList?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var page: JamPage?
    @State private var directory: [JamListener]?
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var section = SectionTab.queue
    @State private var listenerSearch = ""
    @State private var preview: JamStartPreview?
    @State private var review: Review?
    @State private var transfer: JamPage?
    @State private var work: Task<Void, Never>?
    @State private var message = ""
    @State private var guests = false
    @State private var roster = false
    @State private var selectedSong: Int64?
    private var inDetail: Bool { choosing != nil || directory != nil || roster || selectedSong != nil }
    private var sourceMenu: Bool { !television && song == nil && library != nil && page != nil && page?.jam == nil }
    private var heading: String {
        if let choosing { return choosing.rawValue }
        if !television && page != nil && page?.jam == nil { return "Start a Jam" }
        if directory != nil { return "Invite a listener" }
        return roster ? "Listeners" : (page?.jam?.name ?? "Jams")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack {
                #if os(iOS)
                PhoneAlbumButton(label: language[inDetail ? .back : .close],
                                 icon: inDetail ? "chevron_left" : "x", raised: false, action: back)
                Text(heading).font(.title2.bold()).lineLimit(2).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                if work != nil { ProgressView() }
                else if choosing == nil {
                    PhoneAlbumButton(label: language[.refresh], icon: "refresh_cw", raised: false) {
                        load(people: directory != nil)
                    }
                }
                #else
                Button(inDetail ? "Back" : "Close", action: back)
                Spacer()
                if work != nil { ProgressView() }
                else { Button("Refresh") { load(people: directory != nil) } }
                #endif
            }
            #if os(tvOS)
            Text(heading).font(.title2.bold()).foregroundStyle(.tint).lineLimit(2)
            #else
            if let choosing, let library {
                JamSourcePicker(list: choosing, library: library, session: session, expired: expired) { prepare($0) }
            }
            #endif
            if choosing == nil {
                panelContents
            }
        }
        .padding(television ? 52 : 16)
        #if os(iOS)
        .foregroundStyle(colors.text, colors.muted).tint(colors.accent)
        .background(colors.surface.ignoresSafeArea()).presentationDragIndicator(.visible)
        .sheet(item: $preview) { draft in
            JamReviewSheet(source: draft.source, session: session, player: player, cancel: { preview = nil }) {
                preview = nil
                confirm(Review(title: "Start Jam", detail: draft.source.name,
                               action: .start(draft.source.queue), queueID: draft.queueID))
            }
        }
        #endif
        .disabled(work != nil)
        .interactiveDismissDisabled(work != nil)
        .task(id: phase) {
            guard phase == .active else { return }
            if preview == nil && review == nil && directory == nil && choosing == nil { load() }
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 15_000_000_000) } catch { return }
                if player.listeningAlong == nil && preview == nil && review == nil && directory == nil && choosing == nil && page != nil { load() }
            }
        }
        .task(id: (page?.jam?.steeringWaitMs ?? 0) > 0 && phase == .active) {
            // Live playback already follows Jam events. Otherwise check for the host’s answer.
            while phase == .active && (page?.jam?.steeringWaitMs ?? 0) > 0 && player.listeningAlong == nil {
                do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
                if !Task.isCancelled && preview == nil && review == nil && directory == nil && !guests { load() }
            }
        }
        .onReceive(player.$listeningAlong) { live in
            if let live, work == nil, preview == nil, review == nil { page = live }
        }
        .onChange(of: page?.jam?.id) { _ in
            choosing = nil
            directory = nil
            listenerSearch = ""
            section = .queue
            preview = nil
            roster = false
            selectedSong = nil
        }
        .onChange(of: page?.jam?.revision) { _ in
            if let selectedSong, page?.jam?.upcoming.dropFirst().contains(where: { $0.id == selectedSong }) != true {
                self.selectedSong = nil
            }
        }
        .sheet(isPresented: $guests, onDismiss: { if phase == .active { load() } }) {
            if let page, page.jam?.host == true {
                JamGuestPanel(session: session, page: page, expired: expired)
            } else {
                Button("Back") { guests = false }
            }
        }
        .onDisappear { work?.cancel() }
        .alert("Move playback here?", isPresented: Binding(
            get: { transfer != nil }, set: { if !$0 { transfer = nil } }
        ), presenting: transfer) { selected in
            Button("Move playback here") { host(selected) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("This device will control the Jam. If another music app keeps playing, pause it there.") }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .modalDialog(review?.title ?? "", isPresented: Binding(
            get: { review != nil }, set: { if !$0 { review = nil } }
        ), presenting: review) { pending in
            Button(pending.destructive ? String(pending.title.dropLast()) : "Confirm",
                   role: pending.destructive ? .destructive : nil) { confirm(pending) }
            Button("Cancel", role: .cancel) {}
        } message: { pending in Text(pending.detail) }
    }

    private var panelContents: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 16) {
                if !message.isEmpty { Text(message).foregroundStyle(.secondary) }
                if let directory {
                    if directory.isEmpty { Text("No one else to invite yet").font(.headline) }
                    Text("Only accounts with a saved display name appear here. Listeners can be offline. People already invited or in this Jam are hidden.")
                        .font(.subheadline).foregroundStyle(.secondary)
                    if directory.isEmpty {
                        Text("Ask them to save a display name in Settings → Profile, then refresh.").foregroundStyle(.secondary)
                    } else {
                        #if os(iOS)
                        if directory.count > 6 || !listenerSearch.isEmpty {
                            JamSearchField(placeholder: "Search listeners", query: $listenerSearch)
                        }
                        #endif
                        let query = listenerSearch.trimmingCharacters(in: .whitespacesAndNewlines)
                        let matches = query.isEmpty ? directory : directory.filter {
                            $0.displayName.localizedCaseInsensitiveContains(query)
                        }
                        if matches.isEmpty { Text("No matches").foregroundStyle(.secondary) }
                        ForEach(matches) { person in
                            #if os(iOS)
                            HStack {
                                Text(person.displayName).font(.body.weight(.medium))
                                Spacer()
                                Button("Invite") { invite(person) }.listeningSecondary()
                                    .accessibilityLabel("Invite " + person.displayName)
                            }
                            #else
                            Button(person.displayName) { invite(person) }
                            #endif
                        }
                    }
                } else if roster, let jam = page?.jam {
                    ForEach(jam.participants) { person in participant(person, host: jam.host) }
                } else if let page {
                    if let jam = page.jam { controls(jam, page: page) } else { start }
                    if television || page.jam == nil || section == .people {
                        invitations(page)
                    }
                }
            }.padding(television ? 32 : 4)
        }
        #if os(iOS)
        .scrollDismissesKeyboard(.interactively)
        #endif
    }

    private func invite(_ person: JamListener) {
        review = Review(title: "Invite to Jam?", detail: person.displayName, action: .invite(person))
    }

    @ViewBuilder private func invitations(_ page: JamPage) -> some View {
        if !page.invites.isEmpty { Text("Invitations").font(.headline) }
        ForEach(page.invites, id: \.jamId) { invite in
            VStack(alignment: .leading, spacing: 8) {
                Text(invite.name + " · " + invite.hostName)
                HStack {
                    if page.jam == nil { Button("Join") { load(.answer(invite, join: true)) }.listeningSecondary() }
                    Button("Decline") { load(.answer(invite, join: false)) }.frame(minHeight: 44)
                }
            }
        }
    }

    private func confirm(_ pending: Review) {
        choosing = nil
        guard !session.offlineOnly, player.downloads?.online != false else {
            message = "Go online to use Jams."
            return
        }
        if case .start(let snapshot) = pending.action, let queueID = pending.queueID {
            guard queueID == player.queueID, let current = player.accountSnapshot(),
                  JamStart(name: "", queue: snapshot)?.matches(current) == true else {
                message = "The queue changed. Choose it again to review."
                return
            }
            load(.start(current))
        } else { load(pending.action) }
    }

    private func prepare(_ source: JamStart, current: Bool = false) {
        preview = JamStartPreview(source: source, queueID: current ? player.queueID : nil)
    }

    @ViewBuilder private var start: some View {
        #if os(iOS)
        if sourceMenu {
            Text("Choose music to share. Your personal queue stays separate.").foregroundStyle(.secondary)
            VStack(spacing: 0) {
                let ready = player.accountSnapshot() != nil
                DirectoryLink(label: "Now Playing queue", icon: "audio_lines", category: true,
                              subtitle: ready ? "From the current song and position" : "Needs 1–500 library songs outside radio") {
                    guard let state = player.accountSnapshot(),
                          let source = JamStart(name: player.queueName?.name ?? "Now Playing queue", queue: state) else {
                        message = "Choose a fully loaded queue of 1–500 library songs outside radio."
                        return
                    }
                    message = ""
                    prepare(source, current: true)
                }.disabled(!ready).opacity(ready ? 1 : 0.65)
                DirectoryLink(label: "Playlist", icon: "list_music", category: true, subtitle: "From the first playable song") {
                    message = ""
                    choosing = .playlists
                }
                DirectoryLink(label: "Saved queue", icon: "list_video", category: true, subtitle: "From the saved song and position") {
                    message = ""
                    choosing = .saved
                }
            }
        } else { currentSource }
        #else
        currentSource
        #endif
    }

    @ViewBuilder private var currentSource: some View {
        Text("Share songs with other listeners. Your own queue stays separate.").foregroundStyle(.secondary)
        #if os(iOS)
        if let song { trackHeading(song, status: "Selected song") }
        Button("Review Jam") {
            guard let state = song.map({ QueueSnapshot(tracks: [$0], index: 0, offsetMs: 0, repeatMode: 0, next: nil) }) ?? player.accountSnapshot(),
                  let source = JamStart(name: song == nil ? "Now Playing queue" : "Selected song", queue: state) else {
                message = "Choose a fully loaded queue of 1–500 library songs outside radio."
                return
            }
            prepare(source, current: song == nil)
        }.listeningPrimary()
        #else
        Button("Start a Jam") {
            guard let source = song.map({ QueueSnapshot(tracks: [$0], index: 0, offsetMs: 0, repeatMode: 0, next: nil) }) ?? player.accountSnapshot() else {
                message = "Choose a fully loaded queue of 1–500 library songs outside radio."
                return
            }
            review = Review(title: "Start a Jam?", detail: "Share from “" + source.tracks[source.index].title +
                "” onward. The Jam starts paused. Choose Play Jam here when ready.", action: .start(source))
        }
        #endif
    }

    @ViewBuilder private func steeringKeys(_ jam: Jam) -> some View {
        #if os(iOS)
        HStack(spacing: 12) {
            PhoneAlbumButton(label: language[.previous], icon: "skip_back") { load(.skip(forward: false)) }
            if jam.seekTarget(forward: false) != nil {
                seekButton(forward: false)
            }
            if jam.seekTarget(forward: true) != nil {
                seekButton(forward: true)
            }
            PhoneAlbumButton(label: language[.next], icon: "skip_forward") { load(.skip(forward: true)) }
        }
        .frame(maxWidth: .infinity).disabled((jam.steeringWaitMs ?? 0) > 0)
        .accessibilityElement(children: .contain).accessibilityLabel("Control Jam playback")
        #else
        HStack {
            Button("Previous") { load(.skip(forward: false)) }
            Button("Next") { load(.skip(forward: true)) }
        }.disabled((jam.steeringWaitMs ?? 0) > 0)
        HStack {
            if jam.seekTarget(forward: false) != nil {
                Button("Back 15s") { load(.seek(forward: false)) }
            }
            if jam.seekTarget(forward: true) != nil {
                Button("Forward 15s") { load(.seek(forward: true)) }
            }
        }
        #endif
        if let wait = jam.steeringWaitMs {
            Text(wait > 0 ? "Waiting for the host’s player…" : "The host’s player hasn’t answered.")
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func controls(_ jam: Jam, page: JamPage) -> some View {
        let localHost = jam.host && player.listeningAlong?.jam?.id == jam.id
        #if os(iOS)
        phonePlayback(jam, page: page, localHost: localHost)
        if typeSize.isAccessibilitySize {
            PhoneSettingsChoice(label: "Jam", options: SectionTab.allCases, selection: $section, name: { $0.rawValue })
        } else {
            Picker("Jam", selection: $section) {
                ForEach(SectionTab.allCases, id: \.self) { item in Text(item.rawValue).tag(item) }
            }.pickerStyle(.segmented).frame(minHeight: 44)
        }
        switch section {
        case .queue:
            if jam.canSteer && !localHost { steeringKeys(jam) }
            if let track = song ?? player.current, player.listeningAlong == nil || song != nil {
                HStack(spacing: 8) {
                    Button(song == nil ? "Add current song" : "Add to Jam") { add(track) }.listeningSecondary()
                    if jam.host && song != nil {
                        Button("Play next") { add(track, next: true) }.listeningSecondary()
                    }
                }
            }
            queue(jam)
        case .people:
            if jam.host {
                VStack(spacing: 0) {
                    DirectoryLink(label: "Invite listeners", icon: "users_round", category: true) { load(people: true) }
                    DirectoryLink(label: "Guest link", icon: "external_link", category: true, subtitle: "For people without an account") {
                        guests = true
                    }
                }
            }
            if !jam.participants.isEmpty { Text("Listeners").font(.headline) }
            ForEach(jam.participants) { person in participant(person, host: jam.host) }
        case .settings:
            if jam.host {
                permission("Song requests", detail: jam.songsWait ? "Host reviews each request" : "Requests approved automatically") {
                    reviewApproval(jam)
                }
                permission("Skip, seek and move songs", detail: jam.membersSteer ? "Host and members" : "Host only") {
                    reviewSteering(jam)
                }
            }
            if player.listeningAlong?.jam?.id == jam.id {
                Button(localHost ? "Stop hosting" : "Stop listening") { player.stopListeningAlong() }.listeningSecondary()
                Text("Your personal queue will return paused.").font(.subheadline).foregroundStyle(.secondary)
            }
            Divider()
            leave(jam)
            Text(jam.host ? "Ends the Jam for everyone." : "Other listeners can keep playing.")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        #else
        if localHost {
            Text(player.jamPaused ? "Jam paused" : "Hosting on this device").foregroundStyle(.secondary)
        } else {
            Text(jam.playing ? "Playing on the host’s device" : (jam.host ? "Jam paused" : "Host paused")).foregroundStyle(.secondary)
        }
        JamQueueLabel(song: jam.upcoming[0], session: session, player: player).foregroundStyle(.tint)
        if let credit = jam.upcoming[0].credit { Text(credit).foregroundStyle(.secondary) }
        if jam.canSteer && !localHost {
            steeringKeys(jam)
        }
        if jam.canHostHere {
            if localHost {
                JamHostKeys(player: player)
                Button("Stop hosting") { player.stopListeningAlong() }
            } else {
                Button(jam.playing ? "Move playback here" : "Play Jam here") {
                    if jam.playing { transfer = page } else { host(page) }
                }
                Text("Play for everyone. Your personal queue will return paused.").foregroundStyle(.secondary)
            }
        }
        if jam.canListenAlong {
            if player.listeningAlong?.jam?.id == jam.id {
                Button(player.jamPaused ? "Rejoin live" : "Pause here") { player.pauseJam(!player.jamPaused) }
                Button("Stop listening") { player.stopListeningAlong() }
            } else {
                Button("Listen along") {
                    if !player.listenAlong(page, session: session) {
                        message = "Use local playback at normal speed and try again."
                    }
                }
                Text("Follow the host on this device. Your own queue will return paused.").foregroundStyle(.secondary)
            }
        }
        if let track = song ?? player.current, player.listeningAlong == nil || song != nil {
            Button(song == nil ? "Add current song" : "Add to Jam") { add(track) }
        }
        if jam.host, let song { Button("Play next in Jam") { add(song, next: true) } }
        if !jam.participants.isEmpty {
            Button("Listeners") { selectedSong = nil; roster = true }
        }
        if jam.host {
            Button("Invite listeners") { load(people: true) }
            Button("Guest link") { selectedSong = nil; guests = true }
            Button(jam.songsWait ? "Approve requests automatically" : "Review requests first") { reviewApproval(jam) }
            Button(jam.membersSteer ? "Only host controls playback" : "Let members skip and move songs") { reviewSteering(jam) }
        }
        leave(jam)
        queue(jam)
        #endif
    }

    private func add(_ track: Track, next: Bool = false) {
        review = Review(title: next ? "Play next in Jam?" : "Add to Jam?", detail: track.title + " · " + track.artistName,
                        action: .add(track, next: next))
    }

    private func reviewApproval(_ jam: Jam) {
        review = Review(title: jam.songsWait ? "Approve requests automatically?" : "Review requests first?",
                        detail: "Applies to new requests only.", action: .requireApproval(!jam.songsWait))
    }

    private func reviewSteering(_ jam: Jam) {
        review = Review(title: jam.membersSteer ? "Limit controls to the host?" : "Allow member controls?",
                        detail: "Covers skipping, seeking and moving songs.", action: .allowSteering(!jam.membersSteer))
    }

    private func leave(_ jam: Jam) -> some View {
        Button(jam.host ? "End Jam" : "Leave Jam", role: .destructive) {
            review = Review(title: jam.host ? "End Jam?" : "Leave Jam?",
                            detail: jam.host ? "This ends the Jam for everyone." : jam.name, action: .leave)
        }
        .frame(minHeight: 44)
    }

    @ViewBuilder private func queue(_ jam: Jam) -> some View {
        if !jam.waiting.isEmpty { Text("Waiting for approval").font(.headline) }
        if jam.approvableIDs.count > 1 {
            Button("Approve all") {
                review = Review(title: "Approve all playable requests?",
                                detail: "Add \(jam.approvableIDs.count) songs to the Jam. Unavailable requests stay pending.",
                                action: .approveAll(jam.approvableIDs))
            }.listeningSecondary()
        }
        ForEach(jam.waiting) { song in
            #if os(iOS)
            phoneSong(song, actionable: jam.host || song.requester?.isMe == true) {
                self.waitingActions(song, host: jam.host)
            }
            #else
            songRow(song)
            if let credit = song.credit { Text(credit).foregroundStyle(.secondary) }
            HStack { self.waitingActions(song, host: jam.host) }
            #endif
        }
        #if os(iOS)
        if jam.upcoming.count == 1 && jam.waiting.isEmpty {
            Text(jam.host ? "No songs up next. Add a song or invite listeners under People." : "No songs up next. Add a song from your library.")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        #endif
        if jam.upcoming.count > 1 { Text("Up next").font(.headline) }
        if jam.host && jam.upcoming.count > 2 {
            Button("Clear up next", role: .destructive) {
                review = Review(title: "Clear up next?",
                                detail: "Remove \(jam.upNextIDs.count) songs for everyone. The current song and pending requests stay.",
                                action: .clearUpcoming(jam.upNextIDs))
            }.frame(minHeight: 44)
        }
        ForEach(jam.upcoming.dropFirst()) { song in upcoming(song, jam: jam) }
    }

    @ViewBuilder private func waitingActions(_ song: JamSong, host: Bool) -> some View {
        if !host && song.requester?.isMe == true {
            Button("Withdraw request", role: .destructive) {
                review = Review(title: "Withdraw request?", detail: song.label, action: .remove(song.id))
            }
        }
        if host {
            if song.track != nil { Button("Approve") { load(.approve(song.id)) } }
            Button("Decline", role: .destructive) {
                review = Review(title: "Decline request?", detail: song.label, action: .decline(song.id))
            }
        }
    }

    @ViewBuilder private func upcoming(_ song: JamSong, jam: Jam) -> some View {
        // Only compute neighboring destinations for the row that is actually open.
        let remove = jam.host || song.requester?.isMe == true
        let actionable = remove || (jam.membersSteer && jam.upcoming.count > 2)
        #if os(iOS)
        phoneSong(song, actionable: actionable) { self.songActions(song, jam: jam, remove: remove) }
        #else
        if actionable {
            Button { selectedSong = selectedSong == song.id ? nil : song.id } label: {
                JamQueueLabel(song: song, session: session, player: player)
            }
        } else {
            songRow(song)
        }
        if let credit = song.credit { Text(credit).foregroundStyle(.secondary) }
        if selectedSong == song.id { self.songActions(song, jam: jam, remove: remove) }
        #endif
    }

    @ViewBuilder private func songActions(_ song: JamSong, jam: Jam, remove: Bool) -> some View {
        if jam.host, player.listeningAlong?.jam?.id == jam.id, !player.jamPaused, song.track != nil,
           let current = jam.upcoming.first {
            Button("Play now") {
                player.playJamSong(jam.id, from: current.id, song: song.id)
                selectedSong = nil
            }
        }
        ForEach(jam.moves(song.id), id: \.direction) { move in
            Button(move.direction == .next ? "Play next" : (move.direction == .earlier ? "Move up" : "Move down")) {
                load(.move(move))
            }
        }
        if remove {
            Button("Remove from Jam", role: .destructive) {
                review = Review(title: "Remove from Jam?", detail: song.label, action: .remove(song.id))
            }
        }
    }

    @ViewBuilder private func participant(_ person: JamPerson, host: Bool) -> some View {
        let name = person.label(profile: television ? nil : page?.myProfile)
        let canManage = host && person.canDismiss
        #if os(iOS)
        HStack(spacing: 12) {
            JamPortrait(session: session, profile: person.isMe ? page?.myProfile : nil, name: name, expired: expired)
                .id(session.sessionScope)
            VStack(alignment: .leading, spacing: 3) {
                Text(name).font(.body.weight(.medium))
                Text(role(person)).font(.subheadline).foregroundStyle(colors.muted)
            }
            Spacer(minLength: 0)
            if canManage {
                more(name) { self.participantActions(person, name: name) }
            }
        }
        #else
        VStack(alignment: .leading) {
            Text(name)
            Text(role(person)).foregroundStyle(.secondary)
        }
        .focusable(!canManage)
        if canManage { self.participantActions(person, name: name) }
        #endif
        if person.privateName {
            Text("Your name is private. Choose a display name in Settings → Profile so others can invite you.")
                .font(.subheadline).foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func participantActions(_ person: JamPerson, name: String) -> some View {
        if person.canAdmit {
            Button("Admit guest") {
                review = Review(title: "Admit guest?", detail: person.name, action: .manage(person, admit: true))
            }
        }
        let title = person.canAdmit ? "Decline guest" : (person.state == "invited" ? "Cancel invitation" : "Remove listener")
        Button(title, role: .destructive) {
            var detail = person.name
            if person.state == "joined" {
                detail = person.guest
                    ? "Removing " + name + " drops their waiting songs, changes the guest code and clears everyone waiting at the door."
                    : "Remove " + name + " and their waiting songs? Approved songs stay."
            }
            review = Review(title: title + "?", detail: detail, action: .manage(person, admit: false))
        }
    }

    #if os(iOS)
    private func seekButton(forward: Bool) -> some View {
        Button { load(.seek(forward: forward)) } label: {
            Image(systemName: forward ? "goforward.15" : "gobackward.15")
                .font(.title3).frame(width: 44, height: 44)
                .phoneSurface(colors.raised, in: Circle(), role: .control)
        }.buttonStyle(.plain).accessibilityLabel(forward ? "Forward 15 seconds" : "Back 15 seconds")
    }

    private func trackHeading(_ track: Track?, status: String, credit: String? = nil) -> some View {
        HStack(spacing: 12) {
            QueueCover(track: track, session: session, player: player, side: 80)
            VStack(alignment: .leading, spacing: 3) {
                Text(status).font(.caption.weight(.semibold)).foregroundStyle(colors.accent)
                Text(track?.title ?? "Unavailable song").font(.headline).lineLimit(2)
                if let track { Text(track.artistName).font(.subheadline).foregroundStyle(colors.muted).lineLimit(2) }
                if let credit { Text(credit).font(.caption).foregroundStyle(colors.muted) }
            }
        }.accessibilityElement(children: .combine)
    }

    @ViewBuilder private func phonePlayback(_ jam: Jam, page: JamPage, localHost: Bool) -> some View {
        let here = player.listeningAlong?.jam?.id == jam.id
        let status = here ? jam.localStatus(paused: player.jamPaused)
                          : (jam.playing ? "Playing on the host’s device" : (jam.host ? "Jam paused" : "Host paused"))
        if let song = jam.upcoming.first { trackHeading(song.track, status: status, credit: song.credit) }
        if jam.canHostHere || jam.canListenAlong {
            if here {
                PhoneJamTransport(player: player, host: localHost)
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    Button {
                        if jam.host {
                            if jam.playing { transfer = page } else { host(page) }
                        } else if !player.listenAlong(page, session: session) {
                            message = "Use local playback at normal speed and try again."
                        }
                    } label: {
                        Label(jam.host ? (jam.playing ? "Move playback here" : "Play Jam here") : "Listen along",
                              systemImage: jam.host ? "play.fill" : "headphones").frame(maxWidth: .infinity)
                    }.listeningPrimary()
                    Text(jam.host ? "Play for everyone. Your personal queue will return paused."
                                  : "Follow the host here. Your personal queue will return paused.")
                        .font(.footnote).foregroundStyle(colors.muted)
                }
            }
        }
    }

    private func permission(_ title: String, detail: String, action: @escaping () -> Void) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body.weight(.medium))
                Text(detail).font(.subheadline).foregroundStyle(colors.muted)
            }
            Spacer(minLength: 0)
            Button("Change", action: action).listeningSecondary().accessibilityLabel("Change " + title)
        }
    }

    private func more<Actions: View>(_ name: String, @ViewBuilder actions: @escaping () -> Actions) -> some View {
        Menu {
            Section { actions() } header: { Text(name) }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20).foregroundStyle(colors.muted)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("More actions for " + name)
    }

    private func phoneSong<Actions: View>(_ song: JamSong, actionable: Bool, @ViewBuilder actions: @escaping () -> Actions) -> some View {
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 3) {
                JamQueueLabel(song: song, session: session, player: player)
                if let credit = song.credit {
                    Text(credit).font(.caption).foregroundStyle(colors.muted).padding(.leading, 54)
                }
            }.accessibilityElement(children: .combine)
            if actionable { more(song.label, actions: actions) }
        }
    }
    #endif

    private func role(_ person: JamPerson) -> String {
        if person.host { return "Host" }
        if person.state == "invited" { return "Invited" }
        if person.canAdmit { return "Waiting at the door" }
        return person.guest ? "Guest" : "Listener"
    }

    private func songRow(_ song: JamSong) -> some View {
        JamQueueLabel(song: song, session: session, player: player)
            #if os(tvOS)
            .focusable()
            #endif
    }

    private func host(_ selected: JamPage) {
        if !player.listenAlong(selected, session: session, hosting: true) {
            message = "Use local playback at normal speed and try again."
        }
    }

    private func back() {
        guard work == nil else { return }
        if choosing != nil { choosing = nil }
        else if directory != nil { directory = nil; listenerSearch = "" }
        else if roster { roster = false }
        else if selectedSong != nil { selectedSong = nil }
        else { dismiss() }
    }

    private func load(_ action: JamAction? = nil, people: Bool = false) {
        guard work == nil else { return }
        guard !session.offlineOnly else { message = "Go online to use Jams."; return }
        message = ""
        work = Task { @MainActor in
            defer { work = nil }
            do {
                if people, let page {
                    directory = try await session.jamListeners(page)
                    return
                }
                directory = nil
                if let action, let page {
                    self.page = try await session.changeJam(page, action)
                    if case .start = action, self.page?.jam?.host != true {
                        message = "Couldn’t confirm a new Jam. Refresh to check before starting another."
                    }
                    if case .leave = action { player.stopListeningAlong() }
                } else {
                    page = try await session.jams()
                }
                if page == nil { message = "Jams need DroppedNeedle 3.5 or later." }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch JamError.changed {
                guard !Task.isCancelled else { return }
                page = nil
                message = "The Jam changed. Refresh to review it."
            }
            catch {
                guard !Task.isCancelled else { return }
                if people {
                    message = "Couldn’t load the listener directory. Try again."
                    return
                }
                page = nil
                message = action == nil ? "Couldn’t load Jams. Try refreshing."
                    : "Couldn’t confirm this change. Refresh to check the Jam."
            }
        }
    }
}
#endif
