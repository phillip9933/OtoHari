#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TrackPicker: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var draft: TrackSelection
    let add: ([Track]) -> Void
    var cancel: (() -> Void)? = nil
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    #if os(tvOS)
    @State private var actions = false
    #endif

    var body: some View {
        VStack(spacing: television ? 20 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: cancel == nil ? "Cancel" : "Back", icon: "arrow_left", raised: false, action: cancel ?? close)
                Text("Select tracks").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
            }
            selection
            PhoneSelectionBar(count: draft.count, busy: false, notice: "", cancel: nil,
                all: { draft.all() }, clear: { draft.clear() },
                play: { submit { player.play($0, at: 0, session: session) } },
                shuffle: { submit { player.playShuffled($0, session: session) } },
                next: { submit { player.enqueue($0, placement: .next, session: session) } },
                upNext: { submit { player.enqueue($0, placement: .upNext, session: session) } },
                queue: { submit { player.enqueue($0, placement: .end, session: session) } }) {
                if !session.offlineOnly {
                    Button { add(draft.selected()) } label: { Label("Add to playlist", systemImage: "music.note.list") }
                }
                if let store = player.downloads {
                    DownloadControl(store: store, tracks: draft.selected())
                }
            }
            #else
            HStack {
                Button(actions || cancel != nil ? "Back" : "Cancel", action: back)
                Spacer()
                Text("\(draft.count) of \(draft.rows.count) loaded").foregroundStyle(.tint)
            }
            if actions {
                options(draft.selected())
            } else {
                selection
            }
            #endif
        }
        #if os(tvOS)
        .font(.caption)
        .onExitCommand(perform: back)
        #endif
    }

    private var selection: some View {
        CheckRows(entries: draft.rows, count: draft.count, contains: { draft.contains($0) },
                  toggle: { draft.toggle($0) }, title: { $0.title },
                  subtitle: { [$0.artistName, $0.albumTitle].filter { !$0.isEmpty }.joined(separator: " · ") },
                  all: { draft.all() }, clear: { draft.clear() },
                  action: "Actions", next: {
                      #if os(tvOS)
                      actions = true
                      #endif
                  }, inlineBar: true)
    }

    #if os(iOS)
    private func submit(_ action: ([Track]) -> Void) {
        let tracks = draft.selected()
        guard !tracks.isEmpty else { return }
        action(tracks)
        close()
    }
    #else
    private func back() {
        if actions { actions = false } else { (cancel ?? close)() }
    }

    private func options(_ tracks: [Track]) -> some View {
        ScrollView {
            VStack(spacing: 28) {
                Button("Play") { player.play(tracks, at: 0, session: session); close() }
                Button("Shuffle") { player.playShuffled(tracks, session: session); close() }
                TelevisionQueueActions(player: player, tracks: tracks, close: close)
                if !session.offlineOnly { Button("Add to playlist") { add(tracks) } }
                if let store = player.downloads { DownloadControl(store: store, tracks: tracks) }
            }.padding(30)
        }
    }
    #endif
}

private struct CheckRows<Item>: View {
    let entries: [Item]
    let count: Int
    let contains: (Int) -> Bool
    let toggle: (Int) -> Void
    let title, subtitle: (Item) -> String
    let all, clear: () -> Void
    let action: String
    let next: () -> Void
    var inlineBar = false
    @Environment(\.listeningColors) private var colors
    @FocusState private var focus: Int?

