import Foundation

public enum QueuePlacement { case next, upNext, end }

/// Ranks identify occurrences. -1 is an unplayed pick, 0 a manually moved
/// or consumed pick. Both keep their slot through shuffle.
public struct UpcomingOrder: Equatable, Codable, Sendable {
    public private(set) var shuffled: Bool
    private var ranks: [Int]
    fileprivate var count: Int { ranks.count }

    public init(count: Int) {
        shuffled = false
        ranks = (0..<count).map { $0 + 1 }
    }

    // PlayerQueueOrder.Saved.original lists current indices in original order.
    // Invert it once so duplicate song IDs keep distinct ranks.
    init(earlier count: Int, original: [Int]?, priority: [Int], current: Int) throws {
        self.init(count: count)
        if let original {
            guard original.count == count, Set(original) == Set(ranks.indices) else { throw DNError.invalidResponse }
            shuffled = true
            for (rank, index) in original.enumerated() { ranks[index] = rank + 1 }
        }
        guard priority.count <= count, Set(priority).count == priority.count,
              priority.allSatisfy({ ranks.indices.contains($0) }) else { throw DNError.invalidResponse }
        for index in priority where index > current { ranks[index] = -1 }
    }

    func valid(_ count: Int) -> Bool {
        let movable = ranks.filter { $0 > 0 }
        return ranks.count == count && ranks.allSatisfy { (-1...1_000_000_000).contains($0) }
            && Set(movable).count == movable.count
    }

    public var snapshot: Self? { shuffled || ranks.contains(where: { $0 <= 0 }) ? self : nil }

    /// Evict only played history at a page boundary. Repeat All needs its original loop.
    public mutating func trimHistory(current: Int, adding: Int, windowStart: Int, repeatAll: Bool) -> Int {
        guard ranks.indices.contains(current), current > 50, adding > 0, !repeatAll,
              windowStart > 0 || adding > 2_000 - count, windowStart <= 1_000_000_000 - current else { return 0 }
        let trim = current - 50
        ranks.removeFirst(trim)
        return trim
    }

    public func picked(_ position: Int) -> Bool { ranks.indices.contains(position) && ranks[position] == -1 }

    // Pending picks can be noncontiguous. A manually moved next song is fixed too.
    func allowsMix(after current: Int, size: Int) -> Bool {
        guard ranks.indices.contains(current), count == size,
              !ranks.indices.contains(current + 1) || ranks[current + 1] != 0 else { return false }
        return insertion(current: current, placement: .upNext) == current + 1
    }

    public enum Group: Sendable { case picks, original }

    /// Only label transitions after the playing occurrence, including noncontiguous picks.
    public func heading(_ position: Int, current: Int) -> Group? {
        guard ranks.indices.contains(current), ranks.indices.contains(position), position > current else { return nil }
        let previous = position > current + 1 && picked(position - 1)
        guard picked(position) != previous else { return nil }
        return previous ? .original : .picks
    }

    /// A selection made while browsing follows normal track advances, never a replacement queue.
    public func pickPosition(origin: UUID, queueID: UUID, size: Int, current: Int, streamingRadio: Bool,
                             placement: QueuePlacement) -> Int? {
        guard origin == queueID, !streamingRadio, size == count, ranks.indices.contains(current) else { return nil }
        return insertion(current: current, placement: placement)
    }

    public func insertion(current: Int, placement: QueuePlacement) -> Int? {
        guard let start = queueInsertion(size: ranks.count, current: current, playNext: placement != .end) else { return nil }
        return placement == .upNext ? max(start, (ranks.lastIndex(of: -1) ?? -1) + 1) : start
    }

    public func destination(current: Int, from: Int) -> Int? {
        guard ranks.indices.contains(from), from > current, !picked(from),
              let end = insertion(current: current, placement: .upNext) else { return nil }
        return from < end ? end - 1 : end
    }

    public mutating func consume(through index: Int) {
        guard ranks.indices.contains(index), let first = ranks.firstIndex(of: -1), first <= index else { return }
        for i in first...index where ranks[i] == -1 { ranks[i] = 0 }
    }

    public func canToggle(_ current: Int) -> Bool {
        ranks.indices.contains(current) && (shuffled ||
            ranks.indices.dropFirst(current + 1).lazy.filter { ranks[$0] > 0 }.prefix(2).count == 2)
    }

    /// Return source indices for the new order. Never replay the already-heard prefix.
    public mutating func toggle(_ current: Int, draw: (([Int]) -> [Int])? = nil) -> [Int]? {
        guard canToggle(current) else { return nil }
        let positions = ranks.indices.filter { $0 > current && ranks[$0] > 0 }
        let sources = shuffled ? positions.sorted { ranks[$0] < ranks[$1] } : (draw?(positions) ?? permutation(positions))
        guard sources.count == positions.count, Set(sources) == Set(positions) else { return nil }
        var plan = Array(ranks.indices)
        for (position, source) in zip(positions, sources) { plan[position] = source }
        ranks = shuffled ? plan.map { ranks[$0] } : plan.map { ranks[$0] <= 0 ? ranks[$0] : $0 + 1 }
        shuffled.toggle()
        return plan
    }

