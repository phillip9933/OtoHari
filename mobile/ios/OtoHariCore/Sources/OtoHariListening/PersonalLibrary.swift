#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct AlbumMembership: View {
    let session: DroppedNeedle.LibrarySession
    let access: LibraryAccess
    let pin: Pin
    let place: AlbumPlace?
    let expired: () -> Void
    let changed: () -> Void
    var inMenu = false
    var mine: Int? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors

    @State private var busy = false
    @State private var confirm = false
    @State private var confirmWhole = false
    @State private var problem = false
    @State private var undo: AlbumUndo?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let undo {
                Text("Removed from your library").foregroundStyle(colors.muted)
                HStack {
                    Button("Undo") { restore(undo) }.listeningSecondary()
                    Button("Done") { finish() }.listeningSecondary()
                }.disabled(busy)
            } else if problem || place == nil {
                Button("Check library status again") { problem = false; changed() }.listeningSecondary()
            } else if let place, place != .missing {
                if place != .yours {
                    Text(place.label).foregroundStyle(colors.muted)
                    if access.restricted { Text("Approval is required to play this album.").foregroundStyle(colors.muted) }
                }
                if busy { Text("Updating library…").foregroundStyle(colors.muted) }
                else if place == .yours {
                    if let mine {
                        let label = access.restricted ? "Ask to add whole album" : "Add whole album"
                        Button { confirmWhole = true } label: {
                            Label(label, systemImage: "plus")
                                .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                            .alert(label + "?", isPresented: $confirmWhole) {
                                Button("Cancel", role: .cancel) {}
                                Button(label) { change(.yours, completingPart: mine) }
                            } message: {
                                Text("DroppedNeedle will include all songs and may request missing tracks using your request quota.")
                            }
                    }
                    removeButton
                        .alert("Remove \(pin.title)?", isPresented: $confirm) {
                            Button("Cancel", role: .cancel) {}
                            Button("Remove from my library", role: .destructive) { change(.yours) }
                        } message: {
                            Text("Server files and downloads stay in place." + (access.restricted ? " Adding it again will need approval." : ""))
                        }
                } else {
                    if place == .waiting {
                        Button("Cancel ask") { change(place) }.listeningSecondary()
                    } else {
                        let label = access.restricted ? "Ask to add" : "Add to my library"
                        Button(label) { confirm = true }
                            .listeningSecondary()
                            .alert(label + "?", isPresented: $confirm) {
                                Button("Cancel", role: .cancel) {}
                                Button(label) { change(.server) }
                            } message: {
                                Text("If this album is incomplete, DroppedNeedle may request missing tracks and use your request quota.")
                            }
                    }
                }
            }
        }
    }

    @ViewBuilder private var removeButton: some View {
        if inMenu {
            Divider()
            Button { confirm = true } label: {
                HStack(spacing: 12) {
                    Image(systemName: "minus").frame(width: 18, height: 18).accessibilityHidden(true)
                    Text("Remove from my library")
                }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
        } else {
            Button("Remove from my library") { confirm = true }.listeningSecondary()
        }
    }

    private func finish() {
        if inMenu { dismiss() }
        changed()
    }

    private func restore(_ receipt: AlbumUndo) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do { try await session.restoreAlbums(receipt); finish() }
            catch DNError.signedOut { expired() }
            catch { undo = nil; problem = true }
        }
    }

    private func change(_ before: AlbumPlace, completingPart: Int? = nil) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do {
                undo = try await session.updateAlbum(pin.key, before: before, access: access, completingPart: completingPart).undo
                if undo == nil { finish() }
            }
            catch DNError.signedOut { expired() }
            catch { problem = true }
        }
    }
}

#if os(iOS)
struct SongMembership: View {
    let session: DroppedNeedle.LibrarySession
    let track: Track
    let expired: () -> Void
    let changed: () -> Void
    @State private var place: AlbumPlace?
    @State private var busy = false
    @State private var confirm = false
    @State private var problem = false

