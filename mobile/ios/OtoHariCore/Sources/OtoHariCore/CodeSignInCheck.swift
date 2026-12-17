/// A missing flag can mean an older server. An explicit false does not identify the cause.
public struct CodeSignInCheck: Sendable {
    public let phone, tv: Bool?
    private func label(_ value: Bool?) -> String {
        guard let value else { return "Not reported" }
        return value ? "Available" : "Off"
    }
    public var phoneStatus: String { "Phone (otohari) · " + label(phone) }
    public var tvStatus: String { "TV (otohari-tv) · " + label(tv) }
    public func guidance(television: Bool) -> String {
        if (television ? tv : phone) == true { return "This device can request a code. Go back and select Continue." }
        if phone == true || tv == true {
            let id = television ? "otohari-tv" : "otohari"
            return "In DN, check that \(id) is registered as a Device session with Sign in with a code enabled."
        }
        if phone == nil && tv == nil { return "This server doesn’t report code support. Check the DN version and app registrations." }
        return "Check Device session and Sign in with a code for each app in DN. Under Security, check the public HTTPS address. If there’s a proxy, make sure it forwards the host and HTTPS scheme and DN trusts its address."
    }
}
