import CarPlay
import UIKit

@MainActor
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var controller: CPInterfaceController?
    private let queue = CPListTemplate(title: "Play Queue", sections: [])
    private var displayed: [DNPlayerPlugin.CarTrack] = []
    private weak var player: DNPlayerPlugin?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect controller: CPInterfaceController) {
        self.controller = controller
        queue.emptyViewTitleVariants = ["No songs queued"]
        queue.emptyViewSubtitleVariants = ["Choose music in OtoHari on your iPhone while parked."]
        controller.setRootTemplate(queue, animated: false, completion: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(connectPlayer),
            name: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil)
        connectPlayer()
    }

    @objc private func connectPlayer() {
        guard controller != nil, player == nil else { return }
        let phone = PlayerViewController.phone
        guard phone.isViewLoaded || UIApplication.shared.isProtectedDataAvailable else {
            queue.emptyViewTitleVariants = ["Unlock your iPhone while parked"]
            queue.emptyViewSubtitleVariants = ["OtoHari needs access to your saved sign-in."]
            return
        }
        queue.emptyViewTitleVariants = ["No songs queued"]
        queue.emptyViewSubtitleVariants = ["Choose music in OtoHari on your iPhone while parked."]
        phone.loadViewIfNeeded()
        player = phone.player
        phone.player.carQueueChanged = { [weak self] in self?.refresh() }
        refresh()
    }

    private func refresh() {
        guard let player else { return }
        let tracks = player.carTracks(limit: min(50, CPListTemplate.maximumItemCount))
        guard tracks != displayed else { return }
        displayed = tracks
        let items = tracks.map { track in
            let item = CPListItem(text: track.title, detailText: track.artist)
            item.isPlaying = track.playing
            item.handler = { [weak self] _, finished in
                defer { finished() }
                self?.play(track.key)
            }
            return item
        }
        queue.updateSections(items.isEmpty ? [] : [CPListSection(items: items)])
    }

    private func play(_ key: UUID) {
        guard let controller, let player else { return }
        do {
            guard try player.playFromCar(key) else { refresh(); return }
            let nowPlaying = CPNowPlayingTemplate.shared
            if controller.topTemplate !== nowPlaying {
                controller.pushTemplate(nowPlaying, animated: true, completion: nil)
            }
        } catch {
            let close = CPAlertAction(title: "OK", style: .default) { [weak controller] _ in
                controller?.dismissTemplate(animated: true, completion: nil)
            }
            let alert = CPAlertTemplate(titleVariants: ["Audio playback is unavailable."], actions: [close])
            controller.presentTemplate(alert, animated: true, completion: nil)
        }
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController controller: CPInterfaceController) {
        NotificationCenter.default.removeObserver(self, name: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil)
        player?.carQueueChanged = nil
        player = nil
        self.controller = nil
        displayed = []
        queue.updateSections([])
    }
}
