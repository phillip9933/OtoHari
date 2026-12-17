#if canImport(SwiftUI)
import SwiftUI
import OtoHariCore

struct FilterPositions: View {
    @Binding var rows: [FilteredSection]
    let home: Bool
    let titles: [String]

    var body: some View {
        Text("Filtered sections").font(.headline)
        if rows.isEmpty { Text("Create one in Library → Filtered sections.") }
        ForEach($rows) { $row in
            FilterPosition(section: $row, home: home, titles: titles, label: row.name)
        }
    }
}

public struct FilterPosition: View {
    @Binding private var section: FilteredSection
    private let home: Bool
    private let titles: [String]
    private let label: String
    @State private var editing = false

    public init(section: Binding<FilteredSection>, home: Bool, titles: [String], label: String) {
        self._section = section
        self.home = home
        self.titles = titles
        self.label = label
    }

    public var body: some View {
        let slot = section.slot(home)
        let position = min(slot?.after ?? 0, titles.count)
        VStack(alignment: .leading, spacing: 12) {
            Text(label).bold()
            HStack {
                Button(slot == nil ? "Add" : "Remove") {
                    section.place(home, slot == nil ? SectionSlot() : nil)
                    editing = false
                }
                if let slot {
                    if position > 0 { Button("Up") { var next = slot; next.after = position - 1; section.place(home, next) } }
                    if position < titles.count { Button("Down") { var next = slot; next.after = position + 1; section.place(home, next) } }
                }
            }
            if let slot {
                Text(position == 0 ? (home ? "After pins" : "After shortcuts") : "After " + titles[position - 1])
                Button(editing ? "Close display" : slot.display?.label ?? "Display · Standard") { editing.toggle() }
                if editing {
                    ShelfOptions(id: section.kind == .songs ? "library.tracks" : "library.albums", display: slot.display) { value in
                        var next = slot
                        next.display = value
                        section.place(home, next)
                    }
                }
            }
        }
    }
}
#endif
