import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum ProfileField: String, CaseIterable, Sendable {
    case name = "display_name", username, email

    public var label: String {
        switch self {
        case .name: return "Display name"
        case .username: return "Username"
        case .email: return "Email"
        }
    }

    public func normalized(_ raw: String) -> String? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        switch self {
        case .name: return (1...64).contains(value.unicodeScalars.count) ? value : nil
        case .username:
            return value.range(of: #"^[A-Za-z0-9._-]{3,32}\z"#, options: .regularExpression) != nil ? value : nil
        case .email:
            let email = value.lowercased()
            return email.isEmpty || (email.contains("@") && email.utf8.count >= 5) ? email : nil
        }
    }
}

public enum ProfileProblem: Error, LocalizedError {
    case changed, unsupported, conflict, invalid, unverified
    public var errorDescription: String? {
        switch self {
        case .changed: return "Your DN profile changed. Refresh before editing again."
        case .unsupported: return "This DN server doesn’t support this profile option."
        case .conflict: return "That username or email is already in use."
        case .invalid: return "DN couldn’t accept that value. Check it and try again."
        case .unverified: return "Couldn’t confirm the change. Refresh your profile before trying again."
        }
    }
}

public struct AccountProfile: Sendable {
    public let libraryAccess: LibraryAccess?
    fileprivate let scope: UUID
    fileprivate let owner: String
    fileprivate let avatar: String?
    public let name: String
    private let username, email: String?
    public var photoSupported: Bool { avatar != nil }
    public var hasPhoto: Bool { avatar?.isEmpty == false }
    public func avatarChanged(from previous: AccountProfile) -> Bool { avatar != previous.avatar }

    public func value(_ field: ProfileField) -> String? {
        switch field {
        case .name: return name
        case .username: return username
        case .email: return email
        }
    }

    fileprivate init(_ reply: Reply, scope: UUID) throws {
        switch reply.status {
        case 401: throw DNError.signedOut
        case 404, 405, 501: throw ProfileProblem.unsupported
        case 409: throw ProfileProblem.conflict
        case 400, 422: throw ProfileProblem.invalid
        case 200: break
        default: throw DNError.invalidResponse
        }
        guard let row = try JSONSerialization.jsonObject(with: reply.data) as? Row else { throw DNError.invalidResponse }
        try self.init(row: row, scope: scope)
    }

    init(row: Row, scope: UUID) throws {
        guard let owner = row["id"] as? String, validID(owner), !owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let name = row["display_name"] as? String else { throw DNError.invalidResponse }
        // A missing key is unsupported. A null value is editable but currently empty.
        func text(_ key: String) throws -> String? {
            guard let raw = row[key] else { return nil }
            if raw is NSNull { return "" }
            guard let string = raw as? String else { throw DNError.invalidResponse }
            return string
        }
        self.scope = scope
        self.libraryAccess = LibraryAccess(row)
        self.owner = owner
        self.name = name
        let display = try text("username_display") ?? ""
        username = try text("username").map { display.isEmpty ? $0 : display }
        email = try text("email")
        avatar = try text("avatar_url")
    }
}

private let photoLimit = 5 * 1024 * 1024

public extension DroppedNeedle.LibrarySession {
    func accountProfile() async throws -> AccountProfile {
        try AccountProfile(await client.fetch(request("me"), 65536), scope: sessionScope)
    }

    private func checkProfile(_ before: AccountProfile, matches: (AccountProfile) -> Bool) async throws {
        guard before.scope == sessionScope else { throw ProfileProblem.changed }
        let latest = try await accountProfile()
        guard latest.owner == before.owner, matches(latest) else { throw ProfileProblem.changed }
        try Task.checkCancellation()
    }

    private func writeProfile(_ path: String, _ method: String, _ body: Row) async throws -> AccountProfile {
        var call = request(path)
        call.httpMethod = method
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        return try AccountProfile(await client.fetch(call, 65536), scope: sessionScope)
    }

    func isDisplayNameListed(_ profile: AccountProfile) async throws -> Bool {
        guard profile.scope == sessionScope else { throw ProfileProblem.changed }
        return try await listenerDirectory().contains { $0.id == profile.owner }
    }

    // Compare only the edited field so a web edit to another field survives.
    func updateProfile(_ before: AccountProfile, field: ProfileField, raw: String,
                       shareCurrentName: Bool = false) async throws -> AccountProfile {
        // Only an explicit opt-in should mark DN's auto-assigned name as chosen.
        guard let value = field.normalized(raw), let previous = before.value(field),
              (shareCurrentName ? (field == .name && value == previous) : value != previous)
        else { throw ProfileProblem.invalid }
        try await checkProfile(before) { $0.value(field) == previous }
        let body: Row = [field.rawValue: value.isEmpty ? NSNull() as Any : value]
        let saved = try await writeProfile(field == .name ? "me" : "me/" + field.rawValue,
                                           field == .name ? "PATCH" : "PUT", body)
        guard saved.owner == before.owner, saved.value(field) == value else { throw ProfileProblem.unverified }
        if shareCurrentName {
            guard try await isDisplayNameListed(saved) else { throw ProfileProblem.unverified }
        }
        return saved
    }

    func profilePhoto(_ profile: AccountProfile) async throws -> Data? {
        guard profile.scope == sessionScope else { throw ProfileProblem.changed }
        guard profile.hasPhoto, let avatar = profile.avatar else { return nil }
        // Only the revision is useful. Never send credentials to a provider-supplied URL.
        var query: [URLQueryItem] = []
        if let split = avatar.range(of: "?v=") {
            let version = String(avatar[split.upperBound...])
            if version.range(of: #"^[A-Za-z0-9_-]{1,128}\z"#, options: .regularExpression) != nil {
                query = [URLQueryItem(name: "v", value: version)]
            }
        }
        let reply = try await client.fetch(request("users/" + profile.owner + "/avatar", query: query), photoLimit)
        if reply.status == 401 { throw DNError.signedOut }
        guard reply.status == 200, (1...photoLimit).contains(reply.data.count) else { throw DNError.invalidResponse }
        return reply.data
    }

    func setProfilePhoto(_ before: AccountProfile, png: Data) async throws -> AccountProfile {
        guard before.photoSupported, (1...photoLimit).contains(png.count) else { throw ProfileProblem.invalid }
        try await checkProfile(before) { $0.avatar == before.avatar }
        let saved = try await writeProfile("me/avatar", "POST",
                                           ["content_type": "image/png", "image_base64": png.base64EncodedString()])
        guard saved.owner == before.owner, saved.hasPhoto, saved.avatar != before.avatar,
              try await profilePhoto(saved) == png else { throw ProfileProblem.unverified }
        return saved
    }
}
