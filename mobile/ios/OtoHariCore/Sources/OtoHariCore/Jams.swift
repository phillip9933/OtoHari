import Foundation

public struct JamInvite: Decodable, Equatable, Sendable {
    public let jamId, name, hostName: String
}
public struct JamPerson: Identifiable, Equatable, Sendable {
    public let id: Int64
    public let name, state: String
    public let host, guest, isMe: Bool
    public var privateName: Bool { isMe && (name == "No display name" || name.isEmpty) }
    public func label(profile: AccountProfile?) -> String {
        guard isMe else { return name }
        let local = privateName ? (profile?.name.trimmingCharacters(in: .whitespacesAndNewlines) ?? "") : name
        return local.isEmpty || local == "No display name" ? "You" : local + " (you)"
    }
    public var canAdmit: Bool { !host && !isMe && guest && state == "waiting" }
    public var canDismiss: Bool { !host && !isMe && (state == "joined" || state == "invited" || canAdmit) }
}
public struct JamSong: Identifiable, Sendable {
    public let id: Int64
    public let track: Track?
    public let requester: JamPerson?
}
public struct JamListener: Decodable, Identifiable, Sendable {
    public let id, displayName: String
}
public struct Jam: Sendable {
    public let id, name: String
    package let revision: Int64
    public let host, canSteer, playing, songsWait, membersSteer: Bool
    public let upcoming, waiting: [JamSong]
    fileprivate let people: Set<String>
    fileprivate let listener: String
    let clock: JamClock?
    let playerID: String
    public let participants: [JamPerson]
    let previousSong: JamSong?
    let asked: JamAsk?
}
public struct JamPlacement: Equatable, Sendable {
    public enum Direction: Sendable { case next, earlier, later }
    let id, after: Int64
    public let direction: Direction
}
public extension Jam {
    var approvableIDs: [Int64] { host ? waiting.filter { $0.track != nil }.map(\.id) : [] }
    var upNextIDs: [Int64] { host ? upcoming.dropFirst().map(\.id) : [] }

    // Only the unplayed suffix is editable. Repeated tracks have distinct song IDs.
    func canRemove(_ id: Int64) -> Bool {
        guard let song = upcoming.dropFirst().first(where: { $0.id == id }) ?? waiting.first(where: { $0.id == id })
        else { return false }
        return host || song.requester?.isMe == true
    }

    func moves(_ id: Int64) -> [JamPlacement] {
        guard host || membersSteer, let i = upcoming.firstIndex(where: { $0.id == id }), i > 0 else { return [] }
        var choices: [JamPlacement] = []
        if host && i > 2 { choices.append(JamPlacement(id: id, after: upcoming[0].id, direction: .next)) }
        if i > 1 { choices.append(JamPlacement(id: id, after: upcoming[i - 2].id, direction: .earlier)) }
        if i + 1 < upcoming.count { choices.append(JamPlacement(id: id, after: upcoming[i + 1].id, direction: .later)) }
        return choices
    }
}
public struct JamPage: Sendable {
    let session: UUID
    public let jam: Jam?
    public let invites: [JamInvite]
    public let myProfile: AccountProfile?
}
public enum JamAction {
    case start(QueueSnapshot), answer(JamInvite, join: Bool), invite(JamListener), add(Track, next: Bool = false)
    case approveAll([Int64]), clearUpcoming([Int64])
    case decline(Int64), requireApproval(Bool), allowSteering(Bool)
    case approve(Int64), skip(forward: Bool), seek(forward: Bool), leave
    case move(JamPlacement), remove(Int64), manage(JamPerson, admit: Bool)
}
public enum JamError: Error { case changed }

private struct JamDocument: Decodable {
    struct Person: Decodable {
        let id: Int64?
        let userId, name: String?
        let state: String
        let host: Bool
    }
    struct Song: Decodable { let id: Int64; let addedBy: Int64?; let track: Track }
    struct Playing: Decodable {
        let songId: Int64
        let isPlaying: Bool
        let player: String
        let atMs, positionMs: Int64?
        let asked: JamAsk?
    }
    struct Full: Decodable {
        let id, name: String
        let revision: Int64
        let nowMs: Int64?
        let membersSteer, songsWait: Bool
        let people: [Person]
        let songs: [Song]
        let queue, waiting: [Int64]
        let playing: Playing

