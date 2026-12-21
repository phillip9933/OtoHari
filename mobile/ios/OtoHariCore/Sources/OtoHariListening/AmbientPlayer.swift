import Foundation
import OtoHariCore

extension ClockFormat {
    // Initialize each pair once, including the accessibility label for analog clocks.
    private static func formats(_ pattern: String, _ withSeconds: String) -> (minutes: DateFormatter, seconds: DateFormatter) {
        func make(_ pattern: String) -> DateFormatter {
            let formatter = DateFormatter()
            formatter.locale = .autoupdatingCurrent
            formatter.timeZone = .autoupdatingCurrent
            formatter.dateFormat = pattern
            return formatter
        }
        return (make(pattern), make(withSeconds))
    }

    private static let twelveHour = formats("h:mm a", "h:mm:ss a")
    private static let twentyFourHour = formats("HH:mm", "HH:mm:ss")

    func clockLabel(_ date: Date, seconds: Bool) -> String {
        if self == .system {
            return date.formatted(date: .omitted, time: seconds ? .standard : .shortened)
        }
        let pair = self == .twelve ? Self.twelveHour : Self.twentyFourHour
        return (seconds ? pair.seconds : pair.minutes).string(from: date)
    }
}

#if os(tvOS) || os(iOS)
import SwiftUI
import AVFoundation

struct AmbientControls: View {
    @Binding var tile: PlayerTile

    private func option(_ name: String, _ selected: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Label(name, systemImage: selected ? "checkmark.circle.fill" : "circle") }
    }

    var body: some View {
        if tile.field == .fireplace {
            Text("Christmas decorations").font(.headline)
            ForEach(Decorations.allCases, id: \.self) { mode in
                option(mode.rawValue.capitalized, mode == (tile.decorations ?? .december)) { tile.decorations = mode }
            }
            option("Motion", tile.still != true) { tile.still = false }
            option("Still image", tile.still == true) { tile.still = true }
            if tile.still != true {
                Toggle("Fire sounds with music", isOn: Binding(get: { tile.crackle == true }, set: { tile.crackle = $0 }))
            }
            AmbientVideoDownloads()
        } else if tile.field == .clock {
            let face = tile.clockFace ?? .modern
            Text("Clock face").font(.headline)
            ForEach(ClockFace.allCases, id: \.self) { value in
                option(value.rawValue.capitalized, face == value) { tile.clockFace = value }
            }
            if face.analog {
                Text("Hands").font(.headline)
                ForEach(ClockHands.allCases, id: \.self) { value in
                    option(value.rawValue.capitalized, (tile.hands ?? .baton) == value) { tile.hands = value }
                }
            } else {
                Text("Time format").font(.headline)
                ForEach(ClockFormat.allCases, id: \.self) { value in
                    let title = value == .system ? "System" : (value == .twelve ? "12 hour" : "24 hour")
                    option(title, (tile.clockFormat ?? .system) == value) { tile.clockFormat = value }
                }
            }
            Toggle("Seconds", isOn: Binding(get: { tile.seconds == true }, set: { tile.seconds = $0 }))
        }
    }
}

struct AmbientVideoDownloads: View {
    @ObservedObject private var store = AmbientMediaStore.shared

    private func formatBytes(_ bytes: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: bytes, countStyle: .binary)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Motion video downloads").font(.headline)
            Text("The player uses the smoothest version you’ve downloaded. Still images always work offline.")
                .font(.caption).foregroundStyle(.secondary)
            ForEach(AmbientScene.allCases, id: \.self) { scene in
                let state = store.state(for: scene)
                let sizeText = formatBytes(scene.expectedBytes)
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("\(scene.title) · \(sizeText)")
                        Spacer()
                        switch state {
                        case .notDownloaded:
                            Button("Download") { store.download(scene) }
                                .listeningSecondary()
                                .accessibilityLabel("Download \(scene.title)")
                        case .downloading:
                            Button("Cancel", role: .cancel) { store.cancel(scene) }
                                .frame(minHeight: 44)
                                .accessibilityLabel("Cancel \(scene.title) download")
                        case .downloaded:
                            Button("Remove", role: .destructive) { store.remove(scene) }
                                .frame(minHeight: 44)
                                .accessibilityLabel("Remove \(scene.title) video")
                        case .failed:
                            Button("Retry") { store.download(scene) }
                                .listeningSecondary()
                                .accessibilityLabel("Retry \(scene.title) download")
                        }
                    }
                    switch state {
                    case let .downloading(bytes, _):
                        ProgressView(value: state.fraction)
                        Text("\(formatBytes(bytes)) of \(sizeText) · \(Int(state.fraction * 100))%")
                            .font(.caption).foregroundStyle(.secondary)
                    case .downloaded:
                        Text("Downloaded").font(.caption).foregroundStyle(.secondary)
                    case let .failed(message):
                        Text(message).font(.caption).foregroundStyle(.red)
                    case .notDownloaded:
                        EmptyView()
                    }
                }
            }
        }
    }
}

