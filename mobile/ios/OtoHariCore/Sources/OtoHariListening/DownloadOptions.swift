#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct DownloadRefresh: View {
    private struct RefreshKey: Equatable {
        let lists: [DeviceList]
        let filters: [FilteredSection]
    }
    @ObservedObject var store: SavedMusic
    let lists: [DeviceList]
    let filters: [FilteredSection]
    let active: Bool
    var body: some View {
        Color.clear.task(id: RefreshKey(lists: lists, filters: filters)) {
            guard active, store.ready else { return }
            while !Task.isCancelled {
                store.syncIfDue(lists, filters: filters)
                do { try await Task.sleep(nanoseconds: 60_000_000_000) } catch { return }
            }
        }.id(active && store.ready)
    }
}

private extension StreamQuality {
    var label: String { codec == .original ? "Original" : "\(codec.rawValue) · \(kbps) kbps" }
}

struct AheadOptions: View {
    let name: String
    @Binding var value: ReadAhead

    var body: some View {
        #if os(iOS)
        VStack(alignment: .leading, spacing: 6) {
            Text("\(name) tracks ahead").font(.subheadline.weight(.medium))
            PhoneSettingsChoice(
                label: "\(name) tracks ahead",
                options: ReadAhead.counts,
                selection: $value.count,
                name: { $0 == 0 ? "Off" : String($0) }
            )
        }
        if value.count > 0 {
            VStack(alignment: .leading, spacing: 6) {
                Text("\(name) speed limit").font(.subheadline.weight(.medium))
                PhoneSettingsChoice(
                    label: "\(name) speed limit",
                    options: ReadAhead.rates,
                    selection: $value.rateKiBps,
                    name: { $0 == 0 ? "Unlimited" : "\($0) KiB/s" }
                )
            }
        }
        #else
        Picker("\(name) tracks ahead", selection: $value.count) {
            ForEach(ReadAhead.counts, id: \.self) { count in
                Text(count == 0 ? "Off" : String(count)).tag(count)
            }
        }
        if value.count > 0 {
            Picker("\(name) speed limit", selection: $value.rateKiBps) {
                ForEach(ReadAhead.rates, id: \.self) { rate in
                    Text(rate == 0 ? "Unlimited" : "\(rate) KiB/s").tag(rate)
                }
            }
        }
        #endif
    }
}

