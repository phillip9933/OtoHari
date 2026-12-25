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
    @Environment(\.appLanguage) private var language
    @State private var notice: InterfaceLabel?
    @State private var draft: ConcertPlan?
    @State private var saving: Task<Void, Never>?
    @State private var expanded: ConcertCity.Point?
    @State private var text = ""
    @State private var query = ""
    @State private var attempt = 0
    @State private var submitted = false
    @State private var reveal: ConcertCity.Point?
    #if os(tvOS)
    @FocusState private var cityFocus: ConcertCity.Point?
    #endif
    @State private var results: [CitySuggestion]?
    @State private var failed = false
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: language[.cancel], icon: "arrow_left", raised: false) { dismiss() }
                    .disabled(saving != nil)
                Text(language[.exploreConcertCities]).font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                if draft?.dirty == true && notice == nil {
                    Button(language[.smartServerSave], action: save).listeningPrimary().disabled(saving != nil)
                }
            }
            #else
            HStack {
                Button(language[.cancel]) { dismiss() }.disabled(saving != nil)
                Spacer()
                if draft?.dirty == true && notice == nil {
                    Button(language[.smartServerSave], action: save).disabled(saving != nil)
                }
            }
            Text(language[.exploreConcertCities]).font(.title2.bold()).foregroundStyle(.tint)
            #endif
            if let notice {
                Text(language[notice])
                if notice == .cityVerifyFailed {
                    #if os(iOS)
                    Button(language[.cityRetrySave], action: save).listeningPrimary()
                    #else
                    Button(language[.cityRetrySave], action: save)
                    #endif
                } else {
                    #if os(iOS)
                    Button(language[.cityReload]) { revision += 1 }.listeningSecondary()
                    #else
                    Button(language[.cityReload]) { revision += 1 }
                    #endif
                }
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
            reveal = nil
            clearSearch()
            do {
                let plan = try await session.concertCities()
                try Task.checkCancellation()
                draft = plan
                if plan == nil { notice = .cityManage }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { notice = .cityLoadFailed } }
        }
        .task(id: attempt) {
            let term = query
            guard !term.isEmpty else { return }
            do {
                if !submitted { try await Task.sleep(nanoseconds: 300_000_000) }
                try Task.checkCancellation()
                // A Search key press during this read should only dismiss the keyboard.
                submitted = true
                let matches = try await session.searchCities(term)
                try Task.checkCancellation()
                results = matches
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
        .onDisappear { saving?.cancel() }
        #if os(tvOS)
        .onExitCommand { if saving == nil { dismiss() } }
        #else
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(saving != nil)
        #endif
    }

    private func save() {
        guard saving == nil, let draft, draft.dirty, notice == nil || notice == .cityVerifyFailed else { return }
        notice = nil
        clearSearch()
        saving = Task { @MainActor in
            defer { saving = nil }
            do {
                try await session.saveConcertCities(draft)
                try Task.checkCancellation()
                saved()
                dismiss()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is AnswerChanged { notice = .cityConflict }
            catch { if !Task.isCancelled { notice = .cityVerifyFailed } }
        }
    }

    private func clearSearch(_ value: String = "") {
        text = value
        submitted = false
        query = television ? "" : (concertCityQuery(value) ?? "")
        results = nil
        failed = false
        attempt += 1
    }

    private var valid: Bool { concertCityQuery(text) != nil }

    private func search() {
        guard let term = concertCityQuery(text) else { return }
        focused = false
        guard query != term || failed || (!submitted && results == nil) else { return }
        submitted = true
        query = term
        results = nil
        failed = false
        attempt += 1
    }

    private func add(_ city: ConcertCity) {
        focused = false
        draft?.add(city)
        expanded = city.id
        clearSearch()
        reveal = city.id
    }

    private func picker(_ plan: ConcertPlan) -> some View {
        ScrollViewReader { scroll in
            cities(plan)
                .onChange(of: reveal) { target in
                    guard let target else { return }
                    scroll.scrollTo(target, anchor: .top)
                    #if os(iOS)
                    reveal = nil
                    #endif
                }
        }
    }

    private func cities(_ plan: ConcertPlan) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                Text(language[.cityHelp])
                    .font(television ? .body : .subheadline)
                    .foregroundStyle(.secondary)
                if plan.full {
                    Text(language[.cityFull]).foregroundStyle(.secondary)
                } else {
                    HStack(spacing: 10) {
                        #if os(iOS)
                        TextField(language[.cityFind], text: Binding(get: { text }, set: { clearSearch($0) }))
                            .focused($focused).submitLabel(.search).onSubmit(search)
                            .listeningInput()
                        Button(language[.search], action: search).listeningSecondary().disabled(!valid)
                        #else
                        TextField(language[.cityFind], text: Binding(get: { text }, set: { clearSearch($0) }))
                            .focused($focused).onSubmit(search)
                            .padding(12).background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                        Button(language[.search], action: search).disabled(!valid)
                        #endif
                    }
                    if !text.isEmpty && !valid { Text(language[.cityLength]).font(.caption).foregroundStyle(.secondary) }
                    if !query.isEmpty { matches(plan) }
                }
                Text(language[.cityCount].replacingOccurrences(of: "{count}", with: String(plan.items.count))).font(.headline)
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
                    .id(city.id)
                    #else
                    VStack(alignment: .leading, spacing: 20) {
                        Button(city.label + " · " + city.radius.formatted() + " km") {
                            expanded = expanded == city.id ? nil : city.id
                        }
                        .focused($cityFocus, equals: city.id)
                        if expanded == city.id { radius(city, plan) }
                    }
                    .id(city.id)
                    .task(id: reveal) {
                        guard reveal == city.id else { return }
                        cityFocus = city.id
                        reveal = nil
                    }
                    #endif
                }
                #if os(tvOS)
                if plan.dirty && plan.items.count > 4 {
                    Button(language[.smartServerSave], action: save)
                }
                #endif
            }.padding(television ? 24 : 4)
        }
    }

    @ViewBuilder private func matches(_ plan: ConcertPlan) -> some View {
        if failed { Text(language[.cityUnavailable]) }
        else if let results {
            if results.isEmpty { Text(language[.cityMissing]).foregroundStyle(.secondary) }
            ForEach(results, id: \.city.id) { match in
                #if os(iOS)
                HStack(spacing: 12) {
                    Text(match.label).font(.body.weight(.medium)).foregroundStyle(colors.text)
                    Spacer(minLength: 8)
                    if plan.contains(match.city) {
                        Text(language[.cityAdded]).font(.caption.weight(.semibold)).foregroundStyle(colors.muted)
                    } else {
                        Button(language[.boardInclude]) {
                            add(match.city)
                        }
                        .listeningSecondary()
                        .accessibilityLabel(language[.homeAddSection].replacingOccurrences(of: "{title}", with: match.label))
                    }
                }
                .padding(.horizontal, 14).padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                #else
                if plan.contains(match.city) { Text(match.label + " · " + language[.cityAdded]).foregroundStyle(.secondary) }
                else {
                    Button(language[.homeAddSection].replacingOccurrences(of: "{title}", with: match.label)) {
                        add(match.city)
                    }
                }
                #endif
            }
        } else { ProgressView() }
    }

    @ViewBuilder private func radius(_ city: ConcertCity, _ plan: ConcertPlan) -> some View {
        Text(language[.cityRadius].replacingOccurrences(of: "{city}", with: city.name)).font(television ? .body : .caption).foregroundStyle(.secondary)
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
                            .foregroundStyle(selected ? colors.onAction : colors.text)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .frame(minHeight: 40)
                            .phoneSurface(selected ? colors.action : colors.raised, in: Capsule())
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
            Label(language[.homeRemoveSection].replacingOccurrences(of: "{title}", with: city.name), systemImage: "trash")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)
        }
        #else
        Button(language[.homeRemoveSection].replacingOccurrences(of: "{title}", with: city.name), role: .destructive) {
            expanded = nil
            draft?.remove(city)
        }
        #endif
    }
}
#endif
