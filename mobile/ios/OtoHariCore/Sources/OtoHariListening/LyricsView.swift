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
    @State private var lines = [LyricRow]()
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

    private var timed: Bool { lines.contains { $0.start != nil } }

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
            requested = LyricTimeline(lines).browseIndex(at: player.lyricPosition)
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
        }
    }

    @MainActor private func read() async {
        message = nil
        reading = true
        let value: [LyricLine]?
        if retry > 0 && !session.offlineOnly {
            if let store = player.downloads { value = try? await store.refreshLyrics(track) }
            else { value = try? await session.lyrics(track, refresh: true) }
        } else if let saved = await player.downloads?.lyrics(track) { value = saved }
        else { value = try? await session.lyrics(track) }
        guard !Task.isCancelled else { return }
        reading = false
        guard let value else {
            message = lines.isEmpty ? .lyricsError : .lyricsRefreshError
            return
        }
        lines = value.lyricSheet()
        if lines.isEmpty { message = .noLyrics }
        active = nil
        word = nil
        follow = true
        #if os(tvOS)
        requested = nil
        #endif
        sheetRevision += 1
    }

    @MainActor private func followClock() async {
        let timeline = LyricTimeline(lines)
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
            .onChange(of: follow ? (active ?? 0) : nil) { index in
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
        let label = words(line, current: index == active, focused: highlighted)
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
            .buttonStyle(.plain)
            #if os(tvOS)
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

    private func words(_ line: LyricRow, current: Bool, focused: Bool) -> Text {
        if !current { return Text(line.text).foregroundColor(focused ? uiColors.canvas : uiColors.muted) }
        return highlightedWords(line, word, uiColors, focused: focused)
    }
}

func highlightedWords(_ line: LyricRow, _ word: Int?, _ uiColors: ListeningColors, focused: Bool = false) -> Text {
    let accent = focused ? uiColors.canvas : uiColors.accent
    let base = focused ? uiColors.canvas : uiColors.text
    if line.phrases.isEmpty { return Text(line.text).foregroundColor(accent) }
    guard let word, line.phrases.indices.contains(word) else { return Text(line.text).foregroundColor(base) }
    var result = AttributedString()
    for (index, phrase) in line.phrases.enumerated() {
        var part = AttributedString(phrase.text)
        part.foregroundColor = index == word ? accent : base
        if index == word { part.backgroundColor = accent.opacity(0.16) }
        result.append(part)
    }
    return Text(result)
}
#endif
