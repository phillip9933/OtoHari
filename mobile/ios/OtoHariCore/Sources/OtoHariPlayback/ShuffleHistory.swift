import Foundation
import OtoHariCore
#if canImport(CryptoKit)
import CryptoKit
#endif

/// Persist only fingerprints, in least to most recently shuffled order.
/// A group includes duplicate occurrences. Compare the IDs listeners hear.
final class ShuffleHistory {
    private var recent = [String]()
    private var save: (([String]) -> Void)?
    private let fingerprint: ([String]) -> String

    init(fingerprint: @escaping ([String]) -> String) { self.fingerprint = fingerprint }

    #if canImport(CryptoKit)
    convenience init() {
        self.init { ids in
            let value = ids.map { String($0.utf8.count) + ":" + $0 }.joined()
            return SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
        }
    }
    #endif

    func connect(_ owner: String, prefs: UserDefaults = .standard) {
        let key = owner + ".shuffle"
        recent = (prefs.stringArray(forKey: key) ?? []).suffix(128).filter {
            $0.utf8.count == 128 && $0.allSatisfy(\.isHexDigit)
        }
        save = { prefs.set($0, forKey: key) }
    }

    func draw(_ songs: [Track], positions: [Int]? = nil, upcoming: Bool = false, server: Bool = false) -> [Int] {
        let indices = positions ?? Array(songs.indices)
        guard indices.count > 1 else { return indices }
        let ids = indices.map { songs[$0].id }
        guard ids.contains(where: { $0 != ids[0] }) else { return server ? indices : indices.shuffled() }
        let group = fingerprint(ids.sorted())
        let prior = recent.last(where: { $0.hasPrefix(group) }).map { String($0.dropFirst(64)) }
        let last = prior ?? (upcoming ? fingerprint(ids) : nil)
        var result = server ? indices : indices.shuffled()
        var order = fingerprint(result.map { songs[$0].id })
        if order == last {
            result.shuffle()
            order = fingerprint(result.map { songs[$0].id })
            if order == last, let other = result.firstIndex(where: { songs[$0].id != songs[result[0]].id }) {
                result.swapAt(0, other)
                order = fingerprint(result.map { songs[$0].id })
            }
        }
        recent.removeAll { $0.hasPrefix(group) }
        recent.append(group + order)
        if recent.count > 128 { recent.removeFirst() }
        save?(recent)
        return result
    }
}
