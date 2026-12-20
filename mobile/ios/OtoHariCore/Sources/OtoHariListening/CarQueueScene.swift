#if os(iOS) && canImport(CarPlay)
import CarPlay
import Combine
import UIKit
import OtoHariPlayback
import OtoHariCore
import OtoHariHome

/// The phone target supplies the concrete scene class named in its Info.plist.
@MainActor
open class CarQueueScene: UIResponder, CPTemplateApplicationSceneDelegate, CPTabBarTemplateDelegate, CPNowPlayingTemplateObserver {
    private let runtime = ListeningRuntime.shared
    private let statusTemplate = CPListTemplate(title: "OtoHari", sections: [])
    private let queueTemplate = CPListTemplate(title: "Play Queue", sections: [])
    private var controller: CPInterfaceController?
    private var tabBar: CPTabBarTemplate?
    private var tabTemplates: [ObjectIdentifier: CarTab] = [:]
    private var tabTasks: [CarTab: Task<Void, Never>] = [:]
    private var artworkTasks: [Task<Void, Never>] = []
    private var browse: CPListTemplate?
    private var history: [(title: String, rows: [QuickRow], empty: String)] = []
    private var loading: Task<Void, Never>?
    private var generation = UUID()
    private var displayedQueue: [CarQueueRow]?
    private var queueArtwork: Task<Void, Never>?
    private var activeTabs = [CarTab]()
    private var activeGridBrowse = true
    private var activeShowArtwork = true
    private var activeOfflineOnly = false
    private var currentFavorite: Bool?
    private var favoriteTrackId: String?
    private var favoriteTask: Task<Void, Never>?
    private var radioTask: Task<Void, Never>?
    private var connection: Task<Void, Never>?
    private var observations = Set<AnyCancellable>()
    private var accountCancellables = Set<AnyCancellable>()
    private weak var listener: ListeningAccount?