    public mutating func page(_ count: Int) -> [Int] {
        let indices = Array(0..<count)
        let order = shuffled ? permutation(indices) : indices
        let last = max(0, ranks.max() ?? 0)
        ranks.append(contentsOf: order.map { last + $0 + 1 })
        return order
    }

    public mutating func insert(at index: Int, count: Int, playNext: Bool) {
        let last = max(0, ranks.max() ?? 0)
        ranks.insert(contentsOf: (0..<count).map { playNext ? -1 : last + $0 + 1 }, at: index)
    }

    public mutating func move(from: Int, to: Int, prioritize: Bool = false) {
        let wasPicked = ranks.remove(at: from) == -1
        ranks.insert(prioritize || wasPicked ? -1 : 0, at: to)
    }

    public mutating func remove(at index: Int) { ranks.remove(at: index) }

    func kept(_ indices: [Int]) -> Self {
        var result = self
        result.ranks = indices.map { ranks[$0] }
        return result
    }

    private func permutation(_ values: [Int]) -> [Int] {
        if values.count < 2 { return values }
        let result = values.shuffled()
        return result == values ? Array(values.dropFirst()) + [values[0]] : result
    }
}

/// A menu belongs to one occurrence, even when consecutive songs are identical.
public struct UpcomingEdit: Sendable {
    public let position: Int
    private let current: Int
    private let occurrence: UUID
    private let windowStart: Int
    private let queue: [Track]
    private let order: UpcomingOrder
    private let wholeQueue: Bool
    private var first: Int { wholeQueue ? 0 : current + 1 }
    public var song: Track { queue[position] }
    public func entry(_ index: Int) -> String {
        queue[index].title + " · " + queue[index].artistName
    }
    public var moves: MoveRange { MoveRange(number: position + 1, first: first + 1, last: queue.count).shifted(windowStart) }
    public var playNext: Int? { position > current + 1 ? current + 1 : nil }
    public var afterPicks: Int? { order.destination(current: current, from: position) }
    public var up: Int? { position > first ? position - 1 : nil }
    public var down: Int? { position + 1 < queue.count ? position + 1 : nil }

    public init?(_ position: Int, current: Int, occurrence: UUID, queue: [Track], order: UpcomingOrder, windowStart: Int = 0,
                 wholeQueue: Bool = false) {
        guard windowStart >= 0, windowStart <= Int.max - queue.count,
              queue.indices.contains(current), queue.indices.contains(position), wholeQueue || position > current,
              order.count == queue.count else { return nil }
        self.position = position
        self.current = current
        self.occurrence = occurrence
        self.windowStart = windowStart
        self.queue = queue
        self.order = order
        self.wholeQueue = wholeQueue
    }

    /// Move the playing occurrence with its clock. Only removing that occurrence selects a new song.
    public struct Change: Sendable {
        public let queue: [Track]
        public let order: UpcomingOrder
        public let index: Int?
        public let replaceCurrent: Bool
    }

    /// Follow one occurrence through a move or removal, including a prepared duplicate.
    public func relocated(_ index: Int, to: Int?) -> Int? {
        guard queue.indices.contains(index) else { return nil }
        if let to, !queue.indices.contains(to) { return nil }
        if index == position { return to }
        if position < index && (to ?? index) >= index { return index - 1 }
        if position > index, let to, to <= index { return index + 1 }
        return index
    }

    public func change(to: Int?, prioritize: Bool = false) -> Change? {
        if prioritize {
            guard let to, position > current, to > current else { return nil }
        }
        if let to, !(first..<queue.count).contains(to) || (to == position && !prioritize) { return nil }
        var result = queue
        var ranks = order
        let song = result.remove(at: position)
        if let to {
            result.insert(song, at: to)
            ranks.move(from: position, to: to, prioritize: prioritize)
        } else {
            ranks.remove(at: position)
        }
        let selected = result.isEmpty ? nil : relocated(current, to: to) ?? min(current, result.count - 1)
        if let selected { ranks.consume(through: selected) } else { ranks = UpcomingOrder(count: 0) }
        return Change(queue: result, order: ranks, index: selected, replaceCurrent: position == current && to == nil)
    }

    public func matches(now: Int, token: UUID, songs: [Track], latest: UpcomingOrder, windowStart: Int = 0) -> Bool {
        self.windowStart == windowStart && current == now && occurrence == token && order == latest && queue == songs
    }
}
