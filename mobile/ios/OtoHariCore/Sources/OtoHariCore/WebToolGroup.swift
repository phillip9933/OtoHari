import Foundation

public struct WebToolGroup: Identifiable {
    public let title: String
    public let links: [(String, URL)]
    public var id: String { title }
}

public extension DroppedNeedle.LibrarySession {
    func webToolGroups(admin: Bool) -> [WebToolGroup] {
        guard !offlineOnly else { return [] }
        var result = [WebToolGroup(title: "Your account", links: webTools)]
        func group(_ title: String, _ links: [(String, String)]) {
            let routes = links.compactMap { name, path -> (String, URL)? in
                guard let url = URL(string: connectedAddress + "/" + path) else { return nil }
                return (name, url)
            }
            result.append(WebToolGroup(title: title, links: routes))
        }
        if admin {
            group("Library management", [
                ("Library settings and roots", "settings/library"),
                ("Manage library", "library/management"),
                ("Manage artists", "library/management/artists"),
                ("Operation history", "library/management/history"),
                ("Review matches", "library/review"),
                ("Unmatched files", "library/unmatched"),
                ("Duplicates", "library/duplicates"),
                ("Recycle bin", "library/recycle-bin"),
            ])
            group("Server setup", [
                ("Library", "settings?tab=library"),
                ("Editions", "settings?tab=editions"),
                ("Download client", "settings?tab=download-client"),
                ("Indexers and Prowlarr", "settings?tab=indexers"),
                ("Lidarr import", "settings?tab=lidarr-import"),
                ("Connected apps", "settings?tab=connect-apps"),
                ("Jellyfin", "settings?tab=jellyfin"),
                ("Navidrome", "settings?tab=navidrome"),
                ("Plex", "settings?tab=plex"),
                ("YouTube", "settings?tab=youtube"),
                ("Last.fm", "settings?tab=lastfm"),
                ("ListenBrainz", "settings?tab=listenbrainz"),
                ("Spotify", "settings?tab=spotify"),
                ("Live events", "settings?tab=events"),
                ("Get it", "settings?tab=get-it"),
            ])
            group("Server personalization", [
                ("Release types", "settings?tab=settings"),
                ("Web appearance", "settings?tab=appearance"),
                ("Music source", "settings?tab=music-source"),
                ("Sidebar", "settings?tab=sidebar"),
                ("Home", "settings?tab=home"),
                ("Discover", "settings?tab=discover"),
            ])
            group("System", [
                ("Cache", "settings?tab=cache"),
                ("MusicBrainz", "settings?tab=musicbrainz"),
                ("Users", "settings?tab=users"),
                ("Backups", "settings?tab=backups"),
                ("Security", "settings?tab=security"),
                ("Plugins", "settings?tab=plugins"),
                ("Wrapped API", "settings?tab=wrapped"),
                ("Diagnostics", "settings?tab=diagnostics"),
                ("Advanced", "settings?tab=advanced"),
                ("About server", "settings?tab=about"),
            ])
        } else {
            group("Content preferences", [
                ("Home", "settings?tab=home"),
                ("Discover", "settings?tab=discover"),
            ])
        }
        return result
    }
}
