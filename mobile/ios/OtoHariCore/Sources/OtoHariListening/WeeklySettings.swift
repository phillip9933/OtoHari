#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct WeeklySettings: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let close: () -> Void
    @State private var original: DiscoverPreferences?
    @State private var draft: DiscoverPreferences?
    @State private var revision = 0
    @State private var saving: Task<Void, Never>?
    @State private var notice: String?
    @State private var confirm = false

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 28 : 14) {
            HStack {
                Button("Cancel", action: close).disabled(saving != nil)
                Spacer()
                Text("Weekly settings").foregroundStyle(.tint)
                Spacer()
                if let original, let draft, draft != original, notice == nil {
                    Button("Save") {
                        if original.playlists && !draft.playlists { confirm = true }
                        else { save() }
                    }.disabled(saving != nil)
                }
            }
            if let notice {
                Text(notice)
                Button("Reload") { revision += 1 }
            } else if let draft, saving == nil {
                settings(draft)
            } else { ProgressView() }
        }.font(television ? .caption : .body)
        .task(id: revision) {
            notice = nil
            original = nil
            draft = nil
            do {
                let value = try await session.discoverPreferences()
                try Task.checkCancellation()
                original = value
                draft = value
                if value == nil { notice = "Manage weekly settings in DroppedNeedle on this server." }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { notice = "Couldn’t load weekly settings." } }
        }
        .onDisappear { saving?.cancel() }
        #if os(tvOS)
        .onExitCommand { if saving == nil { close() } }
        #endif
        .confirmationDialog("Remove Discover playlists?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Remove and save", role: .destructive) { save() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("DN will remove these generated playlists from your account on all devices. Your own playlists stay.")
        }
    }

    private func settings(_ value: DiscoverPreferences) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text("Changes apply to your DN account. This week’s picks stay the same.")
                Text("New picks each week").font(.headline).foregroundStyle(.tint)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 310 : 130), spacing: television ? 32 : 8)],
                          spacing: television ? 28 : 8) {
                    ForEach(SetDay.allCases, id: \.self) { day in
                        Button(day.rawValue.capitalized) { draft?.day = day }
                            .foregroundStyle(value.day == day ? uiColors.accent : Color.primary)
                            .accessibilityAddTraits(value.day == day ? .isSelected : [])
                    }
                }
                Text("Starts next week at midnight on your server.").foregroundStyle(.secondary)
                Text("How far to explore").font(.headline).foregroundStyle(.tint)
                ForEach(PickDepth.allCases, id: \.self) { depth in
                    Button(depth.label) { draft?.depth = depth }
                        .foregroundStyle(value.depth == depth ? uiColors.accent : Color.primary)
                        .accessibilityAddTraits(value.depth == depth ? .isSelected : [])
                }
                Text(value.depth.explanation).foregroundStyle(.secondary)
                Toggle("Keep Discover playlists in DN", isOn: Binding(
                    get: { value.playlists }, set: { draft?.playlists = $0 }
                ))
                #if os(iOS)
                .toggleStyle(DraftCheckStyle())
                #endif
                Text("Includes your weekly set, From your shelves and Daily Mixes.").foregroundStyle(.secondary)
            }.padding(television ? 28 : 4)
        }
    }

    private func save() {
        guard saving == nil, let original, let draft else { return }
        saving = Task { @MainActor in
            defer { saving = nil }
            do {
                try await session.saveDiscoverPreferences(original, draft: draft)
                if !Task.isCancelled { close() }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is AnswerChanged { notice = "Settings changed on another device. Reload before editing." }
            catch { if !Task.isCancelled { notice = "Couldn’t verify weekly settings. Reload to check." } }
        }
    }
}
#endif
