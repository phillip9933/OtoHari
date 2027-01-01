import Foundation

public struct StyleGroup: Sendable, Equatable, Decodable {
    public let name: String
    public let items: [String]

    public init(name: String, items: [String]) {
        self.name = name
        self.items = items
    }
}

/// Groups retain slot IDs, never a second copy of geometry. Nil remix options
/// expose the available controls, while an empty list explicitly hides them.
public struct LayoutStudio: Sendable, Equatable {
    public static let keyArt = ["chrome", "bakelite", "enamel", "neon", "print", "pixel"]
    public static let typeArt = ["engraved", "slab", "neon", "poster", "typewriter", "pixel"]
    public static let remixOptions = ["surface", "card", "keys", "record", "arm"]

    public var groups: [StyleGroup]
    public var remix: [String]?
    public var followArm: Bool

    public init(groups: [StyleGroup] = [], remix: [String]? = nil, followArm: Bool = true) {
        self.groups = groups
        self.remix = remix
        self.followArm = followArm
    }

    func valid(_ tiles: [PlayerTile]) -> Bool {
        let ids = Set(tiles.map(\.id))
        if let remix, Set(remix).count != remix.count || !Set(remix).isSubset(of: Self.remixOptions) { return false }
        return groups.count <= 12 && Set(groups.map(\.name)).count == groups.count && groups.allSatisfy { group in
            (1...32).contains(group.name.utf16.count) &&
            group.name == group.name.trimmingCharacters(in: .whitespacesAndNewlines) &&
            !group.name.unicodeScalars.contains { $0.properties.generalCategory == .control } &&
            !group.items.isEmpty && Set(group.items).count == group.items.count && ids.isSuperset(of: group.items)
        }
    }

    mutating func remap(_ update: (String) -> String?) {
        groups = groups.compactMap { group in
            let ids = group.items.compactMap(update)
            return ids.isEmpty ? nil : StyleGroup(name: group.name, items: ids)
        }
    }

    var payload: [String: Any] {
        var result: [String: Any] = [:]
        if !groups.isEmpty { result["groups"] = groups.map { ["name": $0.name, "items": $0.items] as [String: Any] } }
        if let remix { result["remix"] = remix }
        if !followArm { result["followArm"] = false }
        return result
    }

    private struct Wire: Decodable {
        let groups: [StyleGroup]?
        let remix: [String]?
        let followArm: Bool?
    }

    init?(payload: Any?) {
        guard let object = payload as? [String: Any],
              Set(object.keys).isSubset(of: ["groups", "remix", "followArm"]),
              !object.values.contains(where: { $0 is NSNull }),
              let data = try? JSONSerialization.data(withJSONObject: object),
              let wire = try? JSONDecoder().decode(Wire.self, from: data) else { return nil }
        if let rows = object["groups"] as? [[String: Any]], !rows.allSatisfy({ $0.count == 2 }) { return nil }
        self.init(groups: wire.groups ?? [], remix: wire.remix, followArm: wire.followArm ?? true)
    }
}

public extension PlayerField {
    var canFollowRim: Bool { [.title, .artist, .album, .text].contains(self) }
}

extension PlayerTile {
    var usesStudio: Bool {
        keyArt != nil || typeArt != nil || rim != nil || appearance.contentWidth != nil ||
            appearance.customKey || appearance.glyph != nil || appearance.fractionalPadding != nil ||
            (!field.button && appearance.hasCaption)
    }

    public var contentPadding: CGFloat { CGFloat(appearance.fractionalPadding ?? Double(padding)) }
}

public extension PlayerGrid {
    var usesStudio: Bool { studio != LayoutStudio() || tiles.contains(where: \.usesStudio) }

    func saveGroup(name: String, ids: Set<String>) -> Self? {
        let items = tiles.filter { ids.contains($0.id) }
        guard !ids.isEmpty, items.count == ids.count, !items.contains(where: { locked($0.field) }) else { return nil }
        let group = StyleGroup(name: name.trimmingCharacters(in: .whitespacesAndNewlines), items: items.map(\.id))
        var next = removeGroup(name: group.name)
        next.studio.groups.append(group)
        return next.studio.valid(tiles) ? next : nil
    }

    func removeGroup(name: String) -> Self {
        var next = self
        next.studio.groups.removeAll { $0.name == name }
        return next
    }

    /// Infer rows from overlapping intervals. A card moves as one piece and
    /// full-height rails do not join every row into a single stack.
    func stackRows() -> [Set<String>] {
        let items = tiles.filter { $0.h < 40 }.sorted { ($0.y, $0.x) < ($1.y, $1.x) }
        let cardEnd = (playerSkin?.card ?? PlayerSkin.Card.none) == PlayerSkin.Card.none ? 0 :
            items.filter { $0.field.skinLayer == .card }.map { $0.y + $0.h }.max() ?? 0
        var rows: [Set<String>] = []
        var end = 0
        for tile in items {
            if tile.y >= end { rows.append([]) }
            rows[rows.count - 1].insert(tile.id)
            end = max(end, tile.y + tile.h, tile.field.skinLayer == .card ? cardEnd : 0)
        }
        return rows
    }