    public func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect controller: CPInterfaceController) {
        self.controller = controller
        CPNowPlayingTemplate.shared.add(self)
        controller.setRootTemplate(statusTemplate, animated: false, completion: nil)
        NotificationCenter.default.publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)
            .receive(on: DispatchQueue.main).sink { [weak self] _ in self?.connect() }.store(in: &observations)
        runtime.$account.dropFirst().receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.connect() }.store(in: &observations)
        connect()
    }

    private func connect() {
        guard controller != nil else { return }
        if runtime.busy {
            guard UIApplication.shared.isProtectedDataAvailable else {
                showStatus("Saved queue unavailable", "Unlock the iPhone to access saved sign-in.")
                return
            }
            runtime.restore()
        }
        guard listener == nil || listener !== runtime.account else { return }
        detach()
        guard let account = runtime.account else {
            showStatus("No songs queued", "Open OtoHari on the iPhone to sign in.")
            return
        }
        listener = account
        showStatus("Restoring queue")
        connection = Task { [weak self, weak account] in
            guard let account else { return }
            do {
                _ = try await account.connect()
                await account.player.awaitQueueRestore()
            } catch {
                guard !Task.isCancelled, let self, self.runtime.account === account else { return }
                self.listener = nil
                self.showStatus("Saved queue unavailable", "Check the connection and sign-in on the iPhone.")
                return
            }
            guard !Task.isCancelled, let self, self.runtime.account === account else { return }
            let player = account.player
            let prefs = player.preferences
            Publishers.Merge4(player.$queue.map { _ in () }, player.$index.map { _ in () },
                              player.$playing.map { _ in () }, player.$occurrence.map { _ in () })
                .receive(on: DispatchQueue.main).sink { [weak self] _ in
                    self?.refreshQueue()
                    self?.refreshNowPlaying()
                }.store(in: &self.accountCancellables)
            Publishers.Merge3(player.$upcomingOrder.map { _ in () }, player.$repeatMode.map { _ in () },
                              player.$speed.map { _ in () })
                .receive(on: DispatchQueue.main).sink { [weak self] _ in
                    self?.refreshNowPlaying()
                }.store(in: &self.accountCancellables)
            player.$current
                .receive(on: DispatchQueue.main).sink { [weak self] track in
                    self?.loadFavoriteStatus(for: track)
                    self?.refreshNowPlaying()
                }.store(in: &self.accountCancellables)
            prefs.$carLayout
                .receive(on: DispatchQueue.main).sink { [weak self] _ in
                    self?.rebuildTabs(force: false)
                    self?.refreshNowPlaying()
                }.store(in: &self.accountCancellables)
            self.loadFavoriteStatus(for: player.current)
            self.rebuildTabs(force: true)
            self.refreshQueue()
            self.refreshNowPlaying()
        }
    }

    private func showStatus(_ title: String, _ detail: String? = nil) {
        displayedQueue = nil
        statusTemplate.emptyViewTitleVariants = [title]
        statusTemplate.emptyViewSubtitleVariants = detail.map { [$0] } ?? []
        statusTemplate.updateSections([])
        if let controller, controller.rootTemplate !== statusTemplate {
            controller.setRootTemplate(statusTemplate, animated: false, completion: nil)
        }
    }

    // MARK: - Root CPTabBarTemplate

    private func rebuildTabs(force: Bool) {
        guard let controller, let account = listener, runtime.account === account else { return }
        let layout = account.player.preferences.carLayout
        let maxTabs = min(CarLayout.maxTabs, CPTabBarTemplate.maximumTabCount)
        let desired = layout.effectiveTabs(
            limit: maxTabs,
            downloads: account.player.downloads != nil,
            sessionOffline: account.session.offlineOnly
        )
        if !force && desired == activeTabs && layout.gridBrowse == activeGridBrowse &&
            layout.showArtwork == activeShowArtwork && layout.offlineOnly == activeOfflineOnly && tabBar != nil {
            return
        }
        cancelTabTasks()
        resetBrowser()
        activeTabs = desired
        activeGridBrowse = layout.gridBrowse
        activeShowArtwork = layout.showArtwork
        activeOfflineOnly = layout.offlineOnly
        tabTemplates.removeAll()

        if desired.isEmpty {
            showStatus("No downloads available", "Save music on your iPhone to listen offline in CarPlay.")
            return
        }

        var templates = [CPTemplate]()
        for tab in desired {
            let template: CPTemplate
            if tab == .queue {
                queueTemplate.tabTitle = tab.title
                queueTemplate.tabImage = UIImage(systemName: tab.systemImage)
                queueTemplate.emptyViewTitleVariants = ["No songs queued"]
                queueTemplate.emptyViewSubtitleVariants = ["Choose music from another tab to start listening."]
                template = queueTemplate
            } else if tab == .pinned && layout.gridBrowse {
                let grid = CPGridTemplate(title: tab.title, gridButtons: [])
                grid.tabTitle = tab.title
                grid.tabImage = UIImage(systemName: tab.systemImage)
                template = grid
            } else {
                let list = CPListTemplate(title: tab.title, sections: [])
                list.tabTitle = tab.title
                list.tabImage = UIImage(systemName: tab.systemImage)
                list.emptyViewTitleVariants = ["Loading…"]
                template = list
            }
            tabTemplates[ObjectIdentifier(template)] = tab
            templates.append(template)
        }

        let bar = CPTabBarTemplate(templates: templates)
        bar.delegate = self
        tabBar = bar
        controller.setRootTemplate(bar, animated: false, completion: nil)
        refreshQueue()
        if let first = templates.first, let firstTab = tabTemplates[ObjectIdentifier(first)] {
            if firstTab != .queue { loadRootTab(firstTab, template: first, account: account) }
        }
    }

    public func tabBarTemplate(_ tabBarTemplate: CPTabBarTemplate, didSelect selectedTemplate: CPTemplate) {
        guard let account = listener, runtime.account === account,
              let tab = tabTemplates[ObjectIdentifier(selectedTemplate)] else { return }
        if tab == .queue {
            refreshQueue()
        } else {
            loadRootTab(tab, template: selectedTemplate, account: account)
        }
    }

    private func loadRootTab(_ tab: CarTab, template: CPTemplate, account: ListeningAccount) {
        tabTasks[tab]?.cancel()
        let folder = QuickMusic.forCarTab(tab)
        let showArt = account.player.preferences.carLayout.showArtwork
        tabTasks[tab] = Task { [weak self, weak account] in
            guard let account else { return }
            let rows = await self?.loadFolderRows(folder, account: account)
            guard let self, !Task.isCancelled, self.runtime.account === account else { return }
            guard let rows else {
                if let list = template as? CPListTemplate {
                    list.emptyViewTitleVariants = ["Unavailable. Select this tab again to retry."]
                    list.updateSections([])
                }
                return
            }
            if let grid = template as? CPGridTemplate {
                self.populateGrid(grid, rows: rows, account: account, showArt: showArt)
            } else if let list = template as? CPListTemplate {
                list.emptyViewTitleVariants = [folder.emptyMessage]
                let items = self.makeListItems(rows: rows, account: account, showArt: showArt, fromRootTab: true)
                list.updateSections(items.isEmpty ? [] : [CPListSection(items: items)])
            }
        }
    }

    private func populateGrid(_ grid: CPGridTemplate, rows: [QuickRow], account: ListeningAccount, showArt: Bool) {
        let cap = min(8, rows.count)
        let slice = Array(rows.prefix(cap))
        let placeholder = Self.symbolGridImage(systemName: "pin.fill")
        let buttons: [CPGridButton] = slice.map { row in
            CPGridButton(titleVariants: [String(row.title.prefix(40))], image: placeholder) { [weak self, weak account] _ in
                guard let self, let account, self.runtime.account === account else { return }
                self.activateRow(row, account: account, fromRootTab: true)
            }
        }
        grid.updateGridButtons(buttons)
        guard showArt, !slice.isEmpty else { return }
        let task = Task { [weak self, weak account, weak grid] in
            guard let self, let account, let grid else { return }
            var images = Array(repeating: placeholder, count: slice.count)
            var updated = false
            for (idx, row) in slice.enumerated() {
                guard !Task.isCancelled else { return }
                if let img = await self.loadThumbnail(for: row, account: account, size: CGSize(width: 80, height: 80)) {
                    images[idx] = img
                    updated = true
                }
            }
            guard updated, !Task.isCancelled, self.runtime.account === account else { return }
            let refreshed: [CPGridButton] = slice.enumerated().map { idx, row in
                CPGridButton(titleVariants: [String(row.title.prefix(40))], image: images[idx]) { [weak self, weak account] _ in
                    guard let self, let account, self.runtime.account === account else { return }
                    self.activateRow(row, account: account, fromRootTab: true)
                }
            }
            grid.updateGridButtons(refreshed)
        }
        artworkTasks.append(task)
    }

    // MARK: - Play Queue Tab

    private func refreshQueue() {
        guard let account = listener, runtime.account === account, controller != nil else { return }
        let rows = account.player.carQueue(limit: CPListTemplate.maximumItemCount)
        let showArt = account.player.preferences.carLayout.showArtwork
        guard rows != displayedQueue else { return }
        queueArtwork?.cancel()
        queueArtwork = nil
        displayedQueue = rows
        let items: [CPListItem] = rows.map { row in
            let item = CPListItem(text: row.title, detailText: row.artist)
            item.isPlaying = row.playing
            item.handler = { [weak self] _, done in
                defer { done() }
                self?.playQueueRow(row)
            }
            return item
        }
        queueTemplate.updateSections(items.isEmpty ? [] : [CPListSection(items: items)])
        guard showArt, !rows.isEmpty else { return }
        // Fetch each unique cover once per queue snapshot, with at most one request in flight.
        queueArtwork = Task { [weak self, weak account] in
            var seen = Set<String>()
            for row in rows where !row.albumId.isEmpty && seen.insert(row.albumId).inserted {
                guard !Task.isCancelled, let self, let account, self.runtime.account === account else { return }
                guard let cover = await self.loadAlbumThumbnail(albumId: row.albumId, account: account) else { continue }
                guard !Task.isCancelled, self.runtime.account === account else { return }
                for (song, item) in zip(rows, items) where song.albumId == row.albumId {
                    item.setImage(cover)
                }
            }
        }
    }

    private func playQueueRow(_ row: CarQueueRow) {
        guard let controller, let account = listener, account === runtime.account else { return }
        guard account.player.playFromCar(row) else { refreshQueue(); return }
        pushNowPlaying(controller)
    }

    // MARK: - Sub-folder Browser (Single Push Template for Deep Hierarchy Safety)

    private func makeListItems(rows: [QuickRow], account: ListeningAccount, showArt: Bool, fromRootTab: Bool) -> [CPListItem] {
        rows.map { row in
            let item = CPListItem(
                text: String(row.title.prefix(256)),
                detailText: String(row.detail.prefix(256)),
                image: nil,
                accessoryImage: nil,
                accessoryType: row.folder == nil ? .none : .disclosureIndicator
            )
            item.handler = { [weak self, weak account] _, done in
                defer { done() }
                guard let self, let account, self.runtime.account === account else { return }
                self.activateRow(row, account: account, fromRootTab: fromRootTab)
            }
            if showArt {
                let task = Task { [weak self, weak account, weak item] in
                    guard let self, let account, let item, !Task.isCancelled else { return }
                    if let image = await self.loadThumbnail(for: row, account: account, size: CGSize(width: 96, height: 96)) {
                        guard !Task.isCancelled else { return }
                        item.setImage(image)
                    }
                }
                artworkTasks.append(task)
            }
            return item
        }
    }

    private func activateRow(_ row: QuickRow, account: ListeningAccount, fromRootTab: Bool) {
        guard let controller else { return }
        if let folder = row.folder {
            openFolder(folder, account: account, fromRootTab: fromRootTab)
        } else if let choice = row.selection {
            guard account.player.playQuick(choice, session: account.session) else {
                if !fromRootTab { showBrowsePage("Downloads changed. Go up and reopen this list.") }
                return
            }
            pushNowPlaying(controller)
        }
    }

    private func openFolder(_ folder: QuickMusic, account: ListeningAccount, fromRootTab: Bool) {
        guard let controller else { return }
        if fromRootTab || browse == nil || controller.topTemplate !== browse {
            resetBrowser()
            let page = CPListTemplate(title: folder.title, sections: [])
            browse = page
            controller.pushTemplate(page, animated: true, completion: nil)
        }
        guard let browse else { return }
        generation = UUID()
        let current = generation
        loading?.cancel()
        browse.trailingNavigationBarButtons = [CPBarButton(title: "Cancel") { [weak self] _ in
            guard let self, self.generation == current else { return }
            self.loading?.cancel()
            if self.history.isEmpty {
                self.controller?.popTemplate(animated: true, completion: nil)
                self.resetBrowser()
            } else {
                self.showBrowsePage()
            }
        }]
        browse.emptyViewTitleVariants = ["Loading…"]
        browse.updateSections([])
        loading = Task { [weak self, weak account] in
            guard let self, let account else { return }
            let rows = await self.loadFolderRows(folder, account: account)
            guard !Task.isCancelled, self.generation == current, self.runtime.account === account else { return }
            guard let rows else {
                if self.history.isEmpty {
                    browse.emptyViewTitleVariants = ["Unavailable. Go back and try again."]
                    browse.trailingNavigationBarButtons = []
                    browse.updateSections([])
                } else {
                    self.showBrowsePage("Unavailable. Choose again to retry.")
                }
                return
            }
            if self.history.count >= 20 { self.history.removeFirst() }
            self.history.append((folder.title, rows, folder.emptyMessage))
            self.showBrowsePage()
        }
    }

    private func showBrowsePage(_ notice: String? = nil) {
        guard let browse, let page = history.last, let account = listener, account === runtime.account else { return }
        generation = UUID()
        let current = generation
        browse.trailingNavigationBarButtons = history.count > 1 ? [CPBarButton(title: "Up") { [weak self] _ in
            guard let self, self.generation == current, self.history.count > 1 else { return }
            self.history.removeLast()
            self.showBrowsePage()
        }] : []
        browse.emptyViewTitleVariants = [page.empty]
        let showArt = account.player.preferences.carLayout.showArtwork
        let items = makeListItems(rows: page.rows, account: account, showArt: showArt, fromRootTab: false)
        browse.updateSections([CPListSection(items: items, header: notice ?? page.title, sectionIndexTitle: nil)])
    }

    private func loadFolderRows(_ folder: QuickMusic, account: ListeningAccount) async -> [QuickRow]? {
        let files = folder.needsDownloadIndex ? account.player.downloads : nil
        let saved = files.flatMap {
            $0.ready ? DownloadedLibrary($0.songs.map(\.track), index: $0.index, feedback: $0.feedback, played: $0.played ?? []) : nil
        }
        let limit = min(41, CPListTemplate.maximumItemCount)
        return try? await folder.load(
            account.session,
            layout: account.model.layout,
            downloads: saved,
            limit: limit,
            discover: account.model.discover,
            filters: account.model.filters,
            displays: account.model.displays
        )
    }

    // MARK: - Now Playing Controls & Observer

    private func refreshNowPlaying() {
        guard let account = listener, runtime.account === account else { return }
        let player = account.player
        let layout = account.player.preferences.carLayout
        let now = CPNowPlayingTemplate.shared
        now.isUpNextButtonEnabled = !player.queue.isEmpty
        now.upNextTitle = "Queue"
        let hasAlbumLink = player.current?.albumPin != nil && !account.session.offlineOnly && !layout.offlineOnly
        now.isAlbumArtistButtonEnabled = hasAlbumLink

        var buttons = [CPNowPlayingButton]()
        for action in layout.normalizedActions {
            switch action {
            case .favorite:
                let heart = currentFavorite == true ? "heart.fill" : "heart"
                let image = UIImage(systemName: heart) ?? UIImage()
                let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                    self?.toggleCurrentFavorite()
                }
                button.isEnabled = player.current != nil
                button.isSelected = currentFavorite == true
                buttons.append(button)
            case .shuffle:
                let button = CPNowPlayingShuffleButton { [weak self] _ in
                    self?.listener?.player.toggleShuffle()
                }
                button.isEnabled = player.queue.count > 1 && player.stationStatus == nil
                buttons.append(button)
            case .repeatMode:
                let button = CPNowPlayingRepeatButton { [weak self] _ in
                    guard let player = self?.listener?.player else { return }
                    player.repeatMode = (player.repeatMode + 1) % 3
                }
                button.isEnabled = player.listeningAlong == nil
                buttons.append(button)
            case .trackRadio:
                let image = UIImage(systemName: "dot.radiowaves.left.and.right") ?? UIImage()
                let button = CPNowPlayingImageButton(image: image) { [weak self] _ in
                    self?.startCurrentTrackRadio()
                }
                button.isEnabled = player.current?.pin.libraryRadio != nil && !account.session.offlineOnly && !layout.offlineOnly
                button.isSelected = player.stationStatus != nil
                buttons.append(button)
            case .speed:
                let button = CPNowPlayingPlaybackRateButton { [weak self] _ in
                    self?.cyclePlaybackSpeed()
                }
                button.isEnabled = player.current != nil
                buttons.append(button)
            }
        }
        now.updateNowPlayingButtons(buttons)
    }

    public func nowPlayingTemplateUpNextButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        guard let controller, let account = listener, runtime.account === account else { return }
        refreshQueue()
        if #available(iOS 17.0, *), let tabBar,
           let queueTab = tabTemplates.first(where: { $0.value == .queue })?.key,
           let template = tabBar.templates.first(where: { ObjectIdentifier($0) == queueTab }) {
            tabBar.select(template)
            controller.popToRootTemplate(animated: true, completion: nil)
            return
        }
        if controller.topTemplate !== queueTemplate {
            controller.pushTemplate(queueTemplate, animated: true, completion: nil)
        }
    }

    public func nowPlayingTemplateAlbumArtistButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        guard let account = listener, runtime.account === account,
              let pin = account.player.current?.albumPin,
              !account.session.offlineOnly, !account.player.preferences.carLayout.offlineOnly else { return }
        openFolder(QuickMusic.fromPin(pin), account: account, fromRootTab: true)
    }

    private func loadFavoriteStatus(for track: Track?) {
        favoriteTask?.cancel()
        favoriteTrackId = track?.id
        guard let track, let account = listener, runtime.account === account else {
            currentFavorite = nil
            return
        }
        if let store = account.player.downloads, store.ready,
           let saved = store.feedback[track.id, .favorite] {
            currentFavorite = saved.value == 1
        } else {
            currentFavorite = nil
        }
        guard !account.session.offlineOnly else { return }
        favoriteTask = Task { [weak self, weak account] in
            guard let account else { return }
            let value = try? await account.session.favoriteStatus(track)
            guard let self, !Task.isCancelled, self.favoriteTrackId == track.id else { return }
            self.currentFavorite = value
            self.refreshNowPlaying()
        }
    }

    private func toggleCurrentFavorite() {
        guard let account = listener, runtime.account === account,
              let track = account.player.current else { return }
        let target = !(currentFavorite == true)
        currentFavorite = target
        refreshNowPlaying()
        if let store = account.player.downloads, store.ready, store.keepsFeedback(track.id) {
            favoriteTask?.cancel()
            favoriteTask = Task { [weak store] in
                try? await store?.edit(track.id, .favorite, target ? 1 : 0)
            }
            return
        }
        guard !account.session.offlineOnly else { return }
        favoriteTask?.cancel()
        favoriteTask = Task { [weak self, weak account] in
            guard let account else { return }
            let result = try? await account.session.favorite(track, enabled: target)
            guard let self, !Task.isCancelled, self.favoriteTrackId == track.id else { return }
            if let result { self.currentFavorite = result }
            self.refreshNowPlaying()
        }
    }

    private func startCurrentTrackRadio() {
        guard let account = listener, runtime.account === account,
              let track = account.player.current,
              let pin = track.pin.libraryRadio,
              !account.session.offlineOnly else { return }
        radioTask?.cancel()
        radioTask = Task { [weak self, weak account] in
            guard let account else { return }
            guard let tracks = try? await account.session.openRadio(pin), !tracks.isEmpty else { return }
            guard let self, !Task.isCancelled, self.runtime.account === account else { return }
            let combined = [track] + tracks.filter { $0.id != track.id }
            account.player.startStation(Station(radio: pin), tracks: combined, session: account.session, index: 0)
            self.refreshNowPlaying()
        }
    }

    private func cyclePlaybackSpeed() {
        guard let player = listener?.player else { return }
        let cycle: [Float] = [1, 1.25, 1.5, 2, 0.75]
        let next: Float
        if let idx = cycle.firstIndex(of: player.speed) {
            next = cycle[(idx + 1) % cycle.count]
        } else {
            next = 1
        }
        player.setSpeed(next)
    }

    private func pushNowPlaying(_ controller: CPInterfaceController) {
        let now = CPNowPlayingTemplate.shared
        if controller.topTemplate !== now {
            controller.pushTemplate(now, animated: true, completion: nil)
        }
    }

    // MARK: - Artwork Helpers

    private func loadThumbnail(for row: QuickRow, account: ListeningAccount, size: CGSize) async -> UIImage? {
        if let song = row.selection?.song {
            return await loadTrackThumbnail(song: song, account: account, size: size)
        }
        if let pin = row.homePin, pin.kind == .album, !pin.key.isEmpty {
            return await loadAlbumThumbnail(albumId: pin.key, account: account, size: size)
        }
        return nil
    }

    private func loadTrackThumbnail(song: Track, account: ListeningAccount, size: CGSize = CGSize(width: 96, height: 96)) async -> UIImage? {
        if let data = await account.player.downloads?.cover(song), let image = Self.scaledImage(data, size: size) {
            return image
        }
        if !song.albumId.isEmpty {
            return await loadAlbumThumbnail(albumId: song.albumId, account: account, size: size)
        }
        return nil
    }

    private func loadAlbumThumbnail(albumId: String, account: ListeningAccount, size: CGSize = CGSize(width: 96, height: 96)) async -> UIImage? {
        if let data = await account.player.downloads?.cover(albumId), let image = Self.scaledImage(data, size: size) {
            return image
        }
        guard !account.session.offlineOnly, !account.player.preferences.carLayout.offlineOnly else { return nil }
        if let data = try? await account.session.cover(albumId: albumId), let image = Self.scaledImage(data, size: size) {
            return image
        }
        return nil
    }

    private static func scaledImage(_ data: Data, size: CGSize) -> UIImage? {
        guard let raw = UIImage(data: data) else { return nil }
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { _ in
            raw.draw(in: CGRect(origin: .zero, size: size))
        }
    }

    private static func symbolGridImage(systemName: String) -> UIImage {
        let size = CGSize(width: 80, height: 80)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { ctx in
            UIColor.secondarySystemFill.setFill()
            UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 14).fill()
            if let icon = UIImage(systemName: systemName)?.withTintColor(.label, renderingMode: .alwaysOriginal) {
                let inset = CGRect(x: 22, y: 22, width: 36, height: 36)
                icon.draw(in: inset)
            }
        }
    }

    // MARK: - Lifecycle & Cleanup

    private func cancelTabTasks() {
        queueArtwork?.cancel()
        queueArtwork = nil
        displayedQueue = nil
        for task in tabTasks.values { task.cancel() }
        tabTasks.removeAll()
        for task in artworkTasks { task.cancel() }
        artworkTasks.removeAll()
    }

    private func resetBrowser() {
        generation = UUID()
        loading?.cancel()
        loading = nil
        history.removeAll()
        browse?.updateSections([])
        browse = nil
    }

    private func detach() {
        cancelTabTasks()
        resetBrowser()
        favoriteTask?.cancel()
        favoriteTask = nil
        radioTask?.cancel()
        radioTask = nil
        connection?.cancel()
        connection = nil
        accountCancellables.removeAll()
        tabTemplates.removeAll()
        activeTabs = []
        tabBar = nil
        currentFavorite = nil
        favoriteTrackId = nil
        listener = nil
        CPNowPlayingTemplate.shared.updateNowPlayingButtons([])
        CPNowPlayingTemplate.shared.isUpNextButtonEnabled = false
        CPNowPlayingTemplate.shared.isAlbumArtistButtonEnabled = false
    }

    public func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                         didDisconnectInterfaceController controller: CPInterfaceController) {
        CPNowPlayingTemplate.shared.remove(self)
        self.controller = nil
        observations.removeAll()
        detach()
        showStatus("No songs queued")
    }
}
#endif
