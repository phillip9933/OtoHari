import Foundation
import OtoHariCore

/// Logical Now Playing quick actions rendered on CarPlay (`CPNowPlayingTemplate`).
public enum CarPlayButtonKind: Equatable, Sendable {
    case favorite(filled: Bool, enabled: Bool)
    case shuffle(enabled: Bool)
    case repeatMode(enabled: Bool)
    case trackRadio(active: Bool, enabled: Bool)
    case guestDJ(mode: GuestDJMode, active: Bool, enabled: Bool)
    case rating(stars: Int?, enabled: Bool)
    case speed(enabled: Bool)

    public var systemImageName: String {
        switch self {
        case .favorite(let filled, _): return filled ? "heart.fill" : "heart"
        case .shuffle: return "shuffle"
        case .repeatMode: return "repeat"
        case .trackRadio: return "dot.radiowaves.left.and.right"
        case .guestDJ: return "sparkles"
        case .rating(let stars, _): return (stars ?? 0) > 0 ? "star.fill" : "star"
        case .speed: return "speedometer"
        }
    }

    public var accessibilityLabel: String {
        switch self {
        case .favorite(let filled, _):
            return filled ? "Remove favorite" : "Favorite"
        case .shuffle:
            return "Shuffle"
        case .repeatMode:
            return "Repeat"
        case .trackRadio(let active, _):
            return active ? "Track Radio active" : "Start Track Radio"
        case .guestDJ(let mode, let active, _):
            return active ? "Queue Mix, \(mode.shortLabel)" : "Start Queue Mix"
        case .rating(let stars, _):
            return CarPlayRatingOption.buttonLabel(for: stars)
        case .speed:
            return "Playback speed"
        }
    }
}

/// Option row presented in the quick 1-5 star CarPlay rating list.
public struct CarPlayRatingOption: Equatable, Sendable {
    public let stars: Int
    public let title: String
    public let detail: String?
    public let isSelected: Bool

    public init(stars: Int, title: String, detail: String?, isSelected: Bool) {
        self.stars = stars
        self.title = title
        self.detail = detail
        self.isSelected = isSelected
    }

    public static func buttonLabel(for currentRating: Int?) -> String {
        guard let currentRating, (1...5).contains(currentRating) else { return "Rate" }
        return currentRating == 1 ? "Rated 1 star" : "Rated \(currentRating) stars"
    }

    public static func label(for stars: Int) -> String {
        let clamped = min(5, max(0, stars))
        if clamped == 0 { return "Clear rating" }
        let filled = String(repeating: "★", count: clamped)
        let empty = String(repeating: "☆", count: 5 - clamped)
        return "\(filled)\(empty) (\(clamped) \(clamped == 1 ? "star" : "stars"))"
    }

    public static func options(currentRating: Int?) -> [CarPlayRatingOption] {
        let active = currentRating.flatMap { (1...5).contains($0) ? $0 : nil }
        var rows = (1...5).reversed().map { stars in
            CarPlayRatingOption(
                stars: stars,
                title: label(for: stars),
                detail: active == stars ? "Current" : nil,
                isSelected: active == stars
            )
        }
        if active != nil {
            rows.append(CarPlayRatingOption(stars: 0, title: label(for: 0), detail: nil, isSelected: false))
        }
        return rows
    }
}

/// Snapshot of player and session state used to plan CarPlay Now Playing buttons.
public struct CarPlayNowPlayingState: Equatable, Sendable {
    public var hasTrack: Bool
    public var isFavorite: Bool?
    public var rating: Int?
    public var isOffline: Bool
    public var canTrackRadio: Bool
    public var isStationActive: Bool
    public var guestDJ: GuestDJMode
    public var canShuffle: Bool
    public var canRepeat: Bool
    public var layoutActions: [CarAction]

    public init(
        hasTrack: Bool,
        isFavorite: Bool? = nil,
        rating: Int? = nil,
        isOffline: Bool = false,
        canTrackRadio: Bool = true,
        isStationActive: Bool = false,
        guestDJ: GuestDJMode = .off,
        canShuffle: Bool = true,
        canRepeat: Bool = true,
        layoutActions: [CarAction] = CarLayout.defaultActions
    ) {
        self.hasTrack = hasTrack
        self.isFavorite = isFavorite
        self.rating = rating
        self.isOffline = isOffline
        self.canTrackRadio = canTrackRadio
        self.isStationActive = isStationActive
        self.guestDJ = guestDJ
        self.canShuffle = canShuffle
        self.canRepeat = canRepeat
        self.layoutActions = layoutActions
    }
}

