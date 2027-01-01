import Foundation

/// Validated, device-local peaking EQ. Importing never enables processing.
public struct ParametricEQ: Equatable, Sendable {
    public struct Problem: Error, Equatable {
        public let line: Int
        public let reason: String
        init(_ line: Int, _ reason: String) { self.line = line; self.reason = reason }
    }

    public struct Band: Equatable, Sendable {
        public let number: Int
        public let enabled: Bool
        public let hz, gainDB, q: Double

        public init(number: Int, enabled: Bool, hz: Double, gainDB: Double, q: Double) throws {
            guard (1...10).contains(number) else { throw Problem(0, "number") }
            try checkValue(hz, 20, 20000, "frequency")
            try checkValue(gainDB, -12, 12, "gain")
            try checkValue(q, 0.1, 20, "q")
            self.number = number
            self.enabled = enabled
            self.hz = hz
            self.gainDB = gainDB
            self.q = q
        }
    }

    public var activeFilterCount: Int { bands.filter { $0.enabled && $0.gainDB != 0 }.count }
    public var headroomDB: Double {
        max(0, preampDB + bands.filter { $0.enabled }.reduce(0.0) { $0 + max(0, $1.gainDB) })
    }
    public let preampDB: Double
    public let bands: [Band]

    public init(preampDB: Double, bands: [Band]) throws {
        try Self.checkValue(preampDB, -12, 12, "preamp")
        guard Set(bands.map(\.number)).count == bands.count else { throw Problem(0, "duplicate") }
        self.preampDB = preampDB
        self.bands = bands
    }

    private static func checkValue(_ v: Double, _ lo: Double, _ hi: Double, _ field: String) throws {
        guard v.isFinite, v >= lo, v <= hi, (v * 1e6).rounded() / 1e6 == v else { throw Problem(0, field) }
    }

    private static func format(_ v: Double) -> String {
        let units = Int((abs(v) * 1e6).rounded())
        var fraction = String(String(1000000 + units % 1000000).dropFirst())
        while fraction.last == "0" { fraction.removeLast() }
        return (v < 0 ? "-" : "") + String(units / 1000000) + (fraction.isEmpty ? "" : "." + fraction)
    }

    public static func fitsProfile(_ text: String) -> Bool {
        text.utf8.count <= 16_384
    }

