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
    var first = false
    var recovered = false
    var use: (PlayerGrid) -> Void = { _ in }
    let apply: (PlayerGrid) -> Void
    @State private var finishOnly = false
    @State private var remix: PlayerGrid?
    @State private var remixExpanded = false

    private func previewGrid(_ item: LayoutChoice) -> PlayerGrid {
        finishOnly && item.grid.hasFinish ? current.applyingFinish(item.grid) : (remix ?? item.grid)
    }

    private func select(_ item: LayoutChoice, keepingFinishOnly: Bool = false) {
        message = ""
        remix = nil
        remixExpanded = false
        finishOnly = keepingFinishOnly && item.grid.hasFinish
        preview = item
    }
    private var direct: Bool { first && !recovered }
    private var shown: [LayoutChoice] {
        (community ? gallery.items : local).filter { category == nil || $0.category == category }
    }
    @State private var local = [LayoutChoice]()
    @State private var category: LayoutCategory?
    @State private var preview: LayoutChoice?
    @State private var returning: String?
    #if os(iOS)
    @Environment(\.dynamicTypeSize) private var textSize
    #endif
    #if os(tvOS)
    private enum Target: Hashable { case device, apply, card(String) }
    @FocusState private var focus: Target?
    #endif
    @State private var naming = false
    @State private var removing = false
    @State private var name = ""
    @State private var message = ""

    private enum Source: Hashable { case device, community }
    @State private var source = Source.device
    private var community: Bool { source == .community }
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
        pending = community && !gallery.loaded
        request += 1
    }

    @MainActor private func loadPage() async {
        guard pending else { return }
        defer { if !Task.isCancelled { pending = false } }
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
        if let item = LayoutChoice.saved(name, target: profile, grid: preview.map(previewGrid) ?? current), prefs.saveCopy(item) {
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
                review(item)
            } else {
                #if os(tvOS)
                sources
                filters
                #else
                tools
                #endif
                if community { galleryStatus }
                ScrollViewReader { proxy in
                    designs.onAppear {
                        if let id = returning { proxy.scrollTo(id, anchor: .center) }
                    }
                }
            }
            if preview == nil, !message.isEmpty { Text(message).foregroundStyle(colors.accent) }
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
        .modalDialog("Remove this copy? Your player and draft will stay as they are.",
                            isPresented: $removing) {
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

    #if os(iOS)
    private func useNow(_ grid: PlayerGrid) {
        if let old = prefs.grids[profile], old != grid,
           !local.contains(where: { $0.id != "active" && $0.target == profile && $0.grid == old }) {
            guard let copy = LayoutChoice.saved("Previous layout", target: profile, grid: old), prefs.saveCopy(copy) else {
                message = "Couldn’t keep your current layout. Free space in the library or choose Customize."
                return
            }
        }
        use(grid)
    }

    private func layoutActions(_ grid: PlayerGrid) -> some View {
        HStack {
            if direct {
                Button { apply(grid) } label: { Text("Customize").frame(maxWidth: .infinity) }
                    .listeningSecondary()
            }
            Button {
                if direct { useNow(grid) } else { apply(grid) }
            } label: {
                Text(direct ? "Apply layout" : "Apply to draft").frame(maxWidth: .infinity)
            }.listeningPrimary()
        }
    }

    private func move(_ index: Int) {
        let items = shown
        guard items.indices.contains(index) else { return }
        withAnimation(.easeOut(duration: 0.18)) {
            select(items[index], keepingFinishOnly: finishOnly)
        }
    }

    private func pageTitle(_ item: LayoutChoice, _ index: Int) -> some View {
        HStack {
            Button { move(index - 1) } label: {
                Image(systemName: "chevron.left").frame(width: 44, height: 44)
            }.disabled(index <= 0).accessibilityLabel("Previous layout")
            VStack {
                Text(profile.title + " · " + String(index + 1) + " of " + String(shown.count))
                Text(item.label(for: profile)).font(.caption).foregroundStyle(colors.muted)
            }.frame(maxWidth: .infinity)
            Button { move(index + 1) } label: {
                Image(systemName: "chevron.right").frame(width: 44, height: 44)
            }.disabled(index + 1 >= shown.count).accessibilityLabel("Next layout")
        }.buttonStyle(.plain)
    }
    #endif

    @ViewBuilder private func copyActions(_ item: LayoutChoice) -> some View {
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
        } else if item.removable { Button("Remove copy", role: .destructive) { removing = true } }
    }

    @ViewBuilder private func review(_ item: LayoutChoice) -> some View {
        #if os(iOS)
        let index = shown.firstIndex { $0.id == item.id } ?? 0
        let grid = previewGrid(item)
        // LayoutSample disables hit testing. Handle paging on its enclosing surface.
        let drawing = ZStack {
            LayoutSample(grid: grid, profile: profile)
                .aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
        }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 24).onEnded { event in
                let dx = event.translation.width
                if abs(dx) >= 44 && abs(dx) > abs(event.translation.height) {
                    move(index + (dx < 0 ? 1 : -1))
                }
            })
        let details = VStack(alignment: .leading, spacing: 10) {
            if item.grid.hasFinish {
                Picker("What to apply", selection: $finishOnly) {
                    Text("Full layout").tag(false)
                    Text("Finish only").tag(true)
                }.pickerStyle(.segmented)
                Text(finishOnly ? "Use the background and keys. Keep your artwork, positions and locks."
                     : "Use the artwork, controls and arrangement shown here.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }
            if !finishOnly && !grid.listenerOptions.isEmpty {
                DisclosureGroup("Remix", isExpanded: $remixExpanded) {
                    LayoutListenerControls(grid: grid) { remix = $0 }.padding(.top, 8)
                    if remix != nil {
                        Button("Reset preview") { remix = nil }.listeningSecondary()
                    }
                }
            }
            copyActions(item)
            if !message.isEmpty { Text(message).foregroundStyle(colors.accent) }
            layoutActions(grid)
        }.frame(maxWidth: .infinity, alignment: .leading)
        pageTitle(item, index)
        GeometryReader { area in
            if area.size.width >= 440 && area.size.width > area.size.height {
                HStack(spacing: 16) {
                    drawing
                    ScrollView { details }.frame(width: area.size.width * 0.46)
                }
            } else if remixExpanded || textSize.isAccessibilitySize || area.size.height < 480 {
                ScrollView {
                    VStack(spacing: 12) {
                        drawing.frame(height: max(150, area.size.height * 0.5))
                        details
                    }
                }
            } else {
                VStack(spacing: 10) { drawing; details.fixedSize(horizontal: false, vertical: true) }
            }
        }
        #else
        Text(profile.title + " · " + item.label(for: profile)).foregroundStyle(colors.muted)
        LayoutSample(grid: item.grid, profile: profile)
            .aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        HStack {
            Button("Apply to draft") { apply(item.grid) }
                .focused($focus, equals: .apply).onAppear { focus = .apply }
            if item.grid.hasFinish {
                Button("Finish only") { apply(current.applyingFinish(item.grid)) }
            }
            copyActions(item)
        }
        if !message.isEmpty { Text(message).foregroundStyle(colors.accent) }
        #endif
    }

    private var location: String {
        switch source {
        case .device: return "On device"
        case .community: return "Community"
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

    private func cardStatus(_ item: LayoutChoice, active: Bool, saved: Bool) -> String {
        let label = item.label(for: profile)
        if active && recovered { return "✓ Draft · " + label }
        if active { return (item.id == "active" ? "✓ " : "✓ In use · ") + label }
        return saved ? "On device · " + label : label
    }

    private var designs: some View {
        let items = community ? gallery.items : local
        let active = items.first { $0.grid == current }?.id
        let width: CGFloat = television ? 320 : profile.wide ? 164 : 134
        let gap: CGFloat = television ? 34 : 12
        return ScrollView {
            #if os(iOS)
            if recovered && first && source == .device {
                Button("Resume draft") { apply(current) }.listeningSecondary()
            }
            #endif
            if source == .device {
                FinishDownload(prefs: prefs)
            }
            if source == .device, !items.contains(where: { category == nil || $0.category == category }) {
                Text("No saved layouts match this style.").foregroundStyle(colors.muted)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: width), spacing: gap, alignment: .top)], spacing: gap) {
                ForEach(items.filter { category == nil || $0.category == category }) { item in
                    let saved = community && local.contains { $0.id == item.id }
                    Button { select(item) } label: {
                        VStack(alignment: .leading, spacing: 6) {
                            LayoutSample(grid: item.grid, profile: profile)
                                .aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                            Text(item.name).font(.headline)
                            Text(cardStatus(item, active: active == item.id, saved: saved))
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
                    .accessibilityLabel(Text(item.name))
                    .accessibilityValue(Text(item.label(for: profile)))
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
        let base = palette.map(ListeningColors.init) ?? uiColors
        let treatment = grid.backgroundTreatment ?? .theme
        let colors = treatment == .oledBlack && !base.dark
            ? ListeningColors(ThemePreset.dark.resolve(dark: true)) : base
        let width = profile.previewWidth
        let landscape = grid.phoneHeader(profile) == .corner
        return GeometryReader { area in
            PlayerCanvas(grid: grid) { tile in
                #if os(iOS)
                PhoneGridSample(tile: tile, artwork: art?.artwork)
                #else
                if let skin = grid.playerSkin, skin.face(for: tile) != .original {
                    SkinButton(skin: skin, tile: tile) { SampleTile(tile: tile, preview: true) }
                } else if let style = tile.keyStyle(art?.artwork) {
                    DeckFaceplate(style: style, finish: tile.buttonFinish, tile: tile) {
                        SampleTile(tile: tile, preview: true)
                    }
                } else { SampleTile(tile: tile, preview: true) }
                #endif
            }
            .environment(\.landscapeDeck, landscape)
            .background {
                if landscape, let skin = grid.playerSkin { SkinSurface(surface: skin.surface) }
            }
            .environment(\.listeningColors, colors)
            .foregroundStyle(colors.text, colors.muted).tint(colors.accent)
            .frame(width: width, height: width / CGFloat(profile.ratio))
            .background {
                GridBackdropLayer(treatment: treatment, dim: grid.backdropDim, blur: grid.backdropBlur,
                                  artworkImage: GridBackdropLayer.sampleCover, finish: finish)
                    .environment(\.listeningColors, colors)
            }.background(colors.canvas)
            #if os(iOS)
            .dynamicTypeSize(.large)
            #endif
            .scaleEffect(area.size.width / width, anchor: .topLeading)
        }.clipped().allowsHitTesting(false).accessibilityHidden(true)
    }
}
#endif
