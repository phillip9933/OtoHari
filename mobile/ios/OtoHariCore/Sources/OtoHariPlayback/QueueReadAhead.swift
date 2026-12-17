import Foundation
import OtoHariCore

/// One bounded window per playing phone. Changes in queue order, path or quality retire old work.
@MainActor
final class QueueReadAhead {
    private struct Window: Equatable {
        let current: String
        let songs: [Track]
        let profile: AheadProfile
    }
    private var window: Window?
    private var task: Task<Void, Never>?
    private var currentID: String?
    private var cleared: String?

    func stop() {
        window = nil
        task?.cancel()
        task = nil
    }

    func clear() {
        cleared = currentID
        stop()
    }

    func follow(_ queue: [Track], index: Int, repeatMode: Int, sleepTracks: Int, profile: AheadProfile,
                room: @escaping @MainActor (Track, Set<String>) -> Int64?,
                fetch: @escaping @Sendable (Track, Int64) async throws -> CapturedAudio,
                save: @escaping @MainActor (Track, CapturedAudio, Set<String>) async -> Void) {
        guard queue.indices.contains(index) else { stop(); return }
        let current = queue[index].id
        currentID = current
        guard current != cleared else { stop(); return }
        cleared = nil
        let songs = profile.settings.upcoming(queue, index: index, repeatMode: repeatMode, sleepTracks: sleepTracks)
        let next = Window(current: current, songs: songs, profile: profile)
        guard next != window else { return }
        stop()
        window = next
        guard !songs.isEmpty else { return }
        task = Task {
            var nearer: Set<String> = [current]
            for song in songs {
                guard !Task.isCancelled else { return }
                defer { nearer.insert(song.id) }
                guard let bytes = room(song, nearer) else { continue }
                guard bytes > 0 else { return }
                do {
                    let audio = try await fetch(song, bytes)
                    guard !Task.isCancelled else { return }
                    if let available = room(song, nearer), audio.bytes <= available {
                        await save(song, audio, nearer)
                    }
                } catch { return }
            }
        }
    }

    func settle() async { await task?.value }
}
