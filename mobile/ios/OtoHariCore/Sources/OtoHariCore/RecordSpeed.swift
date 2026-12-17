import Foundation

/// Display only. Changes never adjust audio rate or take a PCM tap.
public struct RecordSpeed: Equatable, Sendable {
    public let key, title: String
    public let rpm: Double

    public static let normal = RecordSpeed(key: "lp", title: "33⅓ RPM", rpm: 100.0 / 3)
    public static let choices: [RecordSpeed] = {
        var speeds = [RecordSpeed(key: "off", title: "Stationary", rpm: 0)]
        for i in 5...45 {
            speeds.append(RecordSpeed(key: String(i), title: String(i) + " RPM", rpm: Double(i)))
            if i == 33 { speeds.append(normal) }
        }
        return speeds + [RecordSpeed(key: "ludicrous", title: "Ludicrous", rpm: 180)]
    }()

    static func layout(_ rpm: Double) -> RecordSpeed {
        choices.first { $0.rpm == rpm } ?? RecordSpeed(key: String(rpm), title: String(rpm) + " RPM", rpm: rpm)
    }

    public static func restore(_ key: String) -> RecordSpeed { choices.first { $0.key == key } ?? normal }

    public func advance(_ angle: Double, seconds: Double) -> Double {
        (angle + 6 * rpm * min(max(0, seconds), 0.1)).truncatingRemainder(dividingBy: 360)
    }

    // Pivot (870,166), spindle (418,515), arm length 571 in a 1000-unit square.
    public static func armAngle(_ progress: Double) -> Double {
        let radius = 349 - 169 * (progress.isFinite ? max(0, min(1, progress)) : 0)
        let distance = hypot(452.0, 349.0)
        let sweep = acos((distance * distance + 571 * 571 - radius * radius) / (2 * distance * 571))
        return (atan2(452.0, 349.0) - sweep) * 180 / .pi
    }
}
