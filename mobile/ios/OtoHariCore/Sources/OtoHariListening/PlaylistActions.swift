#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore

@MainActor
public final class PlaylistActions: ObservableObject {
    public static let shared = PlaylistActions()
    private let prefix = "app.otohari.phone.playlist."
    private let key = "phone.playlistActions"
    @Published private(set) var pending: PlaylistShortcut?

    @discardableResult
    public func receive(_ shortcut: UIApplicationShortcutItem) -> Bool {
        guard shortcut.type.hasPrefix(prefix), let token = UUID(uuidString: String(shortcut.type.dropFirst(prefix.count))),
              ListeningRuntime.shared.busy || ListeningRuntime.shared.account != nil else { return false }
        pending = PlaylistShortcut(token)
        return true
    }

    func take(owner: String) -> Pin? {
        guard let action = pending else { return nil }
        pending = nil
        return action.resolve(in: links(owner))
    }

    func links(_ owner: String) -> PlaylistLinks {
        PlaylistLinks(owner: owner, data: UserDefaults.standard.data(forKey: key))
    }

    func clear() {
        pending = nil
        UserDefaults.standard.removeObject(forKey: key)
        UIApplication.shared.shortcutItems = UIApplication.shared.shortcutItems?.filter { !$0.type.hasPrefix(prefix) }
    }

    func update(_ pin: Pin, owner: String, remove: Bool) {
        var list = links(owner)
        list.update(pin, remove: remove)
        guard let data = try? list.encode() else { return }
        UserDefaults.standard.set(data, forKey: key)
        let others = (UIApplication.shared.shortcutItems ?? []).filter { !$0.type.hasPrefix(prefix) }
        UIApplication.shared.shortcutItems = list.entries.map {
            UIApplicationShortcutItem(type: prefix + $0.token.uuidString, localizedTitle: $0.pin.title,
                                      localizedSubtitle: nil, icon: UIApplicationShortcutIcon(systemImageName: "music.note.list"))
        } + others
    }
}

@MainActor
struct PlaylistActionButton: View {
    let owner: String
    let pin: Pin
    @State private var pinned = false
    var body: some View {
        Button {
            PlaylistActions.shared.update(pin, owner: owner, remove: pinned)
            pinned = PlaylistActions.shared.links(owner).contains(pin)
        } label: {
            Label(pinned ? "Remove app shortcut" : "Add app shortcut", systemImage: pinned ? "minus.square" : "plus.app")
        }
        .task(id: pin.id) { pinned = PlaylistActions.shared.links(owner).contains(pin) }
    }
}

/// Mounted only on the browsing and playback surfaces so a shortcut never discards an edit.
@MainActor
struct PlaylistActionTarget: View {
    @ObservedObject private var actions = PlaylistActions.shared
    @Environment(\.scenePhase) private var phase
    let owner: String?
    let open: (Pin) -> Void

    init(owner: String?, open: @escaping (Pin) -> Void) {
        self.owner = owner
        self.open = open
    }

    var body: some View {
        Color.clear.frame(width: 0, height: 0)
            .task(id: phase == .active && owner != nil ? actions.pending : nil) {
                guard phase == .active, let owner, !Task.isCancelled, let pin = actions.take(owner: owner) else { return }
                open(pin)
            }
    }
}
#endif
