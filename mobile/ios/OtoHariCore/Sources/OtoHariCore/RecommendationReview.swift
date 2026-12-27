import Foundation

enum RecommendationOrigin: String, Sendable { case topPicks = "top_picks", deck }

public struct Recommendation: Sendable {
    let origin: RecommendationOrigin
    let group: String
    let artistID: String?
    public let title, artist: String
    public var coverTile: String { "group:" + group }
}

public struct RecommendationReview: Sendable {
    let pick: Recommendation
    public let legacy: Bool
    public let previous: [DiscoverAnswer]
    public let actions: [PickAction]

    init(_ pick: Recommendation, ledger: DiscoverLedger) {
        self.pick = pick
        legacy = ledger.legacy
        previous = ledger.items.filter {
            ($0.target == "album" && $0.targetMbid.lowercased() == pick.group) ||
                ($0.target == "artist" && $0.targetMbid.lowercased() == pick.artistID)
        }
        if !previous.isEmpty { actions = [] }
        else if legacy { actions = pick.artistID == nil ? [] : [.pass] }
        else { actions = PickAction.allCases.filter { $0 != .request && ($0 != .artist || pick.artistID != nil) } }
    }
}

public extension DroppedNeedle.LibrarySession {
    // A cached deck can still contain a pick dismissed from another client.
    func guidePage(_ guide: DiscoverGuide) async throws -> ExplorePage {
        guard guide.items.contains(where: { $0.recommendation != nil }) else {
            return ExplorePage(preview: guide)
        }
        do {
            let answers = try await feedbackLedger(allowLegacy: true).items
            let hidden = Set(answers.map { $0.target + ":" + $0.targetMbid.lowercased() })
            let items = guide.items.filter { item in
                guard let pick = item.recommendation else { return true }
                return !hidden.contains("album:" + pick.group) &&
                    !(pick.artistID.map { hidden.contains("artist:" + $0) } ?? false)
            }
            return ExplorePage(items: items, next: nil, notice: guide.notice)
        } catch DNError.signedOut { throw DNError.signedOut }
        catch is CancellationError { throw CancellationError() }
        catch {
            try Task.checkCancellation()
            let notice = [guide.notice, "Couldn’t check previous answers. Some picks may reappear."]
                .filter { !$0.isEmpty }.joined(separator: " · ")
            return ExplorePage(items: guide.items, next: nil, notice: notice)
        }
    }

    func reviewRecommendation(_ pick: Recommendation) async throws -> RecommendationReview {
        RecommendationReview(pick, ledger: try await feedbackLedger(allowLegacy: true))
    }

    func answerRecommendation(_ review: RecommendationReview, action: PickAction) async throws -> String {
        guard review.actions.contains(action) else { throw DNError.denied }
        let pick = review.pick
        let ledger = try await feedbackLedger(allowLegacy: true)
        guard review.legacy == ledger.legacy, RecommendationReview(pick, ledger: ledger).actions.contains(action)
        else { throw AnswerChanged() }
        if !ledger.legacy {
            return try await saveFeedback(pick.group, artistID: pick.artistID, artist: pick.artist, title: pick.title,
                                          origin: pick.origin.rawValue, action: action, existing: ledger.items)
        }
        guard let artistID = pick.artistID else { throw DNError.denied }
        let body = ["release_group_mbid": pick.group, "artist_mbid": artistID,
                    "release_name": pick.title, "artist_name": pick.artist]
        let reply = try await sendFeedback("discover/queue/ignore", payload: body)
        guard reply.status == 204 else { throw DNError.invalidResponse }
        return "Album hidden"
    }
}
