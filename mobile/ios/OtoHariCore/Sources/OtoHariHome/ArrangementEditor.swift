#if canImport(SwiftUI)
import OtoHariCore
import SwiftUI

struct ArrangementEditor<Transfer: View>: View {
    @Binding var layout: HomeLayout
    @Binding var styles: [String: ShelfDisplay]
    @Binding var filters: [FilteredSection]
    let filtersAvailable: Bool
    let blocks: [LibraryBlock]
    @State private var includeLibrary = false
    @Binding var selected: String?
    @ObservedObject var model: HomeModel
    @State private var reviewID: UUID?
    @State private var notice: String?
    let transfer: (String, @escaping (String) -> Void) -> Transfer
    @State private var open = false
    @State private var includeStyles = false
    @State private var code = ""
    @State private var imported: SavedHome?
    @State private var invalid = false
    @State private var previous: HomeSetup?
    @State private var applied: HomeSetup?

    private var current: HomeSetup { HomeSetup(order: HomeArrangement(layout), displays: styles, filters: filtersAvailable ? filters : nil, titles: layout.titles) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button(open ? "Close layouts" : "Layouts and sharing") {
                open.toggle()
                input("")
            }
            if open {
                ViewThatFits(in: .horizontal) {
                    HStack { presets }.fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading) { presets }
                }
                Text("Share this draft").bold()
                Toggle("Include display settings", isOn: $includeStyles)
                Text(includeStyles ? current.code : current.order.code).monospaced().bold()
                    #if os(iOS)
                    .textSelection(.enabled)
                    #endif
                Text("Enter this code on another device to copy the section order. Custom headings, pins, mixes and saved filters stay on each device.")
                    .foregroundStyle(.secondary)
                transfer(includeStyles ? current.code : current.order.code) { value in
                    input(value)
                    if imported == nil && current.preview(code) == nil {
                        invalid = true
                        code = ""
                    }
                }
                TextField("Layout code to preview", text: Binding(get: { code }, set: input))
                    .autocorrectionDisabled()
                #if os(iOS)
                if EarlierSignIn.canReadEarlierWebStorage && model.playbackScope != nil {
                    Button(reviewID == nil ? "Review earlier Home" : "Cancel review") {
                        let start = reviewID == nil
                        input("")
                        if start { reviewID = UUID() }
                    }
                    if let notice { Text(notice) }
                }
                #endif
                preview
            }
        }
        .font(.caption)
        .onChange(of: current) { _ in clearReview() }
        .onChange(of: blocks) { _ in clearReview() }
        #if os(iOS)
        .onChange(of: model.playbackScope) { _ in clearReview() }
        .task(id: reviewID) {
            guard let id = reviewID, let scope = model.playbackScope else { return }
            let snapshot = current
            let order = blocks
            defer { if reviewID == id { reviewID = nil } }
            do {
                let raw = try await EarlierPhoneStorage.home(scope)
                guard !Task.isCancelled, reviewID == id, model.playbackScope == scope else { return }
                guard let raw else {
                    notice = "No earlier Home layout found for this account on this phone."
                    return
                }
                let proposal = await Task.detached { SavedHome(raw, current: snapshot, blocks: order) }.value
                guard !Task.isCancelled, reviewID == id, model.playbackScope == scope,
                      current == snapshot else { return }
                imported = proposal
                if proposal == nil { notice = "No supported sections to import. Your draft is unchanged." }
            } catch {
                if !Task.isCancelled && reviewID == id && model.playbackScope == scope {
                    notice = "Couldn’t read the earlier layout. Your draft is unchanged."
                }
            }
        }
        #endif
    }

    @ViewBuilder private var preview: some View {
        if let imported, imported.filterCount > 0 {
            Text("Saved filters on Home · \(imported.filterCount)")
        }
        if let imported, imported.skipped > 0 || imported.customTitles > 0 {
            Text("Skipped sections · \(imported.skipped)   Custom headings · \(imported.customTitles)")
        }
        if let imported, imported.withLibrary != nil {
            Toggle("Include Library filters · \(imported.libraryNames.count)", isOn: $includeLibrary)
            Text(imported.libraryNames.joined(separator: " · "))
        }
        if let imported, imported.librarySkipped > 0 {
            Text("Skipped Library filters · \(imported.librarySkipped)")
        }
        if let proposed = (includeLibrary ? imported?.withLibrary : imported?.setup) ?? current.preview(code) {
            if proposed == current {
                Text(!includeLibrary && imported?.withLibrary != nil ? "Home unchanged" : "Already using this layout")
            } else {
                Text(proposed.summary)
                if proposed.displays != current.displays {
                    Text("Also changes display settings for the sections shown.")
                }
            }
            HStack {
                if proposed != current {
                    Button("Use in draft") {
                        previous = current
                        applied = proposed
                        apply(proposed)
                    }
                }
                Button("Cancel") { input("") }
            }
        } else if invalid || !code.isEmpty {
            Text("Check the layout code or saved Home data and try again.")
        } else if let previous, current == applied, reviewID == nil {
            Button("Undo layout") {
                self.previous = nil
                applied = nil
                apply(previous)
            }
        }
    }

    private var presets: some View {
        ForEach(HomeArrangement.presets.indices, id: \.self) { index in
            Button(HomeArrangement.presets[index].0) { input(HomeArrangement.presets[index].1.code) }
        }
    }

    private func clearReview() {
        reviewID = nil
        notice = nil
        imported = nil
        includeLibrary = false
    }

    private func input(_ raw: String) {
        clearReview()
        var text = raw.trimmingCharacters(in: .newlines)
        if text.hasPrefix(HomeSetup.qrPrefix) { text.removeFirst(HomeSetup.qrPrefix.count) }
        let first = text.first { !$0.isWhitespace }
        let json = first == "{" || first == "["
        // Discard the pasted document after parsing. Only the preview survives in the view.
        imported = json ? SavedHome(text, current: current, blocks: blocks) : nil
        invalid = json ? imported == nil : text.utf8.count > HomeSetup.limit
        code = json || invalid ? "" : text
    }

    private func apply(_ value: HomeSetup) {
        layout = value.order.applying(to: layout, titles: value.titles)
        styles = value.displays
        if let next = value.filters { filters = next }
        selected = nil
        input("")
    }
}
#endif
