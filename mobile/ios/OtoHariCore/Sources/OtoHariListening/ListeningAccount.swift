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
    private(set) var restoreFailed = false

    func restore() {
        guard !clearingCache, busy || restoreFailed else { return }
        restoreFailed = false
        defer { busy = false }
        do {
            #if os(iOS)
            guard UIApplication.shared.isProtectedDataAvailable else { throw JournalError.unavailable }
            #endif
            let restored = try DeviceVault.load(clientID: clientID)
            #if os(iOS)
            InterfaceAppearance.preparePhoneDefaults(in: .standard, restoredAccount: restored != nil,
                                                     systemGlass: PhoneChrome.supportsGlass)
            #endif
            if let session = restored {
                account = ListeningAccount(session, remembered: true)
            } else {
                #if os(iOS)
                PlaylistActions.shared.clear()
                WidgetActions.shared.clear()
                PhoneRequestAlerts.shared.stop()
                #endif
            }
            locked = false
        } catch {
            restoreFailed = true
            locked = true
        }
    }

    func paired(_ session: DroppedNeedle.LibrarySession) throws {
        guard account == nil, !locked, !clearingCache else { throw JournalError.unavailable }
        do {
            try DeviceVault.pair(session, clientID: clientID)
        } catch JournalError.signingOut {
            throw JournalError.signingOut
        } catch {
            // A failed read-back can leave a valid entry. Retry before offering a new login.
            restoreFailed = true
            locked = true
            throw error
        }
        #if os(iOS)
        WidgetActions.shared.clear()
        PhoneRequestAlerts.shared.stop()
        #endif
        account = ListeningAccount(session, remembered: true)
    }

    func forget() {
        restoreFailed = false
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
        PhoneRequestAlerts.shared.stop()
        if WidgetActions.shared.sink != nil { SharedSongInbox.discardPending() }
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
                player.preferences.connect(owner)
                #if os(iOS) && canImport(WatchConnectivity)
                PhoneWatchSessionBridge.shared.attachLibrary(player, session: session) { [weak self] in
                    guard let self, !self.closed, self.model.storageKey == owner else { return nil }
                    return self.model.layout
                }
                #endif
                #if os(tvOS)
                let playerName = "Apple TV"
                #else
                let playerName = UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
                #endif
                player.handoff.connect(player: player, session: session, owner: owner,
                                       verified: profile?.offline == false, defaultName: playerName)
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
        #if os(iOS) && canImport(WatchConnectivity)
        PhoneWatchSessionBridge.shared.detachLibrary(player)
        #endif
        albumTurn.cancel()
        connection?.cancel()
        connection = nil
        model.forgetSession(session)
        player.stop(forget: true)
    }
}
#endif