/// Generates CarPlay Now Playing buttons within CarPlay's 5-button cap and offline constraints.
public enum CarPlayNowPlayingPlanner {
    public static let maxButtons = 5

    public static func buttons(for state: CarPlayNowPlayingState) -> [CarPlayButtonKind] {
        var result = [CarPlayButtonKind]()
        var hasFavorite = false
        var hasRadioOrDJ = false

        for action in state.layoutActions {
            guard result.count < maxButtons else { break }
            switch action {
            case .favorite:
                hasFavorite = true
                result.append(.favorite(filled: state.isFavorite == true, enabled: state.hasTrack))
            case .shuffle:
                result.append(.shuffle(enabled: state.canShuffle))
            case .repeatMode:
                result.append(.repeatMode(enabled: state.canRepeat))
            case .trackRadio:
                if !state.isOffline {
                    hasRadioOrDJ = true
                    result.append(.trackRadio(
                        active: state.isStationActive,
                        enabled: state.hasTrack && state.canTrackRadio
                    ))
                } else {
                    hasRadioOrDJ = true
                    result.append(.guestDJ(
                        mode: state.guestDJ.isActive ? state.guestDJ : .offlineLocal,
                        active: state.guestDJ == .offlineLocal,
                        enabled: state.hasTrack
                    ))
                }
            case .speed:
                result.append(.speed(enabled: state.hasTrack))
            }
        }

        if !hasFavorite && result.count < maxButtons {
            result.insert(.favorite(filled: state.isFavorite == true, enabled: state.hasTrack), at: 0)
        }

        if result.count < maxButtons {
            result.append(.rating(stars: state.rating, enabled: state.hasTrack))
        }

        if !hasRadioOrDJ && result.count < maxButtons {
            if !state.isOffline && state.canTrackRadio {
                result.append(.trackRadio(active: state.isStationActive, enabled: state.hasTrack))
            } else if state.isOffline {
                result.append(.guestDJ(
                    mode: state.guestDJ.isActive ? state.guestDJ : .offlineLocal,
                    active: state.guestDJ == .offlineLocal,
                    enabled: state.hasTrack
                ))
            }
        }

        return Array(result.prefix(maxButtons))
    }
}

#if os(iOS) && canImport(CarPlay) && canImport(AVFoundation)
import CarPlay
import Combine
import UIKit

/// Coordinates Favorite, Star Rating, and Radio / Guest DJ quick actions on `CPNowPlayingTemplate`.
@MainActor
public final class CarPlayNowPlayingCoordinator {
    private weak var interfaceController: CPInterfaceController?
    private weak var player: LibraryPlayer?
    private var attachObserverID: UUID?
    private var feedbackObserverID: UUID?
    private var playerCancellables = Set<AnyCancellable>()
    private var feedbackTask: Task<Void, Never>?
    private var radioTask: Task<Void, Never>?
    private var refreshTask: Task<Void, Never>?
    private var activeTrackID: String?
    private var currentFavorite: Bool?
    private var currentRating: Int?

    public init() {
        attachObserverID = OtoHariIntentBridge.shared.addAttachObserver { [weak self] executor in
            self?.bind(player: executor as? LibraryPlayer)
        }
        feedbackObserverID = OtoHariIntentBridge.shared.addFeedbackObserver { [weak self] event in
            guard let self, self.activeTrackID == event.trackID else { return }
            if let fav = event.favorite { self.currentFavorite = fav }
            if let stars = event.rating { self.currentRating = stars }
            self.scheduleRefresh()
        }
    }

    public func connect(controller: CPInterfaceController) {
        interfaceController = controller
        if player == nil, let existing = OtoHariIntentBridge.shared.currentExecutor as? LibraryPlayer {
            bind(player: existing)
        }
        scheduleRefresh()
    }

    public func disconnect() {
        refreshTask?.cancel()
        refreshTask = nil
        feedbackTask?.cancel()
        feedbackTask = nil
        radioTask?.cancel()
        radioTask = nil
        interfaceController = nil
        CPNowPlayingTemplate.shared.updateNowPlayingButtons([])
    }

    deinit {
        let bridge = OtoHariIntentBridge.shared
        let attachID = attachObserverID
        let feedbackID = feedbackObserverID
        Task { @MainActor in
            if let attachID { bridge.removeAttachObserver(attachID) }
            if let feedbackID { bridge.removeFeedbackObserver(feedbackID) }
        }
    }