    func moveStack(index: Int, direction: Int) -> Self? {
        let rows = stackRows()
        guard direction == 1 || direction == -1, rows.indices.contains(index),
              rows.indices.contains(index + direction) else { return nil }
        let top = min(index, index + direction)
        let a = tiles.filter { rows[top].contains($0.id) }
        let b = tiles.filter { rows[top + 1].contains($0.id) }
        guard !(a + b).contains(where: { locked($0.field) }),
              let firstStart = a.map(\.y).min(), let secondStart = b.map(\.y).min(),
              let firstEnd = a.map({ $0.y + $0.h }).max(), let secondEnd = b.map({ $0.y + $0.h }).max() else { return nil }
        return rearranged(tiles.map { original in
            var tile = original
            if rows[top].contains(tile.id) { tile.y += secondEnd - firstEnd }
            if rows[top + 1].contains(tile.id) { tile.y -= secondStart - firstStart }
            return tile
        })
    }

    private func rearranged(_ items: [PlayerTile]) -> Self? {
        let next = replacing(tiles: items)
        return items.allSatisfy(next.accepts) ? next : nil
    }

    /// A restored lock must never allow moving just half a selection.
    func moveItems(ids: Set<String>, dx: Int, dy: Int) -> Self? {
        guard !ids.isEmpty, (-30...30).contains(dx), (-40...40).contains(dy),
              ids.allSatisfy({ id in item(id: id).map { !locked($0.field) } == true }) else { return nil }
        return rearranged(tiles.map { original in
            var tile = original
            if ids.contains(tile.id) { tile.x += dx; tile.y += dy }
            return tile
        })
    }

    func styleItems(ids: Set<String>, change: (inout PlayerTile) -> Void) -> Self {
        var items = tiles
        for index in items.indices where ids.contains(items[index].id) && !locked(items[index].field) {
            let original = items[index]
            change(&items[index])
            let tile = items[index]
            guard tile.id == original.id, tile.field == original.field,
                  (tile.x, tile.y, tile.w, tile.h) == (original.x, original.y, original.w, original.h) else { return self }
        }
        return rearranged(items) ?? self
    }
}

public struct RimFrame: Equatable, Sendable {
    public let cx, cy, size: CGFloat
    public let above: Bool

    public func contains(x: CGFloat, y: CGFloat) -> Bool {
        let radius = hypot(x - cx, y - cy)
        return size > 0 && (y <= cy) == above && radius >= 0.36 * size && radius <= 0.50 * size
    }
}

/// Kept in sync with the spindle at (418, 515) on the 1000-unit turntable.
public enum StudioFraming: Sendable {
    case closeUp, fullDeck
    public var scale: CGFloat { self == .closeUp ? 1.19 : 1.04 }
    public var offsetX: CGFloat { self == .closeUp ? -0.08 : 0.025 }
    public var offsetY: CGFloat { self == .closeUp ? -0.04 : 0 }
}

public extension PlayerGrid {
    func rimFrame(_ tile: PlayerTile, width: CGFloat, height: CGFloat, density: CGFloat = 1,
                  framing: StudioFraming = .closeUp) -> RimFrame? {
        guard let rim = tile.rim, let art = item(.artwork) else { return nil }
        let inset = art.contentPadding * density * 2
        let innerWidth = max(0, width * CGFloat(art.w) / 30 - inset)
        let pictureWidth = innerWidth * CGFloat(art.appearance.contentWidth ?? 100) / 100
        let offset = (innerWidth - pictureWidth) * (art.align == .center ? 0 : art.align == .start ? -0.5 : 0.5)
        let square = max(0, min(pictureWidth, height * CGFloat(art.h) / 40 - inset))
        let vinyl = playerSkin?.media == .realistic
        let dx = vinyl ? framing.offsetX - 0.082 * framing.scale : 0
        let dy = vinyl ? framing.offsetY + 0.015 * framing.scale : 0
        let cx = width * CGFloat(2 * art.x + art.w) / 60 + offset + square * dx
        let cy = height * CGFloat(2 * art.y + art.h) / 80 + square * dy
        let diameter = vinyl ? 0.64 * framing.scale / StudioFraming.closeUp.scale : 1
        let size = square * diameter * CGFloat(min(1, tile.curveRadius ?? 1))
        return RimFrame(cx: cx, cy: cy, size: size, above: rim == "above")
    }
}
