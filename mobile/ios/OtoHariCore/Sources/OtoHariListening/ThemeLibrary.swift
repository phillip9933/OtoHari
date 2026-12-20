#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

@MainActor struct ThemeLibrary<Local: View>: View {
    @ObservedObject var prefs: PlaybackPreferences
    @Binding var community: Bool
    let cancelImport: () -> Void
    @ViewBuilder let builtIns: ([ThemeCopy]) -> Local

    @State private var saved = [ThemeCopy]()
    @State private var manage = false
    private typealias Gallery = CommunityPage<CommunityTheme, ThemeCopy>
    @State private var gallery = Gallery()
    @State private var action = Gallery.Action.more
    @State private var request = 0
    @State private var pending = false
    @State private var issue = ""
    @State private var notice = ""
    @State private var preview: ThemeCopy?
    @State private var undo: (previous: DeviceTheme, applied: DeviceTheme)?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            Picker("Theme source", selection: Binding(get: { community }, set: browse)) {
                Text("On device").tag(false)
                Text("Community").tag(true)
            }.pickerStyle(.segmented)
            #else
            HStack {
                Button(community ? "On device" : "✓ On device") { browse(false) }
                    .accessibilityAddTraits(community ? [] : .isSelected)
                Button(community ? "✓ Community" : "Community") { browse(true) }
                    .accessibilityAddTraits(community ? .isSelected : [])
            }
            #endif
            if let change = undo, change.applied == prefs.theme {
                Button("Undo theme change") {
                    cancelImport()
                    prefs.selectTheme(change.previous)
                    undo = nil
                }
            }
            if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
            if community {
                #if os(iOS)
                Link(destination: URL(string: "https://phillip9933.github.io/OtoHari-Community/")!) {
                    Label("Open OtoHari Community", systemImage: "arrow.up.right.square")
                        .frame(minHeight: 44)
                }
                #endif
                if pending { ProgressView() }
                if !issue.isEmpty { Text(issue).foregroundStyle(.secondary) }
                if !pending {
                    HStack {
                        if gallery.hasMore { Button("Load more") { startRead(.more) } }
                        if gallery.canRetry { Button("Retry") { startRead(.retry) } }
                        Button("Refresh") { startRead(.refresh) }
                    }
                }
            } else {
                builtIns(saved)
                if prefs.theme.style != nil && !saved.contains(where: { $0.theme == prefs.theme }) {
                    Button("Save theme copy") {
                        if let copy = ThemeCopy.local(prefs.theme), prefs.saveThemeCopy(copy) {
                            saved = prefs.themeCopies()
                            notice = "Theme saved on this device."
                        } else { notice = "Couldn’t save this theme. Check available space." }
                    }
                }
                if !saved.isEmpty {
                    #if os(iOS)
                    Button { manage.toggle() } label: {
                        Label("Manage saved themes", systemImage: manage ? "chevron.up" : "chevron.down")
                            .frame(minHeight: 44)
                    }
                    #else
                    Text("Saved themes").font(.headline)
                    #endif
                }
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 340 : 138), spacing: television ? 30 : 12)],
                      spacing: television ? 30 : 12) {
                ForEach(community ? gallery.items : (television || manage ? saved : [])) { card($0) }
            }
        }
        .onAppear { saved = prefs.themeCopies() }
        .onChange(of: prefs.theme) { value in if undo?.applied != value { undo = nil } }
        .task(id: request) { if community && pending { await load() } }
        #if os(tvOS)
        .fullScreenCover(item: $preview) { item in detail(item) }
        #else
        .sheet(item: $preview) { item in detail(item).listeningSheetSurface() }
        #endif
    }

    private func detail(_ item: ThemeCopy) -> some View {
        ThemeDetail(prefs: prefs, item: item, community: community, saved: $saved) { theme in
            undo = (prefs.theme, theme)
            prefs.selectTheme(theme)
        }
    }

    private func card(_ item: ThemeCopy) -> some View {

        let active = prefs.theme == item.theme
        return Button {
            cancelImport()
            notice = ""
            preview = item
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                ThemeScene(colors: ListeningColors(item.theme.listeningPalette(dark: false)), style: item.theme.style)
                Text(item.name).font(.headline)
                Text(item.credit).font(.caption).foregroundStyle(.secondary)
                if active { Text("Current theme") }
                else if community && saved.contains(where: { $0.id == item.id }) { Text("Downloaded") }
            }.padding(television ? 12 : 6).multilineTextAlignment(.leading)
                .overlay(RoundedRectangle(cornerRadius: 14)
                    .strokeBorder(active ? Color.accentColor : Color.secondary.opacity(0.35), lineWidth: active ? 2 : 1))
        }
        .accessibilityAddTraits(active ? .isSelected : [])
        #if os(iOS)
        .buttonStyle(.plain)
        #else
        .buttonStyle(.card)
        #endif
    }

    private func browse(_ value: Bool) {
        guard value != community else { return }
        cancelImport()
        community = value
        notice = ""
        action = .more
        pending = community && !gallery.loaded
        request += 1
    }

    private func startRead(_ operation: Gallery.Action) {
        action = operation
        pending = true
        request += 1
    }

    private func load() async {
        defer { if !Task.isCancelled { pending = false } }
        do {
            issue = ""
            let page = try await gallery.loading(action, list: { try await CommunityTheme.list() },
                                                 preview: { try await $0.preview() })
            try Task.checkCancellation()
            gallery = page
            if page.canRetry { issue = "Some themes couldn’t be loaded or verified." }
            else if page.items.isEmpty { issue = "No community themes yet." }
        } catch {
            if !Task.isCancelled { issue = "Community unavailable. Saved themes are on this device." }
        }
    }
}

private struct ThemeDetail: View {
    @ObservedObject var prefs: PlaybackPreferences
    let item: ThemeCopy
    let community: Bool
    @Binding var saved: [ThemeCopy]
    let apply: (DeviceTheme) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var removing = false
    @State private var error = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text(item.name).font(.title.bold())
                Text(item.credit).foregroundStyle(.secondary)
                ThemeScene(colors: ListeningColors(item.theme.listeningPalette(dark: false)), style: item.theme.style)
                if !error.isEmpty { Text(error) }
                if let local = saved.first(where: { $0.id == item.id }) {
                    if local.theme != item.theme {
                        Text("This version differs from your saved copy. Open it from On device.")
                    } else {
                        if item.theme == prefs.theme { Text("Current theme") }
                        else { Button("Apply theme") { apply(item.theme); dismiss() } }
                        if !community {
                            Button("Remove from device", role: .destructive) { removing = true }
                        }
                    }
                } else {
                    Button("Download") {
                        if prefs.saveThemeCopy(item) { saved = prefs.themeCopies(); error = "" }
                        else { error = "Couldn’t save this theme. Check available space." }
                    }
                }
                Button("Close") { dismiss() }
            }.frame(maxWidth: television ? 680 : 430).padding()
            #if os(iOS)
            .listeningSecondary()
            #endif
        }
        .alert("Remove the saved copy?", isPresented: $removing) {
            Button("Cancel", role: .cancel) {}
            Button("Remove copy", role: .destructive) {
                if prefs.removeThemeCopy(item.id) { saved = prefs.themeCopies(); dismiss() }
                else { error = "Couldn’t remove this copy." }
            }
        } message: { Text("Your current theme will stay the same.") }
    }
}
#endif
