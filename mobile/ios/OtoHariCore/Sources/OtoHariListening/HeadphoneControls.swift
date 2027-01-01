#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct HeadphoneControls: View {
    let device: String
    let correction: HeadphoneEQ?
    let offline: Bool
    let apply: (HeadphoneEQ?) -> Bool
    @State private var showing = false
    @State private var removing = false

    var body: some View {
        Text("Headphone correction").font(.headline).foregroundStyle(.tint)
        if let correction {
            Text(correction.model + " · AutoEq")
            Button("Remove correction") { removing = true }
                .confirmationDialog("Remove headphone correction?", isPresented: $removing, titleVisibility: .visible) {
                    Button("Remove", role: .destructive) { _ = apply(nil) }
                } message: {
                    Text("Your previous parametric settings will be restored on " + device + ".")
                }
        }
        if offline {
            Text("Go online to browse AutoEq profiles.").font(.footnote).foregroundStyle(.secondary)
        } else {
            Text("Browse the AutoEq catalog on GitHub. Matching stays on this device. Selecting a model downloads its filters.")
                .font(.footnote).foregroundStyle(.secondary)
            Button(correction == nil ? "Find headphones" : "Change headphones") { showing = true }
                .listeningSecondary()
                .sheet(isPresented: $showing) {
                    HeadphonePicker(device: device) { value in
                        if apply(value) { showing = false }
                    }
                }
        }
    }
}

private struct HeadphonePicker: View {
    let device: String
    let use: (HeadphoneEQ) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    @State private var models: [HeadphoneModel] = []
    @State private var query = ""
    @State private var selected: HeadphoneModel?
    @State private var result: HeadphoneEQ?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    Text("For " + device).foregroundStyle(colors.muted)
                    if failed {
                        Text(selected == nil ? "Couldn’t load the catalog." : "Couldn’t load a compatible profile for this model.")
                        Button("Retry") { attempt += 1 }
                    } else if let selected {
                        if let result, result.model == selected.name {
                            Text(selected.name).font(.title3.bold())
                            Text("AutoEq · \(selected.source) · Preamp \(result.profile.preampDB, specifier: "%.1f") dB")
                            FilterCurve(response: result.profile.filterResponse)
                            Text("This replaces parametric EQ on this output only. Your music preset and 10-band EQ still apply. Check the model again if you change headphones on a wired adapter.")
                                .foregroundStyle(colors.muted)
                            Button { use(result) } label: {
                                Text("Use in profile").frame(maxWidth: .infinity)
                            }.listeningPrimary()
                        } else { ProgressView("Loading profile") }
                    } else if models.isEmpty {
                        ProgressView("Loading catalog")
                    } else {
                        matches
                    }
                }.padding()
            }
            .scrollDismissesKeyboard(.interactively)
            .foregroundStyle(colors.text).background(colors.canvas)
            .navigationTitle("Find headphones").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(selected == nil ? "Cancel" : "Back") {
                        if selected == nil { dismiss() }
                        else { selected = nil; failed = false; result = nil; attempt += 1 }
                    }
                }
            }
            .task(id: attempt) {
                failed = false
                do {
                    if models.isEmpty {
                        let index = try await HeadphoneModel.catalog()
                        try Task.checkCancellation()
                        if !HeadphoneModel.search(index, query: device).isEmpty { query = device }
                        models = index
                    } else if let selected {
                        let curve = try await selected.download()
                        try Task.checkCancellation()
                        result = curve
                    }
                } catch { if !Task.isCancelled { failed = true } }
            }
        }
    }

    @ViewBuilder private var matches: some View {
        TextField("Brand or model", text: $query)
            .textFieldStyle(.roundedBorder).autocorrectionDisabled()
            .onChange(of: query) { if $0.count > 128 { query = String($0.prefix(128)) } }
        let list = HeadphoneModel.search(models, query: query)
        if list.isEmpty {
            Text(query.count < 2 ? "Type at least two letters or numbers." : "No match. Try the model number on your headphones.")
                .foregroundStyle(colors.muted)
        } else if list.count == 30 {
            Text("Showing 30 matches. Type more to narrow the list.").foregroundStyle(colors.muted)
        }
        ForEach(list, id: \.name) { item in
            Button { selected = item; attempt += 1 } label: {
                HStack {
                    Label(item.name, systemImage: "headphones")
                    Spacer()
                    Image(systemName: "chevron.right")
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }
    }
}
#endif
