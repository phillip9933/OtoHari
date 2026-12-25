#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct YearActions {
    let settings: () -> Void
    let selectYear: (Int) -> Void
}

struct YearReview: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let model: HomeModel
    let initial: Int
    let expired: () -> Void
    let open: (Pin) -> Void
    var phone: YearActions? = nil
    let close: () -> Void
    @State private var years = [YearSummary]()
    @State private var selection: Int?
    @State private var other = 0
    @State private var choosing = false
    @State private var revision = 0
    @State private var review: ListeningYear?
    @State private var comparison: ListeningYear?
    @State private var failure: String?
    @State private var saving = false

    private var year: Int { selection ?? initial }
    private func back() {
        guard !saving else { return }
        if other != 0 { other = 0; comparison = nil }
        else if choosing { choosing = false }
        else if year != 0 { selection = 0; review = nil; phone?.selectYear(0) }
        else { close() }
        failure = nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            #if os(iOS)
            HStack(spacing: 4) {
                Button(action: back) {
                    AppGlyph(name: "arrow_left").frame(width: 22, height: 22)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(Text(language[.back])).disabled(saving)
                Text(year == 0 ? "Your Year" : String(year)).font(.title2.bold()).foregroundStyle(uiColors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                if let phone {
                    PageAction(label: language[.settings], icon: "menu", action: phone.settings)
                }
            }
            #else
            HStack {
                Button(year == 0 ? "Close" : "Back", action: back)
                Text(year == 0 ? "Your Year" : String(year)).bold().foregroundStyle(.tint)
                Spacer()
                if year != 0 && years.count > 1 && !choosing && other == 0 && review != nil {
                    Button("Compare years") { choosing = true }
                }
            }.disabled(saving)
            #endif
            if let failure {
                #if os(iOS)
                ScrollView {
                    VStack(spacing: 14) {
                        AppGlyph(name: "calendar_days").frame(width: 40, height: 40).foregroundStyle(uiColors.accent)
                        Text(failure).font(.headline).multilineTextAlignment(.center)
                        Button("Retry") { revision += 1 }.listeningSecondary()
                    }.frame(maxWidth: .infinity).padding(.top, 32)
                }
                #else
                Text(failure)
                Button("Retry") { revision += 1 }
                #endif
            } else if years.isEmpty {
                ProgressView()
            } else if year == 0 || choosing {
                if choosing { Text("Compare " + String(year) + " with").foregroundStyle(.tint) }
                else if !television { Text("Revisit your most played songs, artists and albums.").font(.subheadline).foregroundStyle(uiColors.muted) }
                ScrollView {
                    LazyVStack(spacing: television ? 24 : 10) {
                        ForEach(years.filter { $0.year != year }, id: \.year) { row in
                            Button {
                                if choosing { other = row.year; choosing = false }
                                else { selection = row.year; phone?.selectYear(row.year) }
                            } label: {
                                #if os(iOS)
                                ReviewYearRow(option: row, featured: !choosing && row.year == years.first?.year)
                                #else
                                HStack {
                                    Text(String(row.year)).font(.headline)
                                    Spacer()
                                    Text("\(row.plays) plays · \(row.label)")
                                }.frame(minHeight: 48)
                                #endif
                            }
                            #if os(iOS)
                            .buttonStyle(.plain)
                            #endif
                        }
                    }.padding(television ? 24 : 4)
                }
            } else if let review, review.summary.year == year {
                if other == 0 {
                    YearStory(session: session, player: player, model: model, original: review,
                              expired: expired, open: open, saving: $saving,
                              compare: years.count > 1 ? { choosing = true } : nil).id(year)
                } else if let comparison, comparison.summary.year == other {
                    YearComparison(a: review, b: comparison)
                } else { ProgressView() }
            } else { ProgressView() }
        }
        .font(television ? .caption : .body)
        .task(id: [year, other, revision]) {
            failure = nil
            do {
                if years.isEmpty {
                    let list = try await session.listeningYears()
                    try Task.checkCancellation()
                    guard let list, !list.isEmpty else {
                        failure = list == nil ? "Your Year needs DroppedNeedle 3.3 or newer." : "No listening years yet."
                        return
                    }
                    years = list
                }
                if year != 0 && review?.summary.year != year {
                    let result = try await session.listeningYear(year)
                    try Task.checkCancellation()
                    review = result
                }
                if other != 0 {
                    let result = try await session.listeningYear(other)
                    try Task.checkCancellation()
                    comparison = result
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failure = "Couldn’t load Your Year." } }
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }
}

#if os(iOS)
private struct ReviewYearRow: View {
    @Environment(\.listeningColors) private var colors
    let option: YearSummary
    let featured: Bool

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(String(option.year)).font(featured ? .system(size: 46, weight: .bold) : .title2.bold())
                    .foregroundStyle(featured ? colors.accent : colors.text)
                Text(option.plays.formatted() + (option.plays == 1 ? " play" : " plays") + " · " + option.label)
                    .font(.subheadline).foregroundStyle(featured ? colors.text : colors.muted)
            }
            Spacer()
            AppGlyph(name: "chevron_right").frame(width: 22, height: 22).foregroundStyle(colors.text)
        }
        .multilineTextAlignment(.leading)
        .padding(.horizontal, 18).padding(.vertical, featured ? 24 : 14)
        .background {
            if featured {
                LinearGradient(colors: [colors.accent.opacity(0.16), colors.surface],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
                GeometryReader { bounds in
                    let diameter = min(bounds.size.width, bounds.size.height) * 1.4
                    ZStack {
                        Circle().fill(colors.accent.opacity(0.07))
                        ForEach(0..<10, id: \.self) { index in
                            Circle().stroke(colors.accent.opacity(0.17), lineWidth: 1)
                                .scaleEffect(0.37 + CGFloat(index) * 0.067)
                        }
                        Circle().fill(colors.accent.opacity(0.28)).scaleEffect(0.26)
                    }.frame(width: diameter, height: diameter)
                        .position(x: bounds.size.width - 32, y: bounds.size.height / 2)
                }.accessibilityHidden(true)
            } else { colors.surface }
        }
        .clipShape(RoundedRectangle(cornerRadius: featured ? 22 : 14))
        .contentShape(Rectangle())
    }
}
#endif

