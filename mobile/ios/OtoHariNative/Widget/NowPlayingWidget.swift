import SwiftUI
import AppIntents
import UIKit
import WidgetKit
#if os(iOS) && canImport(ActivityKit)
import ActivityKit
#endif

private struct Entry: TimelineEntry {
    let date: Date
    let record: PlayerWidgetSnapshot?
}
private struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> Entry {
        Entry(date: Date(), record: PlayerWidgetSnapshot(scope: "", occurrence: "", access: UUID(),
              title: String(localized: "Track Title"), artist: String(localized: "Artist Name"),
              playing: false, canNext: true, artwork: nil))
    }
    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : Entry(date: Date(), record: PlayerWidgetSnapshot.read()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        completion(Timeline(entries: [Entry(date: Date(), record: PlayerWidgetSnapshot.read())], policy: .never))
    }
}
private struct PlayerTile: View {
    @Environment(\.widgetFamily) private var family
    let entry: Entry
    private let accent = Color(red: 200/255, green: 251/255, blue: 108/255)
    private let background = Color(red: 5/255, green: 7/255, blue: 5/255)
    @ViewBuilder private var art: some View {
        if let data = entry.record?.artwork, let image = UIImage(data: data) {
            Image(uiImage: image).resizable().scaledToFill()
        } else { Image(systemName: "music.note").resizable().scaledToFit().padding(12).foregroundStyle(accent) }
    }
    @ViewBuilder private func action(_ name: String, _ icon: String, _ label: LocalizedStringKey) -> some View {
        if let access = entry.record?.access, let url = PlayerWidgetSnapshot.link(name, access: access) {
            Link(destination: url) {
                Image(systemName: icon).frame(minWidth: 42, minHeight: 40).foregroundStyle(accent)
            }.accessibilityLabel(Text(label))
        }
    }
    @ViewBuilder private var content: some View {
        if family == .accessoryRectangular {
            VStack(alignment: .leading) {
                Label("OtoHari", systemImage: "waveform")
                if let record = entry.record {
                    Text(record.title).fontWeight(.semibold).lineLimit(1).privacySensitive()
                    Text(record.artist).lineLimit(1).privacySensitive()
                } else { Text("Open player") }
            }
        } else if let record = entry.record {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 10) {
                    art.frame(width: family == .systemMedium ? 68 : 42, height: family == .systemMedium ? 68 : 42)
                        .clipShape(RoundedRectangle(cornerRadius: 6)).privacySensitive()
                    if family == .systemMedium {
                        VStack(alignment: .leading) {
                            Text(record.title).font(.headline).lineLimit(2)
                            Text(record.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                        }.privacySensitive()
                    }
                }
                if family == .systemSmall {
                    Spacer(minLength: 2)
                    Text(record.title).font(.headline).lineLimit(2).privacySensitive()
                    Text(record.artist).font(.caption).lineLimit(1).foregroundStyle(.secondary).privacySensitive()
                } else {
                    HStack {
                        action("previous", "backward.end.fill", "Previous track")
                        action(record.playing ? "pause" : "play", record.playing ? "pause.fill" : "play.fill", record.playing ? "Pause" : "Play")
                        if record.canNext { action("next", "forward.end.fill", "Next track") }
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        } else {
            Label("Open player", systemImage: "music.note").font(.headline)
        }
    }
    var body: some View {
        if #available(iOSApplicationExtension 17.0, *) {
            content.containerBackground(for: .widget) { background }
                .environment(\.colorScheme, .dark).widgetURL(PlayerWidgetSnapshot.link())
        } else {
            content.frame(maxWidth: .infinity, maxHeight: .infinity).foregroundStyle(.white)
                .background(background).widgetURL(PlayerWidgetSnapshot.link())
        }
    }
}
@main
struct OtoHariWidgetBundle: WidgetBundle {
    var body: some Widget {
        NowPlayingWidget()
        #if os(iOS) && canImport(ActivityKit)
        if #available(iOS 16.2, *) {
            PlaybackLiveActivityWidget()
        }
        #endif
    }
}

