#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome

struct SearchHints: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let source: BrowseSource
    let input: String
    let online: Bool
    let clear: () -> Void
    let choose: (SearchHint) -> Void

    @State private var suggestions = [SearchHint]()

    private func row(_ hint: SearchHint) -> some View {
        Button { choose(hint) } label: {
            VStack(alignment: .leading) {
                Text(hint.term).font(.headline).lineLimit(1)
                Text(hint.label).font(.caption).foregroundStyle(.secondary)
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        }
    }

    var body: some View {
        let recent = model.searches.matching(input, destination: source.destination, scope: source.artistScope)
        let matches = suggestions.filter { hit in !recent.contains { $0.id == hit.id } }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 24 : 12) {
                if !recent.isEmpty {
                    HStack {
                        Text("Recent searches").font(.headline).foregroundStyle(.tint)
                        Spacer()
                        Button("Clear history", action: clear).font(.caption)
                    }
                    ForEach(recent) { row($0) }
                }
                if !matches.isEmpty {
                    Text("In your library").font(.headline).foregroundStyle(.tint)
                    ForEach(matches) { row($0) }
                }
                if recent.isEmpty && matches.isEmpty {
                    Text("Press Search to see results.").foregroundStyle(.secondary)
                }
            }.padding(television ? 30 : 8)
        }
        .task(id: online) {
            suggestions = []
            guard online, let draft = SearchHint(input, source.destination, scope: source.artistScope) else { return }
            do {
                try await Task.sleep(nanoseconds: 250_000_000)
                let hits = try await session.libraryHints(draft)
                try Task.checkCancellation()
                suggestions = hits
            } catch { /* The submitted search owns errors and sign-in recovery. */ }
        }
    }
}
#endif
