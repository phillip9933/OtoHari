import Foundation

/// Shipping v1 used one profile. Each valid v2 network replaces only its own fallback.
public struct EarlierStreaming: Sendable {
    public let wifi, cellular: StreamQuality?

    private struct Quality: Decodable {
        let format: String
        let rate: Int
        var value: StreamQuality? {
            guard StreamQuality.rates.contains(rate),
                  let codec = Codec.allCases.first(where: { $0.rawValue.lowercased() == format }) else { return nil }
            return StreamQuality(codec: codec, kbps: rate)
        }
    }

    private struct Profiles: Decodable {
        enum Keys: CodingKey { case wifi, cellular }
        let wifi, cellular: StreamQuality?
        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy: Keys.self)
            wifi = try? fields.decode(Quality.self, forKey: .wifi).value
            cellular = try? fields.decode(Quality.self, forKey: .cellular).value
        }
    }

    public init(legacy: String, profiles: String) {
        let decoder = JSONDecoder()
        let fallback = try? decoder.decode(Quality.self, from: Data(legacy.utf8)).value
        let saved = try? decoder.decode(Profiles.self, from: Data(profiles.utf8))
        wifi = saved?.wifi ?? fallback
        cellular = saved?.cellular ?? fallback
    }

    public static func available(_ prefs: UserDefaults, owner: String, cellular: Bool) -> Bool {
        prefs.object(forKey: owner + (cellular ? ".cellular" : ".wifi")) == nil
    }
}
