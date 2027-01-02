#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct FindGenre: View {
    let rows: [Pick]
    var sectionTitle: String? = nil
    let select: (DiscoverGuide) -> Void
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @State private var visible = false
    @State private var term = ""
    #if os(iOS)
    @State private var directory = GenreDirectory([])
    #else
    private var target: DiscoverGuide? { genreGuide(term) }
    private var matches: [Pick] {
        let text = term.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? rows : rows.filter { $0.pin.title.localizedCaseInsensitiveContains(text) }
    }
    #endif

    private func showSearch() {
        term = ""
        #if os(iOS)
        directory = GenreDirectory(rows)
        #endif
        visible = true
    }

    @ViewBuilder private var opener: some View {
        #if os(iOS)
        if let sectionTitle {
            HStack {
                Text(sectionTitle).font(.headline).foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                Button(action: showSearch) {
                    HStack(spacing: 6) {
                        AppGlyph(name: "search").frame(width: 18, height: 18).accessibilityHidden(true)
                        Text(language[.discoverFindGenre]).font(.subheadline.weight(.semibold))
                            .multilineTextAlignment(.trailing)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).foregroundStyle(colors.accent)
            }
        } else {
            LibraryShortcut(label: language[.discoverFindGenre], icon: "tags", action: showSearch)
        }
        #else
        Button(language[.discoverFindGenre], action: showSearch)
        #endif
    }

    #if os(iOS)
    @ViewBuilder private var phonePicker: some View {
        let text = term.trimmingCharacters(in: .whitespacesAndNewlines)
        let (names, exact) = directory.search(text)
        let guide = genreGuide(exact ?? text)
        HStack(spacing: 10) {
            PhoneAlbumButton(label: language[.cancel], icon: "arrow_left", raised: false) { visible = false }
            Text(language[.discoverFindGenre]).font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                .accessibilityAddTraits(.isHeader)
            Spacer()
        }
        JamSearchField(placeholder: language[.genreInput], query: $term)
            .submitLabel(.search)
            .onSubmit { if let guide { choose(guide) } }
        if guide == nil && !text.isEmpty {
            Text(language[.genreInvalid]).font(.caption).foregroundStyle(colors.muted)
        }
        if let guide, names.isEmpty {
            Button(language[.genreBrowse]) { choose(guide) }.listeningPrimary()
        }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                ForEach(names, id: \.self) { name in
                    DirectoryLink(label: name, icon: "tags") {
                        if let option = genreGuide(name) { choose(option) }
                    }
                    Rectangle().fill(colors.line.opacity(0.38)).frame(height: 1)
                }
                if let guide, exact == nil, !names.isEmpty {
                    DirectoryLink(label: language[.genreSearchAction].replacingOccurrences(of: "{term}", with: guide.title),
                                  icon: "search") { choose(guide) }
                }
            }.buttonStyle(.plain)
        }.scrollDismissesKeyboard(.interactively).id(text)
    }
    #endif

    var body: some View {
        opener
            .adaptiveSheet(isPresented: $visible) {
                VStack(alignment: .leading, spacing: television ? 26 : 14) {
                    #if os(iOS)
                    phonePicker
                    #else
                    HStack {
                        Button(language[.cancel]) { visible = false }
                        Text(language[.discoverFindGenre]).font(.headline)
                    }
                    TextField(language[.genreInput], text: $term)
                        .onSubmit { if let target { choose(target) } }
                    if target == nil && !term.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(language[.genreInvalid]).foregroundStyle(.secondary)
                    }
                    Button(language[.genreBrowse]) { if let target { choose(target) } }.disabled(target == nil)
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 25) {
                            ForEach(matches, id: \.pin.id) { pick in
                                if let option = genreGuide(pick.pin.key) {
                                    Button(option.title) { choose(option) }
                                }
                            }
                        }.padding(30)
                    }
                    #endif
                }.padding()
                #if os(iOS)
                .background(colors.canvas.ignoresSafeArea())
                #endif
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
