#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct MoveDialog: View {
    let title: String
    let scope: String
    let range: MoveRange
    let entry: (Int) -> String
    let cancel: () -> Void
    let move: (Int) -> Void
    @Environment(\.appLanguage) private var language
    @State private var text = ""
    #if os(tvOS)
    @FocusState private var stepFocus: Int?
    private var steps: [Int] { range.last - range.first >= 10 ? [-10, -1, 1, 10] : [-1, 1] }

    private var remoteSteps: some View {
        HStack(spacing: 32) {
            ForEach(steps, id: \.self) { delta in
                Button(delta > 0 ? "+\(delta)" : String(delta)) {
                    text = range.step(text, by: delta)
                }
                .focused($stepFocus, equals: delta)
            }
        }
        .onAppear {
            if text.isEmpty { text = String(range.number) }
            stepFocus = range.number == range.last ? -1 : 1
        }
    }
    #else
    @Environment(\.listeningColors) private var colors
    @FocusState private var typing: Bool
    @Environment(\.dynamicTypeSize) private var textSize

    private var phoneEditor: some View {
        let target = range.index(text)
        let action = target.map {
            language[.queueMoveNumber].replacingOccurrences(of: "{n}", with: String(range.displayedPosition($0)))
        } ?? language[.queueMoveAction]
        let invalid = !text.isEmpty && target == nil
        let field = language[.queueNewPosition] + " (\(range.first)–\(range.last))"
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(language[.queueMoveTo].trimmingCharacters(in: CharacterSet(charactersIn: "…")))
                    .font(.title2.bold()).accessibilityAddTraits(.isHeader)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.headline).lineLimit(2)
                    Text(scope + " · " + language[.queuePositionOf]
                        .replacingOccurrences(of: "{n}", with: String(range.number))
                        .replacingOccurrences(of: "{total}", with: String(range.last)))
                        .font(.subheadline).foregroundStyle(colors.muted)
                }
                VStack(alignment: .leading, spacing: 6) {
                    Text(field).font(.subheadline).foregroundStyle(colors.muted)
                    TextField(language[.queuePositionField], text: $text)
                        .accessibilityLabel(Text(field))
                        .accessibilityIdentifier("move-position")
                        .keyboardType(.numberPad).focused($typing)
                        .padding(.horizontal, 12).frame(minHeight: 48)
                        .background(colors.canvas, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(typing ? colors.accent : colors.line))
                    if let preview = range.preview(text, language: language, entry: entry) {
                        Text(preview).font(.callout).foregroundStyle(colors.muted)
                    } else if invalid {
                        Text(language[.queueChooseDifferent]).font(.callout).foregroundStyle(colors.text)
                    }
                }
                let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) :
                    AnyLayout(HStackLayout(spacing: 8))
                layout {
                    if range.number != range.first {
                        Button(language[range.startsAfterCurrent ? .queueAfterCurrent : .queueFirst]) {
                            typing = false
                            text = String(range.first)
                        }.listeningSecondary()
                    }
                    if range.number != range.last {
                        Button(language[.queueLast]) { typing = false; text = String(range.last) }.listeningSecondary()
                    }
                }
                Divider()
                layout {
                    Button(language[.cancel], role: .cancel, action: cancel).frame(minHeight: 44)
                    Button(action) { if let target { move(target) } }.listeningPrimary().disabled(target == nil)
                }.frame(maxWidth: .infinity, alignment: .trailing)
            }.padding(20).frame(maxWidth: 500, alignment: .leading)
        }
        .scrollDismissesKeyboard(.interactively)
        .foregroundStyle(colors.text)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(colors.surface.ignoresSafeArea())
        .presentationDetents(textSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
    }
    #endif

    var body: some View {
        #if os(iOS)
        phoneEditor
        #else
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 36 : 18) {
                Text(title).font(.title2.bold()).lineLimit(2)
                Text(scope + " · " + language[.queuePositionOf]
                    .replacingOccurrences(of: "{n}", with: String(range.number))
                    .replacingOccurrences(of: "{total}", with: String(range.last))).foregroundStyle(.secondary)
                Text(language[.queueNewPosition] + " (\(range.first)–\(range.last))")
                remoteSteps
                TextField(language[.queuePositionField], text: $text)
                if let preview = range.preview(text, language: language, entry: entry) {
                    Text(preview).font(.callout).foregroundStyle(.secondary).lineLimit(2)
                }
                HStack {
                    if range.number != range.first {
                        Button(language[range.startsAfterCurrent ? .queueAfterCurrent : .queueFirst]) { text = String(range.first) }
                    }
                    if range.number != range.last { Button(language[.queueLast]) { text = String(range.last) } }
                }
                HStack {
                    Button(language[.cancel], role: .cancel, action: cancel)
                    if let index = range.index(text) {
                        Button(language[.queueMoveNumber].replacingOccurrences(of: "{n}", with: String(range.displayedPosition(index)))) { move(index) }
                    } else if !text.isEmpty && text != String(range.number) {
                        Text(language[.queueChooseDifferent]).font(.caption)
                    }
                }
            }.frame(maxWidth: television ? 900 : 500, alignment: .leading)
                .padding(television ? 64 : 24)
        }
        .onExitCommand(perform: cancel)
        #endif
    }
}
#endif