        func snapshot(listener: String) throws -> Jam {
            let members = people.filter { $0.userId == listener && $0.state == "joined" }
            let all = queue + waiting
            let ids = Set(all)
            guard validID(id), revision > 0, members.count == 1, let me = members.first,
                  all.count <= 520, ids.count == all.count, ids.allSatisfy({ $0 > 0 }),
                  let index = queue.firstIndex(of: playing.songId) else { throw DNError.invalidResponse }
            var roster = [Int64: JamPerson]()
            var participants = [JamPerson]()
            for person in people {
                guard let number = person.id else { continue }
                guard number > 0, let name = person.name, roster[number] == nil else { throw DNError.invalidResponse }
                let member = JamPerson(id: number, name: name, state: person.state, host: person.host,
                                       guest: person.userId == nil, isMe: number == me.id)
                roster[number] = member
                participants.append(member)
            }
            var files = [Int64: JamSong]()
            for song in songs {
                guard ids.contains(song.id), files[song.id] == nil, validID(song.track.id),
                      validID(song.track.albumId) else { throw DNError.invalidResponse }
                files[song.id] = JamSong(id: song.id, track: song.track, requester: song.addedBy.flatMap { roster[$0] })
            }
            // Removed files still have positions. Repeated tracks have separate song IDs.
            func song(_ id: Int64) -> JamSong { files[id] ?? JamSong(id: id, track: nil, requester: nil) }
            var clock: JamClock?
            if let nowMs, let at = playing.atMs, let position = playing.positionMs {
                guard nowMs > 0, at > 0, (0...604800000).contains(position) else { throw DNError.invalidResponse }
                clock = JamClock(now: nowMs, at: at, position: position)
            }
            return Jam(id: id, name: name, revision: revision, host: me.host,
                       canSteer: playing.isPlaying && !playing.player.hasPrefix("app:") && (me.host || membersSteer),
                       playing: playing.isPlaying, songsWait: songsWait, membersSteer: membersSteer,
                       upcoming: queue[index...].map(song), waiting: waiting.map(song),
                       people: Set(people.compactMap(\.userId)), listener: listener, clock: clock,
                       playerID: playing.player, participants: participants, previousSong: queue[..<index].last(where: { files[$0] != nil }).map(song),
                       asked: playing.asked)
        }
    }
    let jam: Full?
    let invites: [JamInvite]
    enum CodingKeys: CodingKey { case jam, invites }
    init(from decoder: Decoder) throws {
        let doc = try decoder.container(keyedBy: CodingKeys.self)
        jam = try doc.decode(Full?.self, forKey: .jam)
        invites = try doc.decode([JamInvite].self, forKey: .invites)
        guard invites.allSatisfy({ validID($0.jamId) }) else { throw DNError.invalidResponse }
    }
}

public extension DroppedNeedle.LibrarySession {
    func jams(following: JamPage? = nil) async throws -> JamPage? {
        if let following, following.session != sessionScope { throw JamError.changed }
        let reply = try await client.fetch(request("jam"), 8_388_608)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let doc = try reply.decode(JamDocument.self)
        var current: Jam?
        var profile: AccountProfile?
        if let jam = doc.jam {
            if let listener = following?.jam?.listener {
                current = try jam.snapshot(listener: listener)
                profile = following?.myProfile
            } else {
                let me = try await read("me")
                guard let id = me["id"] as? String, !id.isEmpty else { throw DNError.invalidResponse }
                current = try jam.snapshot(listener: id)
                // Keep the private label and photo out of invitations, song credits and the shared roster.
                var own: Row = ["id": id, "display_name": me["display_name"] as? String ?? ""]
                own["avatar_url"] = me["avatar_url"] as? String
                profile = try? AccountProfile(row: own, scope: sessionScope)
            }
        }
        return JamPage(session: sessionScope, jam: current, invites: doc.invites, myProfile: profile)
    }

    func jamListeners(_ page: JamPage) async throws -> [JamListener] {
        guard page.session == sessionScope, let jam = page.jam, jam.host else { throw JamError.changed }
        return try await listenerDirectory().filter { !jam.people.contains($0.id) }
    }

    // Chosen display names only. This is independent of who is online.
    internal func listenerDirectory() async throws -> [JamListener] {
        struct Directory: Decodable { let users: [JamListener] }
        let reply = try await client.fetch(request("users/directory"), 8_388_608)
        if reply.status == 401 { throw DNError.signedOut }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try reply.decode(Directory.self).users.filter { validID($0.id) }
    }

