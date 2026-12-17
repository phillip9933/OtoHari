import Foundation

/// A read-only page for the earlier phone board. A tablet edits its own scaled draft.
public struct EarlierLayouts: Sendable {
    public let choices: [LayoutChoice]
    public let skipped: Int
    public let next: Int?

    private struct Page: Decodable {
        struct Entry: Decodable { let name: String?, layout: String }
        let entries: [Entry?]
        let more: Bool
    }

    public init(_ raw: String, target: LayoutTarget, offset: Int) throws {
        let page = try JSONDecoder().decode(Page.self, from: Data(raw.utf8))
        guard (0...(Int.max - 4)).contains(offset), target != .tv, page.entries.count <= 4,
              !page.more || page.entries.count == 4 else { throw DNError.invalidResponse }
        let source = target.fallback ?? target
        choices = page.entries.enumerated().compactMap { index, row -> LayoutChoice? in
            guard let row, row.name != nil || offset + index == 0,
                  let grid = PlayerGrid.decode(Data(row.layout.utf8)) else { return nil }
            let name = row.name ?? "Current in 1.8"
            guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, name.utf16.count <= 80,
                  name.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
            return LayoutChoice(id: "earlier:" + String(offset + index), name: name, target: source, grid: grid,
                                subtitle: row.name == nil ? "1.8 player" : "1.8 preset", removable: false)
        }
        skipped = page.entries.count - choices.count
        next = page.more ? offset + page.entries.count : nil
    }
}
