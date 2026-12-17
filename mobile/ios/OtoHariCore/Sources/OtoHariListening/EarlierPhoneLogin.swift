#if os(iOS)
import Foundation
import Security
import CryptoKit
import OtoHariCore

/// Keychain entries can outlive an uninstall. Require Capacitor's local version
/// stamp as well as the device-only item in the application's own Keychain.
enum EarlierPhoneLogin {
    private static let retiredKey = "native.earlier-sign-in-retired"

    private static var eligible: Bool {
        let files = FileManager.default
        guard !UserDefaults.standard.bool(forKey: retiredKey),
              let library = files.urls(for: .libraryDirectory, in: .userDomainMask).first else { return false }
        return files.fileExists(atPath: library.appendingPathComponent("kvstore/standard/lastBinaryVersionCode").path)
    }

    static func retire() {
        UserDefaults.standard.set(true, forKey: retiredKey)
    }

    private static func lookup(_ key: String) throws -> [String: Any]? {
        guard eligible, key == EarlierSignIn.key || key.hasPrefix("capacitor-storage_dn.mobile.cloudflare.https://")
        else { throw DNError.invalidResponse }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrAccount as String: key,
            kSecAttrService as String: "",
            kSecAttrSynchronizable as String: false,
            kSecReturnAttributes as String: true,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let row = result as? [String: Any],
              row[kSecAttrAccessible as String] as? String == (kSecAttrAccessibleWhenUnlockedThisDeviceOnly as String)
        else { throw DNError.invalidResponse }
        return row
    }

    static func offlineOnly(_ login: EarlierSignIn) throws -> Bool {
        let files = FileManager.default
        guard let root = files.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        else { throw DNError.invalidResponse }
        let key = SHA256.hash(data: login.offlineIdentity).map { String(format: "%02x", $0) }.joined()
        let url = root.resolvingSymlinksInPath().appendingPathComponent("DNOffline")
            .appendingPathComponent(key).appendingPathComponent("library.json")
        guard files.fileExists(atPath: url.path) else { return false }
        let info = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard url.resolvingSymlinksInPath().path == url.path, info.isRegularFile == true,
              let size = info.fileSize, size <= 32 * 1024 * 1024 else { throw DNError.invalidResponse }
        return try EarlierSignIn.offlineOnly(index: Data(contentsOf: url, options: .mappedIfSafe))
    }

    static func read(_ key: String) throws -> Data? {
        guard let row = try lookup(key) else { return nil }
        guard let data = row[kSecValueData as String] as? Data else { throw DNError.invalidResponse }
        return data
    }
}
#endif
