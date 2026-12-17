#if os(iOS) || os(tvOS)
import Foundation
import UIKit
import Combine
import OtoHariCore
import OtoHariPlayback
import OtoHariHome

/// The app and its car scene must see the same player even when the car connects first.
@MainActor
final class ListeningRuntime: ObservableObject {
    static let shared = ListeningRuntime()
    let clientID = television ? "otohari-tv" : "otohari"
    @Published private(set) var account: ListeningAccount?
    @Published private(set) var locked = false
    @Published private(set) var busy = true

    private var clearingCache = false

    func restore() {
        guard busy, !clearingCache else { return }
        defer { busy = false }
        do {
            if let session = try DeviceVault.load(clientID: clientID) {
                account = ListeningAccount(session, remembered: true)
            } else {
                #if os(iOS)
                PlaylistActions.shared.clear()
                WidgetActions.shared.clear()
                #endif
            }
        } catch { locked = true }
    }

    func paired(_ session: DroppedNeedle.LibrarySession, remember: Bool) throws {
        guard account == nil, !locked, !clearingCache else { throw JournalError.unavailable }
        try DeviceVault.pair(session, remember: remember, clientID: clientID)
        #if os(iOS)
        WidgetActions.shared.clear()
        #endif
        account = ListeningAccount(session, remembered: remember)
    }

    func forget() {
        let previous = account
        previous?.close()
        // Don't let the next session reuse this directory while it is still being removed.
        if let cache = previous?.session.viewedMedia {
            clearingCache = true
            busy = true
            Task {
                await cache.forget()
                clearingCache = false
                busy = false
            }
        }
        #if os(iOS)
        PlaylistActions.shared.clear()
        WidgetActions.shared.clear()
        #endif
        account = nil
        do {
            if let previous {
                try DeviceVault.signOut(previous.session, remembered: previous.remembered, clientID: clientID)
            } else if locked {
                try DeviceVault.clear()
            }
            locked = false
        } catch { locked = true }
    }
}

@MainActor
final class ListeningAccount: Identifiable {
    let session: DroppedNeedle.LibrarySession
    let remembered: Bool
    let player = LibraryPlayer()
    let model = HomeModel()
    let albumTurn = AlbumTurn<UIImage>()
    private(set) var saved: SavedQueues?
    private var connection: Task<ListenerProfile?, Error>?
    private var connectedOfflineOnly = false
    private var closed = false

    init(_ session: DroppedNeedle.LibrarySession, remembered: Bool) {
        self.session = session
        self.remembered = remembered
        if remembered, let root = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            session.policy.viewedMedia = ViewedMedia(directory: root.appendingPathComponent("viewed-v1", isDirectory: true)
                .appendingPathComponent(session.offlineScope, isDirectory: true))
        }
        #if os(iOS)
        if remembered {
            player.enableDownloads(session)
            player.downloads?.observeBackgroundPolicy { PhoneDownloadRefresh.schedule($0) }
        }
        #endif
    }

    func connect() async throws -> ListenerProfile? {
        guard !closed else { throw CancellationError() }
        if let connection {
            let profile = try await connection.value
            try Task.checkCancellation()
            if profile?.offline == true, !session.policy.deferHistory {
                guard !closed else { throw CancellationError() }
                try await model.resumeBoards(session)
                return nil
            }
            return connectedOfflineOnly == session.offlineOnly ? profile : nil
        }
        connectedOfflineOnly = session.offlineOnly
        let request = Task<ListenerProfile?, Error> {
            try Task.checkCancellation()
            let profile = try await model.connect(session, rememberedPhone: remembered && !television)
            try Task.checkCancellation()
            if let owner = model.storageKey {
                saved = SavedQueues(owner: owner)
                player.preferences.connect(owner, scope: model.playbackScope)
                if remembered {
                    player.connectQueue(owner: owner, session: session, names: saved)
                    #if os(iOS)
                    if let sink = WidgetActions.shared.sink {
                        await player.awaitQueueRestore()
                        try Task.checkCancellation()
                        guard !closed else { throw CancellationError() }
                        player.attachWidget(sink, owner: owner)
                        if player.current == nil { sink.clear() } else { player.refreshWidget() }
                    }
                    #endif
                }
            }
            return profile
        }
        connection = request
        do { return try await request.value }
        catch { connection = nil; throw error }
    }

    func close() {
        closed = true
        albumTurn.cancel()
        connection?.cancel()
        connection = nil
        model.forgetSession(session)
        player.stop(forget: true)
    }
}
#endif
