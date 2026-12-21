#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

private struct LanguageKey: EnvironmentKey {
    static let defaultValue = AppLanguage.en
}

extension EnvironmentValues {
    var appLanguage: AppLanguage {
        get { self[LanguageKey.self] }
        set { self[LanguageKey.self] = newValue }
    }
}
extension AppLanguage {
    func trackCount(_ count: Int) -> String {
        count == 1 ? self[.queueOneTrack] : self[.queueManyTracks].replacingOccurrences(of: "{n}", with: String(count))
    }
}
#endif
