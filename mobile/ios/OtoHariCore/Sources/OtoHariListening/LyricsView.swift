#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct LyricsView: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let track: Track
    @ObservedObject var player: LibraryPlayer
    var expand: (() -> Void)? = nil
    let close: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduced
    private var inline: Bool { expand != nil }
    @State private var timeline = LyricTimeline([])
    private var lines: [LyricRow] { timeline.rows }
    @State private var message: InterfaceLabel?
    @State private var retry = 0
    @State private var reading = true
    @State private var sheetRevision = 0
    @State private var follow = true
    @State private var active: Int?
    @State private var word: Int?
    @State private var art: UIImage?

    #if os(tvOS)
    private enum Target: Hashable { case screen, line(Int) }
    @FocusState private var focused: Target?
    @State private var requested: Int?
    #endif

    private var timed: Bool { timeline.timed }

    #if os(iOS)
    private var syncLabel: some View {
        Text(language[timeline.syncLabel])
            .font(.caption.weight(.semibold))
            .foregroundStyle(uiColors.accent)
            .lineLimit(2)
    }
    #endif

    private func resumeFollowing() {
        follow = true
        #if os(tvOS)
        requested = nil
        focused = .screen
        #endif
    }

    private var resume: some View {
        Button(language[.resumeLyrics], action: resumeFollowing)
            .font(.subheadline.weight(.semibold))
            #if os(iOS)
            .listeningSecondary()
            .foregroundStyle(uiColors.accent)
            .frame(minHeight: 44)
            #endif
    }

    var body: some View {
        VStack(spacing: inline ? 6 : (television ? 24 : 12)) {
            toolbar
            if !inline { header }
            if lines.isEmpty {
                Spacer()
                if let message {
                    Text(language[message])
                    Button(language[.retry]) { retry += 1 }
                } else { ProgressView(language[.loadingLyrics]) }
                Spacer()
            } else {
                if let message { Text(language[message]).font(.caption).foregroundStyle(.secondary) }
                lyrics
            }
        }
        .font(.body)
        #if os(tvOS)
        // Let the focus engine handle arrows normally. When focus enters the
        // list from the toolbar, anchor it to the current line just once.
        .onAppear { if !inline { focused = .screen } }
        .onChange(of: focused) { target in
            guard timed, follow, case .line = target else { return }
            requested = timeline.browseIndex(at: player.lyricPosition)
            follow = false
        }
        .onExitCommand {
            if timed && !follow { resumeFollowing() } else { close() }
        }
        #endif
        .task(id: track.artworkKey) {
            art = nil
            guard television, !inline, let data = await player.currentArtwork(track.artworkKey), !Task.isCancelled else { return }
            guard let image = await AlbumThumbnail.decode(data, limit: 1024), !Task.isCancelled else { return }
            art = UIImage(cgImage: image)
        }
        .onDisappear { art = nil }
        .onChange(of: player.occurrence) { _ in
            if timed && !follow { resumeFollowing() }
        }
        .task(id: retry) { await read() }
        .task(id: sheetRevision) { await followClock() }
    }

    private var toolbar: some View {
        HStack(spacing: television ? 22 : 8) {
            #if os(tvOS)
            Button(language[inline ? .fullScreen : .exitFullScreen], action: expand ?? close)
                .focused($focused, equals: .screen)
            if timed && !follow { resume }
            Spacer(minLength: 0)
            #else
            if let expand {
                if timed && !follow { resume }
                Spacer(minLength: 0)
                if follow && !lines.isEmpty { syncLabel }
                Button(action: expand) {
                    Image(systemName: "arrow.up.left.and.arrow.down.right").frame(width: 44, height: 44)
                        .phoneSurface(uiColors.phoneRaised, in: Circle(), role: .control)
                }.accessibilityLabel(Text(language[.fullScreen]))
            } else {
                Button(action: close) {
                    HStack(spacing: 6) {
                        AppGlyph(name: "chevron_down").frame(width: 20, height: 20)
                        Text(language[.exitFullScreen]).multilineTextAlignment(.leading)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }.foregroundStyle(uiColors.text)
                Spacer(minLength: 0)
            }
            #endif
            if !inline {
                if !lines.isEmpty && !session.offlineOnly { refreshButton }
                playbackButton
            }
        }.font(television ? .caption : .subheadline)
        .padding(television ? 12 : 0)
    }

    private var playbackButton: some View {
        let title: InterfaceLabel = player.failed ? .retry : player.playing ? .pause : .play
        return Button(action: player.toggle) {
            AppGlyph(name: player.failed ? "refresh_cw" : player.playing ? "pause_filled" : "play_filled")
                .frame(width: television ? 34 : 24, height: television ? 34 : 24)
                #if os(iOS)
                .foregroundStyle(uiColors.onAction)
                .frame(width: 50, height: 50)
                .background(uiColors.action, in: Circle())
                #endif
        }.accessibilityLabel(Text(language[title]))
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }

    private var refreshButton: some View {
        let label = language[reading ? .loadingLyrics : .refreshLyrics]
        return Button {
            guard !reading else { return }
            reading = true
            retry += 1
        } label: {
            #if os(tvOS)
            Text(label)
            #else
            AppGlyph(name: "refresh_cw").frame(width: 20, height: 20)
                .foregroundStyle(uiColors.text).frame(width: 44, height: 44)
                .phoneSurface(uiColors.phoneRaised, in: Circle(), role: .control)
            #endif
        }.accessibilityLabel(Text(label))
    }

    private var header: some View {
        HStack {
            if television, let art {
                Image(uiImage: art).resizable().scaledToFill().frame(width: 96, height: 96)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            }
            VStack(alignment: .leading) {
                Text(track.title).font(.title2.bold()).foregroundStyle(.tint).lineLimit(1)
                Text(track.artistName).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 4)
            if timed && !follow {
                if television {
                    if player.canSeek { Text(language[.seekLyric]).font(.caption).foregroundStyle(.secondary) }
                } else { resume.layoutPriority(1) }
            }
            #if os(iOS)
            if follow && !lines.isEmpty { syncLabel.layoutPriority(1) }
            #endif
        }
    }

    @MainActor private func read() async {
        message = nil
        reading = true
        let value: [LyricLine]?
        var downloaded = false
        if retry > 0 && !session.offlineOnly {
            if let store = player.downloads { value = try? await store.refreshLyrics(track) }
            else { value = try? await session.lyrics(track, refresh: true) }
        } else if let saved = await player.downloads?.lyrics(track) {
            value = saved
            downloaded = true
        }
        else { value = try? await session.lyrics(track) }
        guard !Task.isCancelled else { return }
        reading = false
        guard let value else {
            message = lines.isEmpty ? .lyricsError : .lyricsRefreshError
            return
        }
        timeline = LyricTimeline(value.lyricSheet())
        if lines.isEmpty { message = .noLyrics }
        active = nil
        word = nil
        follow = true
        #if os(tvOS)
        requested = nil
        #endif
        sheetRevision += 1
        if downloaded, !lines.isEmpty, lines.allSatisfy({ $0.phrases.isEmpty }),
           let updated = await player.downloads?.upgradeLyrics(track, previous: value), !Task.isCancelled {
            timeline = LyricTimeline(updated.lyricSheet())
            sheetRevision += 1
        }
    }

    @MainActor private func followClock() async {
        guard timeline.timed else { return }
        while !Task.isCancelled {
            let frame = timeline.frame(at: player.lyricPosition, rate: player.lyricSpeed)
            if active != frame.current { active = frame.current }
            if word != frame.word { word = frame.word }
            do { try await Task.sleep(for: .milliseconds(frame.waitMs)) } catch { return }
        }
    }

    private var lyrics: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: inline ? 6 : (television ? 28 : 14)) {
                    ForEach(lines.indices, id: \.self) { index in
                        row(index).id(index)
                    }
                }.padding(television ? 30 : 4)
            }
            #if os(iOS)
            .simultaneousGesture(DragGesture(minimumDistance: 10).onChanged { drag in
                if follow && timed && abs(drag.translation.height) > abs(drag.translation.width) { follow = false }
            })
            #endif
            #if os(tvOS)
            .task(id: requested) {
                guard let index = requested else { return }
                proxy.scrollTo(index, anchor: .center)
                await Task.yield()
                guard !Task.isCancelled, requested == index, !follow else { return }
                focused = .line(index)
                requested = nil
            }
            #endif
            .onAppear { if follow, let active { proxy.scrollTo(active, anchor: .center) } }
            .onChange(of: follow ? (active ?? timeline.at(player.lyricPosition).current ?? 0) : nil) { index in
                guard let index else { return }
                if reduced { proxy.scrollTo(index, anchor: .center) }
                else { withAnimation { proxy.scrollTo(index, anchor: .center) } }
            }
        }
    }

    @ViewBuilder private func row(_ index: Int) -> some View {
        let line = lines[index]
        #if os(tvOS)
        let highlighted = focused == .line(index)
        #else
        let highlighted = false
        #endif
        let tint = highlighted ? uiColors.accent : index == active ? uiColors.accent.opacity(0.10) : Color.clear
        let label = lineContent(line, current: index == active, focused: highlighted)
            .font(inline ? .body : (television ? .title2 : .title3))
            .multilineTextAlignment(.leading)
            .padding(.horizontal, 12).padding(.vertical, 9)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .background(tint, in: RoundedRectangle(cornerRadius: 10))
            .contentShape(Rectangle())
        if line.seekTarget(duration: player.duration) != nil && player.canSeek {
            Button { [occurrence = player.occurrence] in
                guard player.occurrence == occurrence, player.current?.id == track.id, player.canSeek,
                      let start = line.seekTarget(duration: player.duration) else { return }
                player.seek(to: start)
                resumeFollowing()
            } label: { label }
            #if os(iOS)
            .buttonStyle(LyricTapStyle())
            #else
            .buttonStyle(.plain)
            .focused($focused, equals: .line(index))
            #endif
        } else {
            label
                #if os(tvOS)
                .focusable()
                .focused($focused, equals: .line(index))
                #endif
        }
    }

    @ViewBuilder
    private func lineContent(_ line: LyricRow, current: Bool, focused: Bool) -> some View {
        if !current {
            Text(line.text).foregroundColor(focused ? uiColors.canvas : uiColors.muted)
        } else if line.phrases.isEmpty {
            Text(line.text).foregroundColor(focused ? uiColors.canvas : uiColors.accent)
        } else {
            TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: reduced || player.lyricSpeed <= 0)) { _ in
                KaraokeLineView(
                    line: line,
                    position: player.lyricPosition,
                    fallbackWord: word,
                    uiColors: uiColors,
                    focused: focused,
                    reduced: reduced
                )
            }
        }
    }
}