private struct YearComparison: View {
    let a, b: ListeningYear
    @State private var expanded = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 28 : 16) {
                Text(String(a.summary.year) + " · " + String(b.summary.year) + " · Difference").bold()
                Text(a.summary.label + " · " + b.summary.label).foregroundStyle(.secondary)
                ForEach(a.compare(b), id: \.label) { row in
                    metric(row.label, row.first, row.second)
                }
                if !a.months.isEmpty && !b.months.isEmpty {
                    Button(expanded ? "Hide months" : "Plays by month") { expanded.toggle() }
                    if expanded {
                        ForEach(0..<min(a.months.count, b.months.count), id: \.self) { i in
                            let left = a.months[i], right = b.months[i]
                            metric(left.name + (left.partial || right.partial ? " · partial" : ""), left.plays, right.plays)
                        }
                    }
                }
            }.padding(television ? 26 : 4)
        }
    }

    private func metric(_ label: String, _ first: Int?, _ second: Int?) -> some View {
        let delta = first.flatMap { x in second.map { x - $0 } }
        return VStack(alignment: .leading) {
            Text(label).foregroundStyle(.secondary)
            HStack {
                Text(first.map { String($0) } ?? "—").frame(maxWidth: .infinity, alignment: .leading)
                Text(second.map { String($0) } ?? "—").frame(maxWidth: .infinity, alignment: .leading)
                Text(delta.map { ($0 > 0 ? "+" : "") + String($0) } ?? "—")
                    .foregroundStyle(.tint).frame(maxWidth: .infinity, alignment: .leading)
            }.monospacedDigit()
        }.recapFocus()
    }
}

private extension View {
    @ViewBuilder func recapFocus() -> some View {
        #if os(tvOS)
        self.modifier(YearFocus())
        #else
        self
        #endif
    }
}

#if os(tvOS)
private struct YearFocus: ViewModifier {
    @Environment(\.listeningColors) private var uiColors
    @FocusState private var focused: Bool
    func body(content: Content) -> some View {
        content.padding(8).overlay(RoundedRectangle(cornerRadius: 8).stroke(focused ? uiColors.accent : .clear, lineWidth: 3))
            .focusable().focused($focused)
    }
}
#endif

private enum Slide: String {
    case summary = "In rotation", songs = "Top songs", artists = "Top artists", albums = "Top albums",
         genres = "Genres", new = "Discoveries", months = "Plays by month", encore = "Encore"

