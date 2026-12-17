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
            HStack {
                Button("Cancel") { dismiss() }.disabled(saving != nil)
                Spacer()
                if draft?.dirty == true && notice == nil {
                    Button("Save to DN", action: save).disabled(saving != nil)
                }
            }
            Text("Concert cities").font(.title2.bold()).foregroundStyle(.tint)
            if let notice {
                Text(notice)
                Button("Reload") { revision += 1 }
            } else if let draft, saving == nil {
                picker(draft)
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        .padding(television ? 44 : 18)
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
            LazyVStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text("Find concerts near these cities on all devices using your DroppedNeedle account.").foregroundStyle(.secondary)
                if plan.full {
                    Text("50 cities selected. Remove a city to add another.")
                } else {
                    HStack {
                        TextField("Find a city", text: Binding(get: { text }, set: { clearSearch($0) }))
                            .focused($focused).onSubmit(search)
                            .padding(12).background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                        Button("Search", action: search).disabled(!valid)
                    }
                    if !text.isEmpty && !valid { Text("Enter 2–100 characters.").foregroundStyle(.secondary) }
                    if !query.isEmpty { matches(plan) }
                }
                Text("Cities · " + String(plan.items.count) + " of 50").font(.headline)
                ForEach(plan.items) { city in
                    Button(city.label + " · " + city.radius.formatted() + " km") {
                        expanded = expanded == city.id ? nil : city.id
                    }
                    if expanded == city.id { radius(city, plan) }
                }
                if plan.dirty && plan.items.count > 4 { Button("Save to DN", action: save) }
            }.padding(television ? 24 : 4)
        }
    }

    @ViewBuilder private func matches(_ plan: ConcertPlan) -> some View {
        if failed { Text("City search unavailable. Try again.") }
        else if let results {
            if results.isEmpty { Text("No cities found.") }
            ForEach(results, id: \.city.id) { match in
                if plan.contains(match.city) { Text(match.label + " · Added").foregroundStyle(.secondary) }
                else {
                    Button("Add " + match.label) {
                        draft?.add(match.city)
                        expanded = match.city.id
                        clearSearch()
                    }
                }
            }
        } else { ProgressView() }
    }

    @ViewBuilder private func radius(_ city: ConcertCity, _ plan: ConcertPlan) -> some View {
        Text("Concert radius for " + city.name).foregroundStyle(.secondary)
        ScrollView(.horizontal) {
            HStack(spacing: television ? 28 : 10) {
                ForEach(plan.radii(city), id: \.self) { km in
                    Button((km == city.radius ? "✓ " : "") + km.formatted() + " km") {
                        draft?.resize(city, km: km)
                    }.accessibilityAddTraits(km == city.radius ? .isSelected : [])
                }
            }.padding(television ? 24 : 4)
        }
        Button("Remove " + city.name, role: .destructive) {
            expanded = nil
            draft?.remove(city)
        }
    }
}
#endif