#if os(iOS)
// A plain button can still activate when a press becomes a scroll.
// Let the tap recognizer reject movement and keep VoiceOver activation.
private struct LyricTapStyle: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .onTapGesture { configuration.trigger() }
            .accessibilityAction { configuration.trigger() }
    }
}
#endif

enum KaraokeWordPhase: Equatable {
    case past
    case current(progress: Double)
    case upcoming
}

struct KaraokeLineState: Equatable {
    let phases: [KaraokeWordPhase]
    let activeWord: Int?
    let completed: Bool
}

func karaokeWordProgress(phrase: LyricPhrase, at position: Double) -> Double {
    guard let start = phrase.start, position.isFinite else { return 1 }
    if let end = phrase.end, end > start {
        return min(max((position - start) / (end - start), 0), 1)
    }
    // Last phrase on the final line may have no explicit end timestamp.
    return min(max((position - start) / 0.45, 0), 1)
}

func karaokeLineState(for line: LyricRow, at position: Double, fallbackWord: Int?) -> KaraokeLineState {
    guard !line.phrases.isEmpty else {
        return KaraokeLineState(phases: [], activeWord: nil, completed: false)
    }
    let resolvedWord = line.phrases.firstIndex(where: { $0.active(at: position) })
        ?? fallbackWord.flatMap { line.phrases.indices.contains($0) ? $0 : nil }
    if let liveWord = resolvedWord {
        let phases = line.phrases.enumerated().map { index, phrase -> KaraokeWordPhase in
            if index < liveWord { return .past }
            if index > liveWord { return .upcoming }
            return .current(progress: karaokeWordProgress(phrase: phrase, at: position))
        }
        return KaraokeLineState(phases: phases, activeWord: liveWord, completed: false)
    }
    let hasTimedPhrase = line.phrases.contains { $0.start != nil || $0.end != nil }
    let anyEnded = line.phrases.contains { phrase in
        if let end = phrase.end { return position >= end }
        return false
    }
    let allTimedEnded = hasTimedPhrase && line.phrases.allSatisfy { phrase in
        if let end = phrase.end { return position >= end }
        if let start = phrase.start { return position >= start }
        return anyEnded
    }
    let phases: [KaraokeWordPhase] = line.phrases.map { phrase in
        if allTimedEnded { return .past }
        if let end = phrase.end, position >= end { return .past }
        return .upcoming
    }
    return KaraokeLineState(phases: phases, activeWord: nil, completed: allTimedEnded)
}

