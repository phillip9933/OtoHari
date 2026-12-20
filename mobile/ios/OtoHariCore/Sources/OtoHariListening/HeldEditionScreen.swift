#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct HeldEditionScreen: View {
    let session: DroppedNeedle.LibrarySession
    let entry: HeldEntry
    let expired: () -> Void
    let confirm: (HeldPlan, Bool) -> Void
    @Environment(\.listeningColors) private var colors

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
            LazyVStack(alignment: .leading, spacing: television ? 28 : 10) {
                if failed {
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Couldn’t verify this edition. The album may have changed.")
                            .font(.subheadline).foregroundStyle(colors.text)
                        Button("Reload editions") { select(nil) }.listeningSecondary()
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    Text("Couldn’t verify this edition. The album may have changed.")
                    Button("Reload editions") { select(nil) }
                    #endif
                } else if let plan {
                    summary(plan)
                } else if let options, release == nil {
                    if !options.note.isEmpty { Text(options.note).font(television ? .body : .subheadline).foregroundStyle(.secondary) }
                    if options.partial { Text("Some editions couldn’t be loaded.").foregroundStyle(.secondary) }
                    if options.choices.isEmpty {
                        Text("No editions available yet.").foregroundStyle(.secondary)
                        #if os(iOS)
                        Button("Reload editions") { select(nil) }.listeningSecondary()
                        #else
                        Button("Reload editions") { select(nil) }
                        #endif
                    }
                    ForEach(options.choices) { choice in
                        let label = choice.label.isEmpty ? choice.id : choice.label
                        #if os(iOS)
                        Button { select(choice) } label: {
                            HStack(spacing: 10) {
                                Text(label).font(.body.weight(.medium)).foregroundStyle(colors.text)
                                    .multilineTextAlignment(.leading)
                                Spacer(minLength: 8)
                                AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                            }
                            .padding(.horizontal, 14).padding(.vertical, 14)
                            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                        }.buttonStyle(.plain)
                        #else
                        Button(label) { select(choice) }
                        #endif
                    }
                } else { ProgressView("Checking edition…") }
            }.padding(television ? 28 : 4)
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
        #if os(iOS)
        Button("Other editions") { select(nil) }.listeningSecondary()
        VStack(alignment: .leading, spacing: 8) {
            Text(match.label).font(.headline).foregroundStyle(colors.accent)
            if let releaseLabel = release?.label, !releaseLabel.isEmpty {
                Text(releaseLabel).font(.subheadline).foregroundStyle(colors.muted)
            }
            Text(match.summary).font(.subheadline).foregroundStyle(colors.text)
            if match.automatic {
                Text("DN will also apply the library folder’s automatic file settings.")
                    .font(.caption).foregroundStyle(colors.muted)
            }
            if !match.tracks.isEmpty {
                Button(songs ? "Hide tracks" : "Show edition tracks") { songs.toggle() }.listeningSecondary()
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        if songs {
            ForEach(match.tracks.indices, id: \.self) { index in
                Text(match.tracks[index])
                    .font(.subheadline).foregroundStyle(colors.text)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
            }
        }
        if match.overrideNeeded {
            VStack(alignment: .leading, spacing: 10) {
                Text("None of the library files match this edition.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                Button { useAnyway.toggle() } label: {
                    Label(useAnyway ? "✓ Use anyway" : "Use anyway",
                          systemImage: useAnyway ? "checkmark.square.fill" : "square")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(useAnyway ? colors.accent : colors.text)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }.buttonStyle(.plain)
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(useAnyway ? colors.accent : colors.line))
        }
        if !match.overrideNeeded || useAnyway {
            Button(match.button) { confirm(match, useAnyway) }.listeningPrimary()
        }
        #else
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
                        .padding(12)
                        .background(focused == index ? Color.primary.opacity(0.15) : Color.clear)
                        .focusable().focused($focused, equals: index)
                }
            }
        }
        if match.overrideNeeded {
            Text("None of the library files match this edition.")
            Button(useAnyway ? "✓ Use anyway" : "Use anyway") { useAnyway.toggle() }
        }
        if !match.overrideNeeded || useAnyway { Button(match.button) { confirm(match, useAnyway) } }
        #endif
    }
}
#endif
