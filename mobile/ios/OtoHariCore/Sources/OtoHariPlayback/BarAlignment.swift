import Foundation

/// Each bin spans 10 ms in playback order. Never infer metre from tempo alone.
enum BarAlignment {
    private struct Grid {
        let hits: [Int]
        let phase: Int
        let spacing: Double
    }
    private static func beats(_ x: [Double]) -> Grid? {
        guard (400...1200).contains(x.count), x.allSatisfy({ (0...1).contains($0) }),
              let peak = x.max(), peak >= 0.04 else { return nil }
        func before(_ i: Int) -> Double { (x[i-3] + x[i-2] + x[i-1]) / 3 }
        var hits = [Int]()
        for i in 3..<(x.count - 2) {
            let baseline = before(i)
            if x[i] - baseline < 0.2 * peak || x[i] < 1.6 * baseline || i - (hits.last ?? -12) < 12 { continue }
            guard hits.count < 48 else { return nil }
            hits.append(i)
        }
        guard hits.count >= 9 else { return nil }
        let spacing = Double(hits[hits.count - 1] - hits[0]) / Double(hits.count - 1)
        guard (32...95).contains(spacing) else { return nil }
        var strength = [Double](repeating: 0, count: 4)
        var count = strength
        for (i, hit) in hits.enumerated() {
            if abs(Double(hit - hits[0]) - spacing * Double(i)) > 1.6 { return nil }
            strength[i % 4] += x[hit] - before(hit)
            count[i % 4] += 1
        }
        for i in strength.indices { strength[i] /= count[i] }
        guard let phase = strength.indices.max(by: { strength[$0] < strength[$1] }) else { return nil }
        for i in strength.indices where i != phase && strength[phase] < 1.3 * strength[i] { return nil }
        for i in stride(from: phase, to: hits.count, by: 4) {
            let j = hits[i]
            if x[j] - before(j) < 0.8 * strength[phase] { return nil }
        }
        return Grid(hits: hits, phase: phase, spacing: spacing)
    }

    static func overlap(_ tail: [Double], _ head: [Double], cap: Int) -> Int {
        guard let a = beats(tail), let b = beats(head),
              abs(a.spacing - b.spacing) <= 0.012 * min(a.spacing, b.spacing) else { return 0 }
        for i in stride(from: a.phase, to: a.hits.count, by: 4) {
            let bins = tail.count - a.hits[i] + b.hits[b.phase]
            guard bins >= 40, bins <= min(tail.count, head.count), bins * 10 <= cap else { continue }
            var pairs = 0
            for j in b.hits.indices {
                let k = i + j - b.phase
                if !a.hits.indices.contains(k) || b.hits[j] >= bins { continue }
                if abs(tail.count - a.hits[k] + b.hits[j] - bins) > 2 { pairs = 0; break }
                pairs += 1
            }
            if pairs >= 4 { return bins * 10 }
        }
        return 0
    }
}