private struct KaraokeToken: Identifiable {
    let id: Int
    let leading: String
    let core: String
    let trailing: String
    let phase: KaraokeWordPhase
}

private func splitKaraokeTokens(_ phrases: [LyricPhrase], phases: [KaraokeWordPhase]) -> [KaraokeToken] {
    var tokens = [KaraokeToken]()
    var nextID = 0
    for (index, phrase) in phrases.enumerated() {
        let phase = phases.indices.contains(index) ? phases[index] : .upcoming
        let text = phrase.text
        if text.isEmpty { continue }
        var cursor = text.startIndex
        while cursor < text.endIndex {
            let leadStart = cursor
            while cursor < text.endIndex && text[cursor].isWhitespace {
                cursor = text.index(after: cursor)
            }
            let coreStart = cursor
            while cursor < text.endIndex && !text[cursor].isWhitespace {
                cursor = text.index(after: cursor)
            }
            let trailStart = cursor
            while cursor < text.endIndex && text[cursor].isWhitespace {
                cursor = text.index(after: cursor)
            }
            tokens.append(KaraokeToken(
                id: nextID,
                leading: String(text[leadStart..<coreStart]),
                core: String(text[coreStart..<trailStart]),
                trailing: String(text[trailStart..<cursor]),
                phase: phase
            ))
            nextID += 1
        }
    }
    return tokens
}

