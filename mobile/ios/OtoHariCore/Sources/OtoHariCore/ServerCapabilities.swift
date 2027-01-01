import Foundation

// Use only when the action has no explicit capability in the relevant response.
func supports36Contract(_ version: String) -> Bool {
    var value = version.trimmingCharacters(in: .whitespacesAndNewlines)
    if value.first == "v" { value.removeFirst() }
    let components = value.prefix { $0 != "+" }.split(separator: ".", omittingEmptySubsequences: false)
    guard components.count == 3, components[0] == "3",
          components.allSatisfy({ !$0.isEmpty && $0.utf8.allSatisfy { (48...57).contains($0) } }),
          let minor = Int(components[1]), minor >= 6, Int(components[2]) != nil else { return false }
    return true
}

extension DroppedNeedle.LibrarySession {
    public func supportsDN36() async -> Bool {
        guard !offlineOnly, let version = try? await serverVersion(), !Task.isCancelled else { return false }
        return supports36Contract(version)
    }
}
