#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback
import OtoHariHome

@MainActor struct LayoutBrowser: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ObservedObject var prefs: PlaybackPreferences
    let profile: LayoutTarget
    let current: PlayerGrid
    let transfer: () -> Void
    let close: () -> Void
    let apply: (PlayerGrid) -> Void
    @State private var local = [LayoutChoice]()
    @State private var category: LayoutCategory?
    @State private var preview: LayoutChoice?
    @State private var returning: String?
    #if os(tvOS)
    private enum Target: Hashable { case device, apply, card(String) }
    @FocusState private var focus: Target?
    #endif
    @State private var naming = false
    @State private var removing = false
    @State private var name = ""
    @State private var message = ""

    private enum Source: Hashable { case device, earlier, community }
    @State private var source = Source.device
    private var community: Bool { source == .community }
    @State private var previous = [LayoutChoice]()
    @State private var earlierOffset: Int? = 0
    @State private var skipped = 0
    @State private var request = 0
    private typealias Gallery = CommunityPage<CommunityLayout, LayoutChoice>
    @State private var gallery = Gallery()
    @State private var action = Gallery.Action.more
    @State private var pending = false
    @State private var galleryMessage = ""

    private func browse(_ destination: Source) {
        guard destination != source else { return }
        message = ""
        source = destination
        category = nil
        action = .more
        pending = (community && !gallery.loaded) || (source == .earlier && earlierOffset == 0)
        request += 1
    }

    @MainActor private func loadPage() async {
        guard pending else { return }
        defer { if !Task.isCancelled { pending = false } }
        #if os(iOS)
        if source == .earlier, let identity = prefs.earlierScope, let offset = earlierOffset {
            do {
                message = ""
                let page = try await EarlierPhoneStorage.layouts(identity, target: profile, offset: offset)
                try Task.checkCancellation()
                guard identity == prefs.earlierScope else { return }
                previous += page.choices
                skipped += page.skipped
                earlierOffset = page.next
            } catch {
                if !Task.isCancelled { message = "Couldn’t read 1.8 layouts on this device." }
            }
            return
        }
        #endif
        guard community else { return }
        do {
            galleryMessage = ""
            let target = profile
            let page = try await gallery.loading(action, list: { try await CommunityLayout.list(target) },
                                                 preview: { try await $0.preview() })
            try Task.checkCancellation()
            gallery = page
            if page.canRetry { galleryMessage = "Some previews couldn’t be verified or loaded." }
            else if page.items.isEmpty { galleryMessage = "No compatible layouts for this screen." }
        } catch {
            if !Task.isCancelled { galleryMessage = "Community unavailable. Your saved layouts are on device." }
        }
    }

    private func back() {
        if let item = preview {
            returning = item.id
            preview = nil
        } else if source == .device { close() }
        else { browse(.device) }
    }

    private func reload() {
        local = LayoutChoice.local(profile, grids: prefs.grids, copies: prefs.layoutCopies())
    }

    private func saveCopy() {
        if let item = LayoutChoice.saved(name, target: profile, grid: preview?.grid ?? current), prefs.saveCopy(item) {
            reload()
            category = nil
            message = "Saved " + item.name + " on this device"
        } else {
            message = "Couldn’t save a copy. Check its name and available library space."
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 10) {
            header
            if let item = preview {
                Text(profile.title + " · " + item.label(for: profile)).foregroundStyle(colors.muted)
                LayoutSample(grid: item.grid, profile: profile)
                    .aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                HStack {
                    Button("Apply to draft") { apply(item.grid) }
                        #if os(iOS)
                        .listeningPrimary()
                        #else
                        .focused($focus, equals: .apply)
                        .onAppear { focus = .apply }
                        #endif
                    if community {
                        if local.contains(where: { $0.id == item.id }) { Text("On device").foregroundStyle(colors.accent) }
                        else {
                            Button("Download") {
                                if prefs.saveCopy(item) {
                                    reload()
                                    message = "Saved on device"
                                } else { message = "Couldn’t save. Check available library space." }
                            }
                        }
                    } else if source == .earlier {
                        Button("Save a copy") { name = item.name; naming = true }
                    } else if item.removable { Button("Remove copy", role: .destructive) { removing = true } }
                }
                #if os(iOS)
                .listeningSecondary()
                #endif
            } else {
                #if os(tvOS)
                sources
                filters
                #else
                tools
                #endif
                if community { galleryStatus }
                if source == .earlier { earlierStatus }
                ScrollViewReader { proxy in
                    designs.onAppear {
                        if let id = returning { proxy.scrollTo(id, anchor: .center) }
                    }
                }
            }
            if !message.isEmpty { Text(message).foregroundStyle(colors.accent) }
        }
        .padding(television ? 44 : 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(colors.canvas.ignoresSafeArea())
        .foregroundStyle(colors.text).tint(colors.accent)
        .onAppear { reload() }
        .task(id: request) { await loadPage() }
        .alert("Save a copy", isPresented: $naming) {
            TextField("Layout name", text: $name)
            Button("Save copy", action: saveCopy).disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || name.utf16.count > 80)
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog("Remove this copy? Your player and draft will stay as they are.",
                            isPresented: $removing, titleVisibility: .visible) {
            Button("Remove copy", role: .destructive) {
                guard let item = preview, item.removable else { return }
                message = prefs.removeCopy(item.id) ? "Removed copy" : "Couldn’t remove copy"
                reload()
                preview = nil
            }
            Button("Cancel", role: .cancel) {}
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    private var location: String {
        switch source {
        case .device: return "On device"
        case .community: return "Community"
        case .earlier: return "Earlier layouts"
        }
    }

    private var header: some View {
        HStack(spacing: television ? 20 : 6) {
            #if os(tvOS)
            Button(language[.back], action: back)
            #else
            Button(action: back) {
                AppGlyph(name: "arrow_left").frame(width: 23, height: 23)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(Text(language[.back]))
            #endif
            VStack(alignment: .leading, spacing: 3) {
                Text(preview?.name ?? "Layout library").font(.headline).lineLimit(2).accessibilityAddTraits(.isHeader)
                #if os(iOS)
                if preview == nil {
                    Text(location).font(.caption).foregroundStyle(colors.muted)
                }
                #endif
            }.frame(maxWidth: .infinity, alignment: .leading)
            if preview == nil && source == .device {
                #if os(tvOS)
                Button("Save a copy") { name = ""; naming = true }
                Button("Import or share layout", action: transfer)
                #else
                Button { name = ""; naming = true } label: {
                    ViewThatFits(in: .horizontal) {
                        Label("Save a copy", systemImage: "doc.on.doc").fixedSize()
                        Image(systemName: "doc.on.doc")
                    }.font(.subheadline.weight(.semibold)).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).foregroundStyle(colors.accent).accessibilityLabel("Save a copy")
                Button(action: transfer) {
                    AppGlyph(name: "upload").frame(width: 21, height: 21)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).foregroundStyle(colors.accent).accessibilityLabel("Import or share layout")
                #endif
            }
        }
    }

    #if os(iOS)
    private var tools: some View {
        HStack(spacing: 8) {
            Menu {
                Picker("Style", selection: $category) {
                    Text("All styles").tag(LayoutCategory?.none)
                    ForEach(LayoutCategory.allCases, id: \.self) { value in
                        Text(value.rawValue).tag(Optional(value))
                    }
                }
            } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "filter").frame(width: 16, height: 16)
                    Text(category?.rawValue ?? "All styles")
                    AppGlyph(name: "chevron_down").frame(width: 16, height: 16)
                }.padding(.horizontal, 12).frame(minHeight: 36)
                    .foregroundStyle(category == nil ? colors.text : colors.onAction)
                    .background(category == nil ? colors.phoneRaised : colors.action, in: RoundedRectangle(cornerRadius: 10))
                    .frame(minHeight: 44).contentShape(Rectangle())
            }.accessibilityLabel("Filter by style").accessibilityValue(Text(category?.rawValue ?? "All styles"))
            Spacer(minLength: 0)
            Button { browse(source == .device ? .community : .device) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: source == .device ? "users_round" : "library_big").frame(width: 18, height: 18)
                    Text(source == .device ? "Community" : "On device")
                }.foregroundStyle(colors.accent).padding(.horizontal, 12).frame(minHeight: 42)
                    .frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }.font(.subheadline.weight(.semibold))
    }
    #else
    private var sources: some View {
        HStack {
            Button(source == .device ? "✓ On device" : "On device") { browse(.device) }
                .focused($focus, equals: .device)
                .onAppear { if returning == nil { focus = .device } }
            Button(community ? "✓ Community" : "Community") { browse(.community) }
            Text(profile.title).foregroundStyle(colors.muted)
        }.padding(14)
    }
    #endif

    @ViewBuilder private var earlierStatus: some View {
        if pending { ProgressView("Loading previews…") }
        else if earlierOffset != nil {
            Button(message.isEmpty ? "Load more" : "Retry") { pending = true; request += 1 }
        }
        if skipped > 0 { Text("Unsupported layouts skipped · \(skipped). Originals kept.").foregroundStyle(colors.muted) }
        if !pending && message.isEmpty && !previous.contains(where: { category == nil || $0.category == category }) {
            if category != nil { Text("No matches in loaded layouts.").foregroundStyle(colors.muted) }
            else if skipped == 0 {
                Text("No 1.8 " + (profile.wide ? "wide" : "portrait") + " layouts for this account on this device.")
                    .foregroundStyle(colors.muted)
            }
        }
    }

    private func startRead(_ operation: Gallery.Action) {
        action = operation
        pending = true
        request += 1
    }

    @ViewBuilder private var galleryStatus: some View {
        if pending { ProgressView("Loading previews…") }
        else {
            HStack {
                if gallery.hasMore { Button("Load more") { startRead(.more) } }
                if gallery.canRetry { Button("Retry") { startRead(.retry) } }
                Button("Refresh") { startRead(.refresh) }
            }
            if !galleryMessage.isEmpty { Text(galleryMessage).foregroundStyle(colors.muted) }
            else if !gallery.items.contains(where: { category == nil || $0.category == category }) {
                Text("No matches in loaded layouts.").foregroundStyle(colors.muted)
            }
        }
    }

    #if os(tvOS)
    private var filters: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                filter(nil)
                ForEach(LayoutCategory.allCases, id: \.self) { value in filter(value) }
            }.padding(television ? 14 : 4)
        }
    }

    private func filter(_ value: LayoutCategory?) -> some View {
        Button { category = value } label: {
            Text((category == value ? "✓ " : "") + (value?.rawValue ?? "All"))
        }.accessibilityAddTraits(category == value ? .isSelected : [])
    }

    #endif

    private var designs: some View {
        let items = community ? gallery.items : (source == .earlier ? previous : local)
        let active = items.first { $0.grid == current }?.id
        let width: CGFloat = television ? 320 : profile.wide ? 164 : 134
        let gap: CGFloat = television ? 34 : 12
        return ScrollView {
            if source == .device, !items.contains(where: { category == nil || $0.category == category }) {
                Text("No saved layouts match this style.").foregroundStyle(colors.muted)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: width), spacing: gap, alignment: .top)], spacing: gap) {
                ForEach(items.filter { category == nil || $0.category == category }) { item in
                    let saved = community && local.contains { $0.id == item.id }
                    Button { message = ""; preview = item } label: {
                        VStack(alignment: .leading, spacing: 6) {
                            LayoutSample(grid: item.grid, profile: profile)
                                .aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                            Text(item.name).font(.headline)
                            Text((active == item.id ? "✓ Draft · " : saved ? "On device · " : "") + item.label(for: profile))
                                .font(.caption).foregroundStyle(colors.muted)
                        }.multilineTextAlignment(.leading)
                            .padding(television ? 16 : 10)
                            .background(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14)
                                .strokeBorder(active == item.id ? colors.accent : colors.line, lineWidth: 1))
                    }
                    #if os(tvOS)
                    .buttonStyle(.card)
                    .focused($focus, equals: .card(item.id))
                    #else
                    .buttonStyle(.plain)
                    #endif
                    .accessibilityAddTraits(active == item.id ? .isSelected : [])
                    .id(item.id)
                    .onAppear {
                        guard returning == item.id else { return }
                        #if os(tvOS)
                        focus = .card(item.id)
                        #endif
                        returning = nil
                    }
                }
            }.padding(television ? 26 : 2)
            #if os(iOS)
            if source == .device && EarlierSignIn.canReadEarlierWebStorage && prefs.earlierScope != nil && profile != .tv {
                Button { browse(.earlier) } label: {
                    Label("Import older layouts", systemImage: "clock.arrow.circlepath")
                        .frame(maxWidth: .infinity, minHeight: 44)
                }.padding(.vertical, 8)
            }
            #endif
        }.id(category).id(source)
    }
}

