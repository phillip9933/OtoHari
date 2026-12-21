/// A weekly set can take hours to prepare. Keep the read budget across view and scene changes.
public actor WeeklyRefresh: Equatable {
    public static let intervalSeconds: UInt64 = 15
    public static let limit = 12
    private var remaining = limit

    public init() {}
    public static func == (lhs: WeeklyRefresh, rhs: WeeklyRefresh) -> Bool { lhs === rhs }

    public func settled(_ session: DroppedNeedle.LibrarySession, language: AppLanguage = .en,
                        wait: (UInt64) async throws -> Void = { try await Task.sleep(nanoseconds: $0 * 1_000_000_000) }) async throws -> WeeklyPage? {
        while remaining > 0 && !session.offlineOnly {
            try await wait(Self.intervalSeconds)
            try Task.checkCancellation()
            guard !session.offlineOnly, remaining > 0 else { return nil }
            remaining -= 1
            do {
                let page = try await session.weekly(.week, language: language)
                try Task.checkCancellation()
                guard !session.offlineOnly else { return nil }
                if !page.updating { return page }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch is CancellationError { throw CancellationError() }
            catch { try Task.checkCancellation() }
        }
        return nil
    }
}