    var body: some View {
        if let access = session.libraryAccess, !session.offlineOnly, track.hasDownloadID {
            VStack(alignment: .leading, spacing: 0) {
                if problem {
                    Button("Check library status again", action: changed).listeningSecondary()
                } else if let place, place != .missing {
                    let add = place == .server
                    let label = add ? (access.restricted ? "Ask to add song" : "Add song to my library")
                        : (place == .waiting ? "Cancel song request" : "Remove song from my library")
                    Button { confirm = true } label: {
                        HStack(spacing: 12) {
                            Image(systemName: add ? "plus" : "minus").frame(width: 18, height: 18).accessibilityHidden(true)
                            Text(busy ? "Updating library…" : label)
                        }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(busy)
                        .alert(label + "?", isPresented: $confirm) {
                            Button("Cancel", role: .cancel) {}
                            Button(label, role: add ? nil : .destructive) { change(place, access) }
                        } message: {
                            if place == .yours {
                                Text(track.title + " • The album leaves your library if this is its last song." +
                                     (access.restricted ? " Adding it again will need approval." : ""))
                            } else {
                                Text(track.title + (add ? " • Only this song will be added. Nothing downloads." : ""))
                            }
                        }
                }
            }.task(id: track.id) {
                guard await session.supportsDN36() else { return }
                do { place = try await session.trackPlace(track.id) }
                catch DNError.signedOut { expired() }
                catch { /* Unavailable for non-library sources. */ }
            }
        }
    }

    private func change(_ before: AlbumPlace, _ access: LibraryAccess) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do {
                _ = try await session.changeTrack(track.id, before: before, access: access)
                changed()
            } catch DNError.signedOut { expired() }
              catch { problem = true }
        }
    }
}
#endif

struct CopyActions: View {
    let session: DroppedNeedle.LibrarySession
    let track: Track
    let expired: () -> Void
    let changed: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var review: RecordingCopies?
    @State private var notice = ""
    @State private var busy = false

    @ViewBuilder var body: some View {
        if !session.offlineOnly && session.libraryAccess != nil {
            VStack(alignment: .leading, spacing: 8) {
                if !notice.isEmpty { Text(notice).foregroundStyle(colors.muted) }
                if busy { Text("Checking copies…").foregroundStyle(colors.muted) }
                else if let group = review {
                    ForEach(group.songs) { song in
                        Text("\(song.albumTitle) · \(song.format ?? "") · \(group.ratings[song.id] ?? 0) ★")
                            .foregroundStyle(colors.text)
                    }
                    if group.sharing { Text("One rating for every copy is enabled.").foregroundStyle(colors.muted) }
                    else {
                        #if os(tvOS)
                        Button("Rate all \(group.songs.count) copies") { choosingRating.toggle() }
                            .listeningSecondary()
                        if choosingRating { ratingButtons }
                        #else
                        Menu("Rate all \(group.songs.count) copies") { ratingButtons }.listeningSecondary()
                        #endif
                    }
                } else {
                    #if os(iOS)
                    Button { load() } label: {
                        HStack(spacing: 14) {
                            AppGlyph(name: "search").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                            Text("Find other copies").foregroundStyle(colors.text)
                        }
                        .padding(.horizontal, 12)
                        .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                        .contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    #else
                    Button("Find other copies") { load() }.listeningSecondary()
                    #endif
                }
            }
        }
    }

    @State private var choosingRating = false

    private var ratingButtons: some View {
        ForEach((0...5).reversed(), id: \.self) { stars in
            Button(stars == 0 ? "Clear all ratings" : "\(stars) ★") {
                choosingRating = false
                load(stars)
            }
        }
    }

    private func load(_ stars: Int? = nil) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do {
                if let stars, let review { try await session.rateCopies(review, stars: stars); changed() }
                review = try await session.recordingCopies(track)
                notice = review == nil ? "No other verified copies." : ""
            } catch DNError.signedOut { expired() }
            catch { review = nil; notice = "Couldn’t confirm copies. Check again." }
        }
    }
}

struct RatingSharing: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var pending: SharingReview?
    @State private var busy = false
    @State private var message = ""

    @ViewBuilder var body: some View {
        if session.libraryAccess != nil && !session.offlineOnly {
            if !message.isEmpty { Text(message).foregroundStyle(colors.muted) }
            Button("One rating for every copy") { check(nil) }
                .listeningSecondary()
                .disabled(busy)
                .alert(pending?.enabled == true ? "Stop sharing ratings?" : "Share ratings across verified copies?",
                       isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
                       presenting: pending) { review in
                    Button(review.enabled ? "Turn off" : "Turn on") { check(review) }
                    Button("Cancel", role: .cancel) {}
                } message: { review in
                    Text(review.enabled ? "Copies keep their current stars. Future changes apply separately." :
                        "Rating or clearing one copy changes every verified copy on your account. Conflicting ratings will be merged for \(review.conflicts) recordings.")
                }
        }
    }

    private func check(_ before: SharingReview?) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do {
                if let before {
                    let enabled = try await session.changeSharing(before)
                    message = enabled ? "Ratings now stay in sync." : "Each copy keeps its rating."
                } else { pending = try await session.reviewSharing() }
            } catch DNError.signedOut { expired() }
            catch { message = "Couldn’t confirm this setting. Check it again." }
        }
    }
}
#endif
