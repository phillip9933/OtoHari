import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// The setup QR holds a one-time key. Do not store it or include it in diagnostics.
public struct NearbyTV: Sendable, CustomStringConvertible {
    public let host: String
    let port: UInt16
    let key: Data
    public var description: String { "Nearby TV" }
    private var prefix: String { "OTOHARI-TV1:\(host):\(port):" }
    var qr: String { prefix + key.map { String(format: "%02x", $0) }.joined() }

    init(host: String, port: UInt16, key: Data) {
        self.host = host
        self.port = port
        self.key = key
    }

    public init?(scan: String) {
        let parts = scan.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 4, parts[0] == "OTOHARI-TV1",
              NearbyLAN.ip(String(parts[1])) != nil,
              let port = UInt16(parts[2]), port >= 10240, String(port) == parts[2],
              parts[3].utf8.count == 64, parts[3].utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { return nil }
        var bytes = Data()
        var hex = parts[3]
        while !hex.isEmpty {
            guard let byte = UInt8(hex.prefix(2), radix: 16) else { return nil }
            bytes.append(byte)
            hex = hex.dropFirst(2)
        }
        self.init(host: String(parts[1]), port: port, key: bytes)
    }

    // The combined box carries the random 12-byte nonce, ciphertext and 16-byte tag.
    // Bind direction, local endpoint and preceding nonce to every transfer.
    func seal(_ role: String, _ clear: Data, after previous: Data = Data()) throws -> Data {
        #if canImport(CryptoKit)
        let aad = Data((prefix + role).utf8) + previous.prefix(12)
        let box = try AES.GCM.seal(clear, using: SymmetricKey(data: key), authenticating: aad)
        guard let result = box.combined else { throw DNError.invalidResponse }
        return result
        #else
        throw DNError.unsupported
        #endif
    }

    func open(_ role: String, _ frame: Data, after previous: Data = Data()) throws -> Data {
        #if canImport(CryptoKit)
        let aad = Data((prefix + role).utf8) + previous.prefix(12)
        return try AES.GCM.open(AES.GCM.SealedBox(combined: frame),
                                using: SymmetricKey(data: key), authenticating: aad)
        #else
        throw DNError.unsupported
        #endif
    }

    public func send(address: String) async throws -> String {
        guard ServerQR.address(address) == address, let target = NearbyLAN.ip(host),
              let lan = NearbyLAN.active().first(where: { $0.neighbor(target) }) else { throw DNError.invalidServer }
        return try await NearbySocket.run { channel in
            try channel.bindLocal(lan.ip)
            try channel.connectTo(target, port: port)
            return try self.exchange(on: channel, address: address)
        }
    }

    func exchange(on channel: NearbySocket, address: String) throws -> String {
        let hello = try channel.read(32, seconds: 5)
        guard try open("hello", hello) == Data("OHv1".utf8),
              ServerQR.address(address) == address else { throw DNError.invalidResponse }
        let frame = try seal("server", Data(address.utf8) + Data(count: 1024 - address.utf8.count), after: hello)
        try channel.write(frame)
        let code = try open("code", channel.read(34, seconds: 85), after: frame)
        guard let digits = String(data: code, encoding: .ascii), let page = URL(string: address + "/connect/device"),
              let grant = ServerQR.approval(page.absoluteString + "#code=" + digits.prefix(3) + "-" + digits.suffix(3),
                                            page: page) else { throw DNError.invalidResponse }
        return grant.absoluteString
    }

    public static func receive(show: @escaping @MainActor @Sendable (String) -> Void) async throws -> NearbyOffer {
        guard let lan = NearbyLAN.active().first else { throw DNError.invalidServer }
        return try await NearbySocket.run { listener in
            let port = try listener.listenOn(lan.ip)
            guard port >= 10240 else { throw DNError.invalidServer }
            var random = SystemRandomNumberGenerator()
            let tv = NearbyTV(host: lan.host, port: port, key: Data((0..<32).map { _ in UInt8.random(in: 0...255, using: &random) }))
            DispatchQueue.main.async { show(tv.qr) }
            let end = ProcessInfo.processInfo.systemUptime + 120
            while ProcessInfo.processInfo.systemUptime < end {
                let (channel, peer) = try listener.next(until: end)
                guard lan.neighbor(peer) else { channel.closeNow(); continue }
                do {
                    let offer = try tv.accept(on: channel)
                    try listener.check()
                    guard ProcessInfo.processInfo.systemUptime < end else { throw DNError.expired }
                    return offer
                } catch { channel.closeNow() }
            }
            throw DNError.expired
        }
    }

    func accept(on channel: NearbySocket) throws -> NearbyOffer {
        let hello = try seal("hello", Data("OHv1".utf8))
        try channel.write(hello)
        let frame = try channel.read(1052, seconds: 4)
        let decoded = try open("server", frame, after: hello)
        let bytes = decoded.prefix(while: { $0 != 0 })
        guard decoded.dropFirst(bytes.count).allSatisfy({ $0 == 0 }),
              let text = String(data: bytes, encoding: .ascii),
              let address = ServerQR.address(text) else { throw DNError.invalidServer }
        return NearbyOffer(address: address, tv: self, channel: channel, sent: frame)
    }
}

public final class NearbyOffer: Sendable {
    public let address: String
    private let tv: NearbyTV
    private let channel: NearbySocket
    private let sent: Data
    private let expiry = ProcessInfo.processInfo.systemUptime + 65

    fileprivate init(address: String, tv: NearbyTV, channel: NearbySocket, sent: Data) {
        self.address = address
        self.tv = tv
        self.channel = channel
        self.sent = sent
    }

    public func cancel() { channel.closeNow() }
    public func reply(_ approval: Approval) async throws {
        defer { cancel() }
        guard ProcessInfo.processInfo.systemUptime < expiry, approval.address == address + "/connect/device",
              let page = URL(string: approval.address),
              ServerQR.approval(approval.address + "#code=" + approval.code, page: page) != nil
        else { throw DNError.invalidResponse }
        let data = try tv.seal("code", Data(approval.code.filter { $0 != "-" }.utf8), after: sent)
        try await channel.perform { try $0.write(data) }
    }
}
