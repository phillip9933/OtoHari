import Foundation
import OtoHariCore

extension PhoneBrowse where Selection == Pin {
    func publishLibrary(login: UUID, layout: HomeLayout, recent: [Pin]) throws -> Data? {
        func candidate(_ pin: Pin) -> Candidate? {
            let kind: CompanionBrowse.Kind
            switch pin.kind {
            case .album: kind = .album
            case .playlist: kind = .playlist
            case .smart: kind = .smart
            case .localSmart:
                guard layout.smart.contains(where: { $0.pin.id == pin.id }) else { return nil }
                kind = .smart
            default: return nil
            }
            return Candidate(identity: pin.id, kind: kind, title: pin.title, selection: pin)
        }
        return try publish(login: login, pins: layout.pins.prefix(64).compactMap(candidate),
                           recent: recent.prefix(64).compactMap(candidate))
    }

    func chooseLibrary(_ bytes: Data, login: UUID, layout: HomeLayout,
                       session: DroppedNeedle.LibrarySession,
                       play: @MainActor ([Track]) -> Void) async throws -> Bool {
        guard !session.offlineOnly else { return false }
        return try await choose(bytes, login: login, load: { pin in
            guard let choice = CollectionSelection([Pick(pin, "")], start: pin) else { throw DNError.invalidResponse }
            let songs = try await choice.review(session, layout: layout).selected()
            guard !session.offlineOnly else { throw DNError.denied }
            return songs
        }, play: play)
    }
}

#if os(iOS) && canImport(WatchConnectivity)
import Combine
import WatchConnectivity

/// The paired preview asks for current display labels only while its Library is visible.
/// The phone keeps all identifiers, account ownership and track resolution here.
@MainActor
final class WatchLibrary {
    private let choices = PhoneBrowse<Pin>()
    private var login: UUID?
    private weak var player: LibraryPlayer?
    private var session: DroppedNeedle.LibrarySession?
    private var layout: (@MainActor () -> HomeLayout?)?
    private var offered: HomeLayout?
    private var observations: AnyCancellable?
    private var albums: [Pin] = []
    private var playlists: [Pin] = []
    private var load: Task<Bool, Never>?
    private var loadID: UUID?

    func attach(_ player: LibraryPlayer, session: DroppedNeedle.LibrarySession,
                layout: @escaping @MainActor () -> HomeLayout?) {
        guard Bundle.main.bundleIdentifier == "app.otohari.phone",
              Bundle.main.object(forInfoDictionaryKey: "CFBundleExecutable") as? String == "OtoHariWatchPreview",
              WCSession.isSupported() else { return }
        detach()
        self.player = player
        self.session = session
        self.layout = layout
        observations = player.preferences.$offlineOnly.removeDuplicates().dropFirst().sink { [weak self] _ in
            self?.invalidate()
        }
    }

    func update(_ player: LibraryPlayer, albums: [Pin]? = nil, playlists: [Pin]? = nil) {
        guard self.player === player, session?.offlineOnly == false else { return }
        if let albums { self.albums = Array(albums.prefix(64)) }
        if let playlists { self.playlists = Array(playlists.prefix(64)) }
    }

    func detach(_ owner: LibraryPlayer? = nil) {
        guard owner == nil || owner === player else { return }
        invalidate()
        observations = nil
        session = nil
        player = nil
        layout = nil
        playlists = []
        albums = []
    }

    func invalidate() {
        guard login != nil else { return }
        choices.logout()
        login = nil
        offered = nil
        load?.cancel()
        load = nil
        loadID = nil
        if reachable {
            WCSession.default.sendMessage(["browseClear": true], replyHandler: nil, errorHandler: nil)
        }
    }

    private var reachable: Bool {
        guard WCSession.isSupported() else { return false }
        let paired = WCSession.default
        return paired.activationState == .activated && paired.isPaired && paired.isWatchAppInstalled && paired.isReachable
    }

    private func canPlay(_ player: LibraryPlayer, login: UUID, revision: UUID) -> Bool {
        self.login == login && reachable && self.player === player && player.queueRevision == revision &&
        session?.offlineOnly == false && player.preferences.online &&
        player.guest == nil && player.listeningAlong == nil && player.followTask == nil &&
        player.queueRestore == nil && !player.outputDisconnected && !player.currentVolumePolicy.receiver &&
        !player.handoff.working && !player.handoff.blocked && player.preview.target == .queue &&
        (player.activeSession == nil || player.activeSession?.policy === session?.policy)
    }

    func respond(_ operation: String, command: Data?) async -> [String: Any] {
        guard reachable, let player, player.preferences.online, let session, !session.offlineOnly,
              let current = layout?() else { return [:] }
        if operation == "list" {
            load?.cancel()
            load = nil
            loadID = nil
            let fresh = choices.startLogin()
            login = fresh
            offered = current
            guard let data = try? choices.publishLibrary(login: fresh, layout: current, recent: albums + playlists)
                else { return [:] }
            return ["page": data]
        }

        let revision = player.queueRevision
        guard operation == "play", let command, let login, load == nil, current == offered,
              canPlay(player, login: login, revision: revision) else { return [:] }
        let id = UUID()
        loadID = id
        let work = Task { @MainActor [weak self, weak player] in
            guard let self, let player else { return false }
            var played = false
            _ = try? await self.choices.chooseLibrary(command, login: login, layout: current, session: session) { tracks in
                guard !tracks.isEmpty, self.layout?() == current,
                      self.canPlay(player, login: login, revision: revision) else { return }
                player.play(tracks, at: 0, session: session)
                played = true
            }
            return played
        }
        load = work
        let played = await work.value
        if loadID == id {
            load = nil
            loadID = nil
        }
        return ["played": played]
    }
}
#endif
