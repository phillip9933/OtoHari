#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct PlayerHandoffPanel: View {
    @ObservedObject var link: PlayerHandoff
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var draft = ""
    @State private var editing = false
    @State private var invalidName = false
    @State private var transfer: HandoffDevice?

    var body: some View {
        AccountPanel {
            Toggle("Player handoff", isOn: Binding(get: { link.enabled }, set: { enabled in
                editing = false
                link.enable(enabled)
            })).font(.headline).disabled(!link.available)
            Text("Let other players on this DN account see and control playback while OtoHari is open.")
                .font(.subheadline).foregroundStyle(colors.muted)
            if link.enabled {
                playerName
                if let here = link.here, here.title != nil {
                    Text("This player · " + summary(here)).font(.callout)
                    if !here.canTransfer {
                        Text("Moving a queue requires up to 2,000 fully loaded local DN songs.")
                            .font(.footnote).foregroundStyle(colors.muted)
                    }
                }
            }
            if let issue = link.issue {
                Text(issue).font(.callout)
                if link.enabled, link.available, link.online {
                    Button(language[.retry]) { link.refresh() }.listeningSecondary()
                }
            } else if link.enabled {
                if !link.online {
                    Text("Handoff is paused while offline.").foregroundStyle(colors.muted)
                } else if link.blocked {
                    Text("Use local playback and close any preview or Jam to resume handoff.")
                        .foregroundStyle(colors.muted)
                } else if link.peers.isEmpty {
                    Text("Enable Player handoff on another device signed in to the same DN account.")
                        .font(.callout).foregroundStyle(colors.muted)
                }
            }
            ForEach(link.peers) { peer in
                Rectangle().fill(colors.line).frame(height: 1)
                peerRow(peer)
            }
        }
        .modalDialog("Transfer queue", isPresented: Binding(
            get: { transfer != nil }, set: { if !$0 { transfer = nil } }
        ), presenting: transfer) { peer in
            if link.here?.canTransfer == true {
                Button("Move queue there") { link.send(.transfer, to: peer, moveThere: true) }
            }
            if peer.canTransfer {
                Button("Continue here") { link.send(.transfer, to: peer) }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { peer in
            Text(peer.name + " · The receiving player’s queue will be replaced.")
        }
    }

    @ViewBuilder private var playerName: some View {
        if editing {
            TextField("Player name", text: $draft)
                .listeningInput()
                #if os(iOS)
                .onSubmit { saveName() }
                #endif
            if invalidName {
                Text("Use a shorter, nonempty name up to 60 UTF-8 bytes.").font(.footnote)
            }
            HStack(spacing: television ? 28 : 12) {
                Button(language[.cancel]) { editing = false }.listeningSecondary()
                Button("Save name", action: saveName).listeningPrimary()
            }
        } else {
            HStack {
                Text(link.name).font(.body.weight(.medium))
                Spacer()
                PageAction(label: "Rename player", icon: "pencil") {
                    draft = link.name
                    invalidName = false
                    editing = true
                }
            }
        }
    }

    private func saveName() {
        invalidName = !link.rename(draft)
        if !invalidName { editing = false }
    }

    private func summary(_ device: HandoffDevice) -> String {
        guard let title = device.title else { return "No music queued" }
        return title + (device.playing ? " · Playing" : " · Paused")
    }

    private func peerRow(_ peer: HandoffDevice) -> some View {
        VStack(alignment: .leading, spacing: television ? 16 : 6) {
            Text(peer.name).font(.headline)
            Text(summary(peer)).font(.subheadline).foregroundStyle(colors.muted)
            if let error = peer.error { Text(error).font(.footnote) }
            HStack(spacing: television ? 26 : 8) {
                if peer.title != nil {
                    PageAction(label: language[.previous], icon: "skip_back") { link.send(.previous, to: peer) }
                    PageAction(label: language[peer.playing ? .pause : .play], icon: peer.playing ? "pause" : "play") {
                        link.send(peer.playing ? .pause : .play, to: peer)
                    }
                    PageAction(label: language[.next], icon: "skip_forward") { link.send(.next, to: peer) }
                }
                if let here = link.here, here.canTransfer || peer.canTransfer {
                    PageAction(label: "Transfer queue", icon: "arrow_down_up") { transfer = peer }
                        .disabled(here.busy)
                }
            }
            .disabled(!link.online || link.blocked || link.working || peer.busy)
        }
    }
}
#endif
