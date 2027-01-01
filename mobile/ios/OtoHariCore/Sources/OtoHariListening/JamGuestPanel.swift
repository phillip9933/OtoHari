#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

#if os(tvOS)
/// Only the host can reveal a code. Scope the sheet and its transient state to
/// that specific Jam, even when another device changes who is hosting.
struct TVJamGuestShortcut: View {
    let session: DroppedNeedle.LibrarySession
    let page: JamPage?
    let expired: () -> Void

    var body: some View {
        if let page, let jam = page.jam, session.canManageJamGuests(page) {
            GuestKey(session: session, page: page, expired: expired).id(jam.id)
        }
    }

    private struct GuestKey: View {
        let session: DroppedNeedle.LibrarySession
        let page: JamPage
        let expired: () -> Void
        @State private var open = false
        @FocusState private var focused: Bool

        var body: some View {
            Button { open = true } label: {
                Label("Show guest QR", systemImage: "qrcode").lineLimit(1)
            }
            .focused($focused)
            .sheet(isPresented: $open, onDismiss: { focused = true }) {
                JamGuestPanel(session: session, page: page, expired: expired)
                    .buttonStyle(.automatic)
            }
        }
    }
}
#endif

struct JamGuestPanel: View {
    let session: DroppedNeedle.LibrarySession
    let page: JamPage
    let expired: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var door: JamDoor?
    @State private var pending: DoorChange?
    @State private var busy = true
    @State private var work: Task<Void, Never>?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            #if os(iOS)
            HStack {
                PhoneAlbumButton(label: language[.close], icon: "x", raised: false) { dismiss() }
                Text("Guest link").font(.title2.bold()).accessibilityAddTraits(.isHeader)
            }
            #else
            Button("Back") { dismiss() }
            Text("Guest link").font(.title.bold())
            #endif
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 28 : 14) {
                    if busy { ProgressView() }
                    else if let door {
                        if door.restricted {
                            Text("You don’t have permission to show guest links. You can still turn off an existing link.")
                        } else {
                            if let code = door.code {
                                guestDetails(door, code: code)
                            } else { Text("Guest access is off. Create a link for people without an account.") }
                            #if os(iOS)
                            if door.code == nil {
                                Button { pending = .issue } label: {
                                    Label("Create guest link", systemImage: "qrcode").frame(maxWidth: .infinity)
                                }.listeningPrimary()
                            } else {
                                Button("New code") { pending = .issue }.listeningSecondary()
                            }
                            #else
                            Button(door.code == nil ? "Create guest link" : "New code") { pending = .issue }
                            #endif
                        }
                        if door.code != nil || door.restricted {
                            #if os(iOS)
                            Divider()
                            #endif
                            Button("Turn off guest link", role: .destructive) { pending = .disable }.frame(minHeight: 44)
                        }
                    } else { Text("Couldn’t confirm guest access. Reopen the guest link to check it.") }
                }.padding(television ? 32 : 4)
            }
        }
        .padding(television ? 52 : 16)
        #if os(iOS)
        .foregroundStyle(colors.text, colors.muted).tint(colors.accent)
        .background(colors.surface.ignoresSafeArea()).presentationDragIndicator(.visible)
        #endif
        .task { await load(nil) }
        .task(id: door?.code) {
            if door?.code != nil {
                do { try await Task.sleep(nanoseconds: 60_000_000_000) } catch { return }
                dismiss()
            }
        }
        .onDisappear { work?.cancel() }
        .onChange(of: phase) { if $0 != .active { door = nil; dismiss() } }
        .modalDialog(pending == .disable ? "Turn off guest link?" : (door?.code == nil ? "Create guest link?" : "Change guest code?"),
            isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }), presenting: pending) { action in
            Button(action == .disable ? "Turn off link" : (door?.code == nil ? "Create link" : "Change code"),
                   role: action == .disable ? .destructive : nil) { work = Task { await load(action) } }
            Button("Cancel", role: .cancel) {}
        } message: { action in
            if action == .disable { Text("Removes all guests and their waiting songs. Approved songs stay.") }
            else if door?.code != nil { Text("The old code stops working. Clears everyone waiting at the door. Joined guests stay.") }
            else { Text("Anyone with the link and code can search library titles and artists and suggest songs. Guests can’t stream music.") }
        }
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
    }

    private func guestDetails(_ door: JamDoor, code: String) -> some View {
        let layout = television ? AnyLayout(HStackLayout(spacing: 48)) : AnyLayout(VStackLayout(spacing: 12))
        return layout {
            if let link = door.qr, let qr = linkQR(link) {
                Image(uiImage: qr).interpolation(.none).resizable().scaledToFit()
                    .frame(width: television ? 320 : 210).privacySensitive()
                    .accessibilityLabel("Scan to join the Jam")
            } else { Text("Can’t display the QR code.") }
            VStack(alignment: .leading) {
                Text(code).font(.largeTitle.monospacedDigit()).privacySensitive()
                if door.waiting { Text(television ? "Guests need your approval in Listeners." : "Approve guests under People.") }
                Text("Scan and enter the code to suggest songs. This screen hides after a minute. The link stays on.")
            }
        }
    }

    @MainActor private func load(_ change: DoorChange?) async {
        let expected = door
        busy = true
        door = nil
        defer { busy = false }
        do {
            let response = try await session.guestDoor(page, change: change, expected: expected)
            guard !Task.isCancelled, phase == .active else { return }
            if change == .disable { dismiss() } else { door = response }
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { door = nil }
    }
}
#endif
