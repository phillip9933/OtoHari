#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
#if os(iOS)
import UIKit
#endif

struct CaptionEditor: View {
    @Binding var tile: PlayerTile
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @State private var limited = false
    #if os(iOS)
    @State private var cursor = CaptionCursor()
    @ScaledMetric private var height: CGFloat = 96
    #else
    @State private var choosing = false
    #endif

    var body: some View {
        Text(language[.captionCustom]).font(.caption).foregroundStyle(colors.muted)
        #if os(iOS)
        CaptionInput(text: $tile.template, limited: $limited, cursor: cursor, label: language[.captionCustom], colors: colors)
            .frame(height: height)
            .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(colors.line).allowsHitTesting(false))
        #else
        TextField(language[.captionCustom], text: Binding(get: { tile.template }, set: { value in
            let fits = value.utf16.count <= PlayerCaptionField.limit
            limited = !fits
            if fits { tile.template = value }
        }))
        #endif
        if limited {
            Text(language[.captionLimit]).font(.callout).foregroundStyle(colors.text)
                #if os(iOS)
                .onAppear { UIAccessibility.post(notification: .announcement, argument: language[.captionLimit]) }
                #endif
        }
        HStack {
            #if os(iOS)
            Menu { choices } label: { insertLabel.frame(minHeight: 44) }
            #else
            Button { choosing = true } label: { insertLabel }
                .confirmationDialog(language[.captionInsert], isPresented: $choosing, titleVisibility: .visible) { choices }
            #endif
            Spacer(minLength: 8)
            Text("\(tile.template.utf16.count)/\(PlayerCaptionField.limit)")
                .font(.caption.monospacedDigit()).foregroundStyle(colors.muted).fixedSize()
        }
        VStack(alignment: .leading, spacing: 4) {
            Text(language[.captionPreview]).font(.caption).foregroundStyle(colors.muted)
            Text(tile.caption(title: "Midnight Lines", artist: "Mira", album: "Night Signals",
                              index: 0, count: 12, position: 84, duration: 222))
                .foregroundStyle(colors.text).lineLimit(4)
        }.accessibilityElement(children: .combine)
    }

    private var insertLabel: some View {
        Label(language[.captionInsert], systemImage: "plus")
    }

    private var choices: some View {
        ForEach(PlayerCaptionField.allCases, id: \.self) { field in
            Button(language[field.label] + "  " + field.rawValue) { insert(field) }
                .accessibilityLabel(language[field.label])
        }
    }

    private func insert(_ field: PlayerCaptionField) {
        #if os(iOS)
        cursor.view?.unmarkText()
        let range = cursor.selection
        #else
        let range: NSRange? = nil
        #endif
        let edit = field.inserting(in: tile.template, replacing: range)
        limited = edit == nil
        if let edit { tile.template = edit.text }
        #if os(iOS)
        cursor.restore(text: tile.template, caret: edit?.caret)
        #endif
    }
}

#if os(iOS)
// SwiftUI text selection is unavailable on iOS 16 and 17. Keep the last valid
// selection as the menu temporarily takes focus, without retaining the input.
private final class CaptionCursor {
    weak var view: UITextView?
    var selection: NSRange?

    @MainActor func restore(text: String, caret: Int?) {
        guard let view else { return }
        if let caret {
            view.text = text
            selection = NSRange(location: caret, length: 0)
        }
        let range = selection
        Task { @MainActor [weak view] in
            guard let view, view.window != nil, view.text == text else { return }
            view.becomeFirstResponder()
            if let range {
                view.selectedRange = range
                view.scrollRangeToVisible(range)
            }
        }
    }
}

private struct CaptionInput: UIViewRepresentable {
    @Binding var text: String
    @Binding var limited: Bool
    let cursor: CaptionCursor
    let label: String
    let colors: ListeningColors

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.font = .preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.backgroundColor = .clear
        view.textContainerInset = UIEdgeInsets(top: 10, left: 8, bottom: 10, right: 8)
        view.autocorrectionType = .no
        view.autocapitalizationType = .none
        view.delegate = context.coordinator
        cursor.view = view
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.input = self
        view.textColor = UIColor(colors.text)
        view.tintColor = UIColor(colors.accent)
        view.accessibilityLabel = label
        if view.markedTextRange == nil, view.text != text {
            view.text = text
            view.selectedRange = NSRange(location: text.utf16.count, length: 0)
            cursor.selection = view.selectedRange
        }
    }

    @MainActor final class Coordinator: NSObject, UITextViewDelegate {
        var input: CaptionInput
        init(_ input: CaptionInput) { self.input = input }

        func textViewDidChangeSelection(_ view: UITextView) {
            if view.isFirstResponder, view.selectedRange.location != NSNotFound {
                input.cursor.selection = view.selectedRange
            }
        }

        func textView(_ view: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
            guard view.markedTextRange == nil else { return true }
            let fits = view.text.utf16.count - range.length + text.utf16.count <= PlayerCaptionField.limit
            if !fits { input.limited = true }
            return fits
        }

        func textViewDidChange(_ view: UITextView) {
            // Let an input method compose freely. Only commit a complete in-range result.
            guard view.markedTextRange == nil else { return }
            let overflow = view.text.utf16.count > PlayerCaptionField.limit
            input.limited = overflow
            if overflow {
                view.text = input.text
                view.selectedRange = NSRange(location: input.text.utf16.count, length: 0)
            } else {
                input.text = view.text
            }
            input.cursor.selection = view.selectedRange
        }
    }
}
#endif
#endif