    private func bind(player next: LibraryPlayer?) {
        guard player !== next else { return }
        playerCancellables.removeAll()
        player = next
        activeTrackID = nil
        currentFavorite = nil
        currentRating = nil
        guard let next else {
            if interfaceController != nil { CPNowPlayingTemplate.shared.updateNowPlayingButtons([]) }
            return
        }

        Publishers.Merge4(
            next.$queue.map { _ in () },
            next.$index.map { _ in () },
            next.$playing.map { _ in () },
            next.$occurrence.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] _ in self?.scheduleRefresh() }
        .store(in: &playerCancellables)

        Publishers.Merge4(
            next.$repeatMode.map { _ in () },
            next.$speed.map { _ in () },
            next.$guestDJ.map { _ in () },
            next.$stationStatus.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] _ in self?.scheduleRefresh() }
        .store(in: &playerCancellables)

        Publishers.Merge3(
            next.preferences.$carLayout.map { _ in () },
            next.preferences.$offlineOnly.map { _ in () },
            next.preferences.$currentConnection.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] _ in self?.scheduleRefresh() }
        .store(in: &playerCancellables)

        next.$current
            .receive(on: DispatchQueue.main)
            .sink { [weak self] track in
                self?.loadFeedback(for: track)
                self?.scheduleRefresh()
            }
            .store(in: &playerCancellables)

        loadFeedback(for: next.current)
        scheduleRefresh()
    }

    private func loadFeedback(for track: Track?) {
        feedbackTask?.cancel()
        activeTrackID = track?.id
        guard let track, let player else {
            currentFavorite = nil
            currentRating = nil
            return
        }
        if let store = player.downloads, store.ready {
            currentFavorite = store.feedback[track.id, .favorite].map { $0.value == 1 }
            currentRating = store.feedback[track.id, .rating]?.value
        } else {
            currentFavorite = nil
            currentRating = nil
        }
        guard let session = player.activeSession, !session.offlineOnly, player.preferences.online else { return }
        feedbackTask = Task { [weak self, weak player] in
            async let fav = (try? await session.favoriteStatus(track)) ?? nil
            async let stars = try? await session.rating(track)
            let (resolvedFav, resolvedStars) = await (fav, stars)
            guard !Task.isCancelled, let self, self.player === player, self.activeTrackID == track.id else { return }
            if let resolvedFav { self.currentFavorite = resolvedFav }
            if let resolvedStars { self.currentRating = resolvedStars }
            self.scheduleRefresh()
        }
    }

    private func scheduleRefresh() {
        guard interfaceController != nil else { return }
        refreshTask?.cancel()
        refreshTask = Task { @MainActor [weak self] in
            await Task.yield()
            guard !Task.isCancelled else { return }
            self?.applyButtons()
        }
    }

    private func applyButtons() {
        guard interfaceController != nil, let player else { return }
        let layout = player.preferences.carLayout
        let isOffline = (player.activeSession?.offlineOnly ?? false) || layout.offlineOnly || !player.preferences.online
        let state = CarPlayNowPlayingState(
            hasTrack: player.current != nil,
            isFavorite: currentFavorite,
            rating: currentRating,
            isOffline: isOffline,
            canTrackRadio: player.current?.pin.libraryRadio != nil,
            isStationActive: player.stationStatus != nil,
            guestDJ: player.guestDJ,
            canShuffle: player.queue.count > 1 && player.stationStatus == nil,
            canRepeat: player.listeningAlong == nil,
            layoutActions: layout.normalizedActions
        )
        let descriptors = CarPlayNowPlayingPlanner.buttons(for: state)
        let cpButtons: [CPNowPlayingButton] = descriptors.map { makeButton(for: $0, player: player) }
        CPNowPlayingTemplate.shared.updateNowPlayingButtons(cpButtons)
    }

    private func makeButton(for kind: CarPlayButtonKind, player: LibraryPlayer) -> CPNowPlayingButton {
        switch kind {
        case .favorite(let filled, let enabled):
            let image = UIImage(systemName: kind.systemImageName) ?? UIImage()
            let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                self?.toggleFavorite()
            }
            button.isEnabled = enabled
            button.isSelected = filled
            button.accessibilityLabel = kind.accessibilityLabel
            return button
        case .shuffle(let enabled):
            let button = CPNowPlayingShuffleButton { [weak player] _ in
                player?.toggleShuffle()
            }
            button.isEnabled = enabled
            return button
        case .repeatMode(let enabled):
            let button = CPNowPlayingRepeatButton { [weak player] _ in
                guard let player else { return }
                player.repeatMode = (player.repeatMode + 1) % 3
            }
            button.isEnabled = enabled
            return button
        case .trackRadio(let active, let enabled):
            let image = UIImage(systemName: kind.systemImageName) ?? UIImage()
            let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                self?.handleRadioOrGuestDJ(offline: false)
            }
            button.isEnabled = enabled
            button.isSelected = active
            button.accessibilityLabel = kind.accessibilityLabel
            return button
        case .guestDJ(_, let active, let enabled):
            let image = UIImage(systemName: kind.systemImageName) ?? UIImage()
            let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                self?.handleRadioOrGuestDJ(offline: true)
            }
            button.isEnabled = enabled
            button.isSelected = active
            button.accessibilityLabel = kind.accessibilityLabel
            return button
        case .rating(let stars, let enabled):
            let image = UIImage(systemName: kind.systemImageName) ?? UIImage()
            let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                self?.presentRatingPicker()
            }
            button.isEnabled = enabled
            button.isSelected = (stars ?? 0) > 0
            button.accessibilityLabel = kind.accessibilityLabel
            return button
        case .speed(let enabled):
            let button = CPNowPlayingPlaybackRateButton { [weak self] _ in
                self?.cyclePlaybackSpeed()
            }
            button.isEnabled = enabled
            return button
        }
    }

    private func toggleFavorite() {
        guard let player, let track = player.current else { return }
        let target = !(currentFavorite == true)
        currentFavorite = target
        scheduleRefresh()
        Task { @MainActor [weak self] in
            let outcome = await player.setCurrentFavorite(enabled: target)
            guard let self, self.activeTrackID == track.id else { return }
            if !outcome.succeeded { self.currentFavorite = !target }
            self.scheduleRefresh()
        }
    }

    private func presentRatingPicker() {
        guard let player, let track = player.current else { return }
        guard let controller = interfaceController else {
            let nextStars = ((currentRating ?? 0) + 1) % 6
            applyRating(nextStars, for: track, player: player)
            return
        }
        let options = CarPlayRatingOption.options(currentRating: currentRating)
        let items: [CPListItem] = options.map { option in
            let item = CPListItem(text: option.title, detailText: option.detail)
            item.handler = { [weak self, weak controller, weak player] _, completion in
                defer { completion() }
                if let player {
                    self?.applyRating(option.stars, for: track, player: player)
                }
                controller?.popTemplate(animated: true, completion: nil)
            }
            return item
        }
        let template = CPListTemplate(title: "Rate Track", sections: [CPListSection(items: items, header: track.title, sectionIndexTitle: nil)])
        controller.pushTemplate(template, animated: true, completion: nil)
    }

    private func applyRating(_ stars: Int, for track: Track, player: LibraryPlayer) {
        let previous = currentRating
        currentRating = stars
        scheduleRefresh()
        Task { @MainActor [weak self] in
            let outcome = await player.rateCurrentTrack(stars: stars)
            guard let self, self.activeTrackID == track.id else { return }
            if !outcome.succeeded { self.currentRating = previous }
            self.scheduleRefresh()
        }
    }

    private func handleRadioOrGuestDJ(offline: Bool) {
        guard let player else { return }
        if offline {
            let nextMode: GuestDJMode = player.guestDJ == .offlineLocal ? .off : .offlineLocal
            player.setGuestDJ(nextMode)
            scheduleRefresh()
            return
        }
        guard let track = player.current,
              let pin = track.pin.libraryRadio,
              let session = player.activeSession,
              !session.offlineOnly,
              player.preferences.online else {
            let nextMode: GuestDJMode = player.guestDJ.isActive ? .off : .twofer
            player.setGuestDJ(nextMode)
            scheduleRefresh()
            return
        }
        if player.stationStatus != nil {
            player.finishStation()
            let nextMode: GuestDJMode = player.guestDJ.isActive ? .off : .twofer
            player.setGuestDJ(nextMode)
            scheduleRefresh()
            return
        }
        radioTask?.cancel()
        radioTask = Task { @MainActor [weak self, weak player] in
            guard let player, let tracks = try? await session.openRadio(pin), !tracks.isEmpty,
                  !Task.isCancelled else { return }
            let combined = [track] + tracks.filter { $0.id != track.id }
            player.startStation(Station(radio: pin), tracks: combined, session: session, index: 0)
            self?.scheduleRefresh()
        }
    }

    private func cyclePlaybackSpeed() {
        guard let player else { return }
        let cycle: [Float] = [1, 1.25, 1.5, 2, 0.75]
        let next = cycle.firstIndex(of: player.speed).map { cycle[($0 + 1) % cycle.count] } ?? 1
        player.setSpeed(next)
    }
}
#endif