struct NowPlayingWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: PlayerWidgetSnapshot.kind, provider: Provider()) { PlayerTile(entry: $0) }
            .configurationDisplayName("Now Playing")
            .description("See what’s playing in OtoHari and control your queue.")
            .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}

#if os(iOS) && canImport(ActivityKit)
@available(iOS 16.2, *)
struct PlaybackLiveActivityWidget: Widget {
    private let accent = Color(red: 200/255, green: 251/255, blue: 108/255)
    private let background = Color(red: 5/255, green: 7/255, blue: 5/255)

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PlaybackActivityAttributes.self) { context in
            LiveActivityLockScreenView(state: context.state, accent: accent, background: background)
                .widgetURL(PlayerWidgetSnapshot.link())
                .activityBackgroundTint(background.opacity(0.94))
                .activitySystemActionForegroundColor(accent)
        } dynamicIsland: { context in
            let state = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    LiveActivityArtworkView(path: state.artworkPath, accent: accent, cornerRadius: 8)
                        .frame(width: 48, height: 48)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    CompanionControls(state: state, accent: accent, row: .queue)
                }
                DynamicIslandExpandedRegion(.center) {
                    CompanionTitle(state: state)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    CompanionControls(state: state, accent: accent, row: .song)
                }
            } compactLeading: {
                LiveActivityArtworkView(path: state.artworkPath, accent: accent, cornerRadius: 5)
                    .frame(width: 22, height: 22)
            } compactTrailing: {
                MiniWaveformBarsView(
                    bars: state.miniWaveform,
                    progress: state.progress(),
                    accent: accent,
                    barCount: 5,
                    barWidth: 2,
                    spacing: 1.5,
                    maxHeight: 14,
                    dimmed: !state.playing
                )
            } minimal: {
                LiveActivityArtworkView(path: state.artworkPath, accent: accent, cornerRadius: 4)
                    .frame(width: 20, height: 20)
            }
            .widgetURL(PlayerWidgetSnapshot.link())
            .keylineTint(accent)
        }
    }
}

@available(iOS 16.2, *)
private struct CompanionControls: View {
    enum Row { case queue, song }
    let state: PlaybackActivityAttributes.ContentState
    let accent: Color
    let row: Row

    var body: some View {
        if #available(iOSApplicationExtension 17.0, *), let card = state.companion,
           let item = state.accessToken, UUID(uuidString: item) != nil {
            HStack(spacing: 0) {
                switch row {
                case .queue:
                    if let shuffled = card.shuffled {
                        button(card.change(.shuffle), item, "shuffle",
                               shuffled ? "Restore queue order" : "Shuffle upcoming", active: shuffled)
                    }
                    if let mode = card.repeatMode {
                        button(card.change(.repeatMode), item, mode == 1 ? "repeat.1" : "repeat",
                               mode == 0 ? "Repeat off" : mode == 1 ? "Repeat one" : "Repeat all", active: mode != 0)
                    }
                case .song:
                    let liked = card.favorite == true
                    button(card.change(.favorite), item, liked ? "heart.fill" : "heart",
                           liked ? "Remove favorite" : "Add to favorites", active: liked)
                    Divider().frame(height: 18).overlay(.white.opacity(0.2)).padding(.horizontal, 5)
                    ForEach(1...5, id: \.self) { star in
                        let filled = (card.rating ?? 0) >= star
                        button(card.change(.rating, star: star), item, filled ? "star.fill" : "star",
                               card.rating == star ? "Clear rating" : "Rate \(star) out of 5",
                               active: filled, flexible: true)
                    }
                }
            }
            .privacySensitive()
        }
    }

