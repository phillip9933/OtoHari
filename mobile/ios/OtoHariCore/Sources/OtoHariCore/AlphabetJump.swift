import Foundation

/// Search the displayed order without sorting partial server pages or replacing the queue.
public struct AlphabetJump {
    public static let letters = Array("#ABCDEFGHIJKLMNOPQRSTUVWXYZ")
    public let letter: Character
    private var scanned = 0
    private var seen = Set<String>()

    public init(_ letter: Character) { self.letter = letter }

    public enum Step: Equatable {
        case found(Int), more, missing, stopped
    }

    public mutating func advance(count: Int, next: String?, title: (Int) -> String) -> Step {
        for i in min(scanned, count)..<count where Self.initial(title(i)) == letter { return .found(i) }
        guard let next else { return .missing }
        // Never spin on a broken cursor or an empty page. Leave manual Load more available.
        guard count > scanned, seen.count < 256, seen.insert(next).inserted else { return .stopped }
        scanned = count
        return .more
    }

    public static func initial(_ title: String) -> Character {
        let start = title.drop(while: { $0.isWhitespace }).prefix(8)
        guard let c = DownloadSearch.fold(String(start)).first, c.isASCII, c >= "a", c <= "z" else { return "#" }
        return Character(c.uppercased())
    }

    public static func enabled(_ sort: LibrarySort, count: Int) -> Bool {
        guard count > 30 else { return false }
        switch sort.field {
        case .albumTitle, .artistName, .genre, .trackTitle, .album, .artist: return true
        default: return false
        }
    }

    // Only consume literal rail shortcuts. Do not turn a non-letter key
    // (e.g. Tab, Escape or a function key) into a jump to the # section.
    public static func shortcut(_ text: String, descending: Bool) -> Int? {
        guard text.utf8.count == 1, let key = text.uppercased().first,
              let i = letters.firstIndex(of: key) else { return nil }
        return descending ? letters.count - 1 - i : i
    }

    public static func index(_ fraction: CGFloat) -> Int {
        min(letters.count - 1, Int(max(0, min(1, fraction)) * CGFloat(letters.count)))
    }
}
