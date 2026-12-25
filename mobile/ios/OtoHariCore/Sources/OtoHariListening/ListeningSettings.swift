#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct ListeningSettings: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    @State private var original: ListeningPreferences?
    @State private var draft: ListeningPreferences?
    @State private var revision = 0
    @State private var saving: Task<Void, Never>?
    @State private var notice: String?
    @State private var confirm = false
    @State private var refreshing: Task<Void, Never>?
    @State private var mixStatus = ""

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 26 : 14) {
            #if os(iOS)
            SubpageHeader(title: "Listening preferences", eyebrow: "Account", backLabel: "Cancel",
                          backDisabled: saving != nil, back: { if saving == nil { dismiss() } }) {
                if let original, let draft, original != draft, notice == nil {
                    Button("Save to DN") {
                        if original.flags[.mix] == false && draft.flags[.mix] == true { confirm = true }
                        else { save() }
                    }
                    .listeningPrimary()
                    .disabled(saving != nil || refreshing != nil)
                }
            }
            #else
            HStack {
                Button("Cancel") { dismiss() }.disabled(saving != nil)
                Spacer()
                if let original, let draft, original != draft, notice == nil {
                    Button("Save to DN") {
                        if original.flags[.mix] == false && draft.flags[.mix] == true { confirm = true }
                        else { save() }
                    }.disabled(saving != nil || refreshing != nil)
                }
            }
            Text("Listening preferences").font(.title2.bold()).foregroundStyle(.tint)
            #endif
            if let notice {
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 28 : 16) {
                        Text(notice)
                        Button("Reload") { revision += 1 }
                            #if os(iOS)
                            .listeningSecondary()
                            #endif
                        ratingSection
                    }.padding(television ? 24 : 4)
                }
            } else if let draft, saving == nil {
                controls(draft)
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        .padding(television ? 44 : 18)
        #if os(iOS)
        .listeningSheetSurface()
        .interactiveDismissDisabled(saving != nil)
        #endif
        .task(id: revision) {
            notice = nil
            draft = nil
            original = nil
            do {
                let value = try await session.listeningPreferences()
                try Task.checkCancellation()
                original = value
                draft = value
                if value == nil { notice = "Manage listening preferences in DroppedNeedle on this server." }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { notice = "Couldn’t load listening preferences." } }
        }
        .onDisappear { saving?.cancel(); refreshing?.cancel() }
        #if os(tvOS)
        .onExitCommand { if saving == nil { dismiss() } }
        #endif
        .modalDialog("Automatically request your personal mix?", isPresented: $confirm) {
            Button("Enable and save") { save() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("DroppedNeedle can request music from your personal mix on your behalf. Your server may require approval.")
        }
    }

    private func controls(_ value: ListeningPreferences) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text("Changes apply to your DroppedNeedle account on all devices.").foregroundStyle(.secondary)
                if let visibility = value.visibility {
                    Text("Now Playing visibility").font(.headline)
                    #if os(iOS)
                    PhoneSettingsChoice(label: "Now Playing visibility", options: PlayVisibility.allCases,
                        selection: Binding(get: { visibility }, set: { draft?.visibility = $0 }), name: { $0.title })
                    #else
                    ForEach(PlayVisibility.allCases, id: \.self) { option in
                        Button((visibility == option ? "✓ " : "") + option.title) { draft?.visibility = option }
                            .accessibilityAddTraits(visibility == option ? .isSelected : [])
                    }
                    #endif
                }
                if let source = value.source {
                    Text("Discovery listening source").font(.headline)
                    #if os(iOS)
                    PhoneSettingsChoice(label: "Discovery listening source", options: DiscoverySource.allCases,
                        selection: Binding(get: { source }, set: { draft?.source = $0 }), name: { $0.title })
                    #else
                    ForEach(DiscoverySource.allCases, id: \.self) { item in
                        Button((source == item ? "✓ " : "") + item.title) { draft?.source = item }
                            .accessibilityAddTraits(source == item ? .isSelected : [])
                    }
                    #endif
                }
                let scrobbling = ListeningOption.allCases.filter {
                    value.flags[$0] != nil && $0 != .mix && $0 != .year
                }
                if !scrobbling.isEmpty || value.customScrobbling != nil {
                    Divider()
                    Text("Scrobbling").font(.headline)
                }
                if let active = value.customScrobbling {
                    Text(active ? "DN forwards plays to custom scrobble servers." : "No custom scrobble servers are active.")
                        .foregroundStyle(.secondary)
                    WebDetail(url: session.scrobbleServersPage, label: "Manage scrobble servers in DN")
                }
                ForEach(scrobbling + [.year, .mix], id: \.self) { option in
                    if option == .mix && value.flags[option] != nil {
                        Divider()
                        Text("Personal mix").font(.headline)
                    }
                    if let flag = value.flags[option] {
                        Toggle(option.title, isOn: Binding(get: { flag }, set: { draft?.flags[option] = $0 }))
                        if option == .mix, let approval = value.approval {
                            Text("Current approval · " + approval).foregroundStyle(.secondary)
                        }
                    }
                }
                if value.flags[.mix] != nil {
                    Text("Refresh uses your connected ListenBrainz account.").foregroundStyle(.secondary)
                    Button("Refresh personal mix", action: refreshMix)
                        #if os(iOS)
                        .listeningSecondary()
                        #endif
                        .disabled(refreshing != nil)
                    if !mixStatus.isEmpty { Text(mixStatus).foregroundStyle(.secondary) }
                }
                ratingSection
            }.padding(television ? 24 : 4)
        }
    }

    @ViewBuilder private var ratingSection: some View {
        if session.libraryAccess != nil && !session.offlineOnly {
            VStack(alignment: .leading, spacing: 10) {
                Text("Song ratings").font(.headline)
                Text("Share one star rating across all verified copies of a recording on your account.")
                    .font(.subheadline).foregroundStyle(.secondary)
                RatingSharing(session: session, expired: expired)
            }
            #if os(iOS)
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            #endif
        }
    }

    private func refreshMix() {
        guard saving == nil, refreshing == nil else { return }
        mixStatus = "Requesting a refresh…"
        refreshing = Task { @MainActor in
            defer { refreshing = nil }
            do {
                let status = try await session.refreshPersonalMix()
                try Task.checkCancellation()
                mixStatus = status.rawValue
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { mixStatus = "Couldn’t confirm the refresh. Try again later." } }
        }
    }

    private func save() {
        guard saving == nil, let original, let draft else { return }
        saving = Task { @MainActor in
            defer { saving = nil }
            do {
                try await session.saveListeningPreferences(original, draft: draft)
                try Task.checkCancellation()
                dismiss()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is AnswerChanged { notice = "Preferences changed on another device. Reload to see them." }
            catch { if !Task.isCancelled { notice = "Couldn’t verify listening preferences. Reload to check." } }
        }
    }
}
#endif