    @available(iOSApplicationExtension 17.0, *)
    @ViewBuilder
    private func button(_ change: CompanionState.Change?, _ item: String, _ icon: String,
                        _ label: LocalizedStringKey, active: Bool, flexible: Bool = false) -> some View {
        let symbol = Image(systemName: icon)
            .font(.body.weight(.semibold))
            .foregroundStyle(active ? accent : Color.white.opacity(0.8))
            .frame(maxWidth: flexible ? .infinity : 44, minHeight: 44)
            .contentShape(Rectangle())
        if let change {
            Button(intent: PlaybackCardIntent(change, item: item)) { symbol }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(label))
                .accessibilityAddTraits(active ? .isSelected : [])
        } else {
            symbol.opacity(0.32).accessibilityHidden(true)
        }
    }
}

@available(iOS 16.2, *)
private struct CompanionTitle: View {
    let state: PlaybackActivityAttributes.ContentState
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(state.title).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
            Group {
                if state.companion?.failed == true {
                    Text("Couldn’t save. Try again.").foregroundStyle(.orange)
                } else if let next = state.companion?.upNext, !next.isEmpty {
                    Text("Up next · \(next)")
                } else {
                    Text(state.artist)
                }
            }
            .font(.caption)
            .foregroundStyle(.white.opacity(0.7))
        }
        .lineLimit(1)
        .frame(maxWidth: .infinity, alignment: .leading)
        .privacySensitive()
    }
}

@available(iOS 16.2, *)
private struct LiveActivityLockScreenView: View {
    let state: PlaybackActivityAttributes.ContentState
    let accent: Color
    let background: Color

    var body: some View {
        VStack(spacing: 2) {
            HStack(spacing: 8) {
                LiveActivityArtworkView(path: state.artworkPath, accent: accent, cornerRadius: 8)
                    .frame(width: 40, height: 40)
                CompanionTitle(state: state)
                CompanionControls(state: state, accent: accent, row: .queue)
            }
            CompanionControls(state: state, accent: accent, row: .song)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(background.opacity(0.3))
    }
}

private struct LiveActivityArtworkView: View {
    let path: String?
    let accent: Color
    let cornerRadius: CGFloat

    var body: some View {
        Group {
            if let path, let image = Self.loadImage(at: path) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else {
                ZStack {
                    Color.white.opacity(0.1)
                    Image(systemName: "music.note")
                        .resizable()
                        .scaledToFit()
                        .padding(6)
                        .foregroundStyle(accent)
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
        .privacySensitive()
    }

    private static func loadImage(at path: String) -> UIImage? {
        guard let allowedDir = PlayerWidgetSnapshot.liveActivityArtworkDirectory?.standardizedFileURL.path else {
            return nil
        }
        let target = URL(fileURLWithPath: path).standardizedFileURL
        guard target.path.hasPrefix(allowedDir + "/") else { return nil }
        return UIImage(contentsOfFile: target.path)
    }
}

private struct MiniWaveformBarsView: View {
    let bars: [Double]
    let progress: Double
    let accent: Color
    let barCount: Int
    let barWidth: CGFloat
    let spacing: CGFloat
    let maxHeight: CGFloat
    var dimmed: Bool = false

    private var samples: [Double] {
        let source = bars.isEmpty ? [0.35, 0.65, 0.5, 0.85, 0.45, 0.75, 0.6, 0.9, 0.4, 0.7, 0.55, 0.8, 0.45, 0.65, 0.5, 0.35] : bars
        if source.count == barCount { return source }
        return (0..<barCount).map { idx in
            let pos = Int(Double(idx) * Double(source.count) / Double(barCount))
            return source[min(source.count - 1, max(0, pos))]
        }
    }

    var body: some View {
        HStack(alignment: .center, spacing: spacing) {
            ForEach(Array(samples.enumerated()), id: \.offset) { index, amp in
                let ratio = Double(index) / Double(max(1, barCount))
                let active = !dimmed && ratio <= progress
                let height = max(3, maxHeight * CGFloat(min(1, max(0.18, amp))))
                Capsule(style: .continuous)
                    .fill(active ? accent : Color.white.opacity(dimmed ? 0.35 : 0.28))
                    .frame(width: barWidth, height: height)
            }
        }
        .frame(height: maxHeight)
        .accessibilityHidden(true)
    }
}
#endif
