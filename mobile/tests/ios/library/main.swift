// swiftc mobile/ios/App/App/{OfflineFiles,LibraryContinuation,PlaybackArchive}.swift mobile/tests/ios/library/main.swift -o /tmp/dn-library-test
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

func page(_ ids: [Int], total: Int, next: String?) throws -> LibraryTrackPage {
    let rows: [[String: Any]] = ids.map { ["id": "song-" + String($0), "title": "Song " + String($0),
        "album_title": "Fixture", "artist_name": "Player", "album_id": "a", "release_group_mbid": "group",
        "cover_available": $0 == 0, "art_missing": $0 == 2,
        "album_artist_id": "artist-a", "disc_number": 1, "track_number": $0, "format": "flac", "genre": "Folk", "year": 2020] }
    let json = try JSONSerialization.data(withJSONObject: ["items": rows, "total": total, "next": next as Any? ?? NSNull()])
    return try JSONDecoder().decode(LibraryTrackPage.self, from: json)
}
let total = 2301, cursor = "random+seed/200=α"
let first = try page(Array(0..<200), total: total, next: cursor)
var window = try first.items.map { try $0.track() }, seen = Set(window.map(\.id)), cursors: Set = [cursor]
precondition(window[0].artworkUrl == "/api/v3/library/albums/a/artwork?size=500")
precondition(window[1].artworkUrl == "/api/v3/covers/release-group/group?size=500")
precondition(window[2].artworkUrl == nil)
var state = LibraryContinuation(filters:["sort":"random","order":"asc","q":"a+b","favorites":"true"], after: cursor, loaded: 200, total: total)
try state.validate(window: window.map(\.id))
let deep = LibraryContinuation(filters: ["sort": "title", "order": "asc"], after: "cursor-860", loaded: 860, total: 1200)
try deep.validate(window: (830..<860).map { "deep-" + String($0) })
precondition(deep.loaded - 30 == 830)
let req = try state.request("https://fixture.example/dn", token:"private-fixture",restart:false)
let query = URLComponents(url:req.url!,resolvingAgainstBaseURL:false)!.queryItems!
precondition(req.url!.path == "/dn/api/v3/library/tracks" && req.url!.absoluteString.contains("%2B") && !req.url!.absoluteString.contains("private-fixture"))
precondition(query.first{$0.name=="after"}?.value == cursor && query.first{$0.name=="limit"}?.value == "100")
let directory = FileManager.default.temporaryDirectory.appendingPathComponent("dn-paged-" + UUID().uuidString)
defer { try? FileManager.default.removeItem(at: directory) }
let archive = try PlaybackArchive(folder: directory)
var largest = window.count
while state.loaded < total {
    let n = min(total, state.loaded + 100), next = n == total ? nil : "seed-" + String(n)
    let result = try state.accepting(page(Array(state.loaded..<n), total: total, next: next), existing: seen, cursors: cursors, restart: false)
    let pos = window.count - 26, keep = try LibraryContinuation.placement(current: pos, count: window.count, incoming: result.1.count, restart: false)
    let current = window[pos].id
    window = Array(window.dropFirst(keep.remove)) + result.1
    precondition(window[pos - keep.remove].id == current && pos - keep.remove == 50 && keep.firstNew > 50)
    seen.formUnion(result.1.map(\.id)); if let next { cursors.insert(next) }
    state = result.0; largest = max(largest, window.count)
    if state.loaded == 1000 {
        try archive.save(window,cursor:.init(revision:UUID(),index:50,position:32.5,repeatMode:"all"),continuation:state)
        let recovered = try archive.load()!
        precondition(recovered.cursor.position == 32.5 && recovered.continuation?.after == "seed-1000")
        precondition(recovered.continuation!.loaded - recovered.tracks.count == state.loaded - window.count)
    }
}
precondition(seen.count == total && largest <= 200 && state.after == nil)
let restart = try state.request("https://fixture.example/dn",token:"private-fixture",restart:true)
precondition(URLComponents(url:restart.url!,resolvingAgainstBaseURL:false)!.queryItems!.first{$0.name == "after"} == nil)
let new = try state.accepting(page(Array(0..<100), total: total, next: "seed-100"), existing: seen, cursors: cursors, restart: true)
precondition(new.0.loaded == 100 && new.1.first?.artworkUrl == "/api/v3/library/albums/a/artwork?size=500")
do { _ = try new.0.accepting(page([99,100],total:total,next:"seed-102"),existing:Set(new.1.map(\.id)),cursors:["seed-100"],restart:false); preconditionFailure("Duplicate accepted") } catch is OfflineFiles.Failure {}
do { _ = try new.0.accepting(page([100],total:total,next:"seed-100"),existing:[],cursors:["seed-100"],restart:false); preconditionFailure("Cursor loop accepted") } catch is OfflineFiles.Failure {}
do { _ = try new.0.accepting(page([100],total:2,next:nil),existing:[],cursors:[],restart:false); preconditionFailure("Changed total accepted") } catch is OfflineFiles.Failure {}

