#if os(iOS)
import SwiftUI
import OtoHariCore

struct PhoneSearchHeader<Options: View>: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.dynamicTypeSize) private var typeSize
    @FocusState private var editing: Bool

    @Binding var input: String
    @Binding var libraryOnly: Bool
    let hasQuery: Bool
    let corners: CGFloat
    let submit: () -> Void
    let clear: () -> Void
    let choose: (Destination) -> Void
    let downloads: (() -> Void)?
    let year: () -> Void
    let playlists: () -> Void
    let mixes: () -> Void
    var category: Destination = .all
    @ViewBuilder let resultOptions: () -> Options

    private let categories: [Destination] = [.all, .artists, .albums, .tracks, .genres, .playlists]

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: corners) }
    private var link: Bool { SongLink.present(input) }
    private var compact: Bool { heightClass == .compact || typeSize.isAccessibilitySize }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    searchTitle.fixedSize()
                    Spacer(minLength: 0)
                    librarySwitch.fixedSize()
                }
                VStack(alignment: .leading, spacing: 0) {
                    searchTitle
                    librarySwitch
                }
            }
            .frame(minHeight: 44)
            .padding(.bottom, compact ? 0 : 6)
            HStack(spacing: 7) {
                inputField.preserveHorizontalScroll()
                options
            }
            if link {
                if libraryOnly {
                    Text(language[.searchLinkDisabled])
                        .font(.subheadline).foregroundStyle(colors.muted)
                } else {
                    Button(action: runSearch) {
                        HStack {
                            AppGlyph(name: "search").frame(width: 18, height: 18)
                            Text(language[.searchLink])
                        }
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundStyle(colors.onAction)
                        .phoneSurface(colors.action, in: shape, role: .action)
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 3) {
                    Text(language[.searchCategory]).font(.caption).foregroundStyle(colors.muted).accessibilityHidden(true)
                    PhoneSettingsChoice(label: language[.searchCategory], options: categories,
                        selection: Binding(get: { category }, set: { if $0 != category { select($0) } }),
                        name: categoryLabel, radius: corners)
                        .accessibilityIdentifier("search-category")
                }
            }
        }
        .foregroundStyle(colors.text)
        .buttonStyle(.plain)
    }

    private var searchTitle: some View {
        Text(language[.search])
            .font(compact ? .headline : .largeTitle.bold()).tracking(-1)
            .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
    }

    private var librarySwitch: some View {
        Toggle(language[.libraryOnly], isOn: $libraryOnly)
            .toggleStyle(.switch).tint(colors.action).font(.subheadline)
            .accessibilityHint(Text(language[.libraryOnlyHint]))
            .preserveHorizontalScroll()
    }

    private var inputField: some View {
        HStack(spacing: 0) {
            TextField(language[.searchMusic], text: $input)
                .textFieldStyle(.plain).focused($editing)
                .font(.callout).submitLabel(.search)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onSubmit { runSearch() }
                .padding(.leading, 13)
                .accessibilityLabel(Text(language[.search]))
            if !input.isEmpty || hasQuery {
                Button(action: clear) {
                    AppGlyph(name: "x").frame(width: 18, height: 18)
                        .foregroundStyle(colors.muted)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel(Text(language[.clearSearch]))
            }
            if !input.isEmpty && !link {
                Button(action: runSearch) {
                    AppGlyph(name: "search").frame(width: 20, height: 20)
                        .foregroundStyle(colors.accent)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel(Text(language[.search]))
            }
        }
        .frame(minHeight: 49)
        .phoneSurface(colors.surface, in: shape)
        .overlay(shape.strokeBorder(editing ? colors.accent : colors.line))
    }

    private var options: some View {
        Menu {
            if !link { resultOptions() }
            if !link { Button("Favorites") { select(.favorites) } }
            if let downloads, !link {
                Button(language[.downloads]) { select(.downloads) }
                Button(language[.searchDownloads]) { editing = false; downloads() }
            }
            Button("Your Year") { editing = false; year() }
            Button(language[.navPlaylists]) { editing = false; playlists() }
            Button("Mix Builder") { editing = false; mixes() }
        } label: {
            AppGlyph(name: "sliders_horizontal").frame(width: 19, height: 19)
                .frame(width: 44, height: 44)
                .phoneSurface(colors.raised, in: Circle(), role: .control)
        }
        .accessibilityLabel(Text(language[.searchOptions]))
    }

    private func categoryLabel(_ destination: Destination) -> String {
        switch destination {
        case .artists: return language[.navArtists]
        case .albums: return language[.navAlbums]
        case .tracks: return language[.searchSongs]
        case .genres: return language[.navGenres]
        case .playlists: return language[.navPlaylists]
        default: return language[.topResults]
        }
    }

    private func runSearch() {
        guard !libraryOnly || !link else { return }
        editing = false
        submit()
    }

    private func select(_ destination: Destination) {
        guard !link else { return }
        editing = false
        choose(destination)
    }
}

struct PhoneSearchFailure: View {
    @Environment(\.appLanguage) private var language
    let retry: () -> Void
    let downloads: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(language[.searchFailed])
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 4) { actions }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private var actions: some View {
        Button(action: retry) {
            Label(language[.retry], systemImage: "arrow.clockwise")
        }.listeningSecondary()
        if let downloads {
            Button(language[.searchDownloads], action: downloads).frame(minHeight: 44)
        }
    }
}
#endif
