#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

@MainActor
struct PhoneCarSettings: View {
    @ObservedObject var prefs: PlaybackPreferences
    let downloads: Bool
    @Environment(\.listeningColors) private var colors

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: CGFloat(prefs.theme.style?.corners ?? 12)) }
    private var divider: some View { Rectangle().fill(colors.line).frame(height: 1) }

    private func edit(_ change: (inout CarLayout) -> Void) {
        var next = prefs.carLayout
        change(&next)
        prefs.setCarLayout(next)
    }

    var body: some View {
        let layout = prefs.carLayout
        let tabs = layout.normalizedTabs
        let actions = layout.normalizedActions
        let remainingTabs = CarTab.allCases.filter { !tabs.contains($0) && (downloads || $0 != .downloads) }
        let remainingActions = CarAction.allCases.filter { !actions.contains($0) }
        let addColumns = [GridItem(.adaptive(minimum: 132), spacing: 8)]

        VStack(alignment: .leading, spacing: 16) {
            Text("CarPlay").font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            Text("Choose which top-level tabs and Now Playing buttons appear in CarPlay. Changes update CarPlay automatically.")
                .font(.caption).foregroundStyle(colors.muted)

            Text("Browse tabs (\(tabs.count) of \(CarLayout.maxTabs))")
                .font(.headline).foregroundStyle(colors.accent)
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(tabs.enumerated()), id: \.element) { index, tab in
                    if index > 0 { divider }
                    HStack(spacing: 8) {
                        Text("\(index + 1). \(tab.title)")
                            .font(.body.weight(.medium))
                            .foregroundStyle(colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                        if index > 0 {
                            Button("Up") { edit { $0.moveTab(tab, by: -1) } }
                                .frame(minWidth: 44, minHeight: 44)
                                .accessibilityLabel("Move \(tab.title) up")
                        }
                        if index < tabs.count - 1 {
                            Button("Down") { edit { $0.moveTab(tab, by: 1) } }
                                .frame(minWidth: 44, minHeight: 44)
                                .accessibilityLabel("Move \(tab.title) down")
                        }
                        Button("Remove", role: .destructive) { edit { $0.toggleTab(tab) } }
                            .frame(minWidth: 44, minHeight: 44)
                            .disabled(tabs.count <= 1)
                            .accessibilityLabel("Remove \(tab.title) tab")
                    }.padding(.horizontal, 12).frame(minHeight: 48)
                }
                if !remainingTabs.isEmpty {
                    divider
                    VStack(alignment: .leading, spacing: 8) {
                        Text(tabs.count >= CarLayout.maxTabs ? "Remove a tab above to add another." : "Add tab")
                            .font(.caption).foregroundStyle(colors.muted)
                        LazyVGrid(columns: addColumns, alignment: .leading, spacing: 8) {
                            ForEach(remainingTabs, id: \.self) { tab in
                                Button(tab.title) { edit { $0.toggleTab(tab) } }
                                    .listeningSecondary()
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .disabled(tabs.count >= CarLayout.maxTabs)
                                    .accessibilityLabel("Add \(tab.title) tab")
                            }
                        }
                    }.padding(12)
                }
            }.phoneSurface(colors.surface, in: shape)

            Text("Browsing style").font(.headline).foregroundStyle(colors.accent)
            VStack(alignment: .leading, spacing: 0) {
                Toggle("Quick-tap grid for Pinned items", isOn: Binding(
                    get: { layout.gridBrowse },
                    set: { value in edit { $0.gridBrowse = value } }
                )).toggleStyle(.switch).tint(colors.action).frame(minHeight: 48).padding(.horizontal, 12)
                divider
                Toggle("Show album and playlist artwork", isOn: Binding(
                    get: { layout.showArtwork },
                    set: { value in edit { $0.showArtwork = value } }
                )).toggleStyle(.switch).tint(colors.action).frame(minHeight: 48).padding(.horizontal, 12)
                if downloads {
                    divider
                    Toggle("Downloaded music only in car", isOn: Binding(
                        get: { layout.offlineOnly },
                        set: { value in edit { $0.offlineOnly = value } }
                    )).toggleStyle(.switch).tint(colors.action).frame(minHeight: 48).padding(.horizontal, 12)
                    Text("Shows only offline downloads (and Play Queue if enabled) in CarPlay without switching your iPhone offline.")
                        .font(.caption).foregroundStyle(colors.muted).padding(.horizontal, 12).padding(.bottom, 10)
                }
            }.phoneSurface(colors.surface, in: shape)

            Text("Now Playing buttons (\(actions.count) of \(CarLayout.maxActions))")
                .font(.headline).foregroundStyle(colors.accent)
            VStack(alignment: .leading, spacing: 0) {
                if actions.isEmpty {
                    Text("No extra Now Playing buttons selected. Up Next stays available on Now Playing.")
                        .font(.caption).foregroundStyle(colors.muted).padding(12)
                }
                ForEach(Array(actions.enumerated()), id: \.element) { index, action in
                    if index > 0 { divider }
                    HStack(spacing: 8) {
                        Text("\(index + 1). \(action.title)")
                            .font(.body.weight(.medium))
                            .foregroundStyle(colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 0)
                        if index > 0 {
                            Button("Up") { edit { $0.moveAction(action, by: -1) } }
                                .frame(minWidth: 44, minHeight: 44)
                                .accessibilityLabel("Move \(action.title) up")
                        }
                        if index < actions.count - 1 {
                            Button("Down") { edit { $0.moveAction(action, by: 1) } }
                                .frame(minWidth: 44, minHeight: 44)
                                .accessibilityLabel("Move \(action.title) down")
                        }
                        Button("Remove", role: .destructive) { edit { $0.toggleAction(action) } }
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel("Remove \(action.title) button")
                    }.padding(.horizontal, 12).frame(minHeight: 48)
                }
                if !remainingActions.isEmpty {
                    divider
                    VStack(alignment: .leading, spacing: 8) {
                        Text(actions.count >= CarLayout.maxActions ? "Remove a button above to add another." : "Add button")
                            .font(.caption).foregroundStyle(colors.muted)
                        LazyVGrid(columns: addColumns, alignment: .leading, spacing: 8) {
                            ForEach(remainingActions, id: \.self) { action in
                                Button(action.title) { edit { $0.toggleAction(action) } }
                                    .listeningSecondary()
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .disabled(actions.count >= CarLayout.maxActions)
                                    .accessibilityLabel("Add \(action.title) button")
                            }
                        }
                    }.padding(12)
                }
            }.phoneSurface(colors.surface, in: shape)

            Button("Restore CarPlay defaults") { prefs.setCarLayout(CarLayout()) }
                .listeningSecondary()
        }.foregroundStyle(colors.text)
    }
}
#endif
