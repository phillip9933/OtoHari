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
    #endif

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 36 : 18) {
                Text(title).font(.title2.bold()).lineLimit(2)
                Text("\(scope) · Position \(range.number) of \(range.last)").foregroundStyle(.secondary)
                Text("New position (\(range.first)–\(range.last))")
                #if os(tvOS)
                remoteSteps
                #endif
                TextField("Position", text: $text)
                    #if os(iOS)
                    .keyboardType(.numberPad)
                    .textFieldStyle(.roundedBorder)
                    #endif
                if let preview = range.preview(text, language: language, entry: entry) {
                    Text(preview).font(.callout).foregroundStyle(.secondary).lineLimit(2)
                }
                HStack {
                    if range.number != range.first {
                        Button(range.first == 1 ? "First" : "After current") { text = String(range.first) }
                    }
                    if range.number != range.last { Button("Last") { text = String(range.last) } }
                }
                HStack {
                    Button(language[.cancel], role: .cancel, action: cancel)
                    if let index = range.index(text) {
                        Button("Move to \(range.displayedPosition(index))") { move(index) }
                    } else if !text.isEmpty && text != String(range.number) {
                        Text("Choose a different position in range.").font(.caption)
                    }
                }
            }.frame(maxWidth: television ? 900 : 500, alignment: .leading)
                .padding(television ? 64 : 24)
        }
        #if os(tvOS)
        .onExitCommand(perform: cancel)
        #endif
    }
}
#endif
