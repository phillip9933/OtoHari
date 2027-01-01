#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct SavedStyleGroups: View {
    let grid: PlayerGrid
    @Binding var selection: Set<String>
    let available: Set<String>
    let change: (PlayerGrid) -> Void
    @State private var naming = false
    @State private var name = ""
    @State private var removing: String?

    var body: some View {
        if !grid.studio.groups.isEmpty || !selection.isEmpty {
            EditorProperties(title: "Saved groups") {
                ForEach(grid.studio.groups, id: \.name) { group in
                    row(group)
                }
                if !selection.isEmpty {
                    if naming { saveForm }
                    else {
                        Button("Save group") { name = ""; naming = true }.listeningSecondary()
                    }
                }
            }
            .confirmationDialog("Delete “\(removing ?? "")”?", isPresented: Binding(
                get: { removing != nil }, set: { if !$0 { removing = nil } }
            ), titleVisibility: .visible, presenting: removing) { title in
                Button("Delete group", role: .destructive) { change(grid.removeGroup(name: title)) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in
                Text("The items and their styles will stay in this layout.")
            }
        }
    }

    private func row(_ group: StyleGroup) -> some View {
        let eligible = Set(group.items).intersection(available)
        let count = eligible.count
        let detail = count == 0 ? "Locked" : count < group.items.count ? "\(count) unlocked" : String(count)
        return HStack {
            Button {
                selection = eligible
                naming = false
            } label: {
                HStack {
                    Text(group.name).lineLimit(2)
                    Spacer()
                    Text(detail).font(.caption).foregroundStyle(.secondary)
                    if selection == eligible && !eligible.isEmpty { Image(systemName: "checkmark") }
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.disabled(eligible.isEmpty)
            Button { removing = group.name } label: {
                Image(systemName: "trash").frame(minWidth: 44, minHeight: 44)
            }.accessibilityLabel(Text("Delete group " + group.name))
        }
    }

    @ViewBuilder private var saveForm: some View {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let match = grid.studio.groups.first { $0.name.caseInsensitiveCompare(trimmed) == .orderedSame }
        let locked = match.map { !Set($0.items).isSubset(of: available) } ?? false
        let next = locked ? nil : grid.saveGroup(name: match?.name ?? trimmed, ids: selection)
        TextField("Group name", text: $name)
        if locked {
            Text("Unlock the items in this group before replacing it.").font(.footnote)
        } else if trimmed.utf16.count > 32 {
            Text("Use up to 32 characters.").font(.footnote)
        } else if match == nil && grid.studio.groups.count >= 12 {
            Text("This layout has 12 groups. Delete one before saving another.").font(.footnote)
        } else {
            Text("A group remembers your selection so you can style these items together later.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        HStack {
            Button("Cancel") { naming = false }.frame(minHeight: 44)
            Spacer()
            Button(match == nil ? "Save" : "Replace group") {
                if let next { change(next); naming = false }
            }.listeningPrimary().disabled(next == nil)
        }
    }
}

struct StudioMove: View {
    let grid: PlayerGrid
    let items: [PlayerTile]
    let title: String
    let change: (PlayerGrid) -> Void

    var body: some View {
        let ids = Set(items.map(\.id))
        let options = grid.selectionAlignments(ids)
        let moves = [("left", -1, 0), ("up", 0, -1), ("right", 1, 0), ("down", 0, 1)].map {
            ($0.0, grid.moveItems(ids: ids, dx: $0.1, dy: $0.2))
        }
        EditorProperties(title: title) {
            Text(items.map(\.editorTitle).joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
            if !options.isEmpty, let x = items.map(\.x).min(), let y = items.map(\.y).min() {
                EditorMenu(title: "Align on canvas", value: "Column \(x + 1) · Row \(y + 1)",
                           choices: options.map { $0.0 }) { change(options[$0].1) }
            }
            if moves.contains(where: { $0.1 != nil }) {
                HStack(spacing: 4) {
                    ForEach(moves.indices, id: \.self) { index in
                        let (direction, proposal) = moves[index]
                        Button { if let proposal { change(proposal) } } label: {
                            Image(systemName: "arrow." + direction).frame(maxWidth: .infinity, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .disabled(proposal == nil)
                        .accessibilityLabel(Text(title + " " + direction))
                    }
                }
                #if os(iOS)
                .buttonStyle(.plain)
                #endif
            } else if options.isEmpty {
                Text("No room to move. Resize an item in Arrange to make space.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

struct StudioStack: View {
    @Environment(\.listeningColors) private var colors
    let grid: PlayerGrid
    @Binding var band: Set<String>
    let change: (PlayerGrid) -> Void

    var body: some View {
        let rows = grid.stackRows()
        let down = rows.indices.map { grid.moveStack(index: $0, direction: 1) }
        Text("Move a row above or below its neighbor. Overlapping items travel together. Locked rows stay put.")
            .font(.footnote).foregroundStyle(colors.muted)
        ForEach(rows.indices, id: \.self) { index in
            row(rows[index], up: index > 0 ? down[index - 1] : nil, down: down[index])
        }
    }

    private func row(_ ids: Set<String>, up: PlayerGrid?, down: PlayerGrid?) -> some View {
        let tiles = grid.tiles.filter { ids.contains($0.id) }.sorted { $0.x < $1.x }
        let names = tiles.map(\.editorTitle).joined(separator: " · ")
        let active = band == ids
        return HStack {
            Button { band = ids } label: {
                HStack {
                    if tiles.contains(where: { grid.locked($0.field) }) { Image(systemName: "lock") }
                    Text(names).lineLimit(2).multilineTextAlignment(.leading)
                    Spacer()
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.accessibilityAddTraits(active ? .isSelected : [])
            move(ids, next: up, label: names, direction: "up")
            move(ids, next: down, label: names, direction: "down")
        }
        .padding(.horizontal, 8).padding(.vertical, 4)
        .background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
        .overlay {
            RoundedRectangle(cornerRadius: 12).strokeBorder(active ? colors.accent : colors.line)
                .allowsHitTesting(false)
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }

    private func move(_ ids: Set<String>, next: PlayerGrid?, label: String, direction: String) -> some View {
        Button {
            if let next { band = ids; change(next) }
        } label: {
            Image(systemName: "arrow." + direction).frame(minWidth: 44, minHeight: 44)
        }.disabled(next == nil)
            .accessibilityLabel(Text("Move " + label + " " + direction))
    }
}
#endif
