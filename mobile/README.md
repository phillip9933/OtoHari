> **Historical reference**
> For OtoHari 2.1, use the [native beta checklist](../docs/BETA_READINESS.md). The older build and submission instructions below do not apply to 2.1.

# OtoHari

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="brand/otohari-horizontal-lime.svg">
  <img src="brand/otohari-horizontal-black.svg" alt="OtoHari" width="260">
</picture>

OtoHari is an independent, unofficial music player for Android and iPhone. It connects to your own DroppedNeedle v3 server. The DroppedNeedle project does not develop or endorse OtoHari. Play music from your DN library, manage your queue and playlists, and request albums or songs from the same server. Android is the primary tested platform.

## Install OtoHari

Find the App Store listing or the stable Android APK in [Install](../README.md#install).

## Connect your phone

1. Enter the HTTPS address that opens DroppedNeedle. Include the path if your server uses one.
2. Choose **Continue in browser** or **Use browser sign-in**. Sign in to DroppedNeedle as usual, including through OIDC or authentik, then choose **Allow** to return to OtoHari.
3. Your phone verifies its device session with DN. If the connection drops, choose **Retry connection**. If the one-time code expires, restart browser sign-in.

In the Android APK and iPhone app, if your server only offers HTTP, enter the full address beginning with `http://` and check **Allow unencrypted HTTP for this server**. Anyone who can intercept the connection can read or modify passwords, session tokens, library data and audio. Use HTTPS whenever possible. The Google Play build and browser sign-in, including OIDC and Plex sign-in, require HTTPS.

On Android, expand **Proxy authentication** on the connection screen if your server is behind Cloudflare Access. Enter the client ID and secret from a service token allowed by a **Service Auth** policy. OtoHari stores that token on this device for the server’s HTTPS API and still requires a DroppedNeedle sign-in. If you use browser sign-in, the approval page also needs a Cloudflare policy that lets the browser user sign in. To replace a service token, enter the new pair on the connection screen. Choose **Forget saved token** to remove it from the device.

On stock DroppedNeedle 3.2 or later, an administrator registers OtoHari once under **Settings → Connect Apps → Sign-in from apps**. Use these settings for Android and iPhone.

| Setting | Value |
| --- | --- |
| Name | OtoHari |
| Client ID | `otohari` |
| Return address | `app.droppedneedle.mobile://connect` |
| Access type | Device session |

A reverse proxy must let the phone reach DN’s token and API endpoints. On older servers or servers without an OtoHari registration, use a DN password, Jellyfin sign-in where available, or an existing DN v3 device session token. Signing out closes the local session immediately and retries server revocation when connected. You can revoke a phone under **Profile → Sessions**. [DN App Connect guide](https://github.com/DroppedNeedle/DroppedNeedle/blob/v3.2.0/docs/app-connect.md)

## Update the Android app

On Android 8 or later, open **Settings → App → App updates**. You can also open Settings from the sign-in screen. Choose **Check for updates** to check the Android releases on GitHub. This works independently of your DroppedNeedle account.

The app checks the stable channel about once a day by default. Choose **Beta** to include prereleases, or enable **Download automatically on Wi-Fi** to have the APK ready for later. Open **App updates** to read the release notes, download the APK and install it. If Android asks for permission, allow installs from OtoHari, return to the app and tap **Install update**. Android asks you to confirm the installation.

## Find a setting or change language

Use **Search settings** below the navigation shortcuts. Search in the current app language, English or Japanese for a feature such as “fade”, “キューの先読み” or “EQ”. Selecting a result opens its settings section. Administrator controls appear for administrators.

Under **Settings → App → App language**, choose **Device language**, **English**, **Français**, **Español**, **Deutsch**, **Italiano** or **日本語**. Android 13 and newer also offer this choice in the system’s per-app language settings. The new translations cover common screens and controls. Other app text uses English where a translation is unavailable. Your library’s titles, artist names and lyrics keep their original spelling.

The Settings menu opens with navigation shortcuts. Below them, search for a control such as **Wi-Fi stream quality**, **Playback speed** or **Offline mode**. Each result shows its location. Searching for **Sign out** takes you to the account’s sign-out button before you choose whether to use it.

## Customize your screens

Open **Settings → Appearance & layout** and choose Home, Library, Discover, or Now Playing. Each screen has its own saved layout. **Restore default layout** loads a fresh draft, **Save layout** applies it, and **Cancel** discards it.

By default, Home opens after sign-in and Offline music opens when the phone is disconnected or set to offline-only playback. On Home, combine Library and Discover sections, such as recently added albums, recently played songs, This week, or genres. In a screen’s editor, add or remove a section and use the arrows to reorder it. The sliders beside a section control its preview and display.

Each section can show its contents directly on the screen. Choose **List** or **Grid** and set **Columns** from one to six. Items divide the available width evenly, including on phones. **Row density** sets the spacing and **Preview rows** sets how many rows appear inline. For example, weekly picks can show two rows of six covers while Recently played uses one song per row. Tap an item to open it, or tap the section heading to browse the full collection with its filters and actions. Recently added and Recently played keep the preview visible while the full list refreshes. Going back restores your place in the feed.

Library shelves also work with music saved on this device. Add **Library genres** to Home or Library for a genre shelf. Saved song filters use local track details, and album or artist rules use matches DN has already confirmed. Recently added uses DN’s addition dates when available. Recently played and Discover recommendations need a connection.

Under **Radio stations**, tap a station to see its albums and tracks. **Play station** builds a playable queue from the music in your DN library.

On DN 3.2, **This week** shows your weekly set. Open it to explore more picks or save albums for **Later**. **Past weeks**, **Your taste**, and **What you told Discover** are available in the Home and Discover layout editors. **Daily mixes** play the tracks your library holds and let you open the other albums.

Add **By ear** to find tracks that sound like one in your library. Choose a track, compare its sound, or start a station and steer it with **More like this** and **Not this**. Enable sound analysis in DN’s web settings under **Library**. The server analyses the files in the background.

**Refresh recommendations** reads the latest Discover data on DN 3.2; the server rebuilds it automatically. On DN 3.1, it requests a rebuild. When a server upgrades, matching shelves take their old positions on Home and Discover.

On DN 3.3 or later, **Your Year** appears at the top of Home when your recap is ready. Dismiss the banner to hide it for that year on this device and DN account. A new year's recap appears automatically when available. To bring a dismissed banner back, open **Settings → Home layout → Restore Your Year banner**. You can also add **Your Year** to your **Discover layout**.

Open **Library → Your Year** to browse the calendar years DN has for your account, including after dismissing the Home banner. Opening a past year leaves your playback alone. **Compare years** lets you choose any two years DN lists, see both totals and their difference, and expand **Plays by month**. For a year still in progress, the monthly view also totals the same completed months in both years. If either year is below DN’s recap threshold, you can still compare their play counts.

**Play your recap** starts your highest-ranked available song. Swipe through the slides, or use the automatic slide control. On the final slide you can replay your top songs, save them as a private DN playlist, or share a portrait image. DN estimates listening minutes from track lengths. Genre rankings and artist-minute estimates use the songs in your recap with matching library metadata.

Open **Library → Mix Builder** to build a mix from up to eight artists or up to eight albums. Give it a name to save the recipe and play a fresh selection from your DN library. Use **Pin to Home** on a mix, station, playlist, smart playlist, genre, artist, album or track. On Home, **Arrange pins** changes their order or removes one. Pins belong to the signed-in account on this device. You can play the tracks available on the phone when offline. Android Auto also shows supported Home pins in the same order.

Open **Library** for Playlists, Artists, Albums, Tracks and Genres. Albums and playlists start as two-column grids, artists as three-column portraits, and tracks and genres as lists. Use the toolbar to sort, filter, search, select items, or switch views. **Collection options** controls the number of columns and spacing for that category. More items load as you scroll. Opening a detail and going back keeps your place. Recently added, Recently played and your saved filter shelves open directly from Library. The shelf-view icon beside the Library heading opens the full preview layout.

Search results can use a list or artwork grid. Use the display control beside the results to set the layout, grid columns and row spacing for each search category. The same choices apply to music saved on your device.

Album artwork fills the top of the album page. Shuffle or play from the action row, or tap a numbered track to start there. The **⋮** to the left of Shuffle opens album actions. On an artist page, **⋮** also holds the Home shortcuts for opening the artist and starting their radio station.

Share a song link to OtoHari from the Android share sheet, or paste it into Search. Your DN server resolves supported Spotify, Apple Music, Deezer and YouTube links. Play a library match, or request a missing recording and add it to an editable DN playlist. If your server cannot read a link, search by song title and artist.

For library albums, OtoHari uses the edition’s own artwork when DN reports it is available, then falls back to the release-group cover. Discover feedback and undo use the same account history as DN web. Older DN servers can still hide and restore albums.

When supported by DN, Discover records the picks you actually see, open or sample. Headphones beside a song or album outside your library open a provider sample when DN has one. Open an album to preview individual tracks. Drag the sample timeline to seek within the available clip, up to 30 seconds. Open **Account on DroppedNeedle → Listening → Discover history** to inspect ListenBrainz import status, restart an eligible import or open DN’s ZIP upload page. Forgetting Discover history asks for confirmation and applies to the whole account.

Home, Discover and Library layout edits apply to this device. Under each section’s display options, you can hide it and keep its place for later. DN still controls which recommendations and account content it supplies. Opening the full new releases or concerts list marks it as seen for the account. Open **Concert cities** in the concerts list to manage cities and search radii for both clients. Change your account photo under **Settings → Account → Profile**.

Under an artist’s **Songs**, the popularity sort orders matching recordings by ListenBrainz listens from DN. Unranked songs follow in title order. Open an artist in Library or Discover to filter their discography to albums, EPs or singles. In Library, the artist’s releases use the same list or grid, columns and row density as Albums. You can also change how each of the five Library categories looks from **Settings → Appearance & layout → Library layout**. The Library view lets you find other release types and records for which DN has no release type.

Use **Library → Show shelf view → New filtered section**, or set filters while browsing and choose **Save filters as section**. For a five-star songs shelf, choose Songs, set the minimum rating to five and give it a name. Add the saved section to Home or Library in either screen’s layout editor. The two placements share the saved criteria and can use different row counts and display styles.

Hold a library item to select it. While selecting, hold another item and drag through a range to add it. Starting on a selected item removes that range. Keep holding at the top or bottom edge to scroll faster. With a keyboard, use Shift+Space on a focused item to start selecting. Choose **Cancel selection** to finish. The actions at the top let you play your choices, play them next, add them to the queue or a playlist, or save them on the device. **Select loaded** selects the items displayed so far. Album and artist actions resolve their full track lists.

### Arrange the expanded player

Open **Settings → Appearance & layout → Now Playing layout** or **More actions → Edit player layout** from the player. The editor shows a sample album, song, queue and lyrics. You can edit with an empty queue or while your own music plays. Tap **Preview** to see the current draft at player size. **Back to editing** returns to the same spot with your edits in place. Android Back leaves the preview, then closes the open item editor or picker before exiting the editor. Leaving the editor returns you to the screen you opened it from. If the app restarts while you’re editing, reopen the editor to recover your unfinished layout. The live player changes when you choose **Save layout**. **Cancel** or Android Back from the main editor discards the draft.

The editor uses a 30-column, 40-row grid. Saved layouts from the 15-by-20 grid open at the same proportions. Tap an item to highlight it, then choose **Edit item** to see its options. Hold and drag the tile to move it, or drag its highlighted corner to resize. Pinch the editor canvas or use the zoom buttons for a closer view, up to 300%. Pan to reach another part of the grid. Tap the percentage to fit the full layout again. Choose **Add item** to fill free space. To put two items in the same column, select the first one and choose **Place another item underneath**. The rest of the layout stays in place.

The starter layout puts the cover above the title and artist, with a heart and **More actions** beside the title. The timeline, rating, playback controls, lyrics, audio output and queue sit below. To try it with an existing layout, choose **Restore default layout**, then **Preview**.

The item editor lets you set position and size in cells, padding in pixels, and alignment. Icons can fill their tile or use a fixed size. Actions can show a custom label above or below the icon. Track title, artist and album have separate line limits. Custom text accepts values such as `{artist} · {album}` or `{position}/{count}`.

**Undo** and **Redo** step through the open draft. **Layout library → Export** lets you share a layout as a QR image, JSON file or text. In **Import**, photograph a layout QR code, choose its image or open the JSON file. Review the elements, load the draft into the editor, then choose **Apply layout**. Large layouts can travel as files. Older row-based layouts open on the grid and keep playing in their original form until you save. File sharing works offline.

Set the playback bar to a standard line, animated wave or the song’s measured waveform. Elapsed time, track length and time remaining can each be shown independently. On Android the waveform uses the saved file when available. Otherwise, choosing that style can read an additional stream using your Wi-Fi or cellular profile. The seek bar stays available if a waveform cannot be read. Add **Audio quality** to show the playing format and any reported sample rate, bit depth or bitrate. If only the library format is known, the readout identifies it as the source.

In Now Playing, tap **More actions → Playback visualizer** to replace the artwork with live audio. For one-tap access, add the **Playback visualizer** button in the player layout editor. Choose **Stereo levels**, **Frequency spectrum**, **Mirrored bars**, **Radial spectrum** or **Level history** in the visualizer. The app remembers your choice. Tap **Show artwork** or the visualizer button again to return to the cover. Layouts without an artwork field open the visualizer full-screen. The displays measure decoded audio, including offline playback, on supported outputs.

Tap the quality badge or choose **More actions → Signal path** to see the library file, the stream actually opened, and the audio output. A 24-bit stream can have a different output format. Android reports the format it sends to the system. iPhone reports the active audio session rate and channel count. The system or a connected receiver can convert the audio after this point.

At normal speed, Android sends eligible high-resolution audio to the system as 32-bit float PCM. ReplayGain applies to the float samples, and the equalizer uses the same Android audio session. Playback uses the standard 16-bit path when the output rejects float PCM, the stream needs delay or padding trimmed, or playback runs at a different speed. Signal path shows which format the app is using.

When a synced lyric line contains word timestamps, the player highlights the current word and clears the highlight during a marked pause. Seeking the song updates the highlight in both the artwork view and the full-screen lyrics view. A line-timed lyric still follows the current line, and untimed lyrics can be read at any position.

Layouts are stored on the phone for each DN server and account. **Settings → Account → Account-wide content visibility** controls the account-wide visibility of DN’s Home and Discover content. Administrators can also configure sidebar visibility there. DN reports when a section depends on an unavailable integration.

## Listening and library coverage

| Area | On the phone |
| --- | --- |
| Library | Browse playlists, artists, albums, tracks and genres. Filter by device availability, rating, favorites or format where applicable. Open an artist for albums, guest appearances and credited songs. |
| Now Playing | Swipe down to minimize, up to open the queue, and down again from the queue to return. Tap the track title for details or the album or artist to open it in your library. Tap a star to rate a track. Tap the same star again to clear it. The Lyrics button switches the artwork to lyrics and back. Its layout setting can open full-screen lyrics instead. **More actions** opens favorites, ratings, playlists, downloads and other actions for the song. Open **Sleep timer** to choose 1–240 minutes or 1–99 tracks. **Finish last track** lets the playing song end after the countdown. Android media controls also work with the screen locked. |
| Queue | Play next, append, move or remove individual entries, shuffle or clear upcoming tracks without interrupting the current song, and repeat a song or the queue. Android restores the last queue paused at its saved position for the signed-in account. |
| Playlists | Create, rename and delete playlists, or import an M3U, M3U8 or CSV file and review which tracks DN matched. Add a song or album, reorder tracks, remove one occurrence of a repeated song, and share with viewers or editors. Under **New playlist**, enter a name and create an empty playlist to fill by hand, or choose **Smart playlist** to add rules and preview the tracks they match. Choose this device or, on DN 3.4, save a private minimum-rating playlist to your DN account. |
| Search and requests | Choose Top results, Artists, Albums, Songs, Genres or Playlists below the search box. Switching category keeps the query. Choose an album edition or request an individual recording. View active requests and history, withdraw eligible requests, and manage server downloads. The download queue groups activity by stage and shows status text, icons, progress and file counts when DN supplies them. Administrators can approve or reject requests. |
| Discover | Browse recommendations, genres, popular albums, trending artists and personal charts. Open an artist for releases and top songs. Follow artists to see new releases and concerts. Library radio builds a queue from DN files related to an artist, album or genre. |
| Account | In **Settings → Account → Account on DroppedNeedle**, change your display name, username, email, listening visibility, scrobble preferences and personal-mix settings. Inspect linked services or sign out another device. |

On a DN playlist you own, tap its cover or open **More options → Choose artwork** in the library. The cover is saved to DN and is visible to everyone who can open that playlist. Changes made on DN appear when you reopen the playlist in OtoHari. **Use automatic artwork** restores the album covers. If you chose a cover on this phone in an earlier version, **Use previous device artwork on DroppedNeedle** lets you share that image. Smart playlists are stored on the phone and keep their artwork there.

In **Library → Playlists**, tap the three dots beside a playlist and choose **Delete playlist**. Check the name and location before confirming. A device smart playlist is removed only from this device. Deleting a playlist on DroppedNeedle removes it for everyone who uses it. The songs stay in the library. Shared editing access alone does not grant permission to delete a playlist.

Open a DN playlist and choose **Export playlist** to save an M3U8 or CSV file. This also works for playlists shared with you as a viewer. For M3U8 you can set the path prefix to match the music folder on the receiving device. The app remembers it for this DN account. Android opens the system file picker so you can choose the destination. DN reports how many unavailable entries it skipped.

When importing a playlist, **Only songs already in the library** limits it to playable matches. Servers that support missing songs can keep the other entries, look up their albums, and show progress in the playlist. Owners and editors can request all eligible albums, a single album, or just an eligible song. DN applies the account’s quota and approval rules. DN 3.1 continues to import its local matches.

In **Requests**, switch between **Activity**, **Downloads**, and, for administrators, **Approvals**. Tap an album in Activity to open it, or use the three dots on a row for actions. Expand **Wanted watches** to see what DN is monitoring. You can filter and sort request history in place.

A playlist sent for approval appears as one card on supporting servers. Expand it to choose albums. The confirmation shows how many will be approved and how many will be rejected. Individual requests remain available on DN 3.1.

**Downloads** puts items needing a decision first, followed by in-progress transfers, queued work, scheduled retries, and download history. Tap a row marked **Review matches** or **Review held files** to open it. Match review groups candidates by how well they fit your download settings. Tap a candidate to inspect its files before choosing it.

**Review held files** opens files from that task inside the app. **Review all held files** opens the entries available to your account. Listen to the opening audio, inspect why a file was held, and select the files to act on. DN supplies the eligible actions. You can confirm a replacement or discard, and trusted listeners and administrators can match files to an album or check an edition. Edition review compares editions against the library, then retries the selected held files. Bulk imports, quality upgrades and advanced server administration are available under **App → Open in DN web app**.

A download in **Requests → Downloads** brings music into the DN server library. **Save offline** keeps a copy on the phone. Android reports playback to DN for listening history and linked scrobbling services when the server is reachable.

**Settings → Library → Library statistics** shows collection size, formats and favorites. Administrators can run library scans, view server diagnostics and manage release types. In **Edition preferences**, search for release statuses, formats and countries, then put them in priority order. In **Open in DN web app**, tap a group to reveal its links or search across the pages available to your role. Clearing the search restores the groups you had open. Account security, linking services, backups, plugins, matching, duplicates and bulk edits use the server’s browser interface. Album, artist and playlist details also link directly to their DN web pages.

The phone uses the device volume controls. On Android, **Settings → Playback → Sound → Equalizer** uses DN’s playback audio session. Available bands depend on the device. The mobile queue plays tracks regardless of their rating. Use rating filters in Library to choose what goes into a new queue.

On the Tracks page, **Play all** and **Shuffle all** can continue through the entire filtered collection. For a large library, the player loads the next 100 tracks as you listen and keeps up to 50 earlier tracks at each refill. Queue shows where you are in the whole collection. Saving the loaded queue to a playlist or editing its order uses the tracks currently on the phone. Android restores its place in the collection after you reopen the app.

In **Edit queue** or **Edit playlist**, drag a track by its grip, or tap the grip to enter an exact position. With a keyboard, use the arrow keys on the grip. Moving an entry keeps the current song playing, even when a playlist contains two copies.

On Android, pressing Play on a headset can resume your saved queue after the playback service has stopped. This works with the screen locked after the first device unlock. Open the signed-in app once after upgrading to make an older queue available to your headset.

### Build a smart playlist

From **Library → Playlists → New playlist**, enter a name and choose **Smart playlist**. **Add rule** opens the field picker. Choose a field, its condition and a value. Tap an existing rule to edit it. Use **Add group** when several conditions belong together. For example, choose a five-star rating, then add a group set to **Match any** with two genre rules, Rock and Punk. A song qualifies when it has five stars and either genre.

On DN 3.4, **Playlist options → Sync with DroppedNeedle** saves a private list you can edit in OtoHari or DN web. Add a minimum rating rule to make sync available. DN supplies the track order and membership. When editing a compatible device list, saving to the account creates a shared copy and keeps the original on this device. Open the copy marked **DroppedNeedle** for future shared edits.

Choose **This device** for combined rules, a custom sort or a track limit. **Playlist options** contains sorting and track count. New smart playlists can include up to 10,000 matching tracks. Existing lists keep their saved limit. A smaller cap such as 50 applies after the chosen sort. Shuffle plays those same matches in a fresh order. **Preview tracks** samples the result before you save. The first time you open a smart playlist, matches appear as DN returns them. The phone keeps the completed list for the next visit. After 15 minutes, opening it shows the saved tracks while DN checks for changes. Use **Refresh smart playlist** to check sooner. Changing its rules, sort or limit starts a new search. A pinned smart playlist opens the same list from Home. Offline playback uses available tracks on the device. Use **Play all** or **Shuffle all** to start a large playlist. Adding tracks to an existing queue still uses the mobile queue’s size limits.

In **Library → Tracks → Collection filters**, choose **Save as smart playlist** to keep the current rules, search and sort order. Name the playlist, then save. You can edit those filters again from the playlist.

## Saved queues

Open **Saved queues** from **Library → Saved queues** or the play queue’s Edit menu. Save, rename and delete queues on this device for the current DN account. Restoring a queue starts paused at the saved song and position with its repeat mode, shuffle order and Up Next selections. Offline, the player asks before skipping songs without a local copy. Fully loaded queues and staged smart playlists can contain up to 10,000 track occurrences.

## Playback and storage

In **Settings → Sound**, choose a **Music preset** for the signed-in listener. It stays on this phone and works offline. Enable **output EQ** to combine it with the current output's preset or custom bands. When both are active, the player adds their gains and reduces the combined peak to leave headroom. Set **Music preset** to **Off** to hear the output profile by itself.

Use **Shuffle playlist** to start a fresh order, including after closing and reopening the app. The phone remembers the last shuffle for recent selections on your DN account. If the same songs come up in the same order, it draws again whenever another order is possible. A song you added twice still plays twice. **Play** follows the saved playlist order.

In **Play queue**, shuffle the upcoming songs and tap the shuffle control again to restore their order. The playing song stays at its current position. **Restore previous queue** brings back the queue you replaced. Under **Settings → Playback → Play queue**, enable **Autoplay when the queue ends** to continue a finished queue with related songs from DN. You can also change this while viewing the queue.

**Play next** inserts a song immediately after the playing one. **Add to Up Next** puts it after your other picks, and **Add to queue** appends it to the end. The queue shows your picks under **Up Next** and the original album, playlist or library order below. You can choose a song twice, shuffle the underlying queue, or reopen the app and keep your picks in order. Choose **Similar tracks** in the queue to pick individual suggestions from DN.

In Now Playing, open **More actions → Fades for this song** to use the playback defaults, turn off fades, or set separate fade-in and fade-out times for the song. These choices stay on this device for the signed-in account and work offline. Choosing a song-specific transition skips smart overlap at either end of that song. Consecutive album tracks still play through their shared boundary gaplessly.

**Playback speed** is available in **Playback → Sound** and in **More actions** on the player. **Volume normalization** uses DN’s track or album loudness values for local playback. If the server lacks the loudness endpoint or a value is missing, OtoHari can use ReplayGain metadata from the queue or the audio file. Album mode uses track gain when album gain is missing. Songs with no available gain play at their original level. Under **Settings → Playback → Sound → Equalizer**, enable a separate preset for the connected output to recall its curve when you reconnect.

To move music between Android and the web, enable **Player handoff** in mobile Settings and in the web player's Profile on the same DN account. **Move queue there** and **Continue here** preserve the song, position, order and paused state for fully loaded queues of up to 2,000 local tracks. You can also pause, play or skip on the other device. Keep both players open and connected. This requires the matching DN server and web build.

**Settings → Playback → Streaming quality** has separate Wi-Fi and cellular profiles on this device for the signed-in DN account. Each can use the original file or request MP3 or Opus from 64 to 320 kbps. New accounts start with original audio on both connections. An earlier single quality setting becomes the starting point for both profiles. Each new track download checks the connection, including tracks already in the queue. When you switch between Wi-Fi and cellular, a healthy stream keeps playing. If the connection interrupts the song, the phone tries to resume the same queue entry at its playback position on the available network. Pausing cancels automatic recovery. Ethernet uses the Wi-Fi profile. An unknown transport uses the cellular profile.

DN’s web player has its own preference in **Settings → Personalize → Playback**. On iOS, AVFoundation uses MP3 at the requested bitrate if the device cannot play Ogg Opus. Converted tracks are staged privately for seeking.

The server’s **Settings → Connect Apps → On-the-fly transcoding** switch, ffmpeg and bitrate ceiling govern conversion for all clients. If DN falls back to an original, that file plays at its source bitrate. In **Playback → Track fades**, set **Fade in** and **Fade out** independently to Off, 0.5, 2, 4 or 8 seconds. Both start off on a new installation. Upgrading copies your previous fade length to both controls.

The native player leaves automatic transitions between consecutive tracks on the same album unfaded. This applies with **Smart fades** on or off. You can set **Maximum smart fade** from 2 to 12 seconds. The default is 8 seconds. The player measures the end of one song and the start of the next separately. It uses a short fade around the point where the music changes over, so a long quiet ending can overlap a strong opening without fading that opening in for several seconds. The overlap is limited to half the length of each song. On iPhone, when both tracks have a clear, similarly spaced beat, the player can also align them at the original tempo. With Smart fades on, **Fade in** and **Fade out** appear under **Fallback fades**. Their lengths apply at the start and end of a queue and when the device cannot prepare a transition. Cast and AirPlay receivers manage their own transitions.

On Android, choose **Save offline** on an album, track or selection to keep the music on the phone. **Availability** inside a Library category switches between all library music and tracks available offline on this device. The choice follows you across all five categories and is saved for this DN account on this device. Album and playlist details show how many tracks are playable in DN and how many are on this device. **Track availability** filters playback and selection. Offline music shows which files were downloaded, automatically saved or cached. Playlist editing uses the full order, including repeated tracks. After a restart, a saved album can show the last playable-track count DN reported and the date it was observed. If the phone has never seen a reliable total, or now has more tracks than DN last reported, it shows how many tracks are on the device. A regular playlist is available offline after its membership has been opened and at least one track saved. Use **Library → Offline music** to manage the files.

On Android, **Save offline** queues the selected songs on the device. Downloads continue when you leave the app. The queue waits for an allowed network and pauses for offline-only playback. Tap the download notification or open **Library → Offline music** to see the current song, check which files failed, retry them, or cancel the remaining downloads. Completed songs stay on the device. If Android stops the queue, you can retry it here. **Settings → Downloads & storage → Download preferences → Download notifications** shows whether Android allows progress notifications and opens the system control.

In **Settings → Downloads & storage → Download preferences**, choose **Keep a collection offline** to keep several playlists, artists, saved library filters, recent additions or favorites on Android. The app checks on return and Android schedules another check about every six hours on allowed networks. You can also update immediately. Songs shared across collections take one copy. Manual downloads stay on the device when you unpin a collection. A failed membership check preserves existing copies.

**Download quality** lets you keep originals or request MP3 or Opus at a chosen bitrate for new manual and automatic downloads. You can stream originals on Wi-Fi, stream at a different rate on cellular, and still keep compact downloads for travel. Existing complete downloads keep their format until removed and downloaded again.

Under **Downloads & storage**, choose **Offline mode and playback cache** to play only saved music or set the playback cache limit. **Download preferences** controls download quality and automatic collections. Manual downloads stay until you remove them. Playback cache keeps completed files under its own size limit. The player prefers a complete copy on the device. Each native offline download can hold up to 512 MiB. The browser preview handles audio files up to 256 MiB.

In **Settings → Downloads & storage → Offline mode and playback cache → Cache upcoming songs**, choose how many upcoming tracks to cache and a transfer speed for Wi-Fi and cellular separately. Both start off. Read-ahead uses the playback cache budget and the streaming quality for the current network. Enabling cellular read-ahead allows it to use mobile data while ordinary downloads remain restricted to unmetered connections.

**Include artwork, lyrics & waveforms** saves available cover art and lyrics alongside manual and automatic downloads. Waveforms can also be prepared from the downloaded audio. **Downloads & storage → Device storage → Refresh saved music** updates details from DN while preserving pending edits and the saved audio. To inspect the device’s status, open **Settings → App → Troubleshooting → Review report**. The preview contains app and OS versions, connection type, storage totals and pending activity counts. You choose whether to save the file or share it.

Cover artwork and lyrics you have opened have separate device caches. Under **Cover artwork**, choose up to 4 GiB or tap **Sync artist artwork** to refresh library portraits and available album-art mosaics from DN. Keep this screen open during a sync. It uses your selected cache limit and requires an online connection. Images that DN is still preparing are retried when viewed. **Downloads & storage → Device storage** shows usage and lets you change the limits or clear each cache for this account. Android’s lock screen and media notification can show a cover embedded in the saved song, even without a connection. Timed lyrics keep their seek controls offline. The browser preview uses IndexedDB for media and keeps sign-in in memory.

Timed lyrics follow the playing line inside the lyrics panel. Scroll to read ahead, then tap **Follow current line** to catch up. Tapping a timed line seeks to it and follows the song from there.

You can favorite or rate a saved song while offline. Library and device smart playlists use the change immediately. The app sends it back to the same DN account after it reconnects and you turn off offline-only playback. Offline music shows pending changes and lets you retry a failed sync.

On Android, **Settings → Account → Offline listening history** shows how many listens are waiting for DN. Turn off **Record offline listens** to pause recording and submission, or discard the pending listens. DN accepts offline listens for up to 14 days. If the phone sends a listen and loses the reply, it skips resending that listen to avoid counting it twice. That listen may be missing from your history.

Search also works without a connection. Its Songs, Artists, Albums, Genres and Playlists selectors use the completed music on this device. Opening a result keeps your search and place in the list. If DN stops responding while you’re on Wi-Fi, Search offers device results and a way to retry the server.

Use **More actions → Save offline** to keep the playing song. If it is already cached or automatically saved, keeping it makes it a manual download using the file on the phone. Tap **Downloaded** to manage that copy. To put the same button elsewhere, add the **Offline download** field in the Now Playing editor.

Use the cast icon in Now Playing or **Settings → Playback → Cast and audio output**. On Android, **Play on** lists Chromecast, Sonos and UPnP/DLNA speakers on your Wi-Fi together. Tap a speaker to play there or tap **Refresh speakers** to scan again. Use the eye button to hide a speaker on this phone. **Hidden speakers** lets you bring it back. Select **This device** to stop casting. Google Cast uses Google Play services. Keep the phone connected during playback. The receiver reads the current song from the phone, and the phone authenticates to DN. Stopping the cast returns the queue to the phone paused. Android also offers display mirroring. On iOS, the output button opens the system AirPlay picker.

## Android Auto, speakers and library shortcuts

Android Auto can browse your DN library, playlists, favorites and saved music, and find songs by voice. Under **Playlists → Smart playlists**, the car uses the match lists saved by the phone for the current account. Open the updated phone app once to sync existing playlists. When offline, the car shows the matching tracks available on the device. **Library → Pinned to Home** follows the order you set on the phone, including on dashboards that show only four navigation tabs. Track artwork is shared with the car through Android, including locally available covers during offline playback. Add the OtoHari widget from the Android launcher for playback controls. On Android, tapping the system media card or the widget title opens Now Playing and keeps the current playback state. Open a DN playlist in the app to pin a shortcut that returns to it under your account.

In **Play on → More output options**, Sonos rooms show their groups. Select a room to adjust its volume, join another group or leave a group. When a different speaker coordinates the group, OtoHari checks the group membership with both speakers and asks you to confirm the destination before sharing audio.

Search remembers queries on this device for each DN account and offers suggestions as you type. The alphabetical rail in Artists and Albums also works with saved music. Smart playlist rules can combine rating, genre, year, number of plays and days since the last play. Listening-history rules require per-account play statistics from the matching DN server.

## Change the appearance

Open **Settings → Appearance & layout → Themes** to choose DN’s **Dark**, **Light**, **Midnight** or **System**. The mobile build reads the web theme definitions. Dark and Midnight share a near-black background and lime accent. Dark uses a cream track list on album pages. Midnight uses a deep green track list with light lettering. The strip at the foot of each palette sample shows its album track-list color. System follows the phone’s appearance. Theme selections apply on this device.

**Album artwork background** lets you choose cover colors or Frosted glass for Now Playing or the entire app. Frosted glass blurs the current cover behind the controls. The setting starts off and falls back to your device theme when artwork is unavailable.

Under **Settings → Appearance & layout → Button style and transitions**, choose **Solid Theme Color** for opaque buttons and panels, **Glass** for a clear tint and reflective edge, or **Blur** for a frosted background with adjustable strength. Open **Navigation bar and start screen** to dock or float the navigation bar and pin up to five destinations, including individual Library categories and Settings. The menu icon on Home opens **Navigation**. Tap a destination there, or use the **Settings** groups below it. Choice menus open over the page, above or below the field according to the space available. Select an option to apply it, or tap the field again or press Back to close it. Pinning Settings to the bar moves Home’s shortcut there. **Screen transitions** sets the speed of page fades and player slides. Choose **Quick**, **Gentle** or **Off**. A drag still follows your finger with animations off or reduced motion enabled.

Tap the mini-player title or drag up from anywhere on the mini-player to open Now Playing. On Home you can also pull up from the heading or the end of the feed. Pull up on Now Playing to see the queue or down to return to browsing. Pull down from the top of the queue to return to the player. A vertical drag can start on a player button. A tap still uses the button and a horizontal swipe across the artwork or mini-player skips tracks.

During a slide, hold your finger still to pause it or move back to reverse it. After you let go, you can touch the moving screen to catch it again. Bottom sheets work the same way. Drag down on the handle, or on the sheet contents when they're scrolled to the top, to dismiss.

Under **Settings → Appearance & layout → Mini-player**, choose whether to show the cover and a track progress line. The second line can show the artist, album, both, or be hidden. The two positions beside Play/Pause can each hold Previous, Next or Queue, or be left empty. Opening Queue here and pressing Back takes you to the same place in your library. These choices are saved for this DN account on this device.

The seek bar shows available audio ahead of the playhead as a lighter track. In the animated style, the played portion tapers into the flat rail at the current position. Now Playing uses plain icons across all three surface styles. Active controls such as Lyrics and Repeat use the theme accent. The floating navigation bar and mini-player use a soft shadow over the content.

Choose **Start screen** under **Navigation bar and start screen** to open Home, Library or Now Playing when the app launches. **Now Playing** opens the restored song at its saved position and takes you to Library when the queue is empty. **Automatic** opens Home when connected and Offline music when offline. Each listener can choose a start screen for their DN server on this device.

Use **Import from DN profile** to copy your current DN theme to this device. For custom CSS, OtoHari imports compatible colors and corner radius. Under **Edit or share theme**, you can copy or paste a custom theme as JSON.

| Field | Values |
| --- | --- |
| `version` and `name` | Use version `1` and a name of 1 to 40 characters. |
| `colors` | Set `bg`, `surface`, `raised`, `text`, `muted`, `accent`, `on-accent`, and `line` to six-digit hex colors. |
| `corners` | A radius from 0 to 24 pixels. |
| `spacing` | A gap from 8 to 24 pixels. |
| `typeface` | Use `sans`, `system`, or `serif`. |

## Build and test

From `mobile/`, use the Node.js and pnpm versions in `package.json`. Install the mobile dependencies once for both the app and its shared DroppedNeedle sources.

```sh
pnpm install --frozen-lockfile
pnpm check
pnpm lint
pnpm format:check
pnpm exec playwright install chromium
pnpm test:journey
pnpm sync
```

For Android, install JDK 21 and Android SDK Platform 36. Run `./gradlew assembleDebug` from `android/`. The APK is at `android/app/build/outputs/apk/debug/app-debug.apk`. For iOS, open the project with `pnpm exec cap open ios` on a Mac with Xcode and select a simulator or device. Run `pnpm sync` after you change the Svelte app. The native build reads the copied bundle.

### Verify an unsigned Android build

Both Android release channels use R8 and resource shrinking. After copying the matching web build and running `:app:assembleRelease`, run the APK check from `mobile/` with the Android SDK and NDK installed.

```sh
python3 scripts/verify-android-release.py direct android/app/build/outputs/apk/release/app-release-unsigned.apk android/app/build/outputs/mapping/release/mapping.txt
```

For Play, build the web app with `--mode play`, pass `-Potohari.play=true` to Gradle and replace `direct` with `play` in the check. Also run the bundle check in the Android release workflow. Keep the matching `android/app/build/outputs/mapping/release/mapping.txt` privately with each build for crash diagnosis. Rebuilding a different channel overwrites this path.

### Prepare an Android GitHub release

Set the mobile package version and Android `versionName` to the same version, and increase `versionCode` for every release, including betas. Merge the reviewed release commit to protected `main`. A release maintainer runs **Android release checks** manually on `main` and enters the full independently approved commit SHA. Push the `android-v<version>` tag at that same commit for publication. Restrict creation of release tags and changes to `main` to the repository's approved release process.

On the signing machine, use GitHub CLI to retrieve and verify the artifact from that exact successful run. The verifier checks the repository, workflow, branch, approved SHA, and APK digest. Sign only the verified APK in the chosen output directory with the Android distribution identity.

```sh
node scripts/verify-android-candidate.mjs "$DN_ANDROID_RELEASE_RUN_ID" "$DN_ANDROID_RELEASE_COMMIT" verified-android
```

Release preparation uses the same two values to recheck CI provenance and compares the signed APK's contents with the verified unsigned APK. Python 3.11 or newer is required for this check. Publish the prepared APK and its SHA-256 checksum. Android requires the same signing identity for in-place updates. Debug builds are for device testing.

From `mobile/`, set `ANDROID_HOME` to your SDK directory. Set `DN_ANDROID_RELEASE_CERT_SHA256` to the trusted public distribution certificate’s SHA-256 fingerprint from your release configuration. The stable and beta channels use the same signing identity. Then run the following with the signed APK and an output directory of your choice.

```sh
pnpm android:prepare-update /path/to/signed.apk /path/to/release-assets
```

The command verifies the APK’s signing fingerprint, package, version and release build type against the Android source. It also checks the most recently published Android APK in each release feed, including betas. A new version must have a higher build code in every feed. Preparing an existing version for an unfinished mirror requires the same signed bytes. The command prints the tag, asset path, SHA-256 and destination repositories.

Keep the `android-v<version>` tag. Upload the two file arguments printed by the command with `gh release create` or `gh release upload`. The standard filenames are `otohari-android-<version>.apk` and `otohari-android-<version>.apk.sha256`. Mark beta releases as GitHub prereleases.

For the first stable release after 1.8.0, keep the printed `#otohari-android-<version>.apk` display label on the APK argument. That release alone needs the old download filename for installed updaters. Its checksum references the actual download filename. Upload exactly one APK, since the updater skips releases with multiple APKs. Publish this stable transition before the next beta and keep it available so older installations can upgrade through it. The updated app looks for the new filename on subsequent releases.

### Android release overlap

Installed 0.9.0 and older builds check the DroppedNeedle fork. Starting with 0.9.1, the Android app checks OtoHari. Publish each transition release to both repositories for about a week, through `1.0.0`. Build and sign the APK once. Publish it with its checksum on the fork, then mirror the signed files to OtoHari using the same tag and release channel. Verify the published assets have the same SHA-256. Test an in-place upgrade from the previous public APK and confirm that a subsequent update is offered from OtoHari. [OtoHari releases](https://github.com/phillip9933/OtoHari/releases) · [DroppedNeedle fork releases](https://github.com/phillip9933/DroppedNeedle/releases)

Publish releases after 1.0.0 to OtoHari only. Keep the final 1.0.0 release and APK on the fork so installations that miss the overlap can still upgrade and switch feeds later. Keep the existing Android application ID and signing certificate.

For each mirrored release, publish the signed APK and its checksum on the fork first. In the standalone repository, create the annotated Android tag on the equivalent release commit. Include a trailer on its own line, `Legacy-Source: <full commit SHA of the fork's Android tag>`. Pushing that tag runs **Mirror an Android release**. It verifies the package, version, distribution certificate and both asset digests before publishing the same files and channel here. To retry, run the workflow from `main` with the same tag. A mismatched public asset stops the mirror for inspection.

### iPhone releases

TestFlight uses the existing App Store Connect app, bundle ID and tester groups. Its distribution channel is independent of GitHub’s Android releases. Configure the new repository’s Apple signing environment before moving uploads there.

## How the clients fit together

The mobile app is a separate Svelte entry point. It shares the v3 contract, browser pairing format, theme colors, EQ preset curves and player handoff controls with the web frontend. The mobile build bundles its UI on the device. Browser pairing uses the DN web sign-in page. Handoff uses two account-scoped v3 routes on the matching Rust server. Recent-play smart rules use optional listening-history fields. For ReplayGain, OtoHari reads the upstream `GET /api/v3/library/tracks/{id}/loudness` endpoint and supports older servers that include ReplayGain fields in track, playlist or radio responses. An existing server can still provide library browsing and streaming.

Android uses a Media3 playback service. iOS uses AVQueuePlayer and a resource loader for authenticated byte-range requests. The native player owns the track queue. The Svelte view reads its current state when the user reopens the app. Native API and audio requests authenticate to the selected server. Native session credentials use Keychain or Android Keystore-backed storage. The web preview holds credentials in memory and fetches each track before play.

To check the native player, play a two-track album, lock the screen, and wait for track two. Pause from the lock screen, reopen the app, and check the title and play state. Also test seeking, a headset disconnect, a call interruption, and session revocation on the target OS.
