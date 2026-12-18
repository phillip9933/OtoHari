#if os(iOS) || os(tvOS)
import Security
import Foundation
import OtoHariCore

@MainActor
enum DeviceVault {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.otohari.native.session",
        kSecAttrAccount as String: "device.v1"
    ]

    private static func read(_ clientID: String) throws -> SessionJournal {
        var request = query
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return try SessionJournal(nil, clientID: clientID) }
        guard status == errSecSuccess, let data = result as? Data else { throw DNError.invalidResponse }
        return try SessionJournal(data, clientID: clientID)
    }

    private static func write(_ state: SessionJournal) throws {
        guard let data = try state.encoded() else { try remove(); return }
        let attributes: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: data
        ]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            let request = query.merging(attributes) { _, new in new }
            guard SecItemAdd(request as CFDictionary, nil) == errSecSuccess else { throw DNError.invalidResponse }
        } else if status != errSecSuccess { throw DNError.invalidResponse }
    }

    static func load(clientID: String) throws -> DroppedNeedle.LibrarySession? {
        try read(clientID).active
    }

    #if os(iOS)
    static func canRestoreEarlierPhone() throws -> Bool {
        let journal = try read("otohari")
        return journal.active == nil && journal.pending.isEmpty
    }
    #endif

    static func pair(_ session: DroppedNeedle.LibrarySession, clientID: String) throws {
        var state = try read(clientID)
        state.prune(Date())
        try state.pair(session, remember: true)
        try write(state)
        // Use the cold-start read path before reporting a successful sign-in.
        try read(clientID).verifyActive(session)
        #if os(iOS)
        EarlierPhoneLogin.retire()
        #endif
    }

    static func signOut(_ session: DroppedNeedle.LibrarySession, remembered: Bool, clientID: String) throws {
        #if os(iOS)
        EarlierPhoneLogin.retire()
        #endif
        if remembered {
            var state = try read(clientID)
            try state.signOut(session, now: Date())
            try write(state)
        }
    }

    static func pending(_ clientID: String) throws -> [SessionJournal.Logout] {
        var state = try read(clientID)
        if state.prune(Date()) { try write(state) }
        return state.pending
    }

    static func complete(_ id: UUID, clientID: String) throws {
        // Never commit a stale snapshot across a network await.
        var state = try read(clientID)
        if state.complete(id) { try write(state) }
    }

    static func clear() throws {
        #if os(iOS)
        EarlierPhoneLogin.retire()
        #endif
        try remove()
    }

    private static func remove() throws {
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw DNError.invalidResponse }
    }
}
#endif
