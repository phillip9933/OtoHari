import Foundation

let independent = TrackFades(500, 0, smart: false)
precondition(independent.gain(position: 0.25, duration: 10, keepIntro: false, keepTail: false) == 0.5)
precondition(independent.gain(position: 9.9, duration: 10, keepIntro: false, keepTail: false) == 1)
let fadeOut = TrackFades(0, 2000, smart: false)
precondition(fadeOut.gain(position: 0, duration: 10, keepIntro: false, keepTail: false) == 1)
precondition(fadeOut.gain(position: 9, duration: 10, keepIntro: false, keepTail: false) == 0.5)
precondition(fadeOut.gain(position: 9, duration: 10, keepIntro: false, keepTail: true) == 1)
func quiet(_ bins: Int) -> [Double] { Array(repeating: 0.015, count: bins) + [0.25] }
precondition(TrackFades.overlap(tail: quiet(14), head: quiet(10), outgoing: 6, incoming: 6) == 2.4)
precondition(TrackFades.overlap(tail: quiet(0), head: quiet(2), outgoing: 40, incoming: 40) == 0)
precondition(TrackFades.overlap(tail: quiet(60), head: quiet(80), outgoing: 5, incoming: 10) == 2.5)
precondition(TrackFades.overlap(tail: quiet(80), head: quiet(80), outgoing: 20, incoming: 20) == 8)
precondition(TrackFades.overlap(tail: quiet(120), head: quiet(120), outgoing: 30, incoming: 30, maximum: 12) == 12)
precondition(TrackFades.overlap(tail: quiet(120), head: quiet(120), outgoing: 30, incoming: 30, maximum: 2) == 2)
precondition(TrackFades(500, 2000, smart: true, smartMaxMs: 3000).smartMaxMs == 8000)
precondition(TrackFades(500, 2000, smart: true, smartMaxMs: 12000).settings["smartMaxMs"] as? Int == 12000)
func pulse(_ every: Int, _ phase: Int) -> [Double] {
    (0..<60).map { $0 % every == phase ? 0.4 : 0.12 }
}
let tail = Array(pulse(5, 1).reversed())
precondition(TrackFades.overlap(tail: tail, head: pulse(5, 2), outgoing: 6, incoming: 6) == 2.1)
precondition(TrackFades.overlap(tail: tail, head: pulse(7, 2), outgoing: 6, incoming: 6) == 0)
let a: [String: Any] = ["albumId": "album", "trackNumber": 8]
precondition(TrackFades.albumSequence(a, ["albumId": "album", "trackNumber": 9]))
precondition(TrackFades.albumSequence(a, ["albumId": "album", "discNumber": 2, "trackNumber": 1]))
precondition(!TrackFades.albumSequence(a, ["albumId": "other", "trackNumber": 9]))
let next: [String: Any] = ["albumId": "album", "trackNumber": 9]
let nextDisc: [String: Any] = ["albumId": "album", "discNumber": 2, "trackNumber": 1]
let later: [String: Any] = ["albumId": "album", "trackNumber": 10]
precondition(TrackFades.preservesAlbumBoundary(a, next, shuffled: false, repeatingTrack: false))
precondition(TrackFades.preservesAlbumBoundary(a, nextDisc, shuffled: false, repeatingTrack: false))
precondition(!TrackFades.preservesAlbumBoundary(a, later, shuffled: false, repeatingTrack: false))
precondition(!TrackFades.preservesAlbumBoundary(a, next, shuffled: true, repeatingTrack: false))
precondition(!TrackFades.preservesAlbumBoundary(a, next, shuffled: false, repeatingTrack: true))
precondition(!TrackFades.preservesAlbumBoundary(next, a, shuffled: false, repeatingTrack: false))
let manual = TrackFades(2000, 2000, smart: false)
precondition(manual.gain(position: 1, duration: 10, keepIntro: true, keepTail: false) == 1)
precondition(manual.gain(position: 1, duration: 10, keepIntro: false, keepTail: false) == 0.5)
precondition(manual.gain(position: 9, duration: 10, keepIntro: false, keepTail: true) == 1)
print("Independent fades, measured overlap bounds and automatic album continuity passed.")

precondition(TrackFades.SongRule([]) == nil && TrackFades.SongRule([99, 0]) == nil)
precondition(TrackFades.SongRule([-1])?.fades.gain(position: 0, duration: 10, keepIntro: false, keepTail: false) == 1)
let customSong = TrackFades.SongRule([500, 4000])!.fades
precondition(!customSong.smart && customSong.gain(position: 0.25, duration: 10, keepIntro: false, keepTail: false) == 0.5)
precondition(customSong.gain(position: 9, duration: 10, keepIntro: true, keepTail: true) == 1)
