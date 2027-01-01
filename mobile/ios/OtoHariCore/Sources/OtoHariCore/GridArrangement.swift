/// Editor geometry only. Never change a neighbour or exchange two tiles when aligning.
private func canvasOffsets(_ items: [PlayerTile]) -> [(String, Int, Int)] {
    guard let left = items.map(\.x).min(), let top = items.map(\.y).min(),
          let right = items.map({ $0.x + $0.w }).max(), let bottom = items.map({ $0.y + $0.h }).max() else { return [] }
    let offsets = [
        ("Left edge", -left, 0), ("Center horizontally", (30 - (right - left)) / 2 - left, 0),
        ("Right edge", 30 - right, 0), ("Top edge", 0, -top),
        ("Center vertically", 0, (40 - (bottom - top)) / 2 - top), ("Bottom edge", 0, 40 - bottom)
    ]
    var seen = [(Int, Int)]()
    return offsets.filter { _, dx, dy in
        guard dx != 0 || dy != 0, !seen.contains(where: { $0 == (dx, dy) }) else { return false }
        seen.append((dx, dy))
        return true
    }
}

extension PlayerGrid {
    package func groupAlignments(_ layer: PlayerSkin.Layer) -> [(String, PlayerGrid)] {
        selectionAlignments(layerIDs(layer))
    }

    package func selectionAlignments(_ ids: Set<String>) -> [(String, PlayerGrid)] {
        let items = tiles.filter { ids.contains($0.id) }
        return canvasOffsets(items).compactMap { label, dx, dy in
            moveItems(ids: ids, dx: dx, dy: dy).map { (label, $0) }
        }
    }

    package func itemAlignments(_ tile: PlayerTile) -> [(String, PlayerTile)] {
        guard !locked(tile.field) else { return [] }
        var options = canvasOffsets([tile]).map { label, dx, dy in
            var next = tile
            next.x += dx
            next.y += dy
            return (label, next)
        }
        // Expand only inside the opening containing the current column, across every occupied row.
        var start = 0, end = 30
        if !tile.backdrop {
            for other in tiles {
                if tile.id == other.id || other.backdrop || other.y >= tile.y + tile.h || tile.y >= other.y + other.h { continue }
                if other.x + other.w <= tile.x { start = max(start, other.x + other.w) }
                else { end = min(end, other.x) }
            }
        }
        if end > tile.x {
            var fit = tile
            fit.x = start
            fit.w = end - start
            if !options.contains(where: { $0.1 == fit }) { options.append(("Fill available width", fit)) }
        }
        return options.filter { $0.1 != tile && accepts($0.1) }
    }
}