    // Most Jam routes implicitly target the current membership. Recheck it before
    // writing once and reload the full snapshot, since replies can be partial.
    func changeJam(_ page: JamPage, _ action: JamAction) async throws -> JamPage {
        guard page.session == sessionScope, let latest = try await jams(),
              latest.jam?.id == page.jam?.id, latest.jam?.revision == page.jam?.revision,
              latest.jam?.host == page.jam?.host else { throw JamError.changed }
        let jam = latest.jam
        var call = request("jam")
        var method = "POST"
        var body: [String: Any]?
        switch action {
        case .answer(let invite, let join):
            guard latest.invites.contains(invite), !join || jam == nil else { throw JamError.changed }
            call = request("jam/invites", component: invite.jamId)
            method = join ? "POST" : "DELETE"
        case .start(let source):
            guard jam == nil, source.canShareOnDN else { throw JamError.changed }
            body = ["track_ids": source.tracks[source.index...].map(\.id), "player": UUID().uuidString,
                    "position_ms": source.offsetMs, "is_playing": false]
        case .invite(let listener):
            guard let jam, jam.host, !jam.people.contains(listener.id) else { throw JamError.changed }
            call = request("jam/invites")
            body = ["user_ids": [listener.id]]
        case .add(let track, let next):
            guard let jam, !next || jam.host, validID(track.id) else { throw JamError.changed }
            call = request("jam/songs")
            body = ["track_ids": [track.id]]
            if next { body?["next"] = true }
        case .approveAll(let ids):
            guard !ids.isEmpty, ids == jam?.approvableIDs else { throw JamError.changed }
            call = request("jam/songs/place")
            body = ["song_ids": ids]
        case .clearUpcoming(let ids):
            guard !ids.isEmpty, ids == jam?.upNextIDs else { throw JamError.changed }
            call = request("jam/songs")
            method = "DELETE"
            body = ["song_ids": ids]
        case .approve(let id):
            guard let jam, jam.host, jam.waiting.contains(where: { $0.id == id && $0.track != nil })
            else { throw JamError.changed }
            call = request("jam/songs/place")
            body = ["song_ids": [id]]
        case .decline(let id):
            guard let jam, jam.host, jam.waiting.contains(where: { $0.id == id }) else { throw JamError.changed }
            call = request("jam/songs")
            method = "DELETE"
            body = ["song_ids": [id]]
        case .requireApproval(let enabled):
            guard jam?.host == true else { throw JamError.changed }
            method = "PATCH"
            body = ["songs_wait": enabled]
        case .allowSteering(let enabled):
            guard jam?.host == true else { throw JamError.changed }
            method = "PATCH"
            body = ["members_steer": enabled]
        case .skip, .seek:
            guard let jam, let shown = page.jam else { throw JamError.changed }
            return try await steerJam(latest, shown: shown, jam: jam, action: action)
        case .move(let move):
            guard jam?.moves(move.id).contains(move) == true else { throw JamError.changed }
            call = request("jam/songs/place")
            body = ["song_ids": [move.id], "after": move.after]
        case .remove(let id):
            guard jam?.canRemove(id) == true else { throw JamError.changed }
            call = request("jam/songs")
            method = "DELETE"
            body = ["song_ids": [id]]
        case .manage(let person, let admit):
            guard let jam, jam.host, jam.participants.contains(person),
                  admit ? person.canAdmit : person.canDismiss else { throw JamError.changed }
            call = request("jam/people", component: String(person.id))
            method = admit ? "POST" : "DELETE"
        case .leave:
            guard jam != nil else { throw JamError.changed }
            method = "DELETE"
        }
        call.httpMethod = method
        if let body {
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        try Task.checkCancellation()
        let result = try await client.fetch(call, 8_388_608)
        guard [200, 201, 204].contains(result.status) else { throw JamError.changed }
        try Task.checkCancellation()
        guard let after = try await jams() else { throw JamError.changed }
        func updated() throws -> Jam {
            guard let jam, let live = after.jam, live.id == jam.id, live.revision > jam.revision else { throw JamError.changed }
            return live
        }
        switch action {
        case .add(let track, true):
            guard let jam, let added = try updated().upcoming.dropFirst().first, added.track?.id == track.id,
                  !(jam.upcoming + jam.waiting).contains(where: { $0.id == added.id }) else { throw JamError.changed }
        case .approveAll(let ids):
            let approved = Set(try updated().upcoming.map(\.id))
            guard approved.isSuperset(of: ids) else { throw JamError.changed }
        case .clearUpcoming(let ids):
            let live = try updated()
            guard Set(ids).isDisjoint(with: (live.upcoming + live.waiting).map(\.id)) else { throw JamError.changed }
        case .move(let move):
            let songs = try updated().upcoming
            guard let index = songs.firstIndex(where: { $0.id == move.id }), index > 0,
                  songs[index - 1].id == move.after else { throw JamError.changed }
        case .remove(let id):
            let live = try updated()
            guard !(live.upcoming + live.waiting).contains(where: { $0.id == id }) else { throw JamError.changed }
        case .manage(let person, let admit):
            let member = try updated().participants.first { $0.id == person.id }
            guard admit ? member?.state == "joined" : member == nil else { throw JamError.changed }
        default: break
        }
        return after
    }
}
