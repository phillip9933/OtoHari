/// A library gesture and its destination share one first-page read.
/// No results survive a cancelled gesture or a new navigation revision.
@MainActor
public final class AlbumTurn<Artwork> {
    /// The drag and destination can each disappear while the image is loading.
    /// Only navigation owns cancellation. Keep decoded artwork out of the page data.
    @MainActor
    public final class Cover {
        public private(set) var image: Artwork?
        private var request: Task<Void, Never>?
        private var cancelled = false

        public init() {}

        public func resolve(_ load: @escaping @MainActor () async -> Artwork?) async -> Artwork? {
            guard !cancelled else { return nil }
            if request == nil {
                request = Task { [weak self] in
                    guard !Task.isCancelled else { return }
                    let value = await load()
                    guard !Task.isCancelled else { return }
                    self?.image = value
                }
            }
            await request?.value
            return image
        }

        fileprivate func cancel() {
            cancelled = true
            request?.cancel()
            image = nil
        }
    }

    @MainActor
    public final class Read {
        fileprivate let album: String
        fileprivate let task: Task<BrowsePage, Error>
        fileprivate var page: BrowsePage?

        public let cover: Cover

        fileprivate init(_ pin: Pin, cover: Cover, load: @escaping @MainActor () async throws -> BrowsePage) {
            self.cover = cover
            album = pin.id
            task = Task { try await load() }
        }

        fileprivate func cancel() {
            task.cancel()
            cover.cancel()
        }

        public func preview() async throws -> BrowsePage {
            let result = try await task.value
            try Task.checkCancellation()
            page = result
            return result
        }
    }

    private var drag: Read?
    private var incoming: (revision: Int, read: Read)?
    private var artwork: (revision: Int, album: String, cover: Cover)?

    public func cover(for pin: Pin, revision: Int) -> Cover? {
        guard let artwork, artwork.revision == revision, artwork.album == pin.id else { return nil }
        return artwork.cover
    }

    public func discard(before revision: Int) {
        if let current = artwork, current.revision < revision {
            current.cover.cancel()
            artwork = nil
        }
        if let pending = incoming, pending.revision < revision {
            pending.read.cancel()
            incoming = nil
        }
    }

    public init() {}

    public func begin(_ pin: Pin, session: DroppedNeedle.LibrarySession, cover: Cover? = nil) -> Read {
        begin(pin, cover: cover) { BrowsePage(try await session.open(pin)) }
    }

    func begin(_ pin: Pin, cover: Cover? = nil, load: @escaping @MainActor () async throws -> BrowsePage) -> Read {
        precondition(pin.kind == .album)
        drag?.cancel()
        let read = Read(pin, cover: cover ?? Cover(), load: load)
        drag = read
        return read
    }

    public func dismiss(_ read: Read) {
        guard drag === read else { return }
        drag = nil
        read.cancel()
    }

    public func commit(_ pin: Pin, revision: Int) -> BrowsePage? {
        guard let read = drag, read.album == pin.id else { return nil }
        drag = nil
        incoming?.read.cancel()
        artwork?.cover.cancel()
        artwork = (revision, read.album, read.cover)
        incoming = (revision, read)
        return read.page
    }

    public func take(_ pin: Pin?, revision: Int) async throws -> BrowsePage? {
        discard(before: revision)
        guard let pending = incoming else { return nil }
        guard pending.revision <= revision else { return nil }
        incoming = nil
        guard pending.revision == revision, pin?.id == pending.read.album else {
            pending.read.cancel()
            artwork = nil
            return nil
        }
        let task = pending.read.task
        return try await withTaskCancellationHandler {
            let result = try await task.value
            try Task.checkCancellation()
            return result
        } onCancel: { task.cancel() }
    }

    public func cancel() {
        drag?.cancel()
        incoming?.read.cancel()
        artwork?.cover.cancel()
        artwork = nil
        drag = nil
        incoming = nil
    }
}
