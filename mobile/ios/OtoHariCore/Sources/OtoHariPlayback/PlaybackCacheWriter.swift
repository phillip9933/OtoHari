import Foundation
import OtoHariCore

/// One writer per signed-in download store. A generation change also retires
/// captures still in AVFoundation or waiting on the permission check.
@MainActor
final class PlaybackCacheWriter {
    private let disk: OfflineLibrary
    private let session: DroppedNeedle.LibrarySession
    private var generation = UUID()
    private var installing: Task<Void, Never>?
    private var live = [WeakCapture]()

    private struct WeakCapture { weak var value: PlaybackCapture? }

    init(disk: OfflineLibrary, session: DroppedNeedle.LibrarySession) {
        self.disk = disk
        self.session = session
    }

    func invalidate() {
        generation = UUID()
        for box in live { box.value?.close() }
        live.removeAll()
    }

    func settle() async { await installing?.value }

    func installAhead(_ audio: CapturedAudio, song: Track, profile: AheadProfile,
                      protected: Set<String>, allowed: @escaping @MainActor () -> Bool,
                      update: @escaping @MainActor ([SavedTrack]) -> Void) async {
        let previous = installing
        let token = generation
        let operation = Task { @MainActor in
            await previous?.value
            guard !Task.isCancelled, token == generation, allowed(), !session.offlineOnly else { return }
            if let saved = try? await disk.installCache(audio, track: song, protected: protected, ahead: profile) {
                update(saved)
            }
        }
        installing = operation
        await withTaskCancellationHandler { await operation.value } onCancel: { operation.cancel() }
    }

    func capture(_ song: Track, policy: DownloadPolicy, allowed: @escaping @MainActor () -> Bool,
                 protected: @escaping @MainActor () -> Set<String>,
                 update: @escaping @MainActor ([SavedTrack]) -> Void) -> PlaybackCapture? {
        guard policy.valid, policy.cachePlayback, song.hasDownloadID, allowed(), !session.offlineOnly else { return nil }
        let token = generation
        let capture = PlaybackCapture(budget: policy.cacheBytes) { [weak self] audio in
            Task { @MainActor in
                guard let self, token == self.generation, allowed() else { return }
                // A stream grant alone does not authorize an offline copy.
                do { try await self.session.checkDownloadAccess() }
                catch { return }
                guard token == self.generation, allowed(), !self.session.offlineOnly else { return }
                let previous = self.installing
                self.installing = Task { @MainActor in
                    await previous?.value
                    guard token == self.generation, allowed(), !self.session.offlineOnly else { return }
                    if let saved = try? await self.disk.installCache(audio, track: song, protected: protected()) {
                        update(saved)
                    }
                }
                await self.installing?.value
            }
        }
        live.removeAll { $0.value == nil }
        live.append(WeakCapture(value: capture))
        return capture
    }
}
