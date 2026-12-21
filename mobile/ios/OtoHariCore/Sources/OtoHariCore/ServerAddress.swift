import Foundation

/// Only a listener editing the phone form can choose HTTP. QR, redirects and imports never do.
public enum ServerAddress {
    public static let initial = "https://"

    private static func scheme(_ value: String) -> String? {
        [initial, "http://"].first { value.lowercased().hasPrefix($0) }
    }

    public static func edited(_ raw: String) -> String {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = scheme(value) else { return value }
        let rest = String(value.dropFirst(first.count))
        return scheme(rest) == nil ? value : rest
    }

    public static func switching(_ raw: String, allowHTTP: Bool) -> String {
        let value = edited(raw)
        return (allowHTTP ? "http://" : initial) + value.dropFirst(scheme(value)?.count ?? 0)
    }

    public static func resolved(_ raw: String) -> String {
        let value = edited(raw)
        return value.contains("://") ? value : initial + value
    }

    // Match only canonical dotted decimal RFC 1918 literals. Don't allow
    // abbreviated, octal, integer or URL-escaped representations.
    private static func privateIPv4(_ host: String) -> Bool {
        let fields = host.split(separator: ".", omittingEmptySubsequences: false)
        guard fields.count == 4 else { return false }
        let octets = fields.compactMap { field -> UInt8? in
            guard let byte = UInt8(field), String(byte) == field else { return nil }
            return byte
        }
        guard octets.count == 4 else { return false }
        return octets[0] == 10 ||
            (octets[0] == 172 && (16...31).contains(octets[1])) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    static func localHTTP(_ raw: String) -> Bool {
        guard let parts = URLComponents(string: raw), parts.scheme?.lowercased() == "http",
              let host = parts.host, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, (1...65535).contains(parts.port ?? 80),
              !raw.contains("%"), !raw.contains("\\"), !parts.percentEncodedPath.contains("%"),
              parts.path.split(separator: "/").allSatisfy({ validID(String($0)) }),
              let authority = raw.dropFirst(7).split(separator: "/", omittingEmptySubsequences: false).first,
              String(authority) == host + (parts.port.map { ":" + String($0) } ?? "")
        else { return false }
        return privateIPv4(host) || host.lowercased().range(of: #"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.]local\z"#,
                                     options: .regularExpression) != nil
    }
}
