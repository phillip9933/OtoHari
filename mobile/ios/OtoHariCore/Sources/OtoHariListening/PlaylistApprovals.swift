#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

private extension PlaylistApproval {
    var kindLabel: String {
        if tracks { return "Songs" }
        return items.contains(where: { $0.partialAdd }) ? "Additions" : "Albums"
    }
    var reviewLabel: String { "Review " + kindLabel.lowercased() }
}

private extension ApprovalItem {
    var credit: String {
        let count = songs.map { number in
            if !partialAdd { return "Songs \(number)" }
            return number == 1 ? "1 song only" : "\(number) songs only"
        }
        return [artist, albumTitle, count].compactMap { $0 }.joined(separator: " · ")
    }
}

struct PlaylistApprovals: View {
    let session: DroppedNeedle.LibrarySession
    let notice: String?
    let expired: () -> Void
    let confirm: (RequestDecision) -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors

    @State private var refresh = 0
    @State private var failed = false
    @State private var cards: [PlaylistApproval]?
    @State private var selected: PlaylistApproval?
    @State private var excluded = Set<String>()

    private func back() {
        if selected == nil { close() }
        else { selected = nil; excluded = [] }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                Text(selected?.title ?? "Playlist and library approvals")
                    .font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(2)
                Spacer()
                if selected == nil {
                    PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { cards = nil; refresh += 1 }
                }
            }
            #else
            HStack {
                Button("Back", action: back)
                Text(selected?.title ?? "Playlist and library approvals").font(.headline).foregroundStyle(.tint).lineLimit(2)
                Spacer()
                if selected == nil { Button("Refresh") { cards = nil; refresh += 1 } }
            }
            #endif
            if let notice {
                #if os(iOS)
                Text(notice).font(.subheadline).foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                #else
                Text(notice).font(.caption)
                #endif
            }
            if failed { Text("Couldn’t load approvals. Check your account or server version.").foregroundStyle(.secondary) }
            else if let selected { selection(selected) }
            else if let cards {
                if cards.isEmpty { Text("No playlists or library additions awaiting approval.").foregroundStyle(.secondary) }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                        ForEach(cards) { card in
                            #if os(iOS)
                            VStack(alignment: .leading, spacing: 8) {
                                Text(card.title).font(.headline).foregroundStyle(colors.text)
                                Text("Requested by \(card.requester) · \(card.kindLabel) \(card.items.count)")
                                    .font(.subheadline).foregroundStyle(colors.muted)
                                Button(card.reviewLabel) { selected = card }.listeningSecondary()
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                            #else
                            Text(card.title).font(.headline)
                            Text("Requested by \(card.requester) · \(card.kindLabel) \(card.items.count)").foregroundStyle(.secondary)
                            Button(card.reviewLabel) { selected = card }
                            Divider()
                            #endif
                        }
                    }.padding(television ? 30 : 4)
                }
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .task(id: refresh) {
            failed = false
            do {
                let list = try await session.playlistApprovals()
                try Task.checkCancellation()
                cards = list
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    @ViewBuilder private func selection(_ card: PlaylistApproval) -> some View {
        let count = card.items.count - excluded.count
        Text("Requested by \(card.requester) · Unselected \(card.kindLabel.lowercased()) will be declined.")
            .font(television ? .body : .subheadline)
            .foregroundStyle(.secondary)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                ForEach(card.items) { item in
                    let include = !excluded.contains(item.id)
                    #if os(iOS)
                    Button {
                        if include { excluded.insert(item.id) } else { excluded.remove(item.id) }
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: include ? "checkmark.circle.fill" : "circle")
                                .font(.title3)
                                .foregroundStyle(include ? colors.accent : colors.muted)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.title).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                                Text(item.credit)
                                    .font(.caption).foregroundStyle(colors.muted)
                            }
                            Spacer(minLength: 8)
                            Text(include ? "✓ Included" : "Excluded")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(include ? colors.accent : colors.muted)
                        }
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                        .phoneSurface(include ? colors.accent.opacity(0.12) : colors.surface,
                                      in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(include ? colors.accent : colors.line))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(include ? .isSelected : [])
                    #else
                    VStack(alignment: .leading, spacing: 8) {
                        Text(item.title).font(.headline)
                        Text(item.credit).foregroundStyle(.secondary)
                        Button(include ? "✓ Included" : "Excluded") {
                            if include { excluded.insert(item.id) } else { excluded.remove(item.id) }
                        }
                    }
                    Divider()
                    #endif
                }
            }.padding(television ? 30 : 4)
        }
        #if os(iOS)
        Divider().overlay(colors.line)
        HStack(spacing: 10) {
            Button(count == 0 ? "Select all" : "Select none") {
                excluded = count == 0 ? [] : Set(card.items.map(\.id))
            }.listeningSecondary()
            Spacer(minLength: 4)
            let label = count == 0 ? "Decline all" : "Approve \(count)"
            Button(label) {
                let approved = Set(card.items.map(\.id)).subtracting(excluded)
                let summary = "\(card.title) · \(card.requester) · \(card.kindLabel)\n\nApprove \(count) and decline \(excluded.count)?"
                confirm(RequestDecision(label: label, explanation: summary) {
                    try await session.decidePlaylist(card, approved: approved)
                })
            }.listeningPrimary()
        }
        #else
        HStack {
            Button(count == 0 ? "Select all" : "Select none") {
                excluded = count == 0 ? [] : Set(card.items.map(\.id))
            }
            let label = count == 0 ? "Decline all" : "Approve \(count)"
            Button(label) {
                let approved = Set(card.items.map(\.id)).subtracting(excluded)
                let summary = "\(card.title) · \(card.requester) · \(card.kindLabel)\n\nApprove \(count) and decline \(excluded.count)?"
                confirm(RequestDecision(label: label, explanation: summary) {
                    try await session.decidePlaylist(card, approved: approved)
                })
            }
        }
        #endif
    }
}
#endif
