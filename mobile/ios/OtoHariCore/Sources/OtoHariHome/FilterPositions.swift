#if canImport(SwiftUI)
import SwiftUI
import OtoHariCore

struct FilterPositions: View {
    @Binding var rows: [FilteredSection]
    let home: Bool
    let titles: [String]
    let language: AppLanguage

    var body: some View {
        Text(language[.boardFiltered]).font(.headline)
        if rows.isEmpty { Text(language[.boardCreateHint]) }
        ForEach($rows) { $row in
            FilterPosition(section: $row, home: home, titles: titles, label: row.name, language: language)
        }
    }
}

public struct FilterPosition: View {
    @Binding private var section: FilteredSection
    private let home: Bool
    private let titles: [String]
    private let label: String
    private let language: AppLanguage
    @State private var editing = false

    public init(section: Binding<FilteredSection>, home: Bool, titles: [String], label: String, language: AppLanguage = .en) {
        self.language = language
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
                Button(language[slot == nil ? .boardInclude : .boardRemove]) {
                    section.place(home, slot == nil ? SectionSlot() : nil)
                    editing = false
                }
                if let slot {
                    if position > 0 { Button(language[.pinUp]) { var next = slot; next.after = position - 1; section.place(home, next) } }
                    if position < titles.count { Button(language[.pinDown]) { var next = slot; next.after = position + 1; section.place(home, next) } }
                }
            }
            if let slot {
                Text(position == 0 ? language[home ? .boardAfterPins : .boardAfterShortcuts]
                    : language[.boardAfter].replacingOccurrences(of: "{title}", with: titles[position - 1]))
                Button(editing ? language[.boardCloseDisplay] : ShelfOptions.summary(slot.display, language)) { editing.toggle() }
                if editing {
                    ShelfOptions(id: section.kind == .songs ? "library.tracks" : "library.albums", display: slot.display, language: language) { value in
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
