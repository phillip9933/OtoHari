package app.otohari.core

data class WebToolGroup(val title: String, val links: List<Pair<String, String>>)

// Every route is fixed and relative to the configured server, including any proxy prefix.
fun DroppedNeedle.Session.webToolGroups(admin: Boolean, play: Boolean): List<WebToolGroup> {
    if (offlineOnly) return emptyList()
    return buildList {
        add(WebToolGroup("Your account", webTools))
        if (admin) {
            add(WebToolGroup("Library management", buildList {
                add("Library settings and roots" to "$connectedAddress/settings/library")
                add("Manage library" to "$connectedAddress/library/management")
                add("Manage artists" to "$connectedAddress/library/management/artists")
                add("Operation history" to "$connectedAddress/library/management/history")
                add("Review matches" to "$connectedAddress/library/review")
                add("Unmatched files" to "$connectedAddress/library/unmatched")
                add("Duplicates" to "$connectedAddress/library/duplicates")
                add("Recycle bin" to "$connectedAddress/library/recycle-bin")
            }))
            add(WebToolGroup("Server setup", buildList {
                add("Library" to "$connectedAddress/settings?tab=library")
                add("Editions" to "$connectedAddress/settings?tab=editions")
                if (!play) add("Download client" to "$connectedAddress/settings?tab=download-client")
                if (!play) add("Indexers and Prowlarr" to "$connectedAddress/settings?tab=indexers")
                if (!play) add("Lidarr import" to "$connectedAddress/settings?tab=lidarr-import")
                add("Connected apps" to "$connectedAddress/settings?tab=connect-apps")
                add("Jellyfin" to "$connectedAddress/settings?tab=jellyfin")
                add("Navidrome" to "$connectedAddress/settings?tab=navidrome")
                add("Plex" to "$connectedAddress/settings?tab=plex")
                if (!play) add("YouTube" to "$connectedAddress/settings?tab=youtube")
                add("Last.fm" to "$connectedAddress/settings?tab=lastfm")
                add("ListenBrainz" to "$connectedAddress/settings?tab=listenbrainz")
                add("Spotify" to "$connectedAddress/settings?tab=spotify")
                add("Live events" to "$connectedAddress/settings?tab=events")
                if (!play) add("Get it" to "$connectedAddress/settings?tab=get-it")
            }))
            add(WebToolGroup("Server personalization", buildList {
                add("Release types" to "$connectedAddress/settings?tab=settings")
                add("Web appearance" to "$connectedAddress/settings?tab=appearance")
                if (!play) add("Music source" to "$connectedAddress/settings?tab=music-source")
                add("Sidebar" to "$connectedAddress/settings?tab=sidebar")
                add("Home" to "$connectedAddress/settings?tab=home")
                add("Discover" to "$connectedAddress/settings?tab=discover")
            }))
            add(WebToolGroup("System", buildList {
                add("Cache" to "$connectedAddress/settings?tab=cache")
                add("MusicBrainz" to "$connectedAddress/settings?tab=musicbrainz")
                add("Users" to "$connectedAddress/settings?tab=users")
                add("Backups" to "$connectedAddress/settings?tab=backups")
                add("Security" to "$connectedAddress/settings?tab=security")
                add("Plugins" to "$connectedAddress/settings?tab=plugins")
                add("Wrapped API" to "$connectedAddress/settings?tab=wrapped")
                add("Diagnostics" to "$connectedAddress/settings?tab=diagnostics")
                add("Advanced" to "$connectedAddress/settings?tab=advanced")
                add("About server" to "$connectedAddress/settings?tab=about")
            }))
        } else {
            add(WebToolGroup("Content preferences", buildList {
                add("Home" to "$connectedAddress/settings?tab=home")
                add("Discover" to "$connectedAddress/settings?tab=discover")
            }))
        }
    }
}
