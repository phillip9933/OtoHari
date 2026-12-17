#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct HeldEditionScreen: View {
    let session: DroppedNeedle.LibrarySession
    let entry: HeldEntry
    let expired: () -> Void
    let confirm: (HeldPlan, Bool) -> Void

    @State private var revision = UUID()
    @State private var options: HeldEditions?
    @State private var release: HeldRelease?
    @State private var plan: HeldPlan?
    @State private var failed = false
    @State private var useAnyway = false
    @State private var songs = false
    @FocusState private var focused: Int?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                if failed {
                    Text("Couldn’t verify this edition. The album may have changed.")
                    Button("Reload editions") { select(nil) }
                } else if let plan {
                    summary(plan)
                } else if let options, release == nil {
                    if !options.note.isEmpty { Text(options.note).foregroundStyle(.secondary) }
                    if options.partial { Text("Some editions couldn’t be loaded.") }
                    if options.choices.isEmpty {
                        Text("No editions available yet.")
                        Button("Reload editions") { select(nil) }
                    }
                    ForEach(options.choices) { choice in
                        Button(choice.label.isEmpty ? choice.id : choice.label) { select(choice) }
                    }
                } else { ProgressView("Checking edition…") }
            }.padding(television ? 28 : 6)
        }
        .id(revision)
        .task(id: revision) {
            do {
                if let options, let release {
                    let candidate = try await session.heldPlan(options, release: release)
                    try Task.checkCancellation()
                    plan = candidate
                } else {
                    let response = try await session.heldEditions(entry)
                    try Task.checkCancellation()
                    options = response
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func select(_ choice: HeldRelease?) {
        if choice == nil { options = nil }
        release = choice
        failed = false
        plan = nil
        useAnyway = false
        songs = false
        revision = UUID()
    }

    @ViewBuilder private func summary(_ match: HeldPlan) -> some View {
        Button("Other editions") { select(nil) }
        Text(match.label).font(.headline)
        Text(release?.label ?? "").foregroundStyle(.secondary)
        Text(match.summary)
        if match.automatic { Text("DN will also apply the library folder’s automatic file settings.") }
        if !match.tracks.isEmpty {
            Button(songs ? "Hide tracks" : "Show edition tracks") { songs.toggle() }
            if songs {
                ForEach(match.tracks.indices, id: \.self) { index in
                    Text(match.tracks[index])
                        #if os(tvOS)
                        .padding(12)
                        .background(focused == index ? Color.primary.opacity(0.15) : Color.clear)
                        .focusable().focused($focused, equals: index)
                        #endif
                }
            }
        }
        if match.overrideNeeded {
            Text("None of the library files match this edition.")
            Button(useAnyway ? "✓ Use anyway" : "Use anyway") { useAnyway.toggle() }
        }
        if !match.overrideNeeded || useAnyway { Button(match.button) { confirm(match, useAnyway) } }
    }
}
#endif
