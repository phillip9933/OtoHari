import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private let citiesPath = "following/concerts/cities"
private let unsupportedCityStatus = [404, 405, 501]

public struct ConcertCity: Equatable, Sendable, Identifiable, Codable {
    public struct Point: Hashable, Sendable {
        let latitude: Double
        let longitude: Double
    }
    public let name: String
    public let countryCode: String?
    let latitude: Double
    let longitude: Double
    public fileprivate(set) var radius: Double
    public var id: Point { Point(latitude: latitude, longitude: longitude) }
    public var label: String { [name, countryCode].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ") }

    fileprivate enum CodingKeys: String, CodingKey, CaseIterable {
        case name = "city_name", countryCode = "country_code", latitude, longitude, radius = "radius_km"
    }

    fileprivate var valid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        (-90...90).contains(latitude) && (-180...180).contains(longitude) && (1...500).contains(radius)
    }
}

// Match DN’s Rust char count rather than UTF-16 storage units.
public func concertCityQuery(_ input: String) -> String? {
    let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
    return (2...100).contains(value.unicodeScalars.count) ? value : nil
}

public struct CitySuggestion: Decodable, Sendable {
    public let city: ConcertCity
    public let label: String

    private enum Key: String, CodingKey { case name, country, region, countryCode = "country_code", latitude, longitude }

    public init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: Key.self)
        let name = try row.decode(String.self, forKey: .name).trimmingCharacters(in: .whitespacesAndNewlines)
        let code = try row.decodeIfPresent(String.self, forKey: .countryCode)
        city = try ConcertCity(name: name, countryCode: code, latitude: row.decode(Double.self, forKey: .latitude),
                               longitude: row.decode(Double.self, forKey: .longitude), radius: 32)
        guard city.valid else { throw DNError.invalidResponse }
        let parts = try [name, row.decodeIfPresent(String.self, forKey: .region), row.decodeIfPresent(String.self, forKey: .country) ?? code]
        label = parts.compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }
}

public struct ConcertPlan: Sendable {
    private let original: [ConcertCity]
    public private(set) var items: [ConcertCity]
    public var dirty: Bool { original != items }
    public var full: Bool { items.count >= 50 }
    public func contains(_ city: ConcertCity) -> Bool { items.contains { $0.id == city.id } }
    public func radii(_ city: ConcertCity) -> [Double] {
        var values: Set<Double> = [16, 32, 80, 161, city.radius]
        if let old = original.first(where: { $0.id == city.id }) { values.insert(old.radius) }
        return values.sorted()
    }

    init(_ cities: [ConcertCity]) throws {
        guard cities.count <= 50, Set(cities.map(\.id)).count == cities.count,
              cities.allSatisfy(\.valid) else { throw DNError.invalidResponse }
        original = cities
        items = cities
    }

    public mutating func add(_ city: ConcertCity) {
        guard !full, !contains(city), city.valid else { return }
        guard let position = original.firstIndex(where: { $0.id == city.id }) else { items.append(city); return }
        let index = original.prefix(position).filter { contains($0) }.count
        items.insert(original[position], at: index)
    }

    public mutating func remove(_ city: ConcertCity) { items.removeAll { $0 == city } }

    public mutating func resize(_ city: ConcertCity, km: Double) {
        guard (1...500).contains(km), let index = items.firstIndex(of: city) else { return }
        items[index].radius = km
    }

    // DN replaces the entire list. Keep server ordering and unrelated edits, then append new cities in draft order.
    func merge(_ latest: [ConcertCity]) throws -> [ConcertCity] {
        var merged = latest
        let additions = items.filter { city in !original.contains { $0.id == city.id } }
        for city in original + additions {
            let before = original.first { $0.id == city.id }
            let desired = items.first { $0.id == city.id }
            let current = merged.first { $0.id == city.id }
            if before == desired || current == desired { continue }
            guard current == before else { throw AnswerChanged() }
            if let index = merged.firstIndex(where: { $0.id == city.id }) {
                if let desired { merged[index] = desired } else { merged.remove(at: index) }
            } else if let desired { merged.append(desired) }
        }
        guard merged.count <= 50 else { throw AnswerChanged() }
        return merged
    }
}

private struct SavedCities: Codable {
    let items: [ConcertCity]
    static func read(_ reply: Reply) throws -> ConcertPlan {
        let keys = Set(ConcertCity.CodingKeys.allCases.map(\.rawValue))
        guard reply.status == 200, let data = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let rows = data["items"] as? [Row], rows.count <= 50,
              rows.allSatisfy({ keys.isSuperset(of: $0.keys) }) else { throw DNError.invalidResponse }
        return try ConcertPlan(JSONDecoder().decode(Self.self, from: reply.data).items)
    }
}

public extension DroppedNeedle.LibrarySession {
    func concertCities() async throws -> ConcertPlan? {
        let reply = try await client.fetch(request(citiesPath), 262144)
        if unsupportedCityStatus.contains(reply.status) { return nil }
        return try SavedCities.read(reply)
    }

    func searchCities(_ input: String) async throws -> [CitySuggestion] {
        struct Results: Decodable { let items: [CitySuggestion] }
        guard let q = concertCityQuery(input) else { throw DNError.invalidResponse }
        let call = request("following/concerts/city-search", query: [.init(name: "q", value: q)])
        let reply = try await client.fetch(call, 262144)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        var ids = Set<ConcertCity.Point>()
        return try JSONDecoder().decode(Results.self, from: reply.data).items.filter { ids.insert($0.city.id).inserted }
    }

    func saveConcertCities(_ draft: ConcertPlan) async throws {
        guard draft.dirty else { return }
        guard let latest = try await concertCities()?.items else { throw AnswerChanged() }
        let merged = try draft.merge(latest)
        guard merged != latest else { return }
        var call = request(citiesPath)
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(SavedCities(items: merged))
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 262144)
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        guard try SavedCities.read(reply).items == merged else { throw DNError.invalidResponse }
    }

    /// Full lists only. Reading a Home or Discover preview must never clear an account badge.
    func markFollowingSeen(_ section: ExploreSection) async throws {
        struct Seen: Decodable { let count: Int }
        let path: String
        switch section {
        case .concerts: path = "following/concerts/seen"
        case .releases: path = "following/new-releases/seen"
        default: return
        }
        var call = request(path)
        call.httpMethod = "POST"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if unsupportedCityStatus.contains(reply.status) { return }
        guard reply.status == 200, try JSONDecoder().decode(Seen.self, from: reply.data).count >= 0 else {
            throw DNError.invalidResponse
        }
    }
}