    static func chapters(_ year: ListeningYear) -> [Slide] {
        guard year.summary.available else { return [.summary] }
        var result = [Slide.summary]
        if !year.topSongs.isEmpty { result.append(.songs) }
        if !year.topArtists.isEmpty { result.append(.artists) }
        if !year.albums.isEmpty { result.append(.albums) }
        if !year.genres.isEmpty || year.estimatedGenres && !year.tracks.isEmpty { result.append(.genres) }
        if year.newCount != nil || !year.discoveries.isEmpty { result.append(.new) }
        if !year.months.isEmpty { result.append(.months) }
        return result + [.encore]
    }
}

private struct YearStory: View {
    #if os(iOS)
    @Environment(\.verticalSizeClass) private var heightClass
    #endif
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let model: HomeModel
    let original: ListeningYear
    let expired: () -> Void
    let open: (Pin) -> Void
    @Binding var saving: Bool
    let compare: (() -> Void)?
    @State private var estimates: ListeningYear?
    @State private var index = 0
    @State private var auto = false
    @State private var notice: String?
    @State private var operation: Task<Void, Never>?
    @Environment(\.scenePhase) private var phase
    private var review: ListeningYear { estimates ?? original }
    private var slides: [Slide] { Slide.chapters(original) }
    private var slide: Slide { slides[index] }
    private func move(_ step: Int) {
        guard !saving else { return }
        auto = false
        let next = max(0, min(index + step, slides.count - 1))
        #if os(iOS)
        withAnimation { index = next }
        #else
        index = next
        #endif
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 26 : 12) {
            #if os(iOS)
            if heightClass != .compact { phoneControls(for: slide, at: index) }
            TabView(selection: $index) {
                ForEach(slides.indices, id: \.self) { page in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            if heightClass == .compact { phoneControls(for: slides[page], at: page) }
                            content(for: slides[page])
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(4)
                    }
                    .tag(page)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .disabled(saving)
            #else
            if slides.count > 1 {
                HStack {
                    if index > 0 { Button("Previous") { move(-1) } }
                    Text("\(index + 1)/\(slides.count)").foregroundStyle(.secondary)
                    if index + 1 < slides.count {
                        Button("Next") { move(1) }
                        Button(auto ? "Pause slides" : "Auto") { auto.toggle() }
                    } else { Button("Restart") { move(-index) } }
                }.disabled(saving)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 24 : 14) {
                    Text(slide.rawValue).font(.title2.bold()).foregroundStyle(.tint)
                    content(for: slide)
                }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 26 : 4)
            }.id(index)
            #endif
        }
        .task(id: auto && phase == .active ? index : -1) {
            guard auto, phase == .active else { return }
            guard index + 1 < slides.count else { auto = false; return }
            do { try await Task.sleep(nanoseconds: 8_000_000_000) } catch { return }
            if !Task.isCancelled && auto && index + 1 < slides.count {
                #if os(iOS)
                withAnimation { index += 1 }
                #else
                index += 1
                #endif
            }
        }
        .task {
            do {
                let result = try await session.yearEstimates(original)
                try Task.checkCancellation()
                estimates = result
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {}
        }.onDisappear { operation?.cancel() }
    }

    #if os(iOS)
    private func phoneControls(for pageSlide: Slide, at pageIndex: Int) -> some View {
        VStack(spacing: 8) {
            HStack {
                Text(pageSlide.rawValue).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 2)
                if let compare { Button("Compare years", action: compare).font(.subheadline.bold()).frame(minHeight: 44) }
            }
            if slides.count > 1 {
                HStack(spacing: 4) {
                    ForEach(slides.indices, id: \.self) { part in
                        Capsule().fill(part <= pageIndex ? uiColors.accent : uiColors.muted.opacity(0.22)).frame(height: 4)
                    }
                }.accessibilityHidden(true)
                HStack(spacing: 4) {
                    Text("\(pageIndex + 1) of \(slides.count)").font(.subheadline).foregroundStyle(uiColors.muted)
                    Spacer()
                    PageAction(label: "Previous", icon: "chevron_left") { move(-1) }
                        .disabled(pageIndex == 0).opacity(pageIndex == 0 ? 0.4 : 1)
                    if pageIndex + 1 < slides.count {
                        PageAction(label: auto ? "Pause slides" : "Auto", icon: auto ? "pause" : "play") { auto.toggle() }
                    } else {
                        PageAction(label: "Restart", icon: "refresh_cw") { move(-pageIndex) }
                    }
                    PageAction(label: "Next", icon: "chevron_right") { move(1) }
                        .disabled(pageIndex + 1 == slides.count).opacity(pageIndex + 1 == slides.count ? 0.4 : 1)
                }
            }
        }.disabled(saving)
    }

    private func recapPlay(_ track: Track) -> some View {
        Button { player.play(review.tracks, at: 0, session: session) } label: {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: track.albumId, side: 68).clipShape(RoundedRectangle(cornerRadius: 12))
                VStack(alignment: .leading, spacing: 3) {
                    Text("Play your recap").bold().foregroundStyle(uiColors.accent)
                    Text(track.title).lineLimit(1)
                    Text(track.artistName).foregroundStyle(uiColors.muted).lineLimit(1)
                }
                Spacer(minLength: 0)
                AppGlyph(name: "play_filled").frame(width: 26, height: 26).foregroundStyle(uiColors.accent)
            }.multilineTextAlignment(.leading).padding(12)
                .background(uiColors.surface, in: RoundedRectangle(cornerRadius: 18))
                .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func stat(_ title: String, _ value: Int) -> some View {
        VStack(alignment: .leading) {
            Text(value.formatted()).font(.title2.bold()).foregroundStyle(uiColors.accent)
            Text(title).font(.subheadline).foregroundStyle(uiColors.muted)
        }.frame(maxWidth: .infinity, alignment: .leading).padding(14)
            .background(uiColors.accent.opacity(0.08), in: RoundedRectangle(cornerRadius: 16))
    }
    #endif

    @ViewBuilder private func content(for pageSlide: Slide) -> some View {
        switch pageSlide {
        case .summary, .encore:
            if let first = review.tracks.first {
                #if os(iOS)
                recapPlay(first)
                #else
                HStack {
                    AlbumThumbnail(session: session, id: first.albumId, side: television ? 160 : 84)
                    VStack(alignment: .leading) {
                        Text(first.title).bold().lineLimit(2)
                        Text(first.artistName).lineLimit(1).foregroundStyle(.secondary)
                        Button("Play your recap") { player.play(review.tracks, at: 0, session: session) }
                    }
                }
                #endif
            }
            if pageSlide == .summary { totals } else { encore }
        case .months:
            ForEach(review.months, id: \.name) { month in
                VStack(alignment: .leading) {
                    Text(month.name + (month.partial ? " so far" : "") + " · \(month.plays) plays")
                    if let artist = month.artist { Text(artist).foregroundStyle(.secondary) }
                    ProgressView(value: Double(month.plays), total: Double(max(1, review.months.map(\.plays).max() ?? 1))).tint(uiColors.accent)
                }.recapFocus()
            }
        default:
            if pageSlide == .new {
                if let count = review.newCount { Text("\(count) new artists") }
                if let first = review.firstDiscovery { Text("First · " + first) }
            }
            if review.estimatedGenres && (pageSlide == .artists || pageSlide == .genres) {
                Text("Genre plays and minutes estimated from matching top songs.").foregroundStyle(.secondary)
            }
            let pageRows = rows(for: pageSlide)
            if pageSlide == .genres && pageRows.isEmpty { Text(estimates == nil ? "Checking library…" : "No matching genre tags.") }
            ForEach(pageRows.indices, id: \.self) { i in rankRow(pageRows[i], number: i + 1, slide: pageSlide) }
        }
    }

    private func rows(for pageSlide: Slide) -> [YearRank] {
        switch pageSlide {
        case .songs: return review.topSongs
        case .artists: return review.topArtists
        case .albums: return review.albums
        case .genres: return review.genres
        default: return review.discoveries
        }
    }

    @ViewBuilder private func rankRow(_ row: YearRank, number: Int, slide pageSlide: Slide) -> some View {
        let artist = row.pin?.kind == .artist ? row.pin : nil
        let label = HStack {
            Text(String(number)).monospacedDigit()
            if row.cover != nil || artist != nil {
                AlbumThumbnail(session: session, id: row.cover ?? "", artist: artist)
            }
            VStack(alignment: .leading) {
                Text(row.title).bold().lineLimit(2)
                if !row.artist.isEmpty { Text(row.artist).lineLimit(1) }
                Text("\(row.plays) plays" + (row.minutes.map { " · \($0) min" } ?? "") +
                     (pageSlide == .songs && row.track == nil ? " · Unavailable" : "")).font(.caption)
            }
            Spacer()
        }
        if let track = row.track {
            Button { auto = false; player.play([track], at: 0, session: session) } label: { label }
        } else if let pin = row.pin {
            Button { auto = false; open(pin) } label: { label }
        } else { label.recapFocus() }
    }

    @ViewBuilder private var totals: some View {
        #if os(iOS)
        HStack(spacing: 10) {
            stat("Song plays", review.summary.plays)
            if review.summary.available { stat("Artists", review.artists) }
        }
        if review.summary.available {
            HStack(spacing: 10) {
                stat("Listening days", review.days)
                if let minutes = review.minutes { stat("Estimated minutes", minutes) }
            }
        }
        Text(review.summary.label).font(.caption).foregroundStyle(uiColors.muted)
        #else
        Text("\(review.summary.plays) plays · \(review.summary.label)").font(.title.bold())
        #endif
        if !review.summary.available {
            Text("Keep listening to unlock a full recap.")
        } else {
            if television, let minutes = review.minutes { Text("\(minutes) estimated minutes") }
            if review.unknown > 0 { Text("\(review.unknown) plays without a length") }
            if television { Text("\(review.artists) artists · \(review.days) listening days").recapFocus() }
            if let n = review.songs { Text("\(n) songs") }
            if let first = review.firstSong { Text("First play · " + first).recapFocus() }
            if let n = review.streak { Text("Longest streak · \(n) days").recapFocus() }
            if let dates = review.streakDates { Text(dates) }
            if let day = review.busiestDay { Text("Busiest day · " + day).recapFocus() }
            if let month = review.busiestMonth { Text("Busiest month · " + month).recapFocus() }
            if review.imports { Text("Includes imported listens") }
            if let date = review.through { Text("Through " + date + " · " + review.zone).recapFocus() }
        }
    }

    @ViewBuilder private var encore: some View {
        Text("\(review.tracks.count) available top songs")
        if !review.tracks.isEmpty && model.canEdit {
            if saving { ProgressView() }
            else { Button("Save private playlist on DN", action: save) }
            if let notice { Text(notice) }
        }
        #if os(iOS)
        YearShare(review: review)
        #endif
    }

    private func save() {
        guard !saving else { return }
        saving = true
        notice = nil
        operation = Task { @MainActor in
            defer { saving = false }
            do {
                let pin = try await model.saveYear(session, review: review)
                try Task.checkCancellation()
                open(pin)
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is PlaylistChanged { notice = "Playlist changed. Check your DN playlists." }
            catch { if !Task.isCancelled { notice = "Couldn’t verify the save. Try again." } }
        }
    }
}

