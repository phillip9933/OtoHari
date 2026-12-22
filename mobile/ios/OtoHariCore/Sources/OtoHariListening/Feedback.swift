#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct EditStatus: View {
    @ObservedObject var store: SavedMusic
    var id: String? = nil

    var body: some View {
        let edits = store.feedback.outstanding.filter { id == nil || $0.id == id }
        let blocked = edits.filter { $0.state == .blocked }.count
        let waiting = edits.count - blocked
        if store.feedbackUnreadable { Text("Saved ratings and favorites couldn’t be read.").foregroundStyle(.orange) }
        if !edits.isEmpty {
            if store.syncingFeedback {
                Text("Syncing song changes…").foregroundStyle(.secondary)
            } else {
                if store.feedbackOffline {
                    Text("Connect to retry sync.").foregroundStyle(.secondary)
                } else if store.feedbackUnauthorized {
                    Text("Sign-in expired. Song changes haven’t synced.").foregroundStyle(.orange)
                } else if waiting > 0 {
                    Text("Waiting to sync · \(waiting)").foregroundStyle(.secondary)
                }
                if blocked > 0 { Text("Song changes declined by DroppedNeedle · \(blocked)").foregroundStyle(.orange) }
                Button("Retry sync") { store.syncFeedback(manual: true, only: id) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
        }
    }
}

struct Feedback: View {
    let session: DroppedNeedle.LibrarySession
    let track: Track
    let store: SavedMusic?
    let changed: () -> Void
    var compact = false

    var body: some View {
        if let store {
            StoredFeedback(session: session, track: track, store: store, changed: changed, compact: compact)
        } else {
            SongChoices(session: session, track: track, store: nil, changed: changed, compact: compact)
        }
    }
}

private struct StoredFeedback: View {
    let session: DroppedNeedle.LibrarySession
    let track: Track
    @ObservedObject var store: SavedMusic
    let changed: () -> Void
    var compact = false

    var body: some View {
        if !store.ready {
            ProgressView()
        } else if store.keepsFeedback(track.id) {
            if !store.feedbackUnreadable {
                SongChoices(session: session, track: track, store: store, changed: changed, ledger: store.feedback, compact: compact)
            }
            EditStatus(store: store, id: track.id)
        } else {
            SongChoices(session: session, track: track, store: nil, changed: changed, compact: compact)
        }
    }
}

struct SongChoices: View {
    let session: DroppedNeedle.LibrarySession
    let track: Track
    let store: SavedMusic?
    let changed: () -> Void
    var ledger = FeedbackLedger()
    var compact = false
    @Environment(\.listeningColors) private var colors
    var livePlayer: PlayerFeedback? = nil
    @State private var stars: Int?
    @State private var liked: Bool?
    @State private var checking = true
    @State private var favoriteCheck = 0
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        let selection = store == nil ? liked : ledger[track.id, .favorite].map { $0.value == 1 }
        let rating = store == nil ? stars : ledger[track.id, .rating]?.value
        VStack(spacing: 16) {
            #if os(iOS)
            if let control = livePlayer {
                if failed || ledger[track.id, control.field]?.state == .blocked {
                    Button(action: control.open) {
                        Image(systemName: "exclamationmark.circle").foregroundStyle(.orange)
                            .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel("Review song changes")
                } else if control.field == .favorite {
                    heart(selection)
                } else if rating != nil || store != nil {
                    ratingKeys(rating)
                } else {
                    Button("Rate song", action: control.open).frame(minHeight: 44)
                }
            } else if compact {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) { heart(selection); ratingKeys(rating) }
                        .fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading) { heart(selection); ratingKeys(rating) }
                }
                if store != nil && rating == nil {
                    Text("Rating unknown").foregroundStyle(.secondary)
                    Button("Clear rating") { save(.rating, 0) }
                        .listeningSecondary()
                }
            } else {
                phoneChoices(selection, rating: rating)
            }
            #else
            standardChoices(selection, rating: rating)
            #endif
            if livePlayer == nil {
                if busy { ProgressView() }
                if failed { Text("Couldn’t save this change. Try again.").foregroundStyle(.orange) }
            }
        }
        .disabled(busy)
        .task(id: track.id) {
            guard livePlayer?.field != .favorite else { return }
            let before = ledger[track.id, .rating]
            guard store?.online != false, let result = try? await session.rating(track) else { return }
            if let store { try? await store.observe(track.id, .rating, result, before: before) }
            else if !Task.isCancelled { stars = result }
        }
        .task(id: track.id + ":" + String(favoriteCheck)) {
            guard livePlayer?.field != .rating else { return }
            checking = true
            defer { if !Task.isCancelled { checking = false } }
            let before = ledger[track.id, .favorite]
            guard store?.online != false, let result = try? await session.favoriteStatus(track) else { return }
            if let store { try? await store.observe(track.id, .favorite, result ? 1 : 0, before: before) }
            else if !Task.isCancelled { liked = result }
        }
    }

    #if os(iOS)
    @ViewBuilder private func heart(_ selected: Bool?) -> some View {
        if let selected {
            favoriteButton(selected)
        } else if checking {
            ProgressView().frame(width: 44, height: 44).accessibilityLabel("Checking favorite")
        } else {
            Menu {
                Section("Favorite status unknown") {
                    Button { save(.favorite, 1) } label: { Label("Add to favorites", systemImage: "heart.fill") }
                    Button { save(.favorite, 0) } label: { Label("Remove favorite", systemImage: "heart") }
                    if store?.online != false && !session.offlineOnly {
                        Button { favoriteCheck += 1 } label: { Label("Check again", systemImage: "arrow.clockwise") }
                    }
                }
            } label: {
                HStack(spacing: 2) {
                    AppGlyph(name: "heart").frame(width: 19, height: 19)
                    AppGlyph(name: "chevron_down").frame(width: 12, height: 12)
                }.frame(width: 44, height: 44).foregroundStyle(colors.muted)
                    .background(colors.raised, in: Circle()).contentShape(Circle())
            }.accessibilityLabel("Favorite options").accessibilityIdentifier("song-favorite")
        }
    }

    private func favoriteButton(_ selected: Bool) -> some View {
        Button { save(.favorite, selected ? 0 : 1) } label: {
            AppGlyph(name: selected ? "heart_filled" : "heart")
                .frame(width: 19, height: 19).foregroundStyle(selected ? colors.accent : colors.text)
                .frame(width: 44, height: 44).background(colors.raised, in: Circle())
                .overlay { Circle().stroke(colors.line) }.contentShape(Circle())
        }.buttonStyle(.plain)
        .accessibilityLabel(selected ? "Remove favorite" : "Add to favorites")
        .accessibilityIdentifier("song-favorite")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private func ratingKeys(_ rating: Int?) -> some View {
        if rating != nil || store != nil {
            HStack(spacing: 0) {
                ForEach(1...5, id: \.self) { value in
                    let selected = value <= (rating ?? 0)
                    Button { save(.rating, value == rating ? 0 : value) } label: {
                        AppGlyph(name: selected ? "star_filled" : "star")
                            .frame(width: 20, height: 20).foregroundStyle(selected ? colors.accent : colors.muted)
                            .frame(width: 44, height: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    .accessibilityLabel(Text(value == rating ? "Clear rating" : value == 1 ? "Rate 1 star" : "Rate \(value) stars"))
                    .accessibilityAddTraits(value == rating ? .isSelected : [])
                }
            }
        }
    }

    @ViewBuilder private func phoneChoices(_ selection: Bool?, rating: Int?) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Your DroppedNeedle account")
                .font(.caption.weight(.semibold))
                .foregroundStyle(colors.muted)
            if let selection {
                Button { save(.favorite, selection ? 0 : 1) } label: {
                    HStack(spacing: 8) {
                        AppGlyph(name: selection ? "heart_filled" : "heart")
                            .frame(width: 17, height: 17)
                        Text(selection ? "Remove favorite" : "Add to favorites")
                            .font(.subheadline.weight(.semibold))
                    }
                    .foregroundStyle(selection ? colors.accent : colors.text)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(selection ? colors.accent.opacity(0.16) : colors.surface, in: RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(selection ? colors.accent.opacity(0.45) : colors.line, lineWidth: 1))
                    .contentShape(RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selection ? .isSelected : [])
            } else if checking && store == nil {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("Checking favorite…").font(.caption).foregroundStyle(colors.muted)
                }
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    Text(checking ? "Checking favorite…" : "Favorite status unavailable")
                        .font(.caption).foregroundStyle(colors.muted)
                    HStack(spacing: 8) {
                        Button("Add to favorites") { save(.favorite, 1) }
                            .listeningSecondary()
                            .frame(maxWidth: .infinity)
                        Button("Remove favorite") { save(.favorite, 0) }
                            .listeningSecondary()
                            .frame(maxWidth: .infinity)
                    }
                }
            }
            if rating != nil || store != nil {
                Rectangle().fill(colors.line).frame(height: 1)
                HStack {
                    Group {
                        if let rating {
                            Text(rating == 0 ? "Unrated" : "\(rating) of 5")
                                .foregroundStyle(rating > 0 ? colors.accent : colors.muted)
                        } else {
                            Text("Rating unknown").foregroundStyle(colors.muted)
                        }
                    }
                    .font(.caption.weight(.semibold))
                    Spacer(minLength: 8)
                    if rating != 0 {
                        Button { save(.rating, 0) } label: {
                            HStack(spacing: 4) {
                                AppGlyph(name: "x").frame(width: 12, height: 12)
                                Text("Clear rating").font(.caption.weight(.semibold))
                            }
                            .foregroundStyle(colors.text)
                            .padding(.horizontal, 10).padding(.vertical, 6)
                            .background(colors.surface, in: Capsule())
                            .overlay(Capsule().stroke(colors.line, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                    }
                }
                HStack(spacing: 0) {
                    ForEach(1...5, id: \.self) { value in
                        let filled = value <= (rating ?? 0)
                        Button { save(.rating, value == rating ? 0 : value) } label: {
                            AppGlyph(name: filled ? "star_filled" : "star")
                                .frame(width: 22, height: 22)
                                .foregroundStyle(filled ? colors.accent : colors.muted)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text(value == rating ? "Clear rating" : value == 1 ? "Rate 1 star" : "Rate \(value) stars"))
                        .accessibilityAddTraits(value == rating ? .isSelected : [])
                    }
                }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14), role: .panel)
    }

    #endif

    @ViewBuilder private func standardChoices(_ selection: Bool?, rating: Int?) -> some View {
        Group {
            Text("Your DroppedNeedle account").font(.headline)
            if let selection {
                Button { save(.favorite, selection ? 0 : 1) } label: {
                    Label(selection ? "Remove favorite" : "Add to favorites", systemImage: selection ? "heart.fill" : "heart")
                }
            } else if checking && store == nil {
                Text("Checking favorite…").foregroundStyle(.secondary)
            } else {
                Text(checking ? "Checking favorite…" : "Favorite status unavailable").foregroundStyle(.secondary)
                Button("Add to favorites") { save(.favorite, 1) }
                Button("Remove favorite") { save(.favorite, 0) }
            }
            if rating != nil || store != nil {
                if let rating { Text(rating == 0 ? "Unrated" : String(repeating: "★", count: rating)) }
                else { Text("Rating unknown").foregroundStyle(.secondary) }
                HStack(spacing: television ? 22 : 4) {
                    ForEach(1...5, id: \.self) { value in
                        Button("\(value) ★") { save(.rating, value == rating ? 0 : value) }
                            .frame(minWidth: 42, minHeight: 44)
                            .accessibilityLabel(Text(value == rating ? "Clear rating" : value == 1 ? "Rate 1 star" : "Rate \(value) stars"))
                    }
                }
                if rating != 0 { Button("Clear rating") { save(.rating, 0) } }
            }
        }
    }

    private func save(_ field: FeedbackField, _ value: Int) {
        guard !busy else { return }
        if let livePlayer, livePlayer.player.current?.id != track.id { return }
        busy = true
        failed = false
        Task { @MainActor in
            do {
                if let store { try await store.edit(track.id, field, value) }
                else {
                    switch field {
                    case .favorite: liked = try await session.favorite(track, enabled: value == 1)
                    case .rating: stars = try await session.rate(track, stars: value)
                    }
                    if livePlayer != nil {
                        failed = field == .favorite ? liked != (value == 1) : stars != value
                    }
                    changed()
                }
            } catch { failed = true }
            busy = false
        }
    }
}
#endif
