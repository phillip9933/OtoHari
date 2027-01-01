import Foundation

/// Rebuild the song address from the identifiers accepted by DN. Never contact the shared host.
public enum SongLink {
    public static func present(_ text: String) -> Bool {
        text.range(of: #"(?:^|\s)(?:https?://|spotify:track:)"#, options: [.regularExpression, .caseInsensitive]) != nil
    }

    public static func extract(_ text: String) -> String? {
        guard text.utf16.count <= 8192 else { return nil }
        for word in text.split(whereSeparator: { $0.isWhitespace }) {
            if let address = parse(String(word)) { return address }
        }
        return nil
    }

    private static func parse(_ word: String) -> String? {
        func valid(_ value: String, _ pattern: String) -> Bool {
            value.range(of: "^" + pattern + #"\z"#, options: .regularExpression) != nil
        }
        let spotify = "[a-zA-Z0-9]{22}", store = "[0-9]{1,19}"
        if word.hasPrefix("spotify:track:") { return valid(String(word.dropFirst(14)), spotify) ? word : nil }
        guard word.lowercased().hasPrefix("https://"), !word.contains("\\"),
              word.rangeOfCharacter(from: .controlCharacters) == nil,
              let url = URLComponents(string: word), let host = url.host?.lowercased(),
              let authority = word.dropFirst(8).split(separator: "/", omittingEmptySubsequences: false).first?.lowercased(),
              authority == host || authority == host + ":443" else { return nil }
        let path = url.percentEncodedPath.split(separator: "/").map(String.init)
        guard let id = path.last, let first = path.first else { return nil }
        func query(_ name: String) -> String? { url.queryItems?.first { $0.name == name }?.value }
        switch host {
        case "spotify.link":
            guard valid(id, "[a-zA-Z0-9]{1,40}"), url.percentEncodedPath == "/" + id else { return nil }
            return "https://spotify.link/" + id
        case "open.spotify.com":
            guard valid(id, spotify), path.count == 2 || (path.count == 3 && first.hasPrefix("intl-")),
                  path[path.count - 2] == "track" else { return nil }
            return "https://open.spotify.com/track/" + id
        case "deezer.com", "www.deezer.com":
            guard (2...3).contains(path.count), path[path.count - 2] == "track", valid(id, store) else { return nil }
            return "https://www.deezer.com/track/" + id
        case "link.deezer.com":
            guard path.count == 2, first == "s", valid(id, "[a-zA-Z0-9]{1,40}") else { return nil }
            return "https://link.deezer.com/s/" + id
        case "music.apple.com", "geo.music.apple.com":
            guard valid(first, "[a-zA-Z]{2}"), path.count >= 2 else { return nil }
            let song = path[1] == "album" ? query("i") : (path[1] == "song" ? id : nil)
            guard let song, valid(song, store) else { return nil }
            return "https://music.apple.com/" + first.lowercased() + "/song/" + song
        case "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be":
            let code: String?
            if host == "youtu.be" { code = path.count == 1 ? id : nil }
            else if path == ["watch"] { code = query("v") }
            else if host != "music.youtube.com", path.count == 2, first == "shorts" { code = id }
            else { return nil }
            guard let code, valid(code, "[a-zA-Z0-9_-]{11}") else { return nil }
            return "https://youtu.be/" + code
        case "song.link":
            guard path.count == 2, ["s","i","d"].contains(first), valid(id, first == "s" ? spotify : store) else { return nil }
            return "https://song.link/" + first + "/" + id
        default: return nil
        }
    }

    static func notice(_ status: String) -> String? {
        switch status {
        case "read": return nil
        case "needs_spotify": return "Your DN administrator needs to enable Spotify for this link."
        case "no_match": return "No matching recording. Try searching by title and artist."
        case "unreadable": return "DN couldn’t read this song link."
        default: return "This server didn’t resolve the link. Try searching by title and artist."
        }
    }
}
