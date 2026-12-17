import XCTest
@testable import OtoHariCore

final class NearbyTVTests: XCTestCase {
    let qr = "OTOHARI-TV1:192.168.1.11:54321:000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"

    func testNearbyOnlyAcceptsExactPrivateDestinations() throws {
        let tv = try XCTUnwrap(NearbyTV(scan: qr))
        XCTAssertEqual(tv.qr, qr)
        for bad in ["127.0.0.1", "192.168.1.011", "169.254.1.1", "1.1.1.1", "172.32.0.1",
                    "music.example", "10.1", "localhost", "::1", "192.168.1.256"] {
            XCTAssertNil(NearbyTV(scan: qr.replacingOccurrences(of: tv.host, with: bad)))
        }
        for bad in [qr + "x", qr + "\n", String(qr.dropLast()), qr.replacingOccurrences(of: "54321", with: "00080"),
                    qr.replacingOccurrences(of: "54321", with: "70000"), qr.replacingOccurrences(of: "TV1", with: "TV2")] {
            XCTAssertNil(NearbyTV(scan: bad))
        }
        let lan = NearbyLAN(ip: 0xc0a80163, mask: 0xffffff80)
        XCTAssertTrue(lan.neighbor(try XCTUnwrap(NearbyLAN.ip(tv.host))))
        for ip in ["192.168.1.0", "192.168.1.99", "192.168.1.127", "192.168.1.128", "10.0.0.1"] {
            XCTAssertFalse(lan.neighbor(try XCTUnwrap(NearbyLAN.ip(ip))))
        }
    }

    func testPairingExcludesDownInterfacesAndSelfAssignedAddresses() {
        let ip: UInt32 = 0xc0a80163, mask: UInt32 = 0xffffff00
        let up: UInt32 = 0x1, running: UInt32 = 0x40
        XCTAssertNil(NearbyLAN.interface(ip: ip, mask: mask, flags: up))
        XCTAssertNil(NearbyLAN.interface(ip: ip, mask: mask, flags: running))
        XCTAssertNil(NearbyLAN.interface(ip: 0xa9fe0101, mask: mask, flags: up | running))
        XCTAssertNil(NearbyLAN.interface(ip: ip, mask: 0xff00ff00, flags: up | running))
        XCTAssertEqual(NearbyLAN.interface(ip: ip, mask: mask, flags: up | running)?.host, "192.168.1.99")
    }

    func testSocketCancellationWakesListener() async throws {
        let listener = try NearbySocket()
        _ = try listener.listenOn(0x7f000001)
        let start = ProcessInfo.processInfo.systemUptime
        let work = Task { try await listener.perform { try $0.next(until: start + 10) } }
        try await Task.sleep(nanoseconds: 20_000_000)
        work.cancel()
        do { _ = try await work.value; XCTFail() } catch is CancellationError {}
        XCTAssertLessThan(ProcessInfo.processInfo.systemUptime - start, 3)
    }

    #if canImport(CryptoKit)
    func testAndroidCompatibleFrames() throws {
        func bytes(_ text: String) -> Data {
            var hex = text[...]
            var data = Data()
            while !hex.isEmpty { data.append(UInt8(hex.prefix(2), radix: 16)!); hex = hex.dropFirst(2) }
            return data
        }
        let tv = try XCTUnwrap(NearbyTV(scan: qr))
        let hello = bytes("000102030405060708090a0b084aa02a5bf9a932623590cb9b133636568c85f7")
        XCTAssertEqual(try tv.open("hello", hello), Data("OHv1".utf8))
        let frame = bytes("18191a1b1c1d1e1f20212223525d0322e87da7bfd079e78f3386ec1e92b11859d2a1")
        XCTAssertEqual(try tv.open("code", frame, after: Data(12..<24)), Data("ABC234".utf8))
        XCTAssertThrowsError(try tv.open("code", frame, after: hello))
        XCTAssertThrowsError(try tv.open("server", frame, after: Data(12..<24)))
    }
    #endif
}