    var body: some View {
        #if os(tvOS)
        HStack(alignment: .top, spacing: 36) {
            rows
            VStack(spacing: 26) { choices }.frame(maxHeight: .infinity, alignment: .top).focusSection()
        }
        #else
        VStack(spacing: 10) {
            rows
            if !inlineBar {
                Divider().overlay(colors.line)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        Button("Select all", action: all).listeningSecondary()
                        Button("Clear", action: clear).listeningSecondary()
                        Spacer(minLength: 4)
                        Button(action, action: next).listeningPrimary().disabled(count == 0)
                    }
                    VStack(spacing: 8) {
                        HStack(spacing: 8) {
                            Button("Select all", action: all).listeningSecondary()
                            Button("Clear", action: clear).listeningSecondary()
                        }
                        Button(action, action: next).listeningPrimary().disabled(count == 0)
                    }
                }
                .padding(.top, 2)
            }
        }
        #endif
    }

    private var choices: some View {
        Group {
            Button("Select all", action: all)
            Button("Clear", action: clear)
            Button(action, action: next).disabled(count == 0)
        }
    }

    private var rows: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: television ? 22 : 8) {
                    ForEach(entries.indices, id: \.self) { i in
                        row(i).focused($focus, equals: i).id(i)
                    }
                }.padding(television ? 30 : 4)
            }
            .onAppear {
                if let index = entries.indices.first(where: contains) ?? (television ? entries.indices.first : nil) {
                    proxy.scrollTo(index, anchor: .center)
                    if television { focus = index }
                }
            }
        }
    }

    private func row(_ i: Int) -> some View {
        let picked = contains(i)
        #if os(iOS)
        return Button { toggle(i) } label: {
            HStack(spacing: 12) {
                Image(systemName: picked ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(picked ? colors.accent : colors.muted)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title(entries[i])).font(.body.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                    let sub = subtitle(entries[i])
                    if !sub.isEmpty {
                        Text(sub).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                Text("\(i + 1)").font(.caption.monospacedDigit()).foregroundStyle(colors.muted)
            }
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
            .phoneSurface(picked ? colors.accent.opacity(0.14) : colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(picked ? colors.accent : colors.line))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(picked ? .isSelected : [])
        #else
        return Button { toggle(i) } label: {
            HStack {
                Image(systemName: picked ? "checkmark.circle.fill" : "circle").accessibilityHidden(true)
                VStack(alignment: .leading) {
                    Text(title(entries[i])).font(.headline).lineLimit(1)
                    Text(subtitle(entries[i])).lineLimit(1).opacity(0.8)
                }
                Spacer()
                Text("\(i + 1)").monospacedDigit()
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        }
        .accessibilityAddTraits(picked ? .isSelected : [])
        #endif
    }
}

struct CollectionPicker: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let layout: HomeLayout
    @Binding var draft: CollectionSelection
    let expired: () -> Void
    let add: ([Track]) -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var review: TrackSelection?
    @State private var pending = false
    @State private var message: String?

    var body: some View {
        if let tracks = $review.whilePresented() {
            TrackPicker(session: session, player: player, draft: tracks, add: add, cancel: { review = nil }, close: close)
        } else {
            VStack(alignment: .leading, spacing: television ? 20 : 12) {
                #if os(iOS)
                HStack(spacing: 10) {
                    PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false, action: back)
                    Text("Select music").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                    Spacer()
                    Text("\(draft.count) of \(draft.rows.count) loaded")
                        .font(.caption.weight(.medium)).foregroundStyle(colors.accent)
                }
                #else
                HStack {
                    Button("Cancel", action: back)
                    Spacer()
                    Text("\(draft.count) of \(draft.rows.count) loaded").foregroundStyle(.tint)
                }
                #endif
                if pending {
                    ProgressView("Preparing selected music…")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .task { await load() }
                } else {
                    Text(message ?? "Tracks follow the order you select. Repeated songs are kept.")
                        .font(television ? .caption : .subheadline)
                        .foregroundStyle(.secondary)
                    CheckRows(entries: draft.rows, count: draft.count, contains: { draft.contains($0) },
                              toggle: { draft.toggle($0); message = nil }, title: { $0.title },
                              subtitle: { [$0.label, $0.detail].filter { !$0.isEmpty }.joined(separator: " · ") },
                              all: { draft.all(); message = nil }, clear: { draft.clear(); message = nil },
                              action: "Review tracks", next: { message = nil; pending = true })
                }
            }
            #if os(tvOS)
            .font(.caption)
            .onExitCommand(perform: back)
            #endif
        }
    }

    private func back() {
        if pending { pending = false } else { close() }
    }

    @MainActor private func load() async {
        do {
            let tracks = try await draft.review(session, layout: layout)
            guard !Task.isCancelled, pending else { return }
            review = tracks
        } catch {
            guard !Task.isCancelled, pending else { return }
            switch error {
            case DNError.signedOut: expired()
            case CollectionIssue.empty(let title): message = "No playable library tracks in “\(title)”."
            case CollectionIssue.limit: message = "Too much music. Choose fewer items."
            case is SmartLimit: message = "A smart playlist has too many matches. Narrow its rules."
            default: message = "Couldn’t load the selection. Try again."
            }
        }
        pending = false
    }
}
#endif
