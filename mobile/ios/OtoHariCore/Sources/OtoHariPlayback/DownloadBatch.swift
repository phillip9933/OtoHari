import Foundation
import OtoHariCore

struct DownloadLimit: Error {}

struct DownloadBatch {
    let obsolete: [SavedTrack]
    let promotions: [SavedTrack]
    let missing: [Track]
    let remaining: Int64
    let limited: Bool

    // A partially resolved collection must never authorize removal of older automatic copies.
    init(_ plan: DownloadPlan, saved: [SavedTrack], queued: Set<String>) {
        let byID = Dictionary(uniqueKeysWithValues: saved.map { ($0.track.id, $0) })
        let protected = saved.filter { !$0.cached && (plan.incomplete || queued.contains($0.track.id) || !$0.automatic) }
        var keep = Set(protected.map(\.track.id))
        var free = plan.index.policy.bytes - protected.filter(\.automatic).reduce(Int64(0)) { $0 + $1.bytes }
        var over = free < 0
        var new = [Track]()
        var upgrades = [SavedTrack]()
        for track in plan.wanted where !keep.contains(track.id) {
            guard let song = byID[track.id] else { new.append(track); continue }
            if song.bytes <= free {
                keep.insert(track.id)
                if song.cached { upgrades.append(song) }
                free -= song.bytes
            } else { over = true }
        }
        obsolete = saved.filter { $0.automatic && !keep.contains($0.track.id) }
        promotions = upgrades
        missing = new
        remaining = max(free, 0)
        limited = over
    }
}
