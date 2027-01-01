import Foundation

public struct LyricPhrase: Codable, Sendable, Equatable {
    public let text: String
    public let start, end: Double?

    public func active(at position: Double) -> Bool {
        guard let start else { return false }
        return start <= position && position < (end ?? .infinity)
    }
}

public struct LyricRow: Sendable {
    public let text: String
    public let start: Double?
    public let phrases: [LyricPhrase]
    var end: Double?

    /// A mismatched lyric sheet may outlast this edition. Keep those lines readable.
    public func seekTarget(duration: Double) -> Double? {
        guard let start, start.isFinite, start >= 0, duration <= 0 || start < duration else { return nil }
        return start
    }
}

// Enhanced LRC word stamps are absolute. The next timed line bounds the last
// phrase even if an untimed line or translation appears in between.
private let stamp = try? NSRegularExpression(pattern: #"<([0-9]{1,4}):([0-5][0-9])(?:\.([0-9]{1,3}))?>"#)

private extension LyricLine {
    func row(next nextLine: Double?) -> LyricRow {
        if let words, !words.isEmpty {
            let until = end.map { max($0, words.compactMap(\.end).max() ?? 0) }
            return LyricRow(text: text, start: start, phrases: words, end: until)
        }
        let next = [end, nextLine].compactMap { $0 }.min()
        let plain = LyricRow(text: text, start: start, phrases: [], end: end)
        guard text.contains("<"), let stamp else { return plain }
        let content = text as NSString
        var cursor = 0
        var time = start
        var valid = true
        var phrases = [LyricPhrase]()
        for match in stamp.matches(in: text, range: NSRange(location: 0, length: content.length)) {
            let fraction = match.range(at: 3)
            let digits = fraction.location == NSNotFound ? "0" : content.substring(with: fraction)
            guard let minutes = Int(content.substring(with: match.range(at: 1))),
                  let seconds = Int(content.substring(with: match.range(at: 2))),
                  let ms = Int(digits.padding(toLength: 3, withPad: "0", startingAt: 0)) else { continue }
            let boundary = Double(minutes * 60000 + seconds * 1000 + ms) / 1000
            if boundary < (time ?? 0) || boundary > (next ?? .infinity) { valid = false }
            if cursor < match.range.location {
                let span = NSRange(location: cursor, length: match.range.location - cursor)
                phrases.append(LyricPhrase(text: content.substring(with: span), start: time, end: boundary))
            }
            time = boundary
            cursor = NSMaxRange(match.range)
        }
        guard cursor > 0 else { return plain }
        if cursor < content.length {
            phrases.append(LyricPhrase(text: content.substring(from: cursor), start: time, end: next))
        }
        // Enhanced LRC can carry word times without a separate line cue.
        let timed = valid ? phrases : []
        let cue = start ?? timed.first(where: { $0.start != nil })?.start
        return LyricRow(text: phrases.map(\.text).joined(), start: cue, phrases: timed, end: end)
    }
}

public extension Array where Element == LyricLine {
    func lyricSheet() -> [LyricRow] {
        var next: Double?
        var result = [LyricRow]()
        for line in reversed() {
            let row = line.row(next: next)
            next = row.start ?? next
            if !row.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { result.append(row) }
        }
        return result.reversed()
    }
}

/// Keep original display indices even when translations or unsorted timestamps intervene.
public struct LyricTimeline: Sendable {
    public let rows: [LyricRow]
    public let syncLabel: InterfaceLabel
    private let cues: [(time: Double, index: Int)]
    public var timed: Bool { !cues.isEmpty }

    public init(_ rows: [LyricRow]) {
        self.rows = rows
        cues = rows.enumerated().compactMap { index, row -> (time: Double, index: Int)? in
            guard let time = row.start, time.isFinite else { return nil }
            return (time, index)
        }.sorted { $0.time < $1.time }

        // A stamp around an entire line, blank gap or zero-length cue isn't a word change.
        if cues.isEmpty {
            syncLabel = .plainLyrics
        } else if rows.contains(where: { row in
            row.phrases.lazy.filter { part in
                guard let start = part.start, start < (part.end ?? .infinity) else { return false }
                return part.text.contains { !$0.isWhitespace }
            }.prefix(2).count == 2
        }) {
            syncLabel = .wordSynced
        } else {
            syncLabel = .lineSynced
        }
    }

    public struct Frame: Sendable {
        public let current, next, word: Int?
        public let waitMs: Int
    }

    // Re-anchor to the actual playback clock on every wake, including after a seek.
    public func frame(at seconds: Double, rate: Double) -> Frame {
        let (anchor, next) = at(seconds)
        let current = anchor.flatMap { seconds < (rows[$0].end ?? .infinity) ? $0 : nil }
        let phrases = current.map { rows[$0].phrases } ?? []
        let word = phrases.firstIndex { $0.active(at: seconds) }
        var until = 200
        if rate.isFinite && rate > 0 {
            func wake(_ boundary: Double?) {
                guard let boundary, boundary > seconds else { return }
                let delay = (boundary - seconds) * 1000 / rate
                if delay < Double(until) { until = max(16, Int(delay.rounded(.toNearestOrEven))) }
            }
            wake(next.flatMap { rows[$0].start })
            wake(current.flatMap { rows[$0].end })
            if let word { wake(phrases[word].end) }
            else { wake(phrases.first { ($0.start ?? -.infinity) > seconds }?.start) }
        }
        return Frame(current: current, next: next, word: word, waitMs: until)
    }

    /// Anchor browsing once, then let the remote move independently of playback.
    public func browseIndex(at seconds: Double) -> Int? {
        let window = at(seconds)
        return window.current ?? window.next
    }

    public func at(_ seconds: Double) -> (current: Int?, next: Int?) {
        var low = 0, high = cues.count
        while low < high {
            let mid = (low + high) / 2
            if cues[mid].time <= seconds { low = mid + 1 } else { high = mid }
        }
        return (low > 0 ? cues[low - 1].index : nil, low < cues.count ? cues[low].index : nil)
    }
}