struct Fireplace: View {
    let tile: PlayerTile
    let active: Bool
    let volume: Float
    @ObservedObject private var store = AmbientMediaStore.shared

    var body: some View {
        Group {
            if active {
                TimelineView(.everyMinute) { time in scene(time.date) }
            } else {
                scene(Date())
            }
        }.clipped().allowsHitTesting(false).accessibilityHidden(true)
    }

    private func scene(_ date: Date) -> some View {
        let month = Calendar.autoupdatingCurrent.component(.month, from: date)
        let festive = (tile.decorations ?? .december).visible(month: month)
        let ambient = AmbientScene.forFireplace(festive: festive) { store.state(for: $0) == .downloaded }
        let videoURL = store.verifiedFile(for: ambient)
        return GeometryReader { proxy in
            let size = proxy.size
            ZStack {
                ListeningColors.rgb(0x170c07)
                if let poster = Self.posters[ambient.posterBaseName] {
                    // Match the AVPlayerLayer's aspect-fill crop, including portrait windows.
                    Image(uiImage: poster).resizable().scaledToFill()
                        .frame(width: size.width, height: size.height).clipped()
                }
                if active, tile.still != true, let url = videoURL {
                    FireLoop(url: url, rate: ambient.playbackRate, volume: volume)
                        .frame(width: size.width, height: size.height).id(url)
                }
                LinearGradient(stops: [
                    .init(color: .black.opacity(0.27), location: 0), .init(color: .clear, location: 0.17),
                    .init(color: .black.opacity(0.4), location: 0.24), .init(color: .black.opacity(0.4), location: 0.35),
                    .init(color: .clear, location: 0.43), .init(color: .clear, location: 0.83),
                    .init(color: .black.opacity(0.33), location: 1)
                ], startPoint: .top, endPoint: .bottom)
            }.frame(width: size.width, height: size.height)
        }
    }

    private static let posters: [String: UIImage] = {
        var result = [String: UIImage]()
        for scene in AmbientScene.allCases where result[scene.posterBaseName] == nil {
            let url = Bundle.module.url(forResource: scene.posterBaseName, withExtension: "webp")
                ?? Bundle.module.url(forResource: scene.posterBaseName, withExtension: "jpg")
            if let url {
                result[scene.posterBaseName] = UIImage(contentsOfFile: url.path)
            }
        }
        return result
    }()
}

// A local-only visual layer. Never claim the music player's audio session or remote controls.
private struct FireLoop: UIViewRepresentable {
    let url: URL
    let rate: Float
    let volume: Float

    final class Surface: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        let queue = AVQueuePlayer()
        var loop: AVPlayerLooper?
    }

    func makeUIView(context: Context) -> Surface {
        let view = Surface()
        view.isOpaque = false
        let layer = view.layer as? AVPlayerLayer
        layer?.videoGravity = .resizeAspectFill
        layer?.player = view.queue
        view.queue.isMuted = true
        view.queue.volume = 0
        view.queue.preventsDisplaySleepDuringVideoPlayback = false
        #if os(iOS)
        view.queue.allowsExternalPlayback = false
        #endif
        let item = AVPlayerItem(url: url)
        item.audioTimePitchAlgorithm = .timeDomain
        view.loop = AVPlayerLooper(player: view.queue, templateItem: item)
        view.queue.defaultRate = rate
        view.queue.play()
        return view
    }

    func updateUIView(_ view: Surface, context: Context) {
        view.queue.volume = volume
        view.queue.isMuted = volume == 0
    }

    static func dismantleUIView(_ view: Surface, coordinator: ()) {
        view.queue.pause()
        view.loop?.disableLooping()
        view.loop = nil
        view.queue.removeAllItems()
        (view.layer as? AVPlayerLayer)?.player = nil
    }
}

