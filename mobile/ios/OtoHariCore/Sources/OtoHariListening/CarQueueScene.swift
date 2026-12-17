#if os(iOS) && canImport(CarPlay)
import CarPlay
import Combine
import UIKit
import OtoHariPlayback
import OtoHariCore
import OtoHariHome

/// The phone target supplies the concrete scene class named in its Info.plist.
@MainActor
open class CarQueueScene: UIResponder, CPTemplateApplicationSceneDelegate {
    private let runtime = ListeningRuntime.shared
    private let queue = CPListTemplate(title: "Play Queue", sections: [])
    private var controller: CPInterfaceController?
    private var browse: CPListTemplate?
    private var history: [(title: String, rows: [QuickRow], empty: String)] = []
    private var loading: Task<Void, Never>?
    private var generation = UUID()
    private var displayed = [CarQueueRow]()
    private var connection: Task<Void, Never>?
    private var observations = Set<AnyCancellable>()
    private var changes: AnyCancellable?
    private weak var listener: ListeningAccount?

    public func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect controller: CPInterfaceController) {
        self.controller = controller
        controller.setRootTemplate(queue, animated: false, completion: nil)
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
                empty("Saved queue unavailable", "Unlock the iPhone to access saved sign-in.")
                return
            }
            runtime.restore()
        }
        guard listener == nil || listener !== runtime.account else { return }
        detach()
        guard let account = runtime.account else {
            empty("No songs queued", "Open OtoHari on the iPhone to sign in.")
            return
        }
        listener = account
        empty("Restoring queue")
        connection = Task { [weak self, weak account] in
            guard let account else { return }
            do {
                _ = try await account.connect()
                await account.player.awaitQueueRestore()
            } catch {
                guard !Task.isCancelled, let self, self.runtime.account === account else { return }
                self.listener = nil
                self.empty("Saved queue unavailable", "Check the connection and sign-in on the iPhone.")
                return
            }
            guard !Task.isCancelled, let self, self.runtime.account === account else { return }
            let player = account.player
            self.changes = Publishers.Merge4(player.$queue.map { _ in () }, player.$index.map { _ in () },
                                            player.$playing.map { _ in () }, player.$occurrence.map { _ in () })
                .receive(on: DispatchQueue.main).sink { [weak self] _ in self?.refresh() }
            self.empty("No songs queued", "Choose Music to start listening.")
            self.queue.trailingNavigationBarButtons = [CPBarButton(title: "Music") { [weak self, weak account] _ in
                guard let self, let account, self.runtime.account === account else { return }
                self.openMusic(account)
            }]
            self.refresh()
        }
    }

    private func empty(_ title: String, _ detail: String? = nil) {
        displayed = []
        queue.emptyViewTitleVariants = [title]
        queue.emptyViewSubtitleVariants = detail.map { [$0] } ?? []
        queue.updateSections([])
    }

    private func refresh() {
        guard let listener, runtime.account === listener, controller != nil else { return }
        let rows = listener.player.carQueue(limit: CPListTemplate.maximumItemCount)
        guard rows != displayed else { return }
        displayed = rows
        let items = rows.map { row in
            let item = CPListItem(text: row.title, detailText: row.artist)
            item.isPlaying = row.playing
            item.handler = { [weak self] _, done in
                defer { done() }
                self?.play(row)
            }
            return item
        }
        queue.updateSections(items.isEmpty ? [] : [CPListSection(items: items)])
    }

    private func play(_ row: CarQueueRow) {
        guard let controller, let listener, listener === runtime.account else { return }
        guard listener.player.playFromCar(row) else { refresh(); return }
        let now = CPNowPlayingTemplate.shared
        if controller.topTemplate !== now { controller.pushTemplate(now, animated: true, completion: nil) }
    }

    // Use one template for all levels so a long playlist never exhausts the host's template stack.
    private func openMusic(_ account: ListeningAccount) {
        guard let controller, controller.topTemplate === queue else { return }
        resetBrowser()
        let page = CPListTemplate(title: "Music", sections: [])
        browse = page
        let roots = QuickMusic.carRoots(limit: CPListTemplate.maximumItemCount, downloads: account.player.downloads != nil,
                                        offlineOnly: account.session.offlineOnly)
        history = [("Choose music", roots, "No music here yet")]
        showPage()
        controller.pushTemplate(page, animated: true, completion: nil)
    }

    private func resetBrowser() {
        generation = UUID()
        loading?.cancel()
        loading = nil
        history.removeAll()
        browse?.updateSections([])
        browse = nil
    }

    private func showPage(_ notice: String? = nil) {
        guard let browse, let page = history.last, let listener, listener === runtime.account else { return }
        generation = UUID()
        let current = generation
        browse.trailingNavigationBarButtons = history.count > 1 ? [CPBarButton(title: "Up") { [weak self] _ in
            guard let self, self.generation == current, self.history.count > 1 else { return }
            self.history.removeLast()
            self.showPage()
        }] : []
        browse.emptyViewTitleVariants = [page.empty]
        let items = page.rows.map { row in
            let item = CPListItem(text: String(row.title.prefix(256)), detailText: String(row.detail.prefix(256)),
                                  image: nil, accessoryImage: nil, accessoryType: row.folder == nil ? .none : .disclosureIndicator)
            item.handler = { [weak self, weak listener] _, done in
                defer { done() }
                guard let self, let listener, self.runtime.account === listener, self.generation == current,
                      let controller = self.controller, controller.topTemplate === self.browse else { return }
                if let folder = row.folder {
                    self.open(folder, listener)
                } else if let choice = row.selection {
                    guard listener.player.playQuick(choice, session: listener.session) else {
                        self.showPage("Downloads changed. Go up and reopen this list.")
                        return
                    }
                    controller.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
                }
            }
            return item
        }
        browse.updateSections([CPListSection(items: items, header: notice ?? page.title, sectionIndexTitle: nil)])
    }

    private func open(_ folder: QuickMusic, _ account: ListeningAccount) {
        guard let browse else { return }
        generation = UUID()
        let current = generation
        loading?.cancel()
        browse.trailingNavigationBarButtons = [CPBarButton(title: "Cancel") { [weak self] _ in
            guard let self, self.generation == current else { return }
            self.loading?.cancel()
            self.showPage()
        }]
        browse.emptyViewTitleVariants = ["Loading…"]
        browse.updateSections([])
        loading = Task { [weak self, weak account] in
            guard let account else { return }
            let files = folder.needsDownloadIndex ? account.player.downloads : nil
            let saved = files.flatMap { $0.ready ? DownloadedLibrary($0.songs.map(\.track), index: $0.index, feedback: $0.feedback, played: $0.played ?? []) : nil }
            let limit = min(41, CPListTemplate.maximumItemCount)
            do {
                let rows = try await folder.load(account.session, layout: account.model.layout, downloads: saved, limit: limit,
                                                 discover: account.model.discover, filters: account.model.filters,
                                                 displays: account.model.displays)
                guard let self, !Task.isCancelled, self.generation == current, self.runtime.account === account else { return }
                if self.history.count >= 20 { self.history.remove(at: 1) }
                self.history.append((folder.title, rows, folder.emptyMessage))
                self.showPage()
            } catch {
                guard let self, !Task.isCancelled, self.generation == current, self.runtime.account === account else { return }
                self.showPage("Unavailable. Choose again to retry.")
            }
        }
    }

    private func detach() {
        resetBrowser()
        queue.trailingNavigationBarButtons = []
        connection?.cancel()
        connection = nil
        changes = nil
        listener = nil
        if let controller, controller.topTemplate !== queue {
            controller.popToRootTemplate(animated: false, completion: nil)
        }
    }

    public func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                         didDisconnectInterfaceController controller: CPInterfaceController) {
        self.controller = nil
        observations.removeAll()
        detach()
        empty("No songs queued")
    }
}
#endif
