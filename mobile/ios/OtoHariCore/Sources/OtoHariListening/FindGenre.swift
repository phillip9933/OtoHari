#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct FindGenre: View {
    let rows: [Pick]
    let select: (DiscoverGuide) -> Void
    @State private var visible = false
    @State private var term = ""
    private var target: DiscoverGuide? { genreGuide(term) }
    private var matches: [Pick] {
        let text = term.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? rows : rows.filter { $0.pin.title.localizedCaseInsensitiveContains(text) }
    }

    var body: some View {
        Button("Find a genre") { term = ""; visible = true }
            .fullScreenCover(isPresented: $visible) {
                VStack(alignment: .leading, spacing: television ? 26 : 14) {
                    HStack {
                        Button("Cancel") { visible = false }
                        Text("Find a genre").font(.headline)
                    }
                    TextField("Genre name", text: $term)
                        .onSubmit { if let target { choose(target) } }
                    if target == nil && !term.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text("Enter a shorter, valid genre name.").foregroundStyle(.secondary)
                    }
                    Button("Browse genre") { if let target { choose(target) } }.disabled(target == nil)
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: television ? 25 : 12) {
                            ForEach(matches, id: \.pin.id) { pick in
                                if let option = genreGuide(pick.pin.key) {
                                    Button(option.title) { choose(option) }
                                }
                            }
                        }.padding(television ? 30 : 6)
                    }
                }.padding()
                #if os(tvOS)
                .onExitCommand { visible = false }
                #endif
            }
    }

    private func choose(_ guide: DiscoverGuide) {
        visible = false
        select(guide)
    }
}
#endif
