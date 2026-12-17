/// Decide only on initial entry, after the listener and any requested queue are known.
public enum StartScreen: String, CaseIterable, Sendable {
    case automatic, home, library, player, discover

    public var title: String {
        switch self {
        case .automatic: return "Automatic"
        case .home: return "Home"
        case .library: return "Library"
        case .player: return "Now Playing"
        case .discover: return "Discover"
        }
    }

    public func resolve(offlineLibrary: Bool, hasSong: Bool, television: Bool = false) -> StartScreen {
        switch self {
        case .automatic: return television && offlineLibrary ? .library : .home
        case .player: return hasSong ? .player : .library
        default: return self
        }
    }
}