final class Reply: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        precondition(request.value(forHTTPHeaderField:"Authorization") == "Bearer private-fixture")
        let response = HTTPURLResponse(url:request.url!,statusCode:200,httpVersion:nil,headerFields:["Content-Type":"application/json"])!
        client?.urlProtocol(self,didReceive:response,cacheStoragePolicy:.notAllowed)
        client?.urlProtocol(self,didLoad:Data(#"{"items":[{"id":"stream","title":"Direct"}],"total":1,"next":null}"#.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [Reply.self]
let done = DispatchSemaphore(value: 0)
let fetch = LibraryPageLoad { result in
    guard case let .success(page) = result else { preconditionFailure("Failed to read the DN response") }
    precondition(page.items.first?.id == "stream"); done.signal()
}
fetch.start(req,configuration:config)
precondition(done.wait(timeout:.now()+3) == .success)
print("2,301-song bounded traversal, seeded shuffle, cursor recovery, response validation and authenticated transport passed.")

// Stage metadata in source order, including repeated library tracks. Nothing replaces the playing archive
// until every page has arrived and its initial playback window has been verified.
let smartID = UUID().uuidString.lowercased(), sourceCount = 10_000
let store = archive.smartFiles
func smartTrack(_ rank: Int) -> OfflineFiles.Track {
    let id = "song-" + String(rank / 2)
    return OfflineFiles.Track(id: id, title: "Occurrence " + String(rank), album: "Album", artist: "Artist", streamUrl: "/api/v3/stream/local/" + id, artworkUrl: nil, duration: nil)
}
func mustReject(_ operation: () throws -> Void) {
    do { try operation(); preconditionFailure("Invalid smart queue operation accepted") } catch {}
}
let reversed = Array((0..<sourceCount).reversed())
var smart = LibraryContinuation(filters: [:], after: "5030", loaded: 5030, total: sourceCount, smartSnapshot: smartID,
    smartOrder: Data(reversed.flatMap { [UInt8($0 >> 8), UInt8($0 & 255)] }).base64EncodedString(), smartShuffled: true)
for start in stride(from: 0, to: sourceCount, by: 100) {
    let rows = (start..<start + 100).map(smartTrack)
    try store.stage(id: smartID, start: start, total: sourceCount, tracks: rows, retaining: [])
    if start == 0 {
        try store.stage(id: smartID, start: start, total: sourceCount, tracks: rows, retaining: [])
        mustReject { try store.stage(id: smartID, start: 300, total: sourceCount, tracks: rows, retaining: []) }
        mustReject { try store.stage(id: smartID, start: 0, total: sourceCount, tracks: rows.reversed(), retaining: []) }
        mustReject { _ = try store.window(smart, from: 0, count: 51) }
        mustReject { try store.stage(id: "../another", start: 0, total: sourceCount, tracks: rows, retaining: []) }
        let oldQueue = try archive.load()
        precondition(oldQueue?.tracks.first?.smartIndex == nil && oldQueue?.cursor.position == 32.5)
    }
}
let smartWindow = try store.window(smart, from: 4979, count: 51)
precondition(smartWindow.map(\.smartIndex) == Array(reversed[4979..<5030]))
precondition(smartWindow.map(\.id) == reversed[4979..<5030].map { smartTrack($0).id })
try smart.validate(window: smartWindow.map(\.id))
try archive.save(smartWindow, cursor: .init(revision: UUID(), index: 25, position: 17.5, repeatMode: "all"), continuation: smart)
let reloaded = try PlaybackArchive(folder: directory), restarted = try reloaded.load()!
precondition(restarted.cursor.index == 25 && restarted.cursor.position == 17.5 && restarted.cursor.repeatMode == "all")
precondition(restarted.tracks.map(\.smartIndex) == smartWindow.map(\.smartIndex))
let another = SmartQueueFiles(root: directory.appendingPathComponent("other-account"))
mustReject { _ = try another.window(smart, from: 5030, count: 100) }
let deepPage = try reloaded.smartFiles.window(restarted.continuation!, from: 5030, count: 100)
precondition(deepPage.map(\.smartIndex) == Array(reversed[5030..<5130]))
let ids = try store.page(id: smartID, start: 5000, total: sourceCount).map(\.id)
precondition(ids == (5000..<5100).map { smartTrack($0).id })
try smart.toggleShuffle(displayed: smartWindow.map(\.smartIndex), keepThrough: 25, priority: [26])
let off = try smart.ranks()!
precondition(smart.smartShuffled == false && off.prefix(5006) == reversed.prefix(5006) && off.suffix(20).elementsEqual(4974..<4994))
let smartRestart = try store.window(smart, from: 0, count: 100)
precondition(smartRestart.count == 100)
var duplicateRanks = smart
duplicateRanks.smartOrder = Data(repeating: 0, count: sourceCount * 2).base64EncodedString()
mustReject { _ = try duplicateRanks.ranks() }
for _ in 0..<4 {
    try store.stage(id: UUID().uuidString.lowercased(), start: 0, total: 100, tracks: (0..<100).map(smartTrack), retaining: [smartID])
}
let keep = try FileManager.default.contentsOfDirectory(at: store.root, includingPropertiesForKeys:nil)
precondition(keep.count == 3)
try store.requireComplete(smartID, total: sourceCount)
print("10,000 staged occurrences, page retry, account isolation, shuffled refills, cold restore, bounded cleanup and original-order ID capture passed.")

let unfinished = UUID().uuidString.lowercased()
try store.stage(id: unfinished, start: 0, total: 101, tracks: (0..<100).map(smartTrack), retaining: [smartID])
try archive.discardStage(unfinished, retaining: [unfinished])
_ = try store.page(id: unfinished, start: 0, total: 101)
try archive.discardStage(unfinished, retaining: [])
try archive.discardStage(unfinished, retaining: [])
mustReject { _ = try store.page(id: unfinished, start: 0, total: 101) }
mustReject { try archive.discardStage("../another", retaining: []) }
try archive.discardStage(smartID, retaining: [])
try store.requireComplete(smartID, total: sourceCount)

// A superseded, failed or incomplete save must leave the last durable queue intact.
let newRevision = UUID()
let replacement = try PlaybackArchive.prepare(smartWindow,
    cursor: .init(revision: newRevision, index: 10, position: 0, repeatMode: "off"),
    continuation: restarted.continuation)
do { _ = try archive.stageReplacement(replacement) }
let afterCancel = try archive.load()
precondition(afterCancel?.cursor.revision == restarted.cursor.revision)
let failedSave = try archive.stageReplacement(replacement)
let temporary = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
    .first { $0.lastPathComponent.hasPrefix(".queue-") }!
try FileManager.default.removeItem(at: temporary)
mustReject { try failedSave.commit() }
let afterFailure = try archive.load()
precondition(afterFailure?.cursor.revision == restarted.cursor.revision)
let publish = try archive.stageReplacement(replacement)
try publish.commit()
mustReject { try publish.commit() }
let afterCommit = try archive.load()
precondition(afterCommit?.cursor.revision == newRevision && afterCommit?.cursor.index == 10)

var limited = store
limited.hasRoom = { _, _ in false }
let blocked = UUID().uuidString.lowercased()
mustReject { try limited.stage(id: blocked, start: 0, total: 101, tracks: (0..<100).map(smartTrack), retaining: [smartID]) }
precondition(!FileManager.default.fileExists(atPath: limited.root.appendingPathComponent(blocked).path))
try store.stage(id: blocked, start: 0, total: 101, tracks: (0..<100).map(smartTrack), retaining: [smartID])
mustReject { try limited.stage(id: blocked, start: 100, total: 101, tracks: [smartTrack(100)], retaining: [smartID]) }
mustReject { try limited.requireComplete(blocked, total: 101) }
try limited.discard(blocked, retaining: [smartID])
try store.requireComplete(smartID, total: sourceCount)
let bounded = SmartQueueFiles(root: directory.appendingPathComponent("bounded"))
var protectedIDs = Set<String>()
for _ in 0..<5 {
    let key = UUID().uuidString.lowercased()
    try bounded.stage(id: key, start: 0, total: 1, tracks: [smartTrack(0)], retaining: protectedIDs)
    protectedIDs.insert(key)
}
mustReject { try bounded.stage(id: UUID().uuidString.lowercased(), start: 0, total: 1, tracks: [smartTrack(0)], retaining: protectedIDs) }
for id in protectedIDs { try bounded.requireComplete(id, total: 1) }
print("Low-space refusal, incomplete queue rollback and retained snapshot budget passed.")
