import Foundation

struct TrackFades: Equatable {
    static let durations = [0, 500, 2000, 4000, 8000]
    struct SongRule: Equatable {
        let enabled: Bool
        let input: Int
        let output: Int
        init?(_ stored: [Int]) {
            if stored == [-1] { enabled = false; input = 0; output = 0 }
            else if stored.count == 2 && stored.allSatisfy(TrackFades.durations.contains) {
                enabled = true; input = stored[0]; output = stored[1]
            } else { return nil }
        }
        var fades: TrackFades { TrackFades(input, output, smart: false) }
    }
    static let defaultMaxMs = 8000
    let fadeInMs: Int
    let fadeOutMs: Int
    let smart: Bool
    let smartMaxMs: Int

    init(_ input: Int, _ output: Int, smart: Bool, smartMaxMs: Int = TrackFades.defaultMaxMs) {
        self.fadeInMs = Self.durations.contains(input) ? input : 0
        self.fadeOutMs = Self.durations.contains(output) ? output : 0
        self.smart = smart
        self.smartMaxMs = [2000, 4000, 6000, 8000, 10000, 12000].contains(smartMaxMs)
            ? smartMaxMs : TrackFades.defaultMaxMs
    }
    var settings: [String: Any] {
        ["fadeInMs": fadeInMs, "fadeOutMs": fadeOutMs, "smart": smart, "smartMaxMs": smartMaxMs]
    }

    func gain(position: Double, duration: Double, keepIntro: Bool, keepTail: Bool) -> Float {
        let input = keepIntro ? 0 : Double(fadeInMs) / 1000
        let output = keepTail ? 0 : Double(fadeOutMs) / 1000
        let scale = duration > 0 && input + output > duration ? duration / (input + output) : 1
        return Float(max(0, min(1, input > 0 ? position / (input * scale) : 1,
                                output > 0 && duration > 0 ? (duration - position) / (output * scale) : 1)))
    }
    private static func quiet(_ bins: [Double]) -> Double {
        let threshold = min(0.063, max(0.00316, (bins.max() ?? 0) * 0.45))
        let count = bins.prefix(while: { $0 <= threshold }).count
        return count >= 2 ? Double(count) / 10 : 0
    }
    private static func pulses(_ bins: [Double]) -> (hits: [Int], period: Double)? {
        var hits = [Int]()
        for i in bins.indices.dropFirst() {
            let level = bins[i], previous = bins[i - 1]
            if level >= 0.09, level - previous >= 0.035, level >= 1.45 * previous,
               hits.last.map({ i - $0 >= 3 }) ?? true { hits.append(i) }
        }
        guard hits.count >= 5, let first = hits.first, let last = hits.last else { return nil }
        let period = Double(last - first) / Double(hits.count - 1)
        guard (3...10).contains(period),
              zip(hits.dropFirst(), hits).allSatisfy({ abs(Double($0.0 - $0.1) - period) <= 1 }) else { return nil }
        return (hits, period)
    }
    enum Plan: Equatable {
        case clean
        case quiet(seconds: Double, tail: Double, head: Double)
        case rhythmic(seconds: Double)

        var seconds: Double {
            switch self {
            case .clean: return 0
            case let .quiet(seconds, _, _), let .rhythmic(seconds): return seconds
            }
        }

        // The incoming player's actual start, not the request time, defines length.
        func progress(elapsed: Double, length: Double) -> Double {
            if elapsed >= length { return 1 }
            guard case let .quiet(_, tail, head) = self else { return max(0, elapsed / length) }
            let cut = (min(head, length) + length - min(tail, length)) / 2
            let radius = head > 0 && tail > 0 ? 0.18 : 0.08
            let start = max(0, cut - radius), end = min(length, cut + radius)
            let t = min(1, max(0, (elapsed - start) / (end - start)))
            return t * t * (3 - 2 * t)
        }
    }

    static func plan(tail: [Double], head: [Double], outgoing: Double, incoming: Double,
                        maximum: Double = Double(TrackFades.defaultMaxMs) / 1000) -> Plan {
        let cap = min(maximum, outgoing / 2, incoming / 2)
        let tailTime = quiet(tail), headTime = quiet(head)
        let quietTime = min(cap, tailTime + headTime)
        if quietTime >= 0.4 { return .quiet(seconds: quietTime, tail: tailTime, head: headTime) }
        guard let a = pulses(Array(tail.reversed())), let b = pulses(head),
              abs(a.period - b.period) <= 0.1 * min(a.period, b.period) else { return .clean }
        for count in (2...4).reversed() {
            let seconds = Double(tail.count - a.hits[a.hits.count - count] + b.hits[0]) / 10
            if seconds >= 0.4 && seconds <= cap { return .rhythmic(seconds: seconds) }
        }
        return .clean
    }
    static func preservesAlbumBoundary(_ a: [String: Any], _ b: [String: Any],
                                       shuffled: Bool, repeatingTrack: Bool) -> Bool {
        !shuffled && !repeatingTrack && albumSequence(a, b)
    }

    static func albumSequence(_ a: [String: Any], _ b: [String: Any]) -> Bool {
        func artist(_ track: [String: Any]) -> String {
            if let albumArtist = track["albumArtist"] as? String, !albumArtist.isEmpty { return albumArtist }
            return track["artist"] as? String ?? ""
        }
        let same: Bool
        if let first = a["albumId"] as? String, !first.isEmpty, let second = b["albumId"] as? String, !second.isEmpty {
            same = first == second
        } else {
            let album = a["album"] as? String ?? ""
            same = !album.isEmpty && album.lowercased() == (b["album"] as? String)?.lowercased() && !artist(a).isEmpty && artist(a).lowercased() == artist(b).lowercased()
        }
        guard same, let t = a["trackNumber"] as? Int, t > 0, let n = b["trackNumber"] as? Int, n > 0 else { return false }
        let disc = a["discNumber"] as? Int ?? 1, next = b["discNumber"] as? Int ?? 1
        return (disc == next && t < Int.max && n == t + 1) || (disc < Int.max && next == disc + 1 && n == 1)
    }
}