struct LayoutSample: View {
    @Environment(\.listeningColors) private var uiColors
    let grid: PlayerGrid
    let profile: LayoutTarget

    var body: some View {
        let art = grid.item(.artwork)
        let finish = art?.playerFinish ?? .theme
        let palette = finish == .frosted ? PlayerFinish.graphite.palette : finish.palette
        let colors = palette.map(ListeningColors.init) ?? uiColors
        let width: CGFloat = profile.wide ? 720 : 360
        return GeometryReader { area in
            PlayerCanvas(grid: grid) { tile in
                #if os(iOS)
                PhoneGridSample(tile: tile, artwork: art?.artwork)
                #else
                if let style = tile.keyStyle(art?.artwork) {
                    DeckFaceplate(style: style, finish: tile.buttonFinish, tile: tile) {
                        SampleTile(tile: tile, preview: true)
                    }
                } else { SampleTile(tile: tile, preview: true) }
                #endif
            }
            .environment(\.listeningColors, colors)
            .foregroundStyle(colors.text, colors.muted).tint(colors.accent)
            .frame(width: width, height: width / CGFloat(profile.ratio))
            .background {
                if finish == .frosted {
                    LinearGradient(colors: [0x393058, 0x101527, 0x204343].map(ListeningColors.rgb),
                                   startPoint: .topLeading, endPoint: .bottomTrailing)
                } else { FinishBackground(finish: finish) }
            }.background(colors.canvas)
            .scaleEffect(area.size.width / width, anchor: .topLeading)
        }.clipped().allowsHitTesting(false).accessibilityHidden(true)
    }
}
#endif