    /// Parse the complete file or throw. No partial result and no include resolution.
    public static func importAPO(_ text: String) throws -> ParametricEQ {
        guard fitsProfile(text) else { throw Problem(0, "size") }
        var preamp: Double?
        var bands = [Band]()
        let cleaned = String(text.dropFirst(text.first == "\u{FEFF}" ? 1 : 0))
            .replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        for (offset, raw) in cleaned.split(separator: "\n", omittingEmptySubsequences: false).enumerated() {
            let line = offset + 1
            guard raw.utf8.count <= 512 else { throw Problem(line, "size") }
            let content = raw.utf8.prefix { $0 != 35 }
            guard content.allSatisfy({ $0 == 9 || (32...126).contains($0) }) else { throw Problem(line, "syntax") }
            let p = String(decoding: content, as: UTF8.self).lowercased().split { $0 == " " || $0 == "\t" }
            guard !p.isEmpty else { continue }
            func number(_ i: Int) throws -> Double {
                guard p[i].range(of: #"^[+-]?[0-9]{1,5}(?:\.[0-9]{1,6})?\z"#, options: .regularExpression) != nil,
                      let value = Double(p[i]) else { throw Problem(line, "number") }
                return value
            }
            do {
                if p.count == 3, p[0] == "preamp:", p[2] == "db" {
                    guard preamp == nil else { throw Problem(line, "duplicate") }
                    let value = try number(1)
                    try checkValue(value, -12, 12, "preamp")
                    preamp = value
                } else if p.count == 12, p[0] == "filter",
                          p[1].range(of: #"^(?:[1-9]|10):\z"#, options: .regularExpression) != nil,
                          let id = Int(p[1].dropLast()), p[2] == "on" || p[2] == "off",
                          p[3] == "pk", p[4] == "fc", p[6] == "hz", p[7] == "gain", p[9] == "db", p[10] == "q" {
                    guard !bands.contains(where: { $0.number == id }) else { throw Problem(line, "duplicate") }
                    bands.append(try Band(number: id, enabled: p[2] == "on", hz: number(5), gainDB: number(8), q: number(11)))
                } else { throw Problem(line, "syntax") }
            } catch let error as Problem { throw Problem(line, error.reason) }
        }
        guard !bands.isEmpty || preamp != nil else { throw Problem(0, "empty") }
        return try ParametricEQ(preampDB: preamp ?? 0, bands: bands)
    }

    public func exportAPO() -> String {
        var text = "Preamp: \(Self.format(preampDB)) dB\n"
        for b in bands {
            let state = b.enabled ? "ON" : "OFF"
            text += "Filter \(b.number): \(state) PK Fc \(Self.format(b.hz)) Hz Gain \(Self.format(b.gainDB)) dB Q \(Self.format(b.q))\n"
        }
        return text
    }

    public struct Section: Equatable, Sendable {
        public let b0, b1, b2, a2: Double
        public var a1: Double { b1 }
    }

    public enum Bypass: Equatable, Sendable { case disabled, flat, rate, nyquist, unstable }

    public struct Plan: Equatable, Sendable {
        public let bypass: Bypass?
        public let scale: Double
        public let sections: [Section]
        public let possibleBoostDB: Double
    }

    /// Prepare off the render thread. Unsafe rates bypass the whole profile, including its preamp.
    public func plan(sampleRate: Int, enabled: Bool = false) -> Plan {
        func bypass(_ reason: Bypass) -> Plan {
            Plan(bypass: reason, scale: 1, sections: [], possibleBoostDB: 0)
        }
        guard enabled else { return bypass(.disabled) }
        guard (8000...384000).contains(sampleRate) else { return bypass(.rate) }
        var sections = [Section]()
        var boost = preampDB
        for band in bands where band.enabled && band.gainDB != 0 {
            guard 2 * band.hz < Double(sampleRate) else { return bypass(.nyquist) }
            let omega = 2 * Double.pi * band.hz / Double(sampleRate)
            let a = pow(10, band.gainDB / 40)
            let alpha = sin(omega) / (2 * band.q)
            let a0 = 1 + alpha / a
            let section = Section(b0: (1 + alpha * a) / a0, b1: -2 * cos(omega) / a0,
                                  b2: (1 - alpha * a) / a0, a2: (1 - alpha / a) / a0)
            guard abs(section.a2) < 1 && abs(section.a1) < 1 + section.a2 else { return bypass(.unstable) }
            sections.append(section)
            boost += max(0, band.gainDB)
        }
        guard !sections.isEmpty || preampDB != 0 else { return bypass(.flat) }
        return Plan(bypass: nil, scale: pow(10, preampDB / 20), sections: sections, possibleBoostDB: max(0, boost))
    }

    public struct ResponsePoint: Equatable, Sendable {
        public let hz, db: Double
    }

    /// Filter shape at 48 kHz, independent of preamp and output headroom.
    public var filterResponse: [ResponsePoint] {
        let sampleRate = 48_000
        let sections = plan(sampleRate: sampleRate, enabled: true).sections
        var frequencies = Set((0...240).map { 20.0 * pow(1000.0, Double($0) / 240.0) })
        // A narrow peak can sit between adjacent log samples.
        for band in bands where band.enabled && band.gainDB != 0 { frequencies.insert(band.hz) }
        return frequencies.sorted().map { hz in
            let omega = 2 * Double.pi * hz / Double(sampleRate)
            let c = cos(omega), s = sin(omega)
            // Squared magnitude of c0*exp(iω) + c1 + c2*exp(-iω).
            func power(_ c0: Double, _ c1: Double, _ c2: Double) -> Double {
                let real = (c0 + c2) * c + c1
                let imag = (c0 - c2) * s
                return real * real + imag * imag
            }
            var db = 0.0
            for b in sections {
                db += 10 * log10(power(b.b0, b.b1, b.b2) / power(1, b.a1, b.a2))
            }
            return ResponsePoint(hz: hz, db: db)
        }
    }

    /// Reference render, one state vector per channel. Host applies the final limiter once.
    public final class Processor {
        private let plan: Plan
        private let channels: Int
        private var z1, z2: [Double]
        public init(plan: Plan, channels: Int) throws {
            guard (1...8).contains(channels) else { throw Problem(0, "channels") }
            self.plan = plan
            self.channels = channels
            z1 = Array(repeating: 0, count: channels * plan.sections.count)
            z2 = Array(repeating: 0, count: channels * plan.sections.count)
        }
        public func reset() {
            for i in z1.indices { z1[i] = 0; z2[i] = 0 }
        }
        public func sample(channel: Int, input: Double) -> Double {
            guard (0..<channels).contains(channel) else { return 0 }
            var x = input.isFinite ? input : 0
            for i in plan.sections.indices {
                let b = plan.sections[i]
                let j = channels * i + channel
                let y = b.b0 * x + z1[j]
                z1[j] = b.b1 * (x - y) + z2[j]
                z2[j] = b.b2 * x - b.a2 * y
                if !y.isFinite || !z1[j].isFinite || !z2[j].isFinite {
                    z1[j] = 0
                    z2[j] = 0
                    x = 0
                } else { x = y }
            }
            let out = x * plan.scale
            return out.isFinite ? out : 0
        }
    }
}
