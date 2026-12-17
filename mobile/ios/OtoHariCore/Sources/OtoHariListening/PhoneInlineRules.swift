#if os(iOS)
import SwiftUI
import OtoHariCore

struct PhoneInlineRules: View {
    @Environment(\.listeningColors) private var colors
    let rules: SmartRules
    let apply: (SmartRules) -> Void
    let edit: () -> Void
    let saveSmart: (() -> Void)?
    let addTracks: (() -> Void)?
    @State private var draft: InlineTrackRules?

    private var current: InlineTrackRules? { draft ?? InlineTrackRules(rules) }

    private func fields(_ row: Binding<InlineTrackRules.Row>) -> some View {
        HStack(spacing: 8) {
            PhoneSettingsChoice(label: "Field", options: InlineTrackRules.Field.allCases,
                                selection: row.field, name: { $0.rawValue })
            PhoneSettingsChoice(label: "Condition", options: row.wrappedValue.field.conditions,
                                selection: row.condition, name: InlineTrackRules.Row.label)
        }
    }

    private func editor(_ value: Binding<InlineTrackRules>) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if value.wrappedValue.rows.count > 1 {
                Picker("Match rules", selection: value.any) {
                    Text("Match all of these").tag(false)
                    Text("Match any of these").tag(true)
                }.pickerStyle(.segmented).frame(minHeight: 44)
            }
            ForEach(value.rows) { row in
                if row.wrappedValue.id != value.wrappedValue.rows.first?.id {
                    Text(value.wrappedValue.any ? "OR" : "AND").font(.caption.bold()).foregroundStyle(colors.muted)
                }
                fields(row)
                HStack(spacing: 4) {
                    TextField(hint(row.wrappedValue), text: row.value)
                        .accessibilityLabel("Value").autocorrectionDisabled().textInputAutocapitalization(.never)
                        .listeningInput()
                    Button {
                        let id = row.wrappedValue.id
                        value.wrappedValue.rows.removeAll { $0.id == id }
                    } label: {
                        AppGlyph(name: "x").frame(width: 18, height: 18)
                            .foregroundStyle(colors.muted).frame(width: 44, height: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel("Remove rule")
                }
            }
        }
    }

    private func hint(_ row: InlineTrackRules.Row) -> String {
        switch row.field {
        case .last: return "Days"
        case .rating: return "1–5"
        case .format: return "flac,mp3"
        default: return row.field.rawValue
        }
    }

    private var options: some View {
        Menu {
            Button("Edit rule groups", action: edit)
            Picker("Original audio", selection: Binding(get: { rules.filter.encoding }, set: { encoding in
                if let next = rules.changingTrackFilter({ $0.encoding = encoding }) { apply(next) }
            })) {
                ForEach(TrackEncoding.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                .foregroundStyle(colors.muted).frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("More filter options")
    }

    @ViewBuilder private func tools(dirty: Bool) -> some View {
        if let current {
            Button {
                var next = current
                next.rows.append(.init())
                draft = next
            } label: {
                HStack {
                    AppGlyph(name: "plus").frame(width: 17, height: 17)
                    Text("Add rule")
                }.frame(minHeight: 32)
            }.listeningSecondary().disabled(current.rows.count >= 120)
        } else {
            Button("Edit rule groups", action: edit).listeningSecondary()
        }
        if !dirty && (saveSmart != nil || addTracks != nil) {
            Menu("Save playlist") {
                if let saveSmart { Button("Save as smart playlist", action: saveSmart) }
                if let addTracks { Button("Add all to playlist", action: addTracks) }
            }.frame(minHeight: 44)
        }
        if !dirty && current != nil { options }
    }

    var body: some View {
        let pending = current?.applying(to: rules)
        let dirty = current != nil && pending != rules
        if let current {
            editor(Binding(get: { draft ?? current }, set: { draft = $0 }))
            if dirty {
                HStack {
                    Button("Apply") { if let pending { draft = nil; apply(pending) } }
                        .listeningPrimary().disabled(pending == nil)
                    Button("Cancel") { draft = nil }.listeningSecondary()
                }
            }
        } else {
            Text(rules.ruleSummary).foregroundStyle(colors.muted)
        }
        ViewThatFits(in: .horizontal) {
            HStack { tools(dirty: dirty) }.fixedSize(horizontal: true, vertical: false)
            VStack(alignment: .leading) { tools(dirty: dirty) }
        }.onChange(of: rules.groups) { _ in draft = nil }
    }
}
#endif
