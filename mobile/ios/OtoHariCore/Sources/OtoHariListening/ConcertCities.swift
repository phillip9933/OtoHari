#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct ConcertCities: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let saved: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    @State private var revision = 0
    @State private var notice: String?
    @State private var draft: ConcertPlan?
    @State private var saving: Task<Void, Never>?
    @State private var expanded: ConcertCity.Point?
    @State private var text = ""
    @State private var query = ""
    @State private var attempt = 0
    @State private var results: [CitySuggestion]?
    @State private var failed = false
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false) { dismiss() }
                    .disabled(saving != nil)
                Text("Concert cities").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                if draft?.dirty == true && notice == nil {
                    Button("Save to DN", action: save).listeningPrimary().disabled(saving != nil)
                }
            }
            #else
            HStack {
                Button("Cancel") { dismiss() }.disabled(saving != nil)
                Spacer()
                if draft?.dirty == true && notice == nil {
                    Button("Save to DN", action: save).disabled(saving != nil)
                }
            }
            Text("Concert cities").font(.title2.bold()).foregroundStyle(.tint)
            #endif
            if let notice {
                Text(notice)
                #if os(iOS)
                Button("Reload") { revision += 1 }.listeningSecondary()
                #else
                Button("Reload") { revision += 1 }
                #endif
            } else if let draft, saving == nil {
                picker(draft)
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        .padding(television ? 44 : 18)
        #if os(iOS)
        .background(colors.canvas.ignoresSafeArea())
        #endif
        .task(id: revision) {
            draft = nil
            notice = nil
            expanded = nil
            clearSearch()
            do {
                let plan = try await session.concertCities()
                try Task.checkCancellation()
                draft = plan
                if plan == nil { notice = "Manage concert cities in DroppedNeedle on this server." }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { notice = "Couldn’t load concert cities." } }
        }
        .task(id: attempt) {
            guard !query.isEmpty else { return }
            do {
                let matches = try await session.searchCities(query)
                try Task.checkCancellation()
                results = matches
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
        .onDisappear { saving?.cancel() }
        #if os(tvOS)
        .onExitCommand { if saving == nil { dismiss() } }
        #else
        .interactiveDismissDisabled(saving != nil)
        #endif
    }

    private func save() {
        guard saving == nil, let draft, draft.dirty, notice == nil else { return }
        clearSearch()
        saving = Task { @MainActor in
            defer { saving = nil }
            do {
                try await session.saveConcertCities(draft)
                try Task.checkCancellation()
                saved()
                dismiss()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is AnswerChanged { notice = "Cities changed on another device. Reload to review them." }
            catch { if !Task.isCancelled { notice = "Couldn’t verify your changes. Reload to check your cities." } }
        }
    }

    private func clearSearch(_ value: String = "") {
        text = value
        query = ""
        results = nil
        failed = false
        attempt += 1
    }

    private var valid: Bool { (2...100).contains(text.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count) }

    private func search() {
        guard valid else { return }
        focused = false
        query = text.trimmingCharacters(in: .whitespacesAndNewlines)
        results = nil
        failed = false
        attempt += 1
    }

    private func picker(_ plan: ConcertPlan) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                Text("Find concerts near these cities on all devices using your DroppedNeedle account.")
                    .font(television ? .body : .subheadline)
                    .foregroundStyle(.secondary)
                if plan.full {
                    Text("50 cities selected. Remove a city to add another.").foregroundStyle(.secondary)
                } else {
                    HStack(spacing: 10) {
                        #if os(iOS)
                        TextField("Find a city", text: Binding(get: { text }, set: { clearSearch($0) }))
                            .focused($focused).onSubmit(search)
                            .listeningInput()
                        Button("Search", action: search).listeningPrimary().disabled(!valid)
                        #else
                        TextField("Find a city", text: Binding(get: { text }, set: { clearSearch($0) }))
                            .focused($focused).onSubmit(search)
                            .padding(12).background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                        Button("Search", action: search).disabled(!valid)
                        #endif
                    }
                    if !text.isEmpty && !valid { Text("Enter 2–100 characters.").font(.caption).foregroundStyle(.secondary) }
                    if !query.isEmpty { matches(plan) }
                }
                Text("Cities · " + String(plan.items.count) + " of 50").font(.headline)
                    .foregroundStyle(television ? AnyShapeStyle(.primary) : AnyShapeStyle(colors.accent))
                ForEach(plan.items) { city in
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 12) {
                        Button {
                            expanded = expanded == city.id ? nil : city.id
                        } label: {
                            HStack(spacing: 10) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(city.label).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                                    Text(city.radius.formatted() + " km").font(.caption).foregroundStyle(colors.muted)
                                }
                                Spacer()
                                AppGlyph(name: expanded == city.id ? "chevron_up" : "chevron_down")
                                    .frame(width: 16, height: 16).foregroundStyle(colors.muted)
                            }
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(city.label + " · " + city.radius.formatted() + " km")
                        if expanded == city.id { radius(city, plan) }
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    Button(city.label + " · " + city.radius.formatted() + " km") {
                        expanded = expanded == city.id ? nil : city.id
                    }
                    if expanded == city.id { radius(city, plan) }
                    #endif
                }
                if plan.dirty && plan.items.count > 4 {
                    #if os(iOS)
                    Button("Save to DN", action: save).listeningPrimary()
                    #else
                    Button("Save to DN", action: save)
                    #endif
                }
            }.padding(television ? 24 : 4)
        }
    }

    @ViewBuilder private func matches(_ plan: ConcertPlan) -> some View {
        if failed { Text("City search unavailable. Try again.") }
        else if let results {
            if results.isEmpty { Text("No cities found.").foregroundStyle(.secondary) }
            ForEach(results, id: \.city.id) { match in
                #if os(iOS)
                HStack(spacing: 12) {
                    Text(match.label).font(.body.weight(.medium)).foregroundStyle(colors.text)
                    Spacer(minLength: 8)
                    if plan.contains(match.city) {
                        Text("Added").font(.caption.weight(.semibold)).foregroundStyle(colors.muted)
                    } else {
                        Button("Add") {
                            draft?.add(match.city)
                            expanded = match.city.id
                            clearSearch()
                        }
                        .listeningSecondary()
                        .accessibilityLabel("Add " + match.label)
                    }
                }
                .padding(.horizontal, 14).padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                #else
                if plan.contains(match.city) { Text(match.label + " · Added").foregroundStyle(.secondary) }
                else {
                    Button("Add " + match.label) {
                        draft?.add(match.city)
                        expanded = match.city.id
                        clearSearch()
                    }
                }
                #endif
            }
        } else { ProgressView() }
    }

    @ViewBuilder private func radius(_ city: ConcertCity, _ plan: ConcertPlan) -> some View {
        Text("Concert radius for " + city.name).font(television ? .body : .caption).foregroundStyle(.secondary)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 28 : 8) {
                ForEach(plan.radii(city), id: \.self) { km in
                    #if os(iOS)
                    let selected = km == city.radius
                    Button {
                        draft?.resize(city, km: km)
                    } label: {
                        Text(km.formatted() + " km")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(selected ? colors.onAccent : colors.text)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .frame(minHeight: 40)
                            .phoneSurface(selected ? colors.accent : colors.raised, in: Capsule())
                            .overlay(Capsule().stroke(selected ? Color.clear : colors.line))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    #else
                    Button((km == city.radius ? "✓ " : "") + km.formatted() + " km") {
                        draft?.resize(city, km: km)
                    }.accessibilityAddTraits(km == city.radius ? .isSelected : [])
                    #endif
                }
            }.padding(television ? 24 : 2)
        }
        #if os(iOS)
        Button(role: .destructive) {
            expanded = nil
            draft?.remove(city)
        } label: {
            Label("Remove " + city.name, systemImage: "trash")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)
        }
        #else
        Button("Remove " + city.name, role: .destructive) {
            expanded = nil
            draft?.remove(city)
        }
        #endif
    }
}
#endif
