#if os(iOS) || os(tvOS)
import MediaPlayer
import UIKit
import ImageIO
import OtoHariCore

@MainActor
final class RemotePlayback {
    private var targets: [(MPRemoteCommand, Any)] = []
    private var generation = UUID()
    private let center = MPRemoteCommandCenter.shared()

    #if os(iOS)
    var widget: ((WidgetSong, MPMediaItemArtwork?) -> Void)?
    #endif
    private var artworkKey: String?
    private var artwork: MPMediaItemArtwork?
    private var loading: Task<Void, Never>?

    // The system can retain artwork long after the view disappears. Limit the
    // decoded size and never include a server address in the published metadata.
    private func cover(_ track: Track, player: LibraryPlayer) {
        guard artworkKey != track.artworkKey else { return }
        loading?.cancel()
        artworkKey = track.artworkKey
        artwork = nil
        loading = Task { [weak self, weak player] in
            guard let data = await player?.currentArtwork(track.artworkKey), !Task.isCancelled,
                  let source = CGImageSourceCreateWithData(data as CFData, nil) else { return }
            let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 512]
            guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
                  let self, !Task.isCancelled, artworkKey == track.artworkKey, player?.current?.artworkKey == artworkKey else { return }
            let image = UIImage(cgImage: cg)
            artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            #if os(iOS)
            if let song = player?.widgetSong { widget?(song, artwork) }
            #endif
            guard !targets.isEmpty else { return }
            if var info = MPNowPlayingInfoCenter.default().nowPlayingInfo {
                info[MPMediaItemPropertyArtwork] = artwork
                MPNowPlayingInfoCenter.default().nowPlayingInfo = info
            }
        }
    }

    func activate(_ player: LibraryPlayer) {
        guard targets.isEmpty else { return }
        let session = generation
        func bind(_ command: MPRemoteCommand, _ run: @escaping @MainActor (LibraryPlayer) -> Void) {
            let token = command.addTarget { [weak player, weak self] _ in
                Task { @MainActor in
                    guard let self, session == self.generation, let player else { return }
                    run(player)
                }
                return .success
            }
            targets.append((command, token))
        }
        bind(center.playCommand) { $0.resume() }
        bind(center.pauseCommand) { $0.pause() }
        bind(center.stopCommand) { $0.pause() }
        bind(center.togglePlayPauseCommand) { $0.toggleFromRemote() }
        bind(center.previousTrackCommand) { $0.previous() }
        bind(center.nextTrackCommand) { $0.next() }
        func bindSetting<Value: Sendable>(_ command: MPRemoteCommand,
                read: @escaping (MPRemoteCommandEvent) -> Value?,
                apply: @escaping @MainActor (LibraryPlayer, RemoteQueueOptions, Value) -> Void) {
            let token = command.addTarget { [weak player, weak self] event in
                guard let value = read(event) else { return .commandFailed }
                Task { @MainActor in
                    guard let self, session == self.generation, let player, let options = player.remoteOptions else { return }
                    apply(player, options, value)
                }
                return .success
            }
            targets.append((command, token))
        }
        let speeds = LibraryPlayer.speeds
        center.changePlaybackRateCommand.supportedPlaybackRates = speeds.map { NSNumber(value: $0) }
        bindSetting(center.changePlaybackRateCommand, read: { event -> Float? in
            guard let value = (event as? MPChangePlaybackRateCommandEvent)?.playbackRate,
                  speeds.contains(value) else { return nil }
            return value
        }) { player, _, value in
            if player.speed != value { player.setSpeed(value) }
        }
        bindSetting(center.changeRepeatModeCommand, read: { event -> Int? in
            guard let value = (event as? MPChangeRepeatModeCommandEvent)?.repeatType else { return nil }
            switch value {
            case .off: return 0
            case .one: return 1
            case .all: return 2
            @unknown default: return nil
            }
        }) { player, options, value in
            if options.repeatMode != value { player.repeatMode = value }
        }
        bindSetting(center.changeShuffleModeCommand, read: { event -> Bool? in
            guard let value = (event as? MPChangeShuffleModeCommandEvent)?.shuffleType,
                  value == .items || value == .off else { return nil }
            return value == .items
        }) { player, options, value in
            if options.shouldToggle(value) { player.toggleShuffle() }
        }
        let seek = center.changePlaybackPositionCommand
        let token = seek.addTarget { [weak self, weak player] event in
            guard let seconds = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime, seconds.isFinite else {
                return .commandFailed
            }
            Task { @MainActor in
                guard let self, session == self.generation else { return }
                player?.seek(to: seconds)
            }
            return .success
        }
        targets.append((seek, token))
    }

    func update(_ player: LibraryPlayer, running: Bool) {
        #if os(iOS)
        // Paused queue restoration must not activate the audio session or take over
        // the lock screen. Reuse the previous thumbnail until real playback starts.
        if let widget, let song = player.widgetSong {
            widget(song, artworkKey == player.current?.artworkKey ? artwork : nil)
        }
        #endif
        guard !targets.isEmpty else { return }
        let state: RemoteTransport?
        let sample = player.preview
        if sample.target == .sample {
            clearCover()
            state = RemoteTransport.sample(sample.clips, index: sample.index, position: sample.position,
                                           duration: sample.length, playing: sample.playing)
        } else if let track = player.current {
            state = RemoteTransport(title: track.title, artist: track.artistName, album: track.albumTitle,
                                    index: player.index, count: player.queue.count, repeatMode: player.repeatMode,
                                    position: player.position, duration: player.duration,
                                    rate: running ? Double(player.speed) : 0, seek: player.canSeek, more: player.canPageForward || player.canAutoplayNext || player.canRequestStationNext)
            cover(track, player: player)
        } else {
            clear()
            return
        }
        let options = player.remoteOptions
        center.changePlaybackRateCommand.isEnabled = options != nil
        center.changeRepeatModeCommand.isEnabled = options != nil
        center.changeShuffleModeCommand.isEnabled = options?.canShuffle == true
        center.changeRepeatModeCommand.currentRepeatType = options?.repeatMode == 1 ? .one :
            (options?.repeatMode == 2 ? .all : .off)
        center.changeShuffleModeCommand.currentShuffleType = options?.shuffle == true ? .items : .off
        let available = sample.target.allowsNavigation
        center.previousTrackCommand.isEnabled = available && state?.previous == true
        center.nextTrackCommand.isEnabled = available && state?.next == true
        center.changePlaybackPositionCommand.isEnabled = available && state?.seek == true
        guard let state else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: state.title,
            MPMediaItemPropertyArtist: state.artist,
            MPMediaItemPropertyAlbumTitle: state.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: state.elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: state.rate
        ]
        #if os(iOS)
        info[MPNowPlayingInfoPropertyPlaybackQueueIndex] = state.index
        info[MPNowPlayingInfoPropertyPlaybackQueueCount] = state.count
        #endif
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        if state.duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = state.duration }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func clearCover() {
        loading?.cancel()
        loading = nil
        artwork = nil
        artworkKey = nil
    }

    func clear() {
        clearCover()
        generation = UUID()
        guard !targets.isEmpty else { return }
        for (command, token) in targets { command.removeTarget(token) }
        targets.removeAll()
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }
}
#endif