struct PlayerClock: View {
    let tile: PlayerTile
    let active: Bool
    private var face: ClockFace { tile.clockFace ?? .modern }
    private var seconds: Bool { tile.seconds == true }

    var body: some View {
        Group {
            if !active { display(Date()) }
            else if seconds {
                TimelineView(.periodic(from: Date(timeIntervalSince1970: 0), by: 1)) { display($0.date) }
            } else {
                TimelineView(.everyMinute) { display($0.date) }
            }
        }.allowsHitTesting(false)
    }

    private func display(_ date: Date) -> some View {
        let label = (tile.clockFormat ?? .system).clockLabel(date, seconds: seconds)
        return GeometryReader { proxy in
            if face.analog {
                dial(date)
            } else {
                Text(verbatim: label)
                    .font(.system(size: max(1, proxy.size.height * 0.83), design:
                        face == .serif ? .serif : (face == .mono ? .monospaced : .default)))
                    .monospacedDigit().foregroundStyle(ListeningColors.rgb(0xfff1d6))
                    .shadow(radius: 4, y: 2).lineLimit(1).minimumScaleFactor(0.05)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }.accessibilityElement(children: .ignore).accessibilityLabel(Text(verbatim: label))
    }

    private func dial(_ date: Date) -> some View {
        let time = Calendar.autoupdatingCurrent.dateComponents([.hour, .minute, .second], from: date)
        let second = seconds ? CGFloat(time.second ?? 0) : 0
        let minute = CGFloat(time.minute ?? 0) + second / 60
        let hour = CGFloat((time.hour ?? 0) % 12) + minute / 60
        let cream = ListeningColors.rgb(0xfff1d6)
        let ink = face == .midnight ? cream : ListeningColors.rgb(0x241a14)
        let brass = ListeningColors.rgb(0xc49955)
        return Canvas { context, size in
            let r = min(size.width, size.height) * 0.49
            guard r > 0 else { return }
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            func point(_ angle: CGFloat, _ length: CGFloat) -> CGPoint {
                let radians = angle * .pi / 180
                return CGPoint(x: center.x + sin(radians) * length * r, y: center.y - cos(radians) * length * r)
            }
            func circle(_ at: CGPoint, _ radius: CGFloat, _ color: Color) {
                let d = r * radius
                context.fill(Path(ellipseIn: CGRect(x: at.x - d, y: at.y - d, width: 2*d, height: 2*d)), with: .color(color))
            }
            circle(center, 1, brass)
            circle(center, 0.96, face == .midnight ? ListeningColors.rgb(0x101926) : (face == .railway ? .white : cream))
            for i in 0..<60 {
                let angle = CGFloat(i * 6), major = i % 5 == 0
                var path = Path()
                path.move(to: point(angle, 0.89))
                path.addLine(to: point(angle, major ? 0.71 : 0.83))
                context.stroke(path, with: .color(ink), lineWidth: r * (major ? 0.045 : 0.011))
            }
            func hand(_ angle: CGFloat, _ length: CGFloat, _ width: CGFloat) {
                var path = Path()
                path.move(to: point(angle, length))
                if tile.hands == .sword {
                    path.addLine(to: point(angle + 20, width * 3))
                    path.addLine(to: point(angle, -0.08))
                    path.addLine(to: point(angle - 20, width * 3))
                    path.closeSubpath()
                    context.fill(path, with: .color(ink))
                } else {
                    path.addLine(to: center)
                    let stroke = StrokeStyle(lineWidth: r * (tile.hands == .needle ? 0.022 : width), lineCap: .round)
                    context.stroke(path, with: .color(ink), style: stroke)
                }
            }
            hand(hour * 30, 0.49, 0.085)
            hand(minute * 6, 0.75, 0.055)
            if seconds {
                let red = ListeningColors.rgb(0xdb4f39)
                var path = Path()
                path.move(to: point(second * 6, -0.18))
                path.addLine(to: point(second * 6, 0.86))
                context.stroke(path, with: .color(red), lineWidth: r * 0.02)
                if face == .railway { circle(point(second * 6, 0.64), 0.08, red) }
            }
            circle(center, 0.063, brass)
        }
    }
}
#endif
