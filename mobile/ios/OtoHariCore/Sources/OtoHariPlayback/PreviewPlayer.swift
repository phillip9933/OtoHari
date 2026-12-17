/// Preparing a sample can succeed even when its final start fails. Silence the
/// sample until the queue is paused, and leave the queue alone on failure.
func startPreview(volume: Float, setVolume: (Float) -> Void, play: () -> Bool, pauseQueue: () -> Void) -> Bool {
    setVolume(0)
    guard play() else { return false }
    pauseQueue()
    setVolume(volume)
    return true
}

/// Applies only to a selection inside the same open preview panel.
enum PreviewSelection {
    case pending, replay, load

    init(index: Int, selected: Int, loading: Bool, prepared: Bool) {
        if selected != index { self = .load }
        else if loading { self = .pending }
        else { self = prepared ? .replay : .load }
    }
}

#if canImport(AVFoundation)
import AVFoundation
import Combine
import OtoHariCore

/// A short in-memory sample is never installed as a queue item or reported as a listen.
@MainActor
public final class PreviewPlayer: ObservableObject {
    @Published public private(set) var item: CatalogItem?
    @Published public private(set) var clips = [PreviewClip]()
    @Published public private(set) var index = 0
    @Published public private(set) var loading = false
    @Published public private(set) var failed = false
    @Published public private(set) var expired = false
    @Published public private(set) var playing = false
    @Published public private(set) var position: TimeInterval = 0
    @Published public private(set) var length: TimeInterval = 0
    private weak var owner: LibraryPlayer?
    private var session: DroppedNeedle.LibrarySession?
    private var pick: WeeklyAlbum?
    private var engine: AVAudioPlayer?
    // Leave the current song audible until a usable clip has been prepared.
    var target: TransportTarget { TransportTarget(previewOpen: item != nil, ready: engine != nil && length > 0) }
    var volume: Float = 1 {
        didSet { engine?.volume = volume }
    }
    private var load: Task<Void, Never>?
    private var report: Task<Void, Never>?
    private var timer: AnyCancellable?

    @discardableResult
    public func open(_ item: CatalogItem, session: DroppedNeedle.LibrarySession,
                     player: LibraryPlayer, weekly: WeeklyAlbum? = nil) -> Bool {
        // Recheck on the main actor in case a preview tap raced entering a Jam.
        guard player.canStartPreview, !session.offlineOnly else { return false }
        player.cancelPlayRequest()
        close()
        self.item = item
        self.session = session
        owner = player
        pick = weekly
        select(0)
        return true
    }

    public func select(_ selected: Int) {
        guard let item, let session, clips.indices.contains(selected) || (selected == 0 && clips.isEmpty) else { return }
        switch PreviewSelection(index: index, selected: selected, loading: loading, prepared: engine != nil && !failed) {
        case .pending:
            return
        case .replay:
            seek(0)
            resume()
            return
        case .load:
            break
        }
        clearAudio()
        index = selected
        loading = true
        owner?.previewChanged()
        failed = false
        load = Task { [weak self] in
            guard let self else { return }
            do {
                if clips.isEmpty {
                    let options = try await session.previews(item)
                    try Task.checkCancellation()
                    clips = options
                }
                guard clips.indices.contains(selected) else { loading = false; return }
                let bytes = try await session.previewBytes(clips[selected])
                try Task.checkCancellation()
                let audio = try AVAudioPlayer(data: bytes)
                guard audio.duration.isFinite, audio.duration > 0, audio.prepareToPlay() else { throw DNError.invalidResponse }
                length = min(audio.duration, 30)
                audio.volume = volume
                engine = audio
                loading = false
                resume()
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired = true }
                loading = false
                failed = true
            }
        }
    }

    public func resume() {
        guard let audio = engine, let owner, !playing else { return }
        do {
            #if os(iOS) || os(tvOS)
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default)
            try session.setActive(true)
            #endif
            if position >= length { audio.currentTime = 0; position = 0 }
            guard startPreview(volume: volume, setVolume: { audio.volume = $0 },
                               play: { audio.play() }, pauseQueue: { owner.pauseForPreview() }) else {
                throw DNError.invalidResponse
            }
            playing = true
            owner.previewChanged()
            if let album = pick, let account = self.session {
                pick = nil
                report = Task { try? await account.reportSample(album) }
            }
            timer = Timer.publish(every: 0.1, on: .main, in: .common).autoconnect().sink { [weak self] _ in
                guard let self, let audio = engine else { return }
                if !audio.isPlaying || audio.currentTime >= length {
                    audio.stop()
                    timer = nil
                    position = length
                    playing = false
                    self.owner?.previewChanged()
                } else { position = audio.currentTime }
            }
        } catch { failed = true; clearAudio(); owner.previewChanged() }
    }

    public func pause() {
        if loading { close(); return }
        timer = nil
        engine?.pause()
        position = min(engine?.currentTime ?? position, length)
        playing = false
        owner?.previewChanged()
    }

    public func toggle() { if playing { pause() } else { resume() } }

    public func seek(_ target: TimeInterval) {
        guard let engine, target.isFinite else { return }
        position = min(max(target, 0), length)
        engine.currentTime = position
        owner?.previewChanged()
    }

    private func clearAudio() {
        load?.cancel()
        load = nil
        timer = nil
        engine?.stop()
        engine = nil
        position = 0
        length = 0
        playing = false
    }

    public func close() {
        clearAudio()
        report?.cancel()
        report = nil
        clips = []
        let previous = owner
        owner = nil
        session = nil
        pick = nil
        loading = false
        expired = false
        failed = false
        item = nil
        previous?.previewChanged()
    }
}
#endif
