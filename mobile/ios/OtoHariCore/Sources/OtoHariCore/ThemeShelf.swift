import Foundation

public struct ThemeCopy: Identifiable, Equatable, Sendable {
    public let id, name, credit: String
    public let theme: DeviceTheme

    public static func local(_ theme: DeviceTheme) -> Self? {
        guard let draft = theme.style, let valid = draft.applied() else { return nil }
        return Self(id: "local:" + UUID().uuidString, name: draft.name, credit: "Saved on this device", theme: valid)
    }
}

/// Keep downloaded revisions independent from both the active palette and the editable custom slot.
public struct ThemeShelf {
    private struct Row: Codable {
        let id, name, credit, theme: String
    }
    public let copies: [ThemeCopy]
    private static let limit = 256 * 1024

    public init?(_ data: Data?) {
        guard let data else { copies = []; return }
        guard data.count <= Self.limit, let rows = try? JSONDecoder().decode([Row].self, from: data),
              rows.count <= 100, Set(rows.map(\.id)).count == rows.count else { return nil }
        var result = [ThemeCopy]()
        for row in rows {
            guard (1...140).contains(row.id.utf16.count), (1...100).contains(row.name.utf16.count),
                  (1...160).contains(row.credit.utf16.count), let theme = ThemeDraft.read(row.theme)?.applied() else { return nil }
            result.append(ThemeCopy(id: row.id, name: row.name, credit: row.credit, theme: theme))
        }
        copies = result
    }

    public func adding(_ copy: ThemeCopy) -> Data? {
        guard !copies.contains(where: { $0.id == copy.id }) else { return nil }
        return encode(copies + [copy])
    }

    public func removing(_ id: String) -> Data? { encode(copies.filter { $0.id != id }) }

    private func encode(_ values: [ThemeCopy]) -> Data? {
        guard values.count <= 100 else { return nil }
        let rows = values.map { Row(id: $0.id, name: $0.name, credit: $0.credit, theme: $0.theme.key) }
        guard let data = try? JSONEncoder().encode(rows), data.count <= Self.limit else { return nil }
        return data
    }
}
