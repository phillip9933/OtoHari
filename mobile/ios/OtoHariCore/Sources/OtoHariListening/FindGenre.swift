#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct FindGenre: View {
    let rows: [Pick]
    let select: (DiscoverGuide) -> Void
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @State private var visible = false
    @State private var term = ""
    private var target: DiscoverGuide? { genreGuide(term) }
    private var matches: [Pick] {
        let text = term.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? rows : rows.filter { $0.pin.title.localizedCaseInsensitiveContains(text) }
    }

    private func showSearch() {
        term = ""
        visible = true
    }

    @ViewBuilder private var opener: some View {
        if !television && rows.isEmpty {
            LibraryShortcut(label: language[.discoverFindGenre], icon: "tags", action: showSearch)
        } else {
            Button(language[.discoverFindGenre], action: showSearch)
        }
    }

    var body: some View {
        opener
            .fullScreenCover(isPresented: $visible) {
                VStack(alignment: .leading, spacing: television ? 26 : 14) {
                    #if os(iOS)
                    HStack(spacing: 10) {
                        PhoneAlbumButton(label: language[.cancel], icon: "arrow_left", raised: false) { visible = false }
                        Text(language[.discoverFindGenre]).font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                        Spacer()
                    }
                    TextField(language[.genreInput], text: $term)
                        .onSubmit { if let target { choose(target) } }
                        .listeningInput()
                    if target == nil && !term.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(language[.genreInvalid]).font(.caption).foregroundStyle(colors.muted)
                    }
                    Button(language[.genreBrowse]) { if let target { choose(target) } }
                        .listeningPrimary()
                        .disabled(target == nil)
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
                    #endif
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: television ? 25 : 10) {
                            ForEach(matches, id: \.pin.id) { pick in
                                if let option = genreGuide(pick.pin.key) {
                                    #if os(iOS)
                                    Button { choose(option) } label: {
                                        HStack(spacing: 12) {
                                            Image(systemName: "tag").font(.subheadline).foregroundStyle(colors.accent)
                                            Text(option.title).font(.body.weight(.medium)).foregroundStyle(colors.text)
                                            Spacer()
                                            AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                                        }
                                        .padding(.horizontal, 14).padding(.vertical, 12)
                                        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                                    }.buttonStyle(.plain)
                                    #else
                                    Button(option.title) { choose(option) }
                                    #endif
                                }
                            }
                        }.padding(television ? 30 : 4)
                    }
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