struct DownloadOptions: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var store: SavedMusic
    @State var draft: DownloadPolicy
    let lists: [DeviceList]
    let filters: [FilteredSection]
    let session: DroppedNeedle.LibrarySession
    let close: () -> Void
    @State private var confirm = false

    private func sizeLabel(_ mib: Int) -> String {
        mib < 1024 ? "\(mib) MiB" : "\(mib / 1024) GiB"
    }

    private func byteLabel(_ bytes: Int64) -> String {
        bytes == 0 ? "0 B" : ByteCountFormatter.string(fromByteCount: bytes, countStyle: .binary)
    }

    private func trackCountLabel(_ count: Int) -> String {
        count == 1 ? "1 track" : "\(count) tracks"
    }

    private func cacheSummaryRow(_ title: String, _ value: String) -> some View {
        HStack(spacing: 8) {
            Text(title)
                .font(.caption)
                .foregroundStyle(.secondary)
            Spacer(minLength: 8)
            Text(value)
                .font(.caption.weight(.medium).monospacedDigit())
                .foregroundStyle(colors.text)
                .multilineTextAlignment(.trailing)
        }
        .accessibilityElement(children: .combine)
    }

    private func save() {
        #if os(iOS)
        guard canSave else { return }
        #endif
        store.update(lists, filters: filters, next: draft)
        close()
    }

    private func selected(_ source: DownloadCollection) -> Bool { draft.sources.contains { $0.id == source.id } }

    private func commit() {
        #if os(iOS)
        guard canSave else { return }
        #endif
        guard let old = store.index?.policy, !store.busy, draft.valid else { return }
        if old.sources.contains(where: { !selected($0) }) || old.limitMiB > draft.limitMiB || old.cacheMiB > draft.cacheMiB { confirm = true }
        else { save() }
    }

    @ViewBuilder private var qualitySettings: some View {
        QualityProfile(name: "Download quality", quality: draft.quality) { draft.quality = $0 }
        Text("Applies to new manual and automatic downloads. Existing files stay as saved. Opus uses MP3 on unsupported devices. If DN can’t convert a track, the original may use more space.")
            .foregroundStyle(.secondary)
        Group {
            Text("Included with downloads").font(.headline)
            Toggle("Save artwork and lyrics", isOn: $draft.completeDownloads)
            if draft.completeDownloads {
                Toggle("Prepare waveforms", isOn: $draft.waveforms)
                Text("Preparing waveforms uses extra battery and makes them faster to display offline.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder private var cacheSettings: some View {
        Toggle("Keep completed streams", isOn: $draft.cachePlayback)
        Text("Saves completed streams at streaming quality so played songs replay without re-downloading. When the playback cache fills its limit, the oldest streamed tracks evict automatically without touching your manual or automatic downloads. Turning this off keeps existing cached tracks.")
            .foregroundStyle(.secondary)
        if store.ready {
            let manualSongs = store.songs.filter { !$0.cached && !$0.automatic }
            let automaticSongs = store.songs.filter { !$0.cached && $0.automatic }
            let cachedSongs = store.songs.filter(\.cached)
            let manualBytes = manualSongs.reduce(Int64(0)) { $0 + $1.bytes }
            let automaticBytes = automaticSongs.reduce(Int64(0)) { $0 + $1.bytes }
            let cachedBytes = cachedSongs.reduce(Int64(0)) { $0 + $1.bytes }
            VStack(alignment: .leading, spacing: 6) {
                cacheSummaryRow(
                    "Streamed playback cache",
                    "\(trackCountLabel(cachedSongs.count)) · \(byteLabel(cachedBytes)) of \(sizeLabel(draft.cacheMiB))"
                )
                Divider()
                cacheSummaryRow(
                    "Manual downloads",
                    "\(trackCountLabel(manualSongs.count)) · \(byteLabel(manualBytes))"
                )
                Divider()
                cacheSummaryRow(
                    "Automatic downloads",
                    "\(trackCountLabel(automaticSongs.count)) · \(byteLabel(automaticBytes))"
                )
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
        }
        #if os(iOS)
        VStack(alignment: .leading, spacing: 6) {
            Text("Playback cache limit").font(.subheadline.weight(.medium))
            PhoneSettingsChoice(
                label: "Playback cache limit",
                options: DownloadPolicy.limits,
                selection: $draft.cacheMiB,
                name: sizeLabel
            )
        }
        #else
        Picker("Playback cache limit", selection: $draft.cacheMiB) {
            ForEach(DownloadPolicy.limits, id: \.self) { size in
                Text(sizeLabel(size)).tag(size)
            }
        }
        #endif
    }

    @ViewBuilder private var upcomingSettings: some View {
        Text("Save the next songs in your queue at streaming quality to play through connection drops. They share the playback cache limit. Wi-Fi includes Ethernet.").foregroundStyle(.secondary)
        AheadOptions(name: "Wi-Fi", value: $draft.aheadWifi)
        AheadOptions(name: "Cellular", value: $draft.aheadCellular)
        if draft.aheadCellular.count > 0 {
            Text("Uses mobile data even when Unmetered networks only is on.").foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private var automaticSettings: some View {
        Toggle("Unmetered networks only", isOn: $draft.unmetered)
        Text("Applies to completed streams and automatic downloads.").font(.caption).foregroundStyle(.secondary)
        Text("Checks about every six hours while open. Manual downloads stay separate.")
            .foregroundStyle(.secondary)
        Toggle("Refresh in background", isOn: $draft.background)
        Text("iOS chooses when to refresh selected collections. Offline mode pauses updates.")
            .foregroundStyle(.secondary)
        Text("Automatic audio limit").font(.headline).foregroundStyle(.tint)
        #if os(iOS)
        PhoneSettingsChoice(
            label: "Automatic audio limit",
            options: DownloadPolicy.limits,
            selection: $draft.limitMiB,
            name: sizeLabel
        )
        #else
        Picker("Automatic audio limit", selection: $draft.limitMiB) {
            ForEach(DownloadPolicy.limits, id: \.self) { size in
                Text(sizeLabel(size)).tag(size)
            }
        }
        #endif
    }

    @ViewBuilder private var sources: some View {
        Text("Library").font(.headline).foregroundStyle(.tint)
        ForEach([DownloadCollection.recent, .favorites]) { source in
            Toggle(isOn: Binding(get: { selected(source) }, set: { value in
                if !value { draft.sources.removeAll { $0.id == source.id } }
                else if !selected(source) && draft.sources.count < 32 { draft.sources.append(source) }
            })) {
                VStack(alignment: .leading) {
                    Text(source.name)
                    Text("Latest 25 songs").foregroundStyle(.secondary)
                }
            }.disabled(!selected(source) && draft.sources.count >= 32)
        }
        if !filters.isEmpty {
            Text("Filtered sections").font(.headline).foregroundStyle(.tint)
            Text("Downloads follow your saved filters. Narrow album or artist filters to 100 matches or fewer.")
                .foregroundStyle(.secondary)
            ForEach(filters) { section in
                if let source = DownloadCollection(section),
                   !draft.sources.contains(where: { $0.id == source.id && $0.importedFilter != nil }) {
                    Toggle(isOn: Binding(get: { selected(source) }, set: { value in
                        if !value { draft.sources.removeAll { $0.id == source.id } }
                        else if !selected(source) && draft.sources.count < 32 { draft.sources.append(source) }
                    })) {
                        VStack(alignment: .leading) {
                            Text(section.name)
                            Text(section.kind.rawValue).foregroundStyle(.secondary)
                        }
                    }.disabled(!selected(source) && draft.sources.count >= 32)
                }
            }
        }
        Text("Collections").font(.headline).foregroundStyle(.tint)
        Text("Open an album, artist or playlist and choose Keep offline to add it here.")
            .foregroundStyle(.secondary)
        if draft.sources.count == 32 { Text("32 collections selected. Remove one to add another.").foregroundStyle(.tint) }
        ForEach(draft.sources.filter { source in
            !source.top && (source.kind != .filter || source.importedFilter != nil || !filters.contains { $0.id.uuidString == source.key })
        }) { source in
            HStack {
                VStack(alignment: .leading) {
                    Text(source.name)
                    Text(source.importedFilter != nil ? "Imported filter · fixed rules" :
                         source.kind == .filter ? "Section unavailable · saved files kept" : source.kind.label).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Button("Remove") { draft.sources.removeAll { $0.id == source.id } }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
        }
    }

    #if os(iOS)
    @Environment(\.appLanguage) private var language
    @State private var selection: DownloadSourceDraft

    init(store: SavedMusic, draft: DownloadPolicy, lists: [DeviceList], filters: [FilteredSection],
         session: DroppedNeedle.LibrarySession, close: @escaping () -> Void) {
        self.store = store
        _draft = State(initialValue: draft)
        _selection = State(initialValue: DownloadSourceDraft(draft.sources))
        self.lists = lists
        self.filters = filters
        self.session = session
        self.close = close
    }

    private var canSave: Bool {
        !store.busy && store.ready && store.index != nil && draft.valid && selection.accepts(draft.sources)
    }

    private var phone: some View {
        VStack(alignment: .leading, spacing: 8) {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    PhoneSettingsHeader(title: language[.settings], back: close)
                    Text(language.settingsLabels.downloads).font(.largeTitle.bold()).foregroundStyle(colors.heading)
                    Text("Automatic downloads").font(.headline).foregroundStyle(colors.accent)
                    VStack(alignment: .leading, spacing: 9) {
                        PhoneDownloadSource(session: session, store: store, selection: $selection, sources: $draft.sources)
                        if selection.mode == .multiple {
                            if draft.sources.isEmpty {
                                Text("Select at least one collection or choose Off.").foregroundStyle(colors.muted)
                            }
                            sources
                        }
                        if store.offlineOnly || !store.online {
                            Text("You can edit settings offline. New downloads wait for a connection.")
                                .font(.caption).foregroundStyle(colors.muted)
                        }
                    }.padding(15).frame(maxWidth: .infinity, alignment: .leading)
                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 13))
                    DisclosureGroup("Quality and extras") {
                        VStack(alignment: .leading, spacing: 12) { qualitySettings }.padding(.vertical, 12)
                    }.frame(minHeight: 48)
                    DisclosureGroup("Playback cache") {
                        VStack(alignment: .leading, spacing: 12) { cacheSettings }.padding(.vertical, 12)
                    }.frame(minHeight: 48)
                    DisclosureGroup("Upcoming songs") {
                        VStack(alignment: .leading, spacing: 12) { upcomingSettings }.padding(.vertical, 12)
                    }.frame(minHeight: 48)
                    DisclosureGroup("Network and automatic downloads") {
                        VStack(alignment: .leading, spacing: 12) { automaticSettings }.padding(.vertical, 12)
                    }.frame(minHeight: 48)
                }.padding(.bottom, 24)
            }
            HStack {
                Button("Cancel", action: close).buttonStyle(.plain)
                Spacer()
                Button("Save", action: commit).listeningPrimary().disabled(!canSave)
            }.font(.headline).controlSize(.large).frame(minHeight: 48)
        }
    }
    #endif

    var body: some View {
        Group {
            #if os(iOS)
            phone.toggleStyle(DraftCheckStyle())
            #else
            VStack(spacing: 16) {
                HStack {
                    Button("Cancel", action: close)
                    Spacer()
                    Text("Download settings").foregroundStyle(.tint)
                    Spacer()
                    Button("Save", action: commit).disabled(store.busy)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        qualitySettings
                        Text("Playback cache").font(.headline)
                        cacheSettings
                        Text("Upcoming songs").font(.headline)
                        upcomingSettings
                        Text("Automatic downloads").font(.headline)
                        automaticSettings
                        sources
                    }.padding(6)
                }
            }
            #endif
        }
        .modalDialog("Update download settings?", isPresented: $confirm) {
            Button("Save", action: save)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Changing collections or reducing a limit can remove automatic or cached copies. Manual downloads stay on this phone.")
        }
    }
}

struct CollectionAction: View {
    @ObservedObject var store: SavedMusic
    let source: DownloadCollection
    var browseAction = false
    let edit: (DownloadPolicy) -> Void
    var body: some View {
        if let policy = store.index?.policy, !store.busy {
            let manage = policy.sources.contains { $0.id == source.id } || policy.sources.count >= 32
            let title = manage ? "Manage automatic downloads" : "Keep offline"
            Button {
                var draft = policy
                if !manage { draft.sources.append(source) }
                edit(draft)
            } label: {
                if browseAction {
                    Label(title, systemImage: manage ? "slider.horizontal.3" : "arrow.triangle.2.circlepath")
                } else { Text(title) }
            }
        }
    }
}

struct DownloadCollections: View {
    @ObservedObject var store: SavedMusic
    let lists: [DeviceList]
    let filters: [FilteredSection]
    let edit: (DownloadPolicy) -> Void
    let play: ([Track]) -> Void

    var body: some View {
        if let index = store.index {
            let automatic = store.songs.filter(\.automatic)
            if !store.busy {
                DownloadTool("Download settings", icon: "slider.horizontal.3") { edit(index.policy) }
                if (!index.policy.sources.isEmpty || !automatic.isEmpty) && (television || !store.offlineOnly) {
                    DownloadTool("Update now", icon: "arrow.clockwise") { store.update(lists, filters: filters) }
                }
            }
            if store.scheduleUnavailable {
                Text("Background refresh unavailable. Collections still update while open.").foregroundStyle(.secondary)
            }
            if !index.policy.sources.isEmpty {
                let size = automatic.reduce(Int64(0)) { $0 + $1.bytes } / 1048576
                let cap = index.policy.limitMiB < 1024 ? "\(index.policy.limitMiB) MiB" : "\(index.policy.limitMiB / 1024) GiB"
                Text("Automatic · \(size) MiB of \(cap)").foregroundStyle(.secondary)
                ForEach(index.policy.sources) { source in
                    let ids = index.members[source.id] ?? []
                    let tracks = store.downloaded(ids: ids)
                    HStack {
                        VStack(alignment: .leading) {
                            Text(source.name)
                            Text("\(tracks.count) of \(ids.count) available").foregroundStyle(.secondary)
                        }
                        Spacer()
                        if !tracks.isEmpty { Button("Play") { play(tracks) } }
                    }
                }
                if television { Text("All downloads").font(.headline).foregroundStyle(.tint) }
            }
        }
    }
}
#endif
