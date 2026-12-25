#if DN_PLAYER_WIDGET
import Foundation
import MediaPlayer
import OtoHariPlayback

/// Reuse the shipping snapshot and renderer. The native profile key already includes
/// both the server and the listener, so no server URL or login is needed here.
@MainActor
final class NativeWidget: WidgetSink {
    private let publisher = WidgetPublishing()
    private let namespace = "otohari.native.v1"
    private var previous: WidgetSong?

    static func recognizes(_ url: URL) -> Bool {
        guard let host = PlayerWidgetSnapshot.hostID, url.scheme == host + ".widgets" else { return false }
        let saved = PlayerWidgetSnapshot.read()
        // Reject malformed or expired links before attempting a cold start. The
        // active profile and queue occurrence are checked again after restoration.
        return PlayerWidgetSnapshot.action(url.absoluteString, hostID: host,
                                           occurrence: saved?.occurrence, saved: saved) != nil
    }

    func select(owner: String) {
        previous = nil
        publisher.owner(server: namespace, user: owner)
    }

    func publish(owner: String, song: WidgetSong, artwork: MPMediaItemArtwork?) {
        if song.replaces(previous) { publisher.clear() }
        previous = song
        publisher.publish(server: namespace, user: owner,
                          track: ["id": song.id, "title": song.title, "artist": song.artist, "album": song.album],
                          index: song.index, playing: song.playing, canNext: song.canNext, art: artwork,
                          position: song.position, duration: song.duration, miniWaveform: song.miniWaveform)
    }

    func action(_ url: URL, owner: String, song: WidgetSong) -> String? {
        guard previous?.occurrence == song.occurrence else { return nil }
        return publisher.action(url.absoluteString, server: namespace, user: owner, track: song.id, index: song.index)
    }

    func clear() {
        previous = nil
        publisher.clear()
    }
}
#endif