private struct KaraokeFlowLayout: Layout {
    var isRTL: Bool = false
    var lineSpacing: CGFloat = 2

    private struct RowItem {
        let subview: LayoutSubview
        let size: CGSize
    }

    private struct LayoutRow {
        var items: [RowItem] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(proposal: proposal, subviews: subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let layout = arrange(proposal: ProposedViewSize(width: bounds.width, height: bounds.height), subviews: subviews)
        var y = bounds.minY
        for row in layout.rows {
            if isRTL {
                var x = bounds.maxX
                for item in row.items {
                    x -= item.size.width
                    let itemY = y + (row.height - item.size.height) / 2
                    item.subview.place(
                        at: CGPoint(x: x, y: itemY),
                        anchor: .topLeading,
                        proposal: ProposedViewSize(item.size)
                    )
                }
            } else {
                var x = bounds.minX
                for item in row.items {
                    let itemY = y + (row.height - item.size.height) / 2
                    item.subview.place(
                        at: CGPoint(x: x, y: itemY),
                        anchor: .topLeading,
                        proposal: ProposedViewSize(item.size)
                    )
                    x += item.size.width
                }
            }
            y += row.height + lineSpacing
        }
    }

    private func arrange(proposal: ProposedViewSize, subviews: Subviews) -> (rows: [LayoutRow], size: CGSize) {
        let maxWidth = proposal.width ?? .infinity
        let itemProposal = ProposedViewSize(width: maxWidth.isFinite ? maxWidth : nil, height: nil)
        var rows = [LayoutRow]()
        var current = LayoutRow()

        for subview in subviews {
            let size = subview.sizeThatFits(itemProposal)
            if !current.items.isEmpty && maxWidth.isFinite && current.width + size.width > maxWidth + 0.5 {
                rows.append(current)
                current = LayoutRow()
            }
            current.items.append(RowItem(subview: subview, size: size))
            current.width += size.width
            current.height = max(current.height, size.height)
        }
        if !current.items.isEmpty {
            rows.append(current)
        }

        let totalWidth = rows.map(\.width).max() ?? 0
        let totalHeight = rows.reduce(CGFloat(0)) { $0 + $1.height }
            + lineSpacing * CGFloat(max(0, rows.count - 1))
        return (rows, CGSize(width: totalWidth, height: totalHeight))
    }
}

private struct KaraokeLineView: View {
    @Environment(\.layoutDirection) private var layoutDirection
    let line: LyricRow
    let position: Double
    let fallbackWord: Int?
    let uiColors: ListeningColors
    let focused: Bool
    let reduced: Bool

