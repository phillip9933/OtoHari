#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers
import OtoHariCore

private struct LocalMove: Transferable, Codable {
    let item: RowDrag
    static var transferRepresentation: some TransferRepresentation {
        CodableRepresentation(contentType: UTType(exportedAs: "app.otohari.row-move", conformingTo: .data))
            .visibility(.ownProcess)
    }
}

/// A tap opens exact positioning. Dragging from the grip leaves the rest of the row scrollable.
struct MoveRow<Content: View>: View {
    @Environment(\.appLanguage) private var language
    @Binding var scope: UUID
    let index: Int
    let editable: Range<Int>
    let title: String
    var trailingGrip = false
    var gripIcon = "grip_vertical"
    let exact: () -> Void
    let move: (Int, Int) -> Void
    @ViewBuilder let content: () -> Content
    @State private var targeted = false

    var body: some View {
        HStack(spacing: 4) {
            if trailingGrip { content() }
            grip
                .draggable(LocalMove(item: RowDrag(scope: scope, index: index))) {
                    Text(title).font(.headline).lineLimit(1).padding().background(.regularMaterial)
                }
                .accessibilityLabel(Text(language[.moveSong] + " " + String(index + 1) + " · " + title))
                .accessibilityActions {
                    if editable.contains(index - 1) { Button(language[.moveUp]) { move(index, index - 1) } }
                    if editable.contains(index + 1) { Button(language[.moveDown]) { move(index, index + 1) } }
                }
            if !trailingGrip { content() }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .background {
            if targeted { RoundedRectangle(cornerRadius: 10).fill(.tint.opacity(0.18)) }
        }
        .dropDestination(for: LocalMove.self) { items, _ in
            guard let from = RowDrag.source(items.map(\.item), scope: scope, target: index, editable: editable) else {
                return false
            }
            move(from, index)
            return true
        } isTargeted: { targeted = $0 }
    }

    @ViewBuilder private var grip: some View {
        let button = Button(action: exact) {
            AppGlyph(name: gripIcon).frame(width: 20, height: 20)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.plain).foregroundStyle(.secondary)
        if #available(iOS 17, *) {
            button.onKeyPress(keys: [.upArrow, .downArrow], phases: .down) { key in
                let to = index + (key.key == .upArrow ? -1 : 1)
                guard editable.contains(to) else { return .ignored }
                move(index, to)
                return .handled
            }
        } else {
            button
        }
    }
}
#endif
