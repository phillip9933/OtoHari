import SwiftUI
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
                    VStack(alignment: .trailing, spacing: 4) {
                        MiniWaveformBarsView(
                            bars: state.miniWaveform,
                            progress: state.progress(),
                            accent: accent,
                            barCount: 8,
                            barWidth: 2.5,
                            spacing: 2,
                            maxHeight: 20
                        )
                        Image(systemName: state.playing ? "waveform" : "pause.circle")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(state.playing ? accent : .secondary)
                    }
                    .frame(maxHeight: .infinity, alignment: .center)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(state.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        Text(state.album.isEmpty ? state.artist : "\(state.artist) · \(state.album)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(spacing: 6) {
                        LiveActivityProgressRow(state: state, accent: accent)
                        HStack(spacing: 24) {
                            liveActionButton("previous", icon: "backward.end.fill", label: "Previous track", state: state)
                            liveActionButton(
                                state.playing ? "pause" : "play",
                                icon: state.playing ? "pause.fill" : "play.fill",
                                label: state.playing ? "Pause" : "Play",
                                state: state
                            )
                            if state.canNext {
                                liveActionButton("next", icon: "forward.end.fill", label: "Next track", state: state)
                            }
                        }
                    }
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

    @ViewBuilder
    private func liveActionButton(
        _ name: String,
        icon: String,
        label: LocalizedStringKey,
        state: PlaybackActivityAttributes.ContentState
    ) -> some View {
        if let raw = state.accessToken, let token = UUID(uuidString: raw),
           let url = PlayerWidgetSnapshot.link(name, access: token) {
            Link(destination: url) {
                Image(systemName: icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(accent)
                    .frame(minWidth: 36, minHeight: 28)
            }
            .accessibilityLabel(Text(label))
        } else {
            Image(systemName: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(accent.opacity(0.6))
                .frame(minWidth: 36, minHeight: 28)
                .accessibilityLabel(Text(label))
        }
    }
}

@available(iOS 16.2, *)
private struct LiveActivityLockScreenView: View {
    let state: PlaybackActivityAttributes.ContentState
    let accent: Color
    let background: Color

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                LiveActivityArtworkView(path: state.artworkPath, accent: accent, cornerRadius: 8)
                    .frame(width: 52, height: 52)
                VStack(alignment: .leading, spacing: 2) {
                    Text(state.title)
                        .font(.headline)
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    Text(state.artist)
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.75))
                        .lineLimit(1)
                    if !state.album.isEmpty {
                        Text(state.album)
                            .font(.caption2)
                            .foregroundStyle(.white.opacity(0.55))
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: 8) {
                    control("previous", icon: "backward.end.fill", label: "Previous track")
                    control(
                        state.playing ? "pause" : "play",
                        icon: state.playing ? "pause.fill" : "play.fill",
                        label: state.playing ? "Pause" : "Play"
                    )
                    if state.canNext {
                        control("next", icon: "forward.end.fill", label: "Next track")
                    }
                }
            }
            MiniWaveformBarsView(
                bars: state.miniWaveform,
                progress: state.progress(),
                accent: accent,
                barCount: 16,
                barWidth: 4,
                spacing: 3,
                maxHeight: 16
            )
            LiveActivityProgressRow(state: state, accent: accent)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(background.opacity(0.3))
    }

    @ViewBuilder
    private func control(_ name: String, icon: String, label: LocalizedStringKey) -> some View {
        if let raw = state.accessToken, let token = UUID(uuidString: raw),
           let url = PlayerWidgetSnapshot.link(name, access: token) {
            Link(destination: url) {
                Image(systemName: icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(accent)
                    .frame(width: 28, height: 28)
            }
            .accessibilityLabel(Text(label))
        } else {
            Image(systemName: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(accent.opacity(0.6))
                .frame(width: 28, height: 28)
                .accessibilityLabel(Text(label))
        }
    }
}

@available(iOS 16.2, *)
private struct LiveActivityProgressRow: View {
    let state: PlaybackActivityAttributes.ContentState
    let accent: Color

    var body: some View {
        HStack(spacing: 8) {
            if let range = state.timerRange() {
                Text(timerInterval: range, countsDown: false)
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.white.opacity(0.75))
                    .frame(minWidth: 36, alignment: .leading)
                ProgressView(timerInterval: range, countsDown: false) {
                    EmptyView()
                } currentValueLabel: {
                    EmptyView()
                }
                .tint(accent)
            } else {
                Text(Self.formatClock(state.projectedPosition()))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.white.opacity(0.75))
                    .frame(minWidth: 36, alignment: .leading)
                ProgressView(value: state.progress())
                    .tint(accent)
            }
            Text(Self.formatClock(state.duration))
                .font(.caption2.monospacedDigit())
                .foregroundStyle(.white.opacity(0.6))
                .frame(minWidth: 36, alignment: .trailing)
        }
    }

    private static func formatClock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds < 1e9 else { return "0:00" }
        let total = Int(seconds)
        return String(format: "%d:%02d", total / 60, total % 60)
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