#if os(iOS)
private struct YearShare: View {
    let review: ListeningYear
    @State private var image: Image?
    var body: some View {
        Group {
            if let image {
                ShareLink(item: image, preview: SharePreview("Your Year", image: image)) { Text("Share recap image") }
            } else { Text("Preparing image…") }
        }.onAppear {
            if let bitmap = ImageRenderer(content: card).uiImage { image = Image(uiImage: bitmap) }
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("OTOHARI    /    YOUR YEAR").font(.system(size: 42, weight: .bold)).foregroundStyle(ListeningColors(ThemePreset.dark.resolve(dark: true)).accent)
            Text(String(review.summary.year)).font(.system(size: 205, weight: .bold))
            Text("\(review.summary.plays) plays" + (review.summary.partial ? " so far" : ""))
                .font(.system(size: 78, weight: .bold)).foregroundStyle(ListeningColors(ThemePreset.dark.resolve(dark: true)).accent)
            Text("\(review.artists) artists   ·   \(review.days) listening days").font(.system(size: 48))
            Spacer()
            ForEach(Array(review.topSongs.prefix(5).indices), id: \.self) { i in
                Text("0\(i + 1)    " + review.topSongs[i].title).font(.system(size: 50, weight: .bold))
                Text(review.topSongs[i].artist).font(.system(size: 40)).opacity(0.8)
            }
        }.lineLimit(1).foregroundStyle(.white).padding(80)
        .frame(width: 1080, height: 1440, alignment: .topLeading)
        .background(LinearGradient(colors: [Color(red: 0.18, green: 0.25, blue: 0.16), .black],
                                   startPoint: .topLeading, endPoint: .bottomTrailing))
    }
}
#endif
#endif