    var body: some View {
        let state = karaokeLineState(for: line, at: position, fallbackWord: fallbackWord)
        let tokens = splitKaraokeTokens(line.phrases, phases: state.phases)
        let isRTL = layoutDirection == .rightToLeft
        KaraokeFlowLayout(isRTL: isRTL, lineSpacing: 2) {
            ForEach(tokens) { token in
                KaraokeTokenView(
                    token: token,
                    uiColors: uiColors,
                    focused: focused,
                    reduced: reduced,
                    isRTL: isRTL
                )
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(line.text))
    }
}

private struct KaraokeTokenView: View {
    let token: KaraokeToken
    let uiColors: ListeningColors
    let focused: Bool
    let reduced: Bool
    let isRTL: Bool

    var body: some View {
        let accent = focused ? uiColors.canvas : uiColors.accent
        let upcoming = focused ? uiColors.canvas.opacity(0.62) : uiColors.muted.opacity(0.85)
        switch token.phase {
        case .past:
            Text(token.leading + token.core + token.trailing)
                .foregroundColor(accent)
                .shadow(color: reduced || focused ? .clear : accent.opacity(0.28), radius: 3, x: 0, y: 0)
        case .upcoming:
            Text(token.leading + token.core + token.trailing)
                .foregroundColor(upcoming)
        case .current(let progress):
            let clamped = min(max(progress, 0), 1)
            let attack = min(1.0, clamped / 0.22)
            let release = min(1.0, (1.0 - clamped) / 0.18)
            let envelope = sin(attack * .pi / 2) * sin(release * .pi / 2)
            let scale: CGFloat = reduced ? 1.0 : 1.0 + 0.055 * envelope
            HStack(spacing: 0) {
                if !token.leading.isEmpty {
                    Text(token.leading).foregroundColor(upcoming)
                }
                if !token.core.isEmpty {
                    ZStack {
                        Text(token.core)
                            .foregroundColor(upcoming)
                        Text(token.core)
                            .foregroundColor(accent)
                            .mask {
                                if reduced {
                                    Rectangle()
                                } else {
                                    GeometryReader { geo in
                                        let fill = max(0.08, clamped)
                                        let feather = min(1.0, fill + 0.10)
                                        LinearGradient(
                                            stops: [
                                                .init(color: .white, location: 0),
                                                .init(color: .white, location: fill),
                                                .init(color: .clear, location: feather)
                                            ],
                                            startPoint: isRTL ? .trailing : .leading,
                                            endPoint: isRTL ? .leading : .trailing
                                        )
                                        .frame(width: geo.size.width, height: geo.size.height)
                                    }
                                }
                            }
                    }
                    .padding(.horizontal, 3)
                    .padding(.vertical, 1)
                    .background {
                        if !focused {
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .fill(accent.opacity(reduced ? 0.14 : 0.16 * envelope + 0.04))
                        }
                    }
                    .padding(.horizontal, -3)
                    .padding(.vertical, -1)
                    .shadow(color: reduced || focused ? .clear : accent.opacity(0.42 * envelope), radius: 6, x: 0, y: 0)
                    .scaleEffect(scale)
                }
                if !token.trailing.isEmpty {
                    Text(token.trailing).foregroundColor(upcoming)
                }
            }
        }
    }
}

func highlightedWords(_ line: LyricRow, _ word: Int?, _ uiColors: ListeningColors, focused: Bool = false) -> Text {
    let accent = focused ? uiColors.canvas : uiColors.accent
    let upcoming = focused ? uiColors.canvas.opacity(0.62) : uiColors.muted.opacity(0.85)
    if line.phrases.isEmpty { return Text(line.text).foregroundColor(accent) }
    guard let word, line.phrases.indices.contains(word) else { return Text(line.text).foregroundColor(upcoming) }
    var result = AttributedString()
    for (index, phrase) in line.phrases.enumerated() {
        var part = AttributedString(phrase.text)
        if index < word {
            part.foregroundColor = accent
        } else if index == word {
            part.foregroundColor = accent
            part.backgroundColor = accent.opacity(0.16)
        } else {
            part.foregroundColor = upcoming
        }
        result.append(part)
    }
    return Text(result)
}
#endif
