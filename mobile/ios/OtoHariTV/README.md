# Apple TV, iPhone and iPad previews

Open `mobile/ios/OtoHariTV/OtoHariTV.xcodeproj` in Xcode and choose the
OtoHariTV scheme and a tvOS 16+ simulator. The project uses only the local
Swift package next to it. From mobile/ios, run the following checks on macOS.

```sh
swift test --package-path OtoHariCore
xcrun simctl list devices available
# Set TV_UDID and PHONE_UDID to the simulator IDs you want to use.
xcodebuild -project OtoHariTV/OtoHariTV.xcodeproj -scheme OtoHariTV \
  -configuration Debug -destination "platform=tvOS Simulator,id=$TV_UDID,arch=$(uname -m)" \
  ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY="-" build
xcodebuild -project OtoHariNative/OtoHariNative.xcodeproj -scheme OtoHariNative \
  -configuration Debug -destination "platform=iOS Simulator,id=$PHONE_UDID,arch=$(uname -m)" \
  ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY="-" build
```

For simulator launches use Xcode's ad hoc signature above. An unsigned tvOS
simulator build can fail to read Keychain on first launch. Check that a clean
install shows the server address and pairing controls. Keep the secure storage
error path intact. For compile-only device checks use a generic iOS or tvOS
destination with Release and `CODE_SIGNING_ALLOWED=NO`. A physical device still
needs a development signature and provisioning profile for its preview ID.

## Upgrade and relaunch checks

Update over 1.8 with a saved window on iPhone and iPad. Check both a saved login and a signed-out install. Confirm that the window opens to Home or a usable sign-in screen. Keep the app installed. Force-quit and relaunch twice, then repeat after a device lock and unlock. On a phone with a home indicator, scroll Home in floating and docked modes. Verify no text below the bar, reachable last row and tappable tabs.

## Simulator listening checks

Run from `mobile/ios` on a Mac with Python 3, OpenSSL, Xcode and an installed runtime for the selected platform. Leave port 37230 free. The test script creates its own simulator, generates temporary TLS keys and trusts its CA in that simulator alone. It serves two synthetic WAV tracks over loopback. The server mimics device approval after a pending poll. It never contacts a real DN account. Normal builds leave the server address empty after the HTTPS prefix.

Before starting a simulator, run `node SimulatorTests/verify-projects.mjs` from `mobile/ios` with the mobile dependencies installed. This checks the native widget and both projects’ shared playback modules, test sources and simulator targets.

Run the app test for each platform. Repeat the iOS run with `--password` before `--verify-advance` to exercise local password sign-in and Keychain restore. The fixture requires exactly one login across launches. The extra Swift flag selects the loopback server only in simulator builds. The script checks for one pairing and one counted play before automatic advance. The UI test checks the Home pin after launch, waits for the second track, pauses via touch or the TV remote and verifies the mini player’s title, elapsed time and paused state on another launch.

```sh
for platform in iOS tvOS; do
  if [ "$platform" = iOS ]; then scheme=OtoHariNative; else scheme=OtoHariTV; fi
  python3 ../scripts/simulator-listening.py --verify-advance "$platform" xcodebuild \
    -project "$scheme/$scheme.xcodeproj" -scheme "$scheme" -configuration Debug \
    -destination "platform=$platform Simulator,id=FIXTURE_UDID,arch=$(uname -m)" \
    'OTHER_SWIFT_FLAGS=$(inherited) -DOTOHARI_LOOPBACK_TEST' \
    -parallel-testing-enabled NO ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" \
    CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY="-" test || exit 1
done
```

For the AVFoundation test, use the local package in `mobile/ios/OtoHariCore`. Run `xcodebuild -list` and select its aggregate package scheme. Use the same fixture with the package test target to verify retry, speed changes, seek, automatic advance, listen eligibility and paused queue recovery independently of the UI. The fixture deliberately returns HTTP 404 for the first stream until the player enters its failure state. The test then enables that track, retries and checks the actual playback rate before and after advance.

```sh
cd OtoHariCore
suite=$(xcodebuild -list -json | python3 -c '
import json,sys
names = next(iter(json.load(sys.stdin).values()))["schemes"]
print(next(s for s in ("OtoHariCore-Package", "OtoHariCore") if s in names))')
for platform in iOS tvOS; do
  python3 ../../scripts/simulator-listening.py "$platform" xcodebuild \
    -scheme "$suite" \
    -destination "platform=$platform Simulator,id=FIXTURE_UDID,arch=$(uname -m)" \
    'OTHER_SWIFT_FLAGS=$(inherited) -DOTOHARI_LOOPBACK_TEST' \
    -only-testing:OtoHariCoreTests/SimulatorListeningTests \
    -parallel-testing-enabled NO ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" \
    CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY="-" test || exit 1
done
```

A successful test leaves no saved simulator or signing material. On a forced interruption, check for an abandoned simulator named `OtoHari listening test` before repeating.

## Ownership

- OtoHariCore holds DN device authorization, browsing, paging and credential-bound media requests. Its protocol tests run on macOS or Linux.
- OtoHariHome exposes SwiftUI Home sections, pin controls and an account-scoped model. It depends on OtoHariCore. Only iOS adds the OtoHariMigration resources for 1.8 imports.
- OtoHariPlayback owns an AVPlayer, per-track resource loader, queue recovery, audio session and iPhone lock-screen controls. Direct HTTP reads, conversion staging, seek ordering and queue recovery have portable tests. AVFoundation and Combine require Apple SDKs.
- OtoHariListening owns adaptive SwiftUI screens, pairing, device-only Keychain storage and scene lifecycle.
- OtoHariTV and OtoHariNative are launch targets. The latter is a separate iOS 16+ preview for phones and tablets.
- App remains the existing iOS application. Keep the Capacitor plugin as the phone's sole owner of playback until its service, CarPlay, reporting, fades, handoff and offline behavior are covered by parity tests. Adopt the Swift products incrementally behind that adapter. Do not run a parallel player on iPhone.

## Reusing Home on iPhone and iPad

Link the local OtoHariHome and OtoHariCore products. Create a HomeModel for the
signed-in view tree and connect it before loading Home. Use the same model
for the HomeEditor draft, shelf previews and the pin controls in Discover,
Library and Now Playing. Discard the model on sign-out.

Core's `HomeLayout` owns pin identity, edits and order. `BrowseSource` owns the
query and continuation for each selection. A song pin plays directly and a
collection opens its current contents. Each device keeps its own saved choices.

## Test session

1. Register `otohari-tv` in DN with device sessions and **Sign in with a code**. Use a non-admin test account and a trusted HTTPS URL accessible from both screens.
2. Enter the server address including any reverse proxy path. Scan the QR or type the short code at the displayed URL. Verify the name and code before approving in DN. Check cancellation, denial, expiry and older servers.
3. Check the listening behaviors below, then sign out and revoke the device in DN Profile → Sessions.

The bundle identifier is provisional. Verify on physical tvOS hardware before distribution.
The Swift package references the phone’s PlaybackHistory.swift, OfflineListenReplay.swift and OfflineListenJournal.swift through relative symlinks. OtoHariDSP includes the shipping DNPlayerDSP tap and headers from App/App.
Keep the mobile/ios directory together and preserve symlinks when transferring to a Mac.

## Shared preview behavior

### Set up a TV with your phone

1. Keep the TV and your signed-in phone on the same home network. Leave the TV address field empty to display a temporary setup QR.
2. On the phone, open **Settings → Devices & services → Scan TV QR code**. Check the address, select **Send address**, then check it on the TV and choose **Continue**. The TV asks that DN server for a sign-in code.
3. Compare the code on the TV with the phone. Check the server, app and device name before choosing **Allow**. A phone signed in using App Connect may need to open the DN approval page in the browser.
4. If the QR expires, select **Retry phone setup**. If the devices cannot reach one another, type the server address on the TV and continue with the regular DN QR or enter the code in a browser. Configure proxy access on the TV separately when required.

Nearby setup currently needs a shared private IPv4 subnet. Guest networks, VPNs and client isolation can prevent a connection. Keep the setup QR private. The phone sends only the server address and receives the public code. DN issues the TV its own session, which can be revoked independently.

### Connect a phone

On a phone, enter the HTTPS address or choose **Scan server QR code**. Scan the address shown in another phone’s **DN profile → Show server QR code** or open a QR image from Files. Only a plain HTTPS server address including the base path is supported. Check the address and tap **Continue**. A new scan clears any proxy credentials. OtoHari checks the server once for available sign-in methods. Confirm the address before signing in. Code sign-in takes priority, followed by browser SSO, a password and Plex. **Other sign-in methods** shows the remaining choices and manual device token entry. A server with only Jellyfin password access gets a Jellyfin button. Older registrations can still use the browser. **Change server** keeps the typed address and discards the method list. TV continues directly to code pairing when available.

For troubleshooting, enter your server address and select **Advanced settings → Check code sign-in**. Available means the server offers a code for that app. Off means the server explicitly declined. Not reported means the server omitted the flag. If this device is available, select **Back** and **Continue**. You can leave the other registration off. If only the other device is available, check the registration for this one. If both are off, check the registrations and HTTPS settings. After a change, use **Check again**, then **Back** and **Continue** to request a code.

For code pairing, register each client separately as a Device session with Sign in with a code enabled. In DN Security → Public address include the exact external HTTPS origin (scheme, host and any nonstandard port). Keep the base path in the app's server URL. Check `GET /api/v3/auth/providers?client_id=otohari` and the equivalent query for `otohari-tv` on that URL. Each eligible client should return `device_authorization: true`. When an enabled registration still returns false, check that DN recognizes the original host and HTTPS scheme. Behind a proxy, verify its actual address and header handling before setting `TRUSTED_PROXY_IPS`. A shared gateway address can represent multiple senders.

On DN 3.5 beta 1, HTTPS ends at the reverse proxy. Traefik can send HTTP to the DN service over an isolated Docker bridge on the same host. That bridge limits reachability. It does not encrypt the traffic. Use a stable address for Traefik on that bridge and list only that proxy address in DN's `TRUSTED_PROXY_IPS`. Keep the external Host and let Traefik set `X-Forwarded-Proto` from the incoming connection. The trust setting controls which headers DN accepts. It leaves the HTTP listener and any published LAN port unchanged. Check for direct clients before unpublishing that port. For a cross-host deployment, secure the backend connection separately.

Phones use the existing `otohari` client ID with device authorization enabled.
TVs use `otohari-tv`. Pair on a trusted HTTPS instance. Phones can open the
approval page in the browser, then resume the app. On a phone, **Use a password** uses the
local and Jellyfin methods returned by that server. Choose a method and verify the
HTTPS address before entering credentials. This creates a regular DN session.
Phones can also verify an existing DN device token on the selected server.
A failed code attempt never switches methods automatically. If the server advertises
Plex without device authorization, confirm the server first. Scan the Plex QR on TV
or open the browser from a phone. This creates a regular DN session.
On a phone with browser sign-in available, check the displayed
server and select **Continue in browser**. The existing DN Connect Apps entry
must use client ID `otohari`, credential kind Device session and redirect URI
`app.droppedneedle.mobile://connect`. The phone uses the system sign-in session
on iOS or a default browser supporting Auth Tabs on Android. If the browser
lacks Auth Tabs, choose a compatible browser or use another sign-in method.
The preview registers no global callback handler. Browser sign-in expires after
ten minutes. If the app process exits, start over. A proxy must allow the
browser to reach DN separately. Service credentials stay on API requests.

With a test account and both apps installed, verify cancellation, retry, a
reverse proxy base path, the correct server and account after approval, and
that the shipping app stays closed. Confirm a failed device code never opens
browser SSO and the TV still offers only device pairing or Plex.

Only sign in on a trusted device. The phone or TV keeps the session in protected storage until sign-out, expiry or revocation. It discards the password.
Sign-out removes the active login. The device vault
retains the session and any required proxy credentials for logout only. If DN
is unreachable, OtoHari retries while open and on return to the app. Use
**Retry server sign-out** on the connection screen to try immediately, or
remove the device in DN under **Profile → Sessions**. A confirmed logout
clears that entry. Retries expire after 30 days.

Test with two disposable servers. Disconnect from the first one before signing
out, reopen the app, then connect to the second. Restore access to the first
server and verify only its old device session ends. Restart and check that the
second server still opens with its own queue, artwork, pins and downloads.

- **Library** searches the selected category. Albums, album artists, tracks and favorites use paged server queries. Genre and playlist names are filtered locally. Opening a result plays or browses the full collection.
- **More** can insert a track next, append it to the loaded queue, open the album or find similar local music on servers with sound analysis. Pin a similarity list to run it again. Removing an upcoming entry uses its queue position so duplicates work.
- Favorite and star changes update the signed-in DN account. Reopen the track menu to fetch the latest rating. Pins and Home order remain device-local.
- **Lyrics** shows plain text or highlights timed lines. Select a timed line to seek. Turn off following to scroll independently.
- Test with a remote and touch separately. Check pairing cancellation, remembered sign-in after a cold start, multiple pages of search results, loading an album from a filtered list, repeated songs and a network interruption during sign-out.

## Before replacing the mobile clients

Keep the separate preview identifiers until data migration and feature parity
have been tested. Validate phone background playback, headset and lock-screen controls,
interruption recovery, queue restoration and large queues on hardware.
Then verify downloads and conversion on devices. Cover offline history, gapless playback,
ReplayGain and Smart Fade, casting, car integrations, widgets, playlist editing,
smart rules, requests, alternate sign-in, accessibility, themes and localization.
Exercise existing accounts and upgrades before replacing a shipping target.

## Listening checks

- Pin a track, an album, a playlist and a daily mix. In **Home → Edit Home**, move a pin up, unpin it or hide Recently Added. Reopen the same account, then try a different account. Pins and layout stay on this TV and are keyed by DN server and profile ID. Signing out clears credentials and the live queue but retains those preferences.
- **Discover** reads DN’s published sections. Check daily mixes, album shelves, artists and genres. Full-track playback uses library music. External matches have a separate sample player. A pinned daily mix follows its slot when reopened. Playlists reload by ID and skip entries without a playable local source.
- Open a Daily Mix with a new recommendation between two library tracks. Select the third row and confirm the queue contains the two library tracks with the second playing. Open a recommendation’s **Preview**, then **Album** and return. Verify focus, the queue and the current song. Try a mix of only recommendations. Confirm the covers remain on its Home pin after opening it and that Play and Shuffle are absent.
- Play an ordered list longer than 40 songs, jump near the end of the loaded queue and open a different tab. Check that paging continues from the original selection. Shuffle a filtered library with more than 40 tracks and check that the same random ordering and filters continue across pages. Recently Added shuffles only the loaded rows. Check Queue, repeat one, repeat all, previous, next, pause and seeking.
- Use a test account for real playback. The TV sends start, progress and stop to DN. Confirm a complete listen counts, a seek to the end does not, and playing the same song twice registers two separate listens. TV reporting is best effort while connected.
- On TV, expand Now Playing. Check the three upcoming songs, select one with the remote, open Full queue and return. Leaving the TV app should pause playback.
- On phones, scrub a seekable file. Lock the phone, skip a song and pause from the lock screen or headset. Reopen the player and verify that the same queue is active and only one stream is audible. Test a call and headphone removal separately.
- In Queue, jump to current, move a duplicate to play next, then remove only that occurrence. Playback should continue at the same position.
- Pause midway through a track and restart the app. Once the server confirms the account, the queue should reopen paused at that occurrence with repeat and paging intact. No play should be reported until music starts. Sign out, pair again and check that the live queue is gone. Temporary sessions skip queue storage.
- On a disposable test profile, make just one local archive (pins, Mix Builder saves or device smart playlists) unreadable. Reopen the app. Verify the other two collections remain editable and the last song is still paused at the saved position. Reopen again and compare the unreadable bytes to the original. Repeat for each archive.
- Recovery is best effort. A checkpoint includes display text, library IDs, query and paging state, never the authenticated stream request. It updates on queue changes, pause, backgrounding and every 30 seconds during playback. Ordinary queues and their undo records each support up to 10,000 tracks and 8 MiB. Station recovery retains the 5,000-track and 2 MiB limits and drops played history first. If the current and upcoming songs alone exceed either limit, recovery is skipped. iPhone stores the live queue under Application Support with backup excluded and protection until first unlock. With a remembered profile, verify the first open migrates its former Caches file, including Undo. Check that an existing unreadable checkpoint cannot restore a stale queue. tvOS still uses purgeable Caches storage. Offline listen replay is limited to remembered phone sessions.


## Downloads and TV shelves

Sign in on a phone. Save a track from **More → Download** or save the loaded rows of a collection. The count excludes duplicates and tracks already downloaded. The original file needs DN download permission, a known size of at most 1 GiB and a recognized audio header. Codec support depends on the device. Keep the app open for transfers. Leaving a screen preserves progress, while cancelling retains completed songs. Sign-out removes the device session’s copies.

In **Library → Downloads → Download settings**, confirm **Keep completed streams** starts off. Enable it on an unmetered connection. Play an original and a conversion through to the end. Check the server log for a download permission check and no second audio download. Skip a prepared track before it starts, then seek over the middle of another track. Verify that an unplayed preload and any incomplete file stay out of Downloads. Repeat with download permission denied. Playback should continue without saving a copy.

Reopen offline, play a cached song, keep a different one manually and select a cached song in an automatic collection. After refreshing the collection, clear the cache. Confirm manual and automatic copies remain alongside audio still in use and songs with pending edits. Recheck after switching accounts.

In **Download settings → Cache upcoming songs**, confirm both networks start off. With completed-stream caching off, enable two tracks on Wi-Fi at 128 KiB/s and leave cellular off. Play a long song in a mixed queue. Confirm the next two distinct songs in the two positions are cached in playback order and reopen offline. Test repeated songs, shuffle, repeat one and a sleep timer. Check server traffic during pause, sign-out, skipping, switching to cellular and clearing the cache. Verify the shared space limit, exclusions, protected files and normal playback when permission is denied. With a test data plan, explicitly enable one cellular track and check its rate separately. Check a late cache arrival during Smart Fade.

Open **Library → Downloads**, then try a cold launch without a network and open Downloads again. Search by title, artist or album, play, seek and shuffle. Confirm that removing a download leaves the server’s song untouched. Test cancellation, insufficient space, a truncated file and an account with downloading disabled.

On TV, browse Home, Discover, Albums and Playlists with left and right inside a shelf and up and down between shelves. Check the mini player, expand it and return. Play a daily mix straight from its card and pin it. Edit Home to move or remove the pin. The TV uses streaming and keeps downloads off the remote UI.


## More native listening checks

- In **Edit Home**, add Daily mixes, Radio stations, Playlists and a DN Home section. Move them, remove one, then reopen the same account. The order should persist independently of pins and the web layout. Only enabled sources are requested. An empty shelf can mean DN has no local matches or the account has hidden that section.
- Open a Discover station or **Genre radio**. Pin it and request a new radio mix. The plan should contain up to 25 distinct local files. Opening a station must leave the current song alone until you choose Play. Test a server without radio support.
- In **Settings**, choose different streaming formats for Wi-Fi and other networks. Test original, MP3 and Opus at 64 and 320 kbps. Switch networks during a song, then play another. Existing downloads should still use their saved audio. Check seeking an entry with missing duration from a weekly mix. Verify HTTP 409 fallback to original when conversion is disabled.
- Android seeks live conversions by time. Apple uses MP3 if the system cannot play Ogg Opus. Apple buffers non-range conversions to a private temporary file before playback, with a 96 MiB limit. Test a large file and a canceled download.
- Set a sleep timer from Now Playing. Try a countdown with and without finishing the current track, two repeats of the same track, cancellation, and a manual skip. Check that the lock screen and resuming playback after the timer work. Timers are session-only. The countdown tracks real elapsed time. A complete listen at 2× should count once while a seek to the end should not.
- Under **Queue → Saved queues**, save a fully loaded queue while playing the second occurrence of a repeated song. Check rename, switching queues, loading the exact occurrence, seek position, repeat mode and deletion. Saved queues are separate from the automatic checkpoint. They are scoped to this device, server and account, retain up to 10,000 loaded tracks and 8 MiB of metadata, and contain no stream credentials. Apple TV can evict saved data under storage pressure.
- On TV, page through Albums, open a card well beyond the first visible row, then press Back. Check that the loaded pages remain and focus returns to that card. Try a station pinned to Home and a nested selection from a track menu. Edit the Home rows after returning and check the new order.

- In **Settings**, change ReplayGain between Off, Track and Album. Compare tagged and untagged files, a missing analysis endpoint and a late response after a skip. Test EQ presets, individual bands, returning to Flat and disabling EQ. Check both speakers and Bluetooth. On Android, include Samsung FLAC, 24-bit output and a speed change. On iPhone, test switching to and from AirPlay.
- Turn on **Queue → Autoplay**. Finish the last track with repeat off. Only new local matches should start. Repeat with a sleep boundary, a paused or replaced queue, an empty result and a network failure. A failed or cancelled plan should leave the original queue intact. Test each profile independently.

- On TV, select **Seek** for a seekable track. Left and right adjust by five seconds, down and up by 30. Back should discard the change and Select should apply it once. Repeat while paused and let a song end while the picker is open.
- Add Favorite songs, Recently played albums, Rediscover and Never played to Home in a custom order. Select a favorite song to start that shelf at that song. Recently played albums open a local copy by ID, release group or an unambiguous recording with a matching album title. Check for missing sections on older servers and accounts with limited visibility.
- In Search, type at least two characters and pause. Check that suggestions use only DN library results and recent searches. Test a delayed reply by changing the text. Press Down on TV, choose a suggestion, then switch categories. Verify the submitted term stays in the field. Edit it and use Back to restore the previous search. Try a shared song URL and cancel. Confirm no request for that link and no new history entry.
- Submit searches for two listeners separately and reopen the app. All shows the most recent 12 terms per server and listener, with category and artist scope. Use Clear history on one account and verify the other stays intact. Repeat an earlier term in Search downloads while offline. Only downloaded music should be available. Verify the suggestions API and external providers receive no requests while typing. Broader catalog searches require Search beyond library.
- Under Artists, search with Album artists, Contributors and All. Page through results, open one artist, return to the same search and verify the scope stays selected.

- On TV use **Search**, or on phones use **Library → All**. Search for a title with a literal plus sign. Check artist and album shelves, playback, shuffle, song actions, pinning and Back from a detail. Switch to Tracks to narrow a search without typing again. Check that remote-only hits cannot enter playback.
- On a remembered phone session, download two songs and go offline before starting the first. Verify a full play adds one pending listen under Settings. Seeking to the end on the second should add none. Restart offline, pause reporting and reconnect. Turn reporting back on and confirm one submission with the original start time. Check discard and sign-out with a pending listen. A play that started online should never enter the offline journal. Claims are removed before sending to avoid duplicate plays after a lost reply.
- Start radio from an album, artist, playlist and genre, then use More on a song to compare Track radio and Radio by sound. Confirm both station modes can be pinned independently, produce new plans when reopened and only play local files. Albums and artists without MusicBrainz IDs should still open normally with no radio action. Back should return to the collection.
- Sign in on a phone, download some tracks, then save a queue that mixes downloaded and online tracks. Restart in airplane mode. Under Saved queues, enable Load downloaded tracks only. Confirm repeat entries keep the right play position, missing entries advance or wrap, and an empty match leaves playback unchanged. The toggle filters that load only. It does not disable streaming or change the saved queue. Reconnect, revoke the session and verify a rejected sign-in cannot use the offline profile fallback.

- Use a disposable DroppedNeedle account to create a playlist. Add the loaded tracks of a collection using More, then add a duplicate from Queue. Verify order and durations on the web. Pin it to Home, rename it, then move the second copy across an unavailable song. Remove only that copy. Confirm the pin keeps its place. Cancel deletion and then confirm deletion. Verify the pin disappears.
- While Manage playlist is open, change the order on the web and try to remove a song on the native client. Check that the native client asks to reload. A targeted edit checks the latest snapshot first, but the API does not support an atomic revision condition. If the reply is lost, check the server before repeating the edit. Verify generated and read-only playlists offer no track edits.

- Open Discover → Weekly picks and Later. Check pending or retained sets, expand Why, save a remote album for later and verify it on the web. Remove it in Later, then use Load more and check past week headings. An album needs a local library ID and confirmed membership for Play album. Confirm no external artwork or playback URL is fetched. Verify Back and remote playback controls during loading and after a server error.


## Catalog preview checks

- Open a song in Weekly exploration and move down from **Play if owned** to **Preview**. Verify Close starts focused on TV. Use the hardware Play/Pause key twice, then Close. Focus should return to the same Preview button and Up should reach Play if owned. Repeat from a Search result with remote Back, keeping the query and scroll position.
- With a queue paused partway through a track, try a result with no sample. Press fast-forward and Play/Pause. Neither should start the queue or change its position. Try **Resume queue** separately. On a phone, close a delayed sample and start the owned song immediately. The late response must not interrupt that song.

- With a queue playing, open a weekly album preview below the first screen. Use Back during loading. Verify the song keeps playing, the sample never starts later and remote focus returns to the same album. Repeat with the sample playing. Confirm Close leaves the queue paused, Resume queue continues the same song and the preview does not count as a listen. Verify the screen reader names the album and artist.

- In Search, paste a Spotify, Apple Music, YouTube, Deezer or song.link track link with a caption. Android phone also accepts a text share. Cancel and verify no lookup. Confirm and check that only the cleaned song address reaches DN. On Android TV verify Cancel starts focused and Back from results returns to Search. Older servers without link status should offer a title search.
- Check an owned result and a missing recording. Only the owned copy should play in full. Preview the missing song and cancel a request. Adding it to an editable playlist should create a missing entry without sending a download request. Test a competing web edit before confirming. Verify the server request separately with an eligible test account.
- Start a library queue, search All for an artist and choose **Search beyond library**. This calls DN with scope all. It can send the term to MusicBrainz. Verify library search remains local by default. Verify partial results offer a refresh, and returning keeps the original query.
- Select a remote album from Discover → Weekly picks and Later, then a track from the catalog. Preview looks up the artist and title through the same DN instance. Only the approved Deezer and iTunes delivery hosts receive anonymous sample requests. Clips are limited to 2 MiB in memory and play for up to 30 seconds.
- On TV try Play/Pause, the five-second controls, choosing a different clip and Back. On phones scrub a sample. Close during a slow lookup and background the app during playback. No sample should start after leaving. A missing or failed lookup should leave the queue playing. A ready sample pauses library playback. Resume queue returns to that position.
- Check the DN history with a test account. The weekly sample can send a sampled observation after playback starts. Verify no sample enters listen history, the queue, downloads or playback restoration. Try an old server without the observation route.

## Discover account checks

- Use a disposable DN account. Open Weekly picks → More and pass on one album, then choose Not this artist on another. Check My answers and the web app for the right targets. Verify Cancel leaves answers unchanged, and confirm Undo removes only the selected answer.
- Change one answer on the web before confirming Undo on the phone or TV. The app should ask you to check My answers. Refresh that screen and retry. A server without feedback history should leave the account unchanged. DN has no conditional write here, so two writes racing after the last read can still conflict.
- Choose Request album on an eligible pick. Verify a pending approval is identified, then undo an unrelated answer and check the request status is still shown. Past weeks should have no account action menu. Check Back with the remote from each menu, My answers and weekly picks.
- In Discover → Requests, check My active with requests belonging to two accounts. Only the listener’s own active requests should be shown. Check History against the web client with the same role. Try Next, Previous and Refresh. Check remote focus on long lists and Back during slow loads.
- Compare Waiting for release selection with Awaiting approval. For an album and an exact track, open Review, inspect the matches and file list, then use Back to return without a change. A policy exception should show the reason and Download anyway. Confirm only with disposable sample media. Check a normal selection, Keep watching and Stop search with separate searches.
- Pick a match on the web first. A stale phone or TV selection must return to request status without a second pick. Review held files separately under DN downloads. A missing profile should leave the list read-only. An admin on stable DN 3.4+ can review other listeners’ parked searches under All active.
- Test cancellation, withdrawing as a co-requester and retrying a failed entry from History. In Approvals, test admin approval and refusal. Compare the affected track or album and requester on DN. A server-side change after the final refresh can still race an action because DN has no conditional write on these routes.

### Settings search and language

- Start a song, open Settings and enter `smart fade` or `クロスフェード`. Open the matching fades control, then clear the search. Check that the song and queue have not changed.
- Search for `App language`. Choose Japanese and search for `再生速度`, then `Playback speed`. Both should expose the same speed control. Confirm the chosen language survives a restart and the song, artist and lyrics keep their original text.
- On Android 13 or newer, change OtoHari’s language from the system app settings and check that it takes effect in the player. Check System follows a supported device language and falls back to English. Check an older Android device separately.
- Try German with large text on a phone and TV. Verify navigation labels are reachable and that a remote can open Settings, search, move to a matching control and return. Back with a query should clear it after dismissing the keyboard. Back again should leave Settings.
- Search for a term without a match, review the empty message and clear it. Account actions should stay unavailable offline and the sleep timer should require an active song.

### Retry an interrupted song

Use a disposable DN library and interrupt a stream after part of the song has actually played. Wait longer than the track duration. Retry the same song, let it finish and check the history for one play. Verify the retry resumes near the displayed position. Check the progress requests for a pause and resume between one start and one stop. Never count time spent waiting.

Repeat and skip instead of retrying. Confirm the first song stays uncounted when interrupted early, including after a seek near the end. Repeat with two adjacent copies of one song, a paused player, a rate change and downloaded playback during a reconnect. On TV try the remote's Next and Play keys as well as the on-screen controls.

### Load and save part of a queue

1. Start a filtered Tracks selection spanning several pages. Pause well before the end of the first page. Check the position reads “of … loaded”. Open Queue options with touch or the TV remote. Choose Load more songs, then check the filter, paused position and song order. The control disappears at the final page and in offline mode.
2. Interrupt a page request. Retry from the queue and check that overlapping songs are skipped. Replace the queue during a slow request and verify that the old results never appear in the new queue.
3. With more pages available, add a repeat of a song using Play next. Open Saved queues, give the selection a new name and choose Save loaded songs. Confirm the current queue keeps its title and can still load more. Check the saved copy has the original count and plays from the same occurrence and offset after loading paused. Confirm the copy stays fixed after restarting the app. Saving the incomplete selection directly to the account should remain unavailable.

### Track details

1. Open a Daily Mix, play a song, and select the title on the player. Try the built-in layout and a custom grid. On TV scroll to File size using Down, then close the report. Playback should continue from the same position.
2. Compare a song with two editions against the original file in DN. Check the artist and album artist separately, track and disc, genre, addition date, duration, source codec, rate, channels and size. Switch to conversion and check that the active stream appears under Current playback and the original tags remain under Library file.
3. Open More on a different queue entry while audio plays. Confirm the report stays on the selected file as playback advances and never displays another song’s stream format.
4. On a phone, repeat offline with a manual download, an automatic download and a cached song. Verify the saved size and origin. A lookup failure or missing ID must leave the available credits readable. An unmatched edition must never supply tags.

### Previous button and track navigation

1. Load a paused two-song queue on its second song at seven seconds. Press Previous on the player or with a media key. Check that the second song stays selected at zero, paused, without opening a stream. Press again to select the first song. Repeat with two copies of the same song.
2. Play both songs and repeat from the second song. Check that restarting keeps playback running and does not report another start. Verify both rapid presses and presses exactly three seconds into the song.
3. Within the first three seconds of the first song, check that Previous rewinds it. Enable repeat all and verify it wraps to the last song. Test the mini player, a custom layout, a retro deck, the widget and system controls where available.
4. On a phone, swipe back a track from the artwork after seven seconds. On TV use Left in artwork mode. Both should move directly to the previous song. In a Discover preview, verify Previous stays within the clip list and leaves the queue untouched.

### Playback boundaries

Queue two quiet tracks with different ReplayGain tags followed by a second copy of the last track. Listen for a gap, level jump or leftover EQ on each change. Repeat with gain off, a conversion, repeat one, repeat all and a two-track sleep timer. Move or remove the next entry while the current track plays. Confirm the chosen entry, artwork, elapsed time, seek controls and listen history follow the audible song once. On phones also switch from Wi-Fi to cellular and try a saved file. Check that a failed upcoming stream does not interrupt the current song.

### Lyrics and offline companions

- Expand Now Playing and choose Lyrics. The text replaces the artwork, leaving the playback controls available. Browse stops automatic scrolling and Follow restores it. Choose Full screen for a larger reader, return, then select Lyrics again to restore the artwork. On Cassette and CD layouts check that the fallback transport appears while the faceplate is hidden and that the player controls return afterward.
- Edit the Lyrics tile and choose Full screen. Verify it after saving, switching orientations, reopening, and sharing the layout by code. Choose In artwork in a layout with missing or very small artwork and verify the full screen reader remains available. Check that a lyrics list scroll never opens the queue or skips songs.
- On TV open Artwork, press Up for synced lines or Down and select Full lyrics to read an untimed song. Check Back and remote Play/Pause. Verify the lyric highlight after a speed change, a seek across a short word and a transition to a different song.

1. Play a song with enhanced LRC lyrics. Check word highlighting at normal and double speed, through pause, backward seeks and a track change. Scroll several pages ahead, then return to following during the intro. The first line should be visible.
2. On TV pause midway through a long song and choose Browse lines. Confirm focus starts at the playing line, or the first timed line during the intro. Move with the remote and select a valid line. Check the song stays paused at that timestamp and focus returns to Browse lines. Enter Browse again, press Back once to follow the song and again to close lyrics. Check focus returns to Full lyrics in the artwork controls.
3. Switch the app language and check the inline and full-screen controls. Verify the original lyrics and artist text stay unchanged. Check a translated line with no timestamp and a timestamp at or past the end of the song. Both should be readable and skip no audio. Repeat with plain lyrics, a song without lyrics, and Retry after a connection failure.

On a remembered phone, download two songs on one album with cover art and lyrics. Remove the first, restart offline, then play the second and check its cover and words. A missing companion must not invalidate the audio. Verify account separation and removal on forget. Downloads made before this change need to be saved again to pick up offline artwork and lyrics.

### Preview a Daily Mix from TV playback

1. Pause a song partway through. Open **Choose music → Daily mixes** in the artwork view. Pick a mix with a recommendation between two library songs. Move down the rows. Focusing a preview must not start it.
2. Press Select on the recommendation. Check the sample title, artist, playback, seek and Close. The original queue and paused position must survive. Close and press Down. Select the next song and verify it starts at the second library occurrence.
3. Repeat through **Discover → My Discover**, then through a pinned mix after its daily contents have changed. Try a mix of only recommendations. It should offer previews without a Play all or queue action. Verify a missing sample can be dismissed with Back.
4. For a mixed list, Play, Shuffle and + Queue include only library tracks, including repeats. Android Auto and CarPlay should continue to offer library tracks only.

### Restore a converted song with missing duration

1. Use an isolated library with two recordings that share a title and differ in length. Choose a playlist or Daily Mix whose response omits the duration of a local song. Compare with the same recording from Search.
2. Select MP3, start playback, then seek beyond buffered audio. Confirm the elapsed time and sound match the destination and the total stays at the full song length. Repeat with Opus, then Original. On Android verify a live conversion seek beyond the buffer uses the correct `start_seconds`. Apple can stage a complete file before seeking.
3. Save the queue, pause and relaunch. Verify both automatic recovery and a manual load retain the length. Seek while paused by touch or D-pad, then play. No audio should start before Play.
4. Repeat with the same song twice in the queue. Confirm the correct occurrence resumes. Replace the queue while a save is pending and verify that its name stays with the saved queue.

### Check buffered seeks on iPhone and Apple TV

- On a slow isolated server, resume a saved queue midway through a converted song. Pause before the response completes. Check the displayed offset, lyrics and saved queue stay at the intended position and the player stays silent until Play.
- Seek forward twice and then backward while the first seek is pending. The last selection should win. Skip to another occurrence of the same song before a seek completes and confirm the earlier callback cannot start it. Check the listener report excludes the buffering interval.
- With a proxy that caps byte ranges, serve a FLAC as `application/flac` with a stable strong ETag. Confirm forward and backward seeks play the right audio. Change the ETag during a read and verify playback fails before mixing versions. Try a normal uncapped response without an ETag too.
- The reader allows up to 32 continuations per decoder request. A continuation requires a completely received range, an unchanged total and the same strong ETag. Redirects, changed versions and incomplete transfers must fail.

### Review earlier Home on a phone

- From mobile, run `node --test scripts/earlier-home.test.mjs` to check the native storage reader with synthetic local storage. This does not exercise WebView persistence.
- Use a disposable same-install upgrade. A separate preview app cannot see the shipping app’s storage. On one test server create different saved layouts for two remembered listeners. Include a renamed section, a heading without previews, a hidden section and different Home and Library filters. Repeat with an older v1 layout for one of the pages.
- Open **Edit Home → Layouts and sharing → Review earlier Home**. Only an explicit review should read the earlier layout. Verify the summary is for the signed-in listener. With the 3.2 registry, check that Top picks and This week collapse into the first placement. Check an earlier registry too.
- Check **Include Library filters** starts off. Try **Use in draft → Undo layout**, then import again and Cancel. Reopen the editor. The saved Home and Library should be unchanged. Save a reviewed draft with the option enabled, restart and check both pages, the original storage and the other listener.
- Check a missing layout, malformed data, a filter with an unknown rule and a cancelled read. Make sure none replaces a draft automatically. Switch accounts or change Home during review and confirm a stale draft cannot overwrite the new layout. Check that TV and unremembered sessions do not offer the reader.

### Search the catalog during playback

- In **Choose music → Search**, pause a song, opt into **Search beyond library** and choose **Browse by category**. If only one category has matches, use its direct shortcut, such as **All tracks**. Check the first 24 results, go to the next page, preview a non-library result, then return with **Previous page**. Verify the paused song, queue order, position and remote focus. Repeat with only library hits, a partially available provider and a failed page. Retry the failed page without skipping any results. Back should return to the category choice without visiting each page again.
- On a fresh DN listener with no plays, check **Recently played tracks** before and after one completed song. Use a local song without a MusicBrainz recording ID. Refresh Home and select the song. Exact title, artist and album must match one file. Check a second copy on another page, a different artist, an alternate album and an incomplete listen. None should start an arbitrary file. Repeat from **Choose music** on TV.


- Pause a library song and open **Choose music → Search** on TV. Type a term and submit it from the keyboard. Check the server sees only a library query. Go back and choose **Search beyond library**. Only this explicit action may search outside the library. Check that the term does not create a new recent search.
- Choose an artist, check the description and open its top songs. Return to Albums or Tracks, play a preview and close it. Verify the remote returns to the preview row and the original queue and paused position are unchanged. Try partial provider results. Refresh twice, then check that one Back returns to the search action.
- Paste a supported shared song URL with tracking parameters. Confirm the keyboard cannot submit it automatically. Choose **Look up song** and check DN receives only the canonical address. Check one playable local file, a preview and a provider failure. Try an unsupported host, leave search and reopen it. Verify neither the URL nor the caption is recalled.
- In main Search on both phones and TVs, open **Search beyond library**. Try Top, Artists, Albums and Tracks. Check a local artist without a catalog ID, a duplicate local/catalog artist, a local album, a preview-only recording and a local song. Only the library recordings from the current category page should play together.
- Move to the next page with a remote. Simulate a missing endpoint and an incorrect offset. Check the old page stays usable and Retry requests the failed offset. Check the empty last page, Previous, the selected category and remote focus at both ends. Repeat with touch and verify that a new page scrolls to the top.

### Listening groups during playback

1. Add Your taste and Listening groups to Home. Put the same entries on Discover, give the group section a custom name and move it above a chart. Open Choose music during a song. Check both Home and Discover → My Discover for the saved order and names.
2. Open Your taste. Artists you love and Listening groups should open independently. Check the group shares and play counts against DN. No tuning or follow changes should occur. Check empty groups, an account still updating and a server without taste support. Back must return to the selected row.
3. With no Home pins, open a group, choose an artist and pin Artist radio. Press Back until the top menu returns. Pinned to Home should appear and focus should stay on the original shortcut. Unpin the station and repeat. Try artists with the same name and different MusicBrainz IDs. The selected artist determines the radio seed and charts.

### Browse an artist from TV playback

1. On a test account, put Artists you love and Upcoming concerts on Home. Choose an artist with a catalog ID and no library artist. Start a song, pause, open Choose music and select the artist. Confirm the catalog opens without a song starting or the paused position changing.
2. Open Top songs with a preview between two library songs. Check the preview, close it and play the second library song. Previous should play the first library song. Confirm neither the preview nor any unrelated recording appears in the full queue.
3. Open a concert, then Albums. Page forward with More. Check an unowned release offers Preview and a library release opens its local tracks. Back should restore the selected row at each level. Try EPs and Singles separately.
4. Check an artist with a local ID still offers In your library. Open Artist radio and check the station seed. Repeat on a server without a linked listening account. A chart notice must leave Go back usable. Verify both remotes independently.

### Play from later pages on TV and phone

- In TV artwork controls open **Choose music → Favorite songs**. On a test profile with more than 40 songs, press **More**. Simulate a failed page, press **Retry** and select the first new song. Verify playback starts there and Previous reaches the end of the earlier page. Browsing alone must not start audio or report listens.
- Repeat from a filtered search with overlapping track IDs. Expect each song once across pages. With four consecutive pages of already visible tracks, expect another **More** button before any further request. Go Back and verify the earlier list and focused row are unchanged.
- On a phone and TV, open a pinned album with another page. Make the first request fail and the retry include the last song from page one. Check the retry preserves album order, the old row appears only once and selecting a new song starts the correct recording. In a saved playlist containing A, B, A, verify both occurrences of A are still selectable.
- Browse an artist’s appearances where the first compilation has no matching songs. **More** must still use the next release page and show only tracks for this artist.

### Page through Home with a TV remote

- Put Favorite songs on Home with enough tracks for a second page. Expand it and press **Load more**. Simulate a failed request, then a delayed retry. The remote should stay on Retry and then Loading. Repeated presses must not start additional reads.
- Complete the retry with an overlapping page. Focus should land on the first new song. Moving left should reach the previous song. With a final empty page, return to the last visible song. Repeat after moving to another button while the request is pending. Focus should stay where you left it. Paging alone must not play music or report a listen.

### Review earlier Discover settings on a phone

- Use a disposable same-install upgrade with a remembered, online listener. Give two listeners on the same test server distinct Discover layouts in the earlier app. Include hidden sections, a custom title, list density, grid size and a heading-only preview.
- Open Edit Discover. Only **Review earlier Discover** should read the earlier layout. Check the summary, dismiss it, reopen, choose **Use in draft**, then **Undo import**. Try another import and Cancel. Neither path should change the saved page.
- Save a reviewed layout and relaunch. Verify shortcuts precede sections, both groups keep their own order and the second listener is unchanged. Check the earlier storage still contains the original. Test an older v1 list, a malformed save and a layout with no supported visible items. None should silently replace the draft.
- With the 3.2 registry saved, Top picks and Discover queue collapse to the first This week placement. A hidden first placement stays hidden. Check skipped counts for duplicate and unsupported sections. An older registry keeps separate charts.
- Offline, on TV and without an eligible listener, verify that the phone review option is absent. On every target use Rename on a shortcut and a section. Try a duplicate label, restore the default by clearing it, save and reopen. Verify the same destination opens in Discover and Choose music and focus returns to the same group.

### Milestone anniversaries

- On both phone and TV, add Milestone anniversaries in Edit Discover. Try a custom heading and a grid. Check that it also appears in a reviewed earlier phone layout with discover-anniversaries. Save, relaunch and confirm order and naming. No account changes are needed.
- On a DN 3.1 test library with a milestone record, check that Discover uses its own anniversary shelf. On 3.4 it comes from Home. Confirm a localized shelf name still works and unavailable albums stay out. A record can belong to this shelf as well as another.
- Fail the supplementary Home read. Keep other sections active, retry, open a milestone album and use Back. Check focus returns to the same album. In Choose music → Discover → My Discover, open the same shelf, choose a track and verify queue order and playback.
- Remove the section and check there is no extra request for it. With the section enabled but no milestone records, ordinary Discover should omit the empty shelf. The on-demand TV browser can still open the folder and show an empty result.

### Playback speed and Signal path

1. Start a song in Discover. Open More on the current song. On TV also open Artwork and press Down. Check that Playback speed shows the selected rate. Browse the seven choices, cancel and verify that the song continues at the original rate. Select 1.25× and reopen to check the selected row and focus.
2. Pause and choose 1× · Normal. Confirm the queue and position stay unchanged and playback stays paused. Test automatic transitions, Smart Fade and timed lyrics at half and double speed. Check for a single play report per completed song.
3. Add Audio quality to a custom layout. Select the badge and compare the original library file to the opened stream using original, converted and downloaded audio. Verify speed, listener EQ preset and ReplayGain setting. Advance while the report is open and confirm it closes. On TV also open Signal path from Artwork, scroll with the remote and close it.
4. Switch to a network speaker. Verify the receiver view does not claim local processing and Android hides the local speed shortcut. Verify the setting after returning to local playback. Test AirPlay separately.

### Recover a failed page of songs

1. Open a pinned album with more than 40 songs. Repeat from the four-star Home section. Use a test connection that can interrupt library requests while leaving the stream available. Block the next page when five tracks remain, including the song playing.
2. Confirm the current song keeps playing and Up Next shows **Retry loading songs**. Open the full queue, pause and restore the connection. Retry with touch or the remote. Check the paused position, the next track and the order against DN. Confirm playback reports show no extra start.
3. Delay a retry across the end of the last song. Confirm one automatic advance during active listening. Repeat after leaving TV or pressing Pause. Confirm no sound starts. Starting a retry after the queue already ended should cue the next song paused.
4. Start another album before the pending reply arrives. Verify the new queue and its playback state remain intact. On phones repeat while switching to downloaded music only. Check Back and focus on TV.
5. Use a Rated shelf fixture with five consecutive duplicate pages and a new song on page seven. Tap Load more twice. Check that the control stays reachable after the first tap and the new song appears once after the second. Verify the rating filter on every request.

### Browse a genre

1. Enable Genres in Discover. Choose an existing genre or open Find a genre. Filter the suggested names and try a name outside the list. Check that typing alone sends no requests. Compare In your library and Popular against the same server. Try a non-Latin name and a genre with an ampersand.
2. Check Next page when only artists or only albums continue. The library section belongs on the first page. On TV use Back to return through the pages and then to the selected genre. Test an empty result and retry when a server is temporarily unavailable.
3. Open an owned album and a catalog artist. Confirm the queue stays intact while browsing. Try Genre radio, Library tracks and pinning the genre. From the genre's tracks use Explore genre to reopen the catalog. On Home compare Genres with Library genres. The latter still opens tracks directly.
4. The client uses the released DN v3.4.0 read-only genre endpoint. No changes to server settings are needed. Some reverse proxies reject encoded slashes. Test those names behind the intended proxy separately and retain the existing credential restrictions.

### Discover preferences

Open Your taste in Discover, then use Why? on a weekly album and open Tune artists. Check names and counts against the account on DN. Use disposable data for writes. Tune one artist, confirm on the web and undo from the other device. Try changing the same preference in the web client before confirming on TV. Verify no overwrite and a refresh notice. Group entries and unknown kinds stay read-only. DN has no conditional write here, so a change after the preflight can still race a write. Check missing taste and tuning routes separately on older servers.

### Filtered playback and Home

In Tracks, search for a common term, then choose Only favorites, at least four stars and lossless audio. Check title and date ordering against the same DN account. Open the editor, change the selection and cancel. Start shuffle, switch tabs and resume after restart. Check a second page for the same criteria and shuffle cursor. Check normal album order after opening an album. On a remote, reach all the options, Apply and Cancel without touch. Reset must leave the Favorites category restricted to favorites.

Add Four stars and up and Library shuffle to Home. Move the rows independently, close the app, reopen and check the order. The first row should show recently added rated songs, and the second a fresh sample of the library. Start a song and check that playback stays in its row.

### Library mixes

In Playlists open Mix Builder. Search by artist, go to another page and add up to eight choices. Remove all to switch to albums. Play without saving, then save a named mix, pin it and reopen it from Home. Confirm only library songs play. Rename it, check its position on Home and verify removing it leaves a similarly named daily mix intact. Back out during a slow search or mix request and check that the previous queue stays untouched. On a phone use View songs to download some tracks, disconnect and play the downloaded subset in order. Renames should preserve that option. A seed edit should invalidate it until the next successful plan.

### Artist and album detail

Try an album artist and a contributor with no primary releases. Open About, Albums, Appears on and Similar artists, then return from an album to the original list. Check that Guest tracks queues only the selected artist’s songs from those albums. Check focus and scrolling with the remote. Shuffle Rated or Favorites, continue past the first page and confirm the artist and filter stay fixed. Check artwork on a server with a missing artist photo and on one with optional biography lookups disabled.

Open an album with multiple discs. Follow its artist link, go back, switch on ratings, change a rating and then clear it. Confirm the unrated row stays blank and the toggle survives restart. Check notes and genres below the last page of songs. Compare the filled and outlined flames with the same account in DN. Test the off setting and albums with missing recording IDs. A partial album must not display a popularity ranking.

### Smart playlists and queue focus

On DN main from 4641c1512, open Tracks → DN smart filter. Try a favorite, a rating threshold, artist exclusion, two genres, a year range, zero plays and a last-played window. Preview the first ten tracks, set an optional limit and save to DN. Reopen from Home after pinning. Compare the membership and ordering with DN. Make a conflicting web edit while the native editor is open and confirm that stale changes are rejected and the draft is retained. Confirm the album and artist pickers only show rules DN accepts for each.

On older DN versions, apply a filter in Tracks or Favorites and save it as a smart playlist. A minimum star rating alone with Default sort can be saved to DN if the server supports account lists. Combine other rules on this device. Try Match any with favorites and a star threshold and check that a song matching both appears once. Try Match all with a genre, year and play history. Open a list over 200 songs and play past the first page. Check results against the same account in DN. A list above 10,000 matches should suggest narrowing the rules and leave playback alone.

Pin a device list and a DN list, then add Smart playlists and Saved mixes to Home. Switch profiles and verify each profile sees only its own lists. On an older unversioned server, rename on the web while editing the minimum on TV. Confirm both changes survive. Edit the same field on both clients and check that saving or deleting stale data requires a fresh view. Verify Back returns from songs to the smart playlist screen or to the original Home shelf. Try an older server without account smart playlists.

On TV, scroll well away from the playing song. Jump to current and check that the remote operates on that song. Reorder a future song and check focus follows the moved song. Verify the automatic restore warning above 10,000 songs for ordinary queues or over 5,000 remaining songs for stations. Named queues allow 10,000 songs. All are subject to storage size limits.

### Offline matches and Discover preferences

On a phone, open a device smart playlist online. Download some matches. Disconnect, use Play downloaded and check the order, missing tracks and account isolation. Rename the list and retry. Editing its rules should invalidate old matches until the next successful fetch. Check eviction after visiting 17 distinct lists.

On a test account open Discover, then Weekly settings. Check the day and depth in DN after saving. Cancel a change that would remove generated playlists. Change settings elsewhere before saving and verify the stale edit is blocked. Try a server without preferences.

Under Your taste, tune one artist, then tune their whole group. Check the individual choice survives group undo. Reassign the group on DN before saving and verify the stale action is blocked. Exclude ListenBrainz and restore it. Check scrobbling is unaffected. Verify both dialogs and Back using only the remote.

### Album copies and catalog editions

Start playback, then open a multi-copy album and choose Copies & editions. Confirm the current copy is identified and empty copies are hidden. Open a different copy and verify the track list, artwork, ratings and pin all refer to it. Back should return to the original shelf. Check that browsing leaves the playing queue intact.

Choose Browse editions. Expand two different releases in quick succession. Confirm track times and disc numbers belong to the last one. On TV use Back from well down a long track list to return to that edition. Try each endpoint unavailable separately. An unavailable catalog must leave library copies usable and vice versa.

### Interrupted manual downloads

Save a collection and pause midway. In Library → Downloads, verify that Unfinished downloads lists the first remaining title and count. Close the app, reopen offline and check that completed songs still play. Start another manual download online and verify that the paused requests stay paused. Use Resume to fetch only missing files, beginning each incomplete song from the start. Clear unfinished removes the list after confirmation and leaves completed audio alone. Test a different remembered session and verify isolation.

Only track metadata is saved in the private session folder. Recovery holds up to 10,000 distinct requests and 8 MiB of metadata. If the phone cannot save the list, the transfer can continue with Cancel instead of Pause. An unreadable list stays intact until explicitly cleared. A background refresh does not restart the manual batch.

### Automatic collections on phones

Pair a remembered phone profile. In Library → Downloads → Download settings select recent and favorite songs, then cancel. Open again and save. Both sources cover the newest 25 songs. Add an album, artist, regular playlist, DN smart playlist and device smart playlist via Keep offline. Check overlap and intentional repeats. Test Play from Downloads without a connection. Check the latest complete order, including repeats.

Checks run while the app is open, roughly every six hours or when returning after that interval. Use Update now to retry. The initial automatic audio limit is 512 MiB. Artwork, lyrics and manual copies are separate. Try a metered connection, an expired session, a duplicate page and an oversized track. Confirm an interrupted file never appears. Try turning off a collection and reducing the limit. A failed lookup must not authorize removing files. A partial playlist and songs in the current queue can defer cleanup. Use Keep manually on one song, remove another, then refresh and check the removed song stays excluded until saved manually. Test 32 collections, 10,000 songs per artist, album or smart playlist and 50,000 aggregate memberships. Try a second profile and forget the first.

Turn on Refresh in background and save at least one collection. Check the phone’s scheduled work after a restart. Android uses a persistent job with a six-hour interval. iOS requests processing after six hours and defers when protected data is locked. The operating system determines actual timing. A saved profile is required. Manually started batches are separate and do not enter the scheduler.

- Check that a profile created before this option was added has no job until explicitly enabled. Inspect Android job 7001 or the iOS processing request for the phone bundle’s .downloads identifier. Neither should contain credentials or track IDs.
- With the last refresh due, check a cold launch, warm playback, concurrent foreground download, unavailable network and metered connection. Verify the restored queue and unsynced feedback protect automatic copies from cleanup. Cancel a running update, relaunch and verify that the six-hour pause survives. A manual update can run sooner.
- Interrupt a background run and confirm that completed songs remain available. Retry on an allowed network. Disable all collections, turn on offline mode or sign out and confirm the system request is cancelled. Verify re-enabling network use restores scheduling for an opted-in profile. Verify that the TV apps have no scheduled downloads.

For all clients, open an imported DN playlist as its owner after an album arrives. Confirm new playable entries use file IDs from a fresh playlist detail. Try a shared list as a guest and verify there is no source-resolution write. On TV navigate with only the remote and check that an older server still plays already linked songs.

### Playback and queue checks

In Settings, expand Track fades. Set 0.5 s in and 2 s out. From a song’s More menu, override both with Off. Try switching to another profile with the same song ID, then restore the default on the first profile. Check a short track with two long ramps, an unknown duration, a seek, a speed change and repeat one. Compare with ReplayGain and EQ enabled and disabled. Manual fades are off by default and do not overlap songs.

Open Now Playing on TV and check initial Play/Pause focus. Toggle Shuffle upcoming here and restore the order from Queue. Try a duplicate song, a Play next batch and a manual move before and after shuffling. Check that the current position and listen survive. Only the remaining unplaced rows change. Newly loaded pages shuffle within each page. Check restoration after a restart, loading a named queue and filtering to downloaded songs.

On Android and iPhone, check system artwork while rapidly skipping across albums, offline and after sign-out. On iPhone, choose an AirPlay speaker from Now Playing, then switch back. Verify the displayed route, basic transport and volume, including an interruption.

### Collection covers

In Library, verify that generated playlists appear separately from saved playlists. Open a smart playlist or mix with several albums and pin it. Return to Home, then reopen the app and check the collage. A custom DN cover should take priority. Switch accounts and check that covers do not carry over. Missing images must leave names readable and remote selection functional.

### Copy a Home layout

Use **Home → Edit Home → Layouts and sharing**. Preview Quick play, Discovery or My library, then apply or cancel. Use Undo before changing the order again. Try entering the other device’s code with the remote keyboard. For example, `AAWB-XY3` selects Discovery and hides Recently added tracks. Change one letter and check that Apply is unavailable. The default code includes section order and the Recently added tracks flag. **Include display settings** adds the pin row and visible shelf layouts, densities, chart periods and preview options. Order-only codes leave existing display choices intact. Both versions keep pins, profile details, saved filters, smart playlists and mixes on their original device.

- Change a chart period and hide another preview. Choose **Show Home QR code** on TV. Photograph the whole code, including the white border. On the phone choose **Open layout file or QR image**, review the proposed changes and try **Use in draft**, **Undo layout**, Cancel and Save. Check that the remote Back action closes the image before leaving the editor. Test the opposite direction with a phone keyboard connected to the TV. A Now Playing QR image must be rejected by Home and vice versa.
- For an upgrade rehearsal, save the following synthetic example as a local JSON file. Open it from Edit Home on a phone. Expect a four-column album shelf and a tracks heading with no preview. Check that neither the current pins nor the Library or Discover layouts change. Save and reopen with a second profile and verify isolation.

```json
{"layouts":{"home":[{"id":"library-albums","display":{"columns":4}},{"id":"library-tracks","preview":false}]},"filters":[]}
```

The phone reader accepts a saved `dn.mobile.boards.v2` value or an older `dn.mobile.layout.v1` Home array up to 64 KiB and 192 rows per board. It skips hidden rows, keeps the first position for duplicates, imports custom Home headings and reports unsupported sections. The separate native installers cannot read the shipping app’s WebView storage. Automatic transfer still needs same-install testing. Use disposable fixtures and keep raw account stores private.

- Rename a Home shelf, move it, save, then check the heading online, offline and in the remote browser. Check listener isolation. Home codes and QR images omit headings and private filters.
- Import a v2 board with the same two filters in opposite orders on Home and Library. Leave **Include Library filters** off first. Verify Library stays unchanged. Repeat with it on, save, reopen and confirm each list retains its order and display settings. Repeat with only `layouts.library` present and check that Home stays unchanged. Check undo, conflicting edits and reimport without duplicates.

Test a v2 Home filter on a phone with this sample.

```json
{"layouts":{"home":[{"id":"library-filter-00000001-1111-4111-8111-111111111111"},{"id":"library-albums"}]},"filters":[{"id":"library-filter-00000001-1111-4111-8111-111111111111","name":"Guest artists","kind":"artists","query":"Band","artistScope":"contributors"}]}
```

Check that Guest artists appears before Albums in the preview. Cancel once and verify the original layout remains. Import again, save and reopen Home. Open the shortcut and verify only contributors matching Band appear. A second import should keep one copy. Edit its rules locally and verify another import skips the conflicting definition. Home codes and QR images omit private filters, so transferring this layout to a TV should transfer only Albums. Check that filters created on the TV still work.

### By ear and continuous playback

- Open **Discover → By ear**. Choose a song on a DN server with sound analysis, compare two tracks and inspect their shared tags. Switch matches while loading. With sound analysis missing or disabled, verify search and Back remain usable.
- Select a different match and choose **Start radio**. Confirm the first plan uses that match, sound only and library tracks. **Browse radio** should still let you inspect a station without starting it. Try **More like this**, then **Not this** on the same song. Check the next song starts and account ratings and favorites stay unchanged. **Stop radio** should pause and retain the queue.
- While playing, cancel a delayed start and then try a station with no playable results. Both should leave the old queue intact. Retry with a playable plan. On TV, use only the remote to move from the selected match to Play, Start radio, the station controls and Back.
- Try **More → Sound mix** on a song. Check Stay close, Sound trail, Artist rotation, Album tour, Artist detour and Near and far. Play next avoids duplicates in the current queue. Start mix starts with the chosen song and continues from the library.
- From a radio station, **Play** runs the batch once. **Start station** requests more when five tracks or fewer remain. Check More like this, Not this and End station in Now Playing and Queue. Changing the queue, enabling repeat or closing the session should prevent any outstanding request from changing the queue. Verify background and sleep timer behavior on hardware.
- Named queues keep the planned tracks. For a remembered sign-in the live queue also keeps the station seed, accepted votes and exhaustion state across restarts. Check that losing the connection leaves the queue playable and a failed request can be retried.

### Artist catalog and Discover verification

- Search for two artists sharing a name. Only **Search beyond library** should send the search beyond the local catalog. Open each result and compare artist details, artwork and radio seeds. Check **All releases** from a linked library artist too.
- Filter to sparse EPs and singles, page forward, preview an unowned release and press Back. Verify the chosen filter and position remain. Open an owned release and check its library copy. Play a top song in the middle of the list and verify the remaining queue contains only matching local songs.
- In **Discover → Charts & following**, change period and page through a chart. Check concerts, recent releases and followed artists. On a disposable account, cancel a follow, then confirm it and verify the change in DN and Following. Change it on the web before confirming a second edit and check that the native app requests a refresh.
- Repeat with a remote only. Check focus after previews and paging, long descriptions, disabled chart sources, artists without artwork and servers without follow support.
- Open an unowned album through Details on search results, charts and an artist page. Check notes and editions. Cancel the request and verify no change. On a test server, request one chosen edition and verify the group and release identifiers sent. Confirm that an album already owned or requested cannot be requested here again.

### Resume and TV playback checks

- On a test profile start a station, vote, pause and reopen. Check the same song occurrence, position and station. It should stay paused until Play. Retry while offline and leave it paused for a minute, then resume online near the end of the list. Exhausted stations require an explicit retry. Change profiles and check isolation.
- Save the queue, rename it and reopen. The queue title should follow the latest saved name. Deleting the named copy should clear the title without clearing playback. Loading a named copy should play its fixed songs without reopening the station.
- On a TV remote open **Now Playing → Artwork**. Select toggles playback. Left and Right skip songs. Down opens Up next alongside the artwork. Select a track to jump, use Play next on a later track to promote it or press Back to return to artwork. Back from artwork returns to controls. Check a missing cover, long titles, hiding the hints, play/pause from the remote, repeat one, repeat all, and a sleep timer ending after one or two tracks. Check remote access to every Up Next row with station controls open.
- Use a disposable account. In expanded Now Playing and a custom layout, tap the heart twice. Rate a song four stars, then tap the fourth star again to clear it. Check the results on DN. With a remote, keep focus on a star during a track change. Check that an old response never fills the next song’s stars. Narrow rating keys should open the full chooser. Test a downloaded song offline, then reconnect and verify the final values.
- Open the song feedback panel. Verify favorites and stars against DN, including another version of the same song. Let playback advance with the panel open. Changes should target the song named in the panel. Try a server without the favorite flag and check both explicit actions.
- Add Library shuffle, Playlists and Favorite songs to Home. Simulate a playlist outage and retry the failed section. The shuffle cards should keep their order. Remove the last favorite from the player shortcut and check that the empty favorites row disappears without a reshuffle.

### Song edits and artwork lyrics

- On a remembered phone sign-in download a track outside the newest 25 favorites. In Downloads, refresh favorites and ratings. Check the Favorites and Rated filters and play each filtered queue. Turn off networking, remove the heart, rate the song twice and reopen the app. Confirm the last choice appears in Downloads and Now Playing. Reconnect while the app is active and check the same track on DN. A stale lookup or reply must leave a newer choice intact.
- Return a temporary error, then a rejection for one field. Check that automatic retries pause after transient errors and that a rejected choice stays visible until a manual retry or new edit. Retry one song independently. Removing the downloaded file should leave unsynced edits available through Downloads. Verify sign-out clears the local edits and a second account cannot see them. Test corruption on a disposable profile only.
- On TV, press Up in Artwork for synced lyrics. Check the current and following lines, word highlighting, pause and resume, a reverse seek, and skipping to a song with untimed or missing lyrics. Press Up again to hide lyrics. Check that Select, Left, Right, Down and Back still work and that no lyrics are fetched in Artwork until requested.

### Discover station and recommendation checks

Use a remote to open a station from Discover. Inspect its suggestions, pin the station, view its queue and go Back twice. Focus should return to the station card. Start the station and confirm the queue contains library files. Preview a missing album and return to the active queue. In New from your artists, advance a page, open a library album and go Back to the same page. Check that a local chart recording on another album never plays as a substitute.

### Library release filters

Open an artist, select Albums and choose a release type. Use a collection with EPs beyond the first page, a compilation and an unidentified album. Load more, enter a release and go Back. Check the selection and focused cover. Check Unknown and Refresh types with partial metadata. All releases and Appears on must still work without the owned-releases endpoint.

### Home highlights

Enable Discover highlights and Radio stations. Move highlights between two shelves, then check that its position survives a restart and a section-code round trip. Open a recommendation for an album outside the library and verify the sample transport. Go back, open a station, check the artwork and return focus. A retry of a different shelf should leave both sections intact.

### Album joins and ReplayGain

Use a continuous piece split into numbered tracks. Turn on a two-second intro and outro. From the album page, let it advance naturally across a track boundary and a disc boundary. Only the first intro and final outro should fade. Repeat via a newly saved queue and phone downloads. Try Play next with a different album, seek to the beginning, enable shuffle, repeat one song and set sleep after one track. Check that the expected manual ramps return. Legacy saves without positions need a fresh browse for album joins.

With track normalization enabled, delay one loudness response until after audio starts. Confirm the level stays steady across that play, pause and resume, and EQ edits. Replay the song and verify the cached measurement applies. Changing ReplayGain mode manually should still change the playing song. Include high-resolution and 16-bit audio, originals and transcodes. Measure the actual output on devices before assuming sample-accurate gapless playback.

### Smart Fade device checks

In Settings → Track fades, choose a maximum overlap from 2 to 12 seconds. Off is the default. Use two long tracks with known quiet edges, then two loud cuts. Check the measured join with ReplayGain and EQ on and off. Strong edges, ordered album joins, explicit song overrides (even zero), duplicate songs and sleep after the current track should never trigger an overlap. Very short or unknown lengths and late analysis fall back to ordinary playback. Streaming analysis can use extra data.

On iPhone, compare time to first sound and bytes read before playback for a large original, variable bitrate MP3, server conversion and download. With Smart Fade off and on, scrub forward, backward and rapidly between distant cues. Do this while playing and paused, including the final 30 seconds. Check the preview against the settled time and the audible cue. Repeat during a song change and verify the new track does not inherit the old drag. Check the custom rail and rotary control as well as the built-in player.

On iPhone and Apple TV, queue two unrelated tracks. Use a 44.1 kHz original with distinct spoken counts or other unique cues in the last minute. Record from at least 55 seconds before the end through the transition, first with Smart Fade off and then on. Compare the audio itself as the next song loads, particularly with 48 and 30 seconds left. A moving playhead can hide a repeated phrase. Check for backward jumps of any length, including the reported 2.32 s and 0.74 s repeats. Repeat with a converted stream, an offline file and the waveform bar. Confirm each cue plays once, an eligible pair still overlaps and the server only converts each track once.

Repeat at 40%, 70% and 100% player volume and at half, normal and double speed. Keep the physical output at a safe level. With two independent test signals and full-scale peak estimates, a 40% player level should yield about 28.3% per deck at the midpoint. At 100%, the peak ceiling should limit each deck to 50%. Check muting and restoring the level mid-fade without restarting the transition.

Interrupt the incoming track partway through its quiet intro, then resume before the taper. The part already played should count toward the transition. Simulate the outgoing decoder reporting playback while its position stays fixed. Check that the incoming song takes over when its clock moves more than 100 ms ahead of the expected position or the outgoing clock fails to advance for 500 ms. Check a route change between two outputs with identical EQ, including switching during an overlap.

Test local downloads on phone, originals, MP3 and Opus from the server. Try pause, seek, remote next, replace Play next, change speed, change output, interrupt playback and sign out mid-transition. Stall the incoming stream before and after the first audible notes. Confirm the gain returns to unity, the old song does not reappear and no intro plays twice. Verify one advance in the media session, listen history, sleep counter and restored queue. Test Apple external playback separately with mixing disabled.

### Output EQ and signal path checks

Use the remote or touch to pick a music preset and set the default EQ in playback settings. Start playback, connect headphones, enable separate EQ and adjust one band. Switch outputs during playback, during Smart Fade and while paused. Check that the fallback curve returns, the headphone profile survives a restart and ReplayGain stays unchanged. Switching listener should change only the music preset. Disabling separate EQ discards that calibration. Android remembers the last observed playback route and may share profiles between identical devices when no address is available. Apple external playback bypasses local processing.

Open Signal path from the current song's actions. Compare the source with original, converted, conversion fallback and phone downloads. Inspect a different song, then disconnect from DN. Missing library data should never show another song's format. The last stage describes the local audio track or session, not the format after any receiver or system conversion.

### Queue replacement and Up Next

Use Play next to insert immediately, Add to Up Next to follow other picks, or Add to queue to append. Pick the same song twice. Promote an existing row from Edit and on TV use Play next in Now Playing. Check the current song continues. Toggle shuffle twice, skip past a pick, jump back and check consumed picks stay consumed. Save and load a named queue, including a downloaded subset on phones. Loading should stay paused until Play.

Replace a station or paged queue with an album. In Queue → Options choose Restore previous queue. Check the exact occurrence, offset, saved name, shuffle, repeat and station votes or paging cursor. Restoring again switches back. A previously playing queue resumes in the same session. After a restart both queues are paused. Check that large stations can trim played history without dropping upcoming tracks. Sign out and check that neither queue reappears for another listener.

Shuffle two distinct songs repeatedly across launches. The two orders should alternate. Try two copies of one song plus one other song. Duplicate positions must survive and the exact audible order should change. Repeat from TV with picked songs and an already playing track. Only eligible positions may shuffle. Check that a server-shuffled first page still continues with its own cursor. The device keeps only fingerprints of the latest orders for up to 128 selections per listener.

### Your Year

On DN 3.3 or newer, dismiss a Home recap, change users, and reopen the first profile. Check Edit Home → Restore Your Year banner and verify the next year can appear independently. Use Library or Discover → Your Year even with the banner hidden. Test an unsupported server, a year with too few plays and an in-progress year. Compare any two years and check the total for the same completed months.

Start with a song playing. Open a past recap, browse slides with the remote, toggle Auto and confirm playback continues. On phones try swiping and sharing the final image. Select Play your recap to play only available songs in rank order, then try Pause and Skip. With a disposable listener, save a private playlist, interrupt after append, retry and open the same playlist from another device. Confirm that no tracks were duplicated and a shared or foreign draft stays untouched.


### Home editing and playback checks

1. In Edit Home, unpin a collection, reorder sections and change a section to a
   six-column grid. Cancel or press Back. Confirm the original Home is intact.
2. Save a two-column list, switch to a three-column grid and switch back.
   Verify the list width survived. Hide one preview and check Show all still
   opens its contents. Expand and collapse a section using only the TV remote.
3. Enter a collection from a grid and return. Check focus and scroll position
   on TV. Repeat after changing rows and density. Check compact phone widths.
4. Start a song in Favorites, Four stars and up or Library shuffle. Leave Home
   and advance beyond the first page. Check ordering, filters and duplicates.
5. Restore defaults, save and relaunch. Pins and saved mixes should survive.
   Check a second account and server. Display settings remain local unless explicitly included in a layout code. DN web preferences must be unchanged.


### Discover layout and remote checks

Use Discover → Edit to add the Past weeks and Dig further shortcuts, move
Later above This week and move Radio stations above Recommendations. Set
stations to a grid, hide the Genres preview and save. Reopen each shortcut and
check the selected weekly tab. Try a station, return with Back and check focus.
Expand Genres, browse into an album and return. Check the original Home still
has its own order, pins and display settings. Repeat with an empty response,
a DN login without any stations, and a cached listener profile after relaunch.
Editing the layout makes no account changes.

### Refresh during a connection failure

1. Use a disposable listener. In Discover choose Refresh and delay the page response. Keep the existing rows in view and check remote focus. Select twice. Simulate a failure and verify the earlier mix stays visible. Retry, then check that a changed mix replaces it without starting playback.
2. Check the live registry at GET /api/v3/me/section-prefs. DN 3.1 advertises top_picks or discover_queue without weekly_set. Only an explicit Discover refresh can send POST /api/v3/discover/refresh for that listener. A 202 response with status ok acknowledges the background request. If the following read fails, retry the read and check that the rebuild was requested once. DN 3.2 and 3.4 include weekly_set even when hidden. Reload these and unknown registries with reads only. Test downloaded-only mode, expired sessions and a reverse proxy base path.
3. Open Home with Favorite songs, a saved song filter and Recently added. Fail one read while refreshing. Check that previous results remain playable and successful sections update. Return an empty result on retry and verify the old songs disappear without stopping the current queue. Repeat on Library. Switch accounts and confirm that previous items never cross accounts.

## Playlist acceptance checks

Use a disposable listener and synthetic songs. Include a regular playlist and a DN smart playlist with the same ID, a device smart playlist and a generated mix.

1. From Library → Playlists, search by title. With one source unavailable, check that the other groups still open and that Retry restores the missing group.
2. Open a smart playlist, play two songs and verify automatic advance and one eligible listen per song. Return to the list. Open Manage using touch or the TV remote and cancel deletion. Confirm that the list remains.
3. Delete only the test smart playlist. Check that the regular list with the same ID and its pins still work. Change a second definition before confirming deletion and check that it is preserved.
4. Add one track to Zebra. Open Add to playlist for another track and verify the last destination is already selected. Use Change playlist to confirm the remaining choices are alphabetical. Cancel, simulate a rejected add and verify neither changes the default. Remove access to Zebra and check the fallback.
5. Check Back from a phone shortcut and from the TV manager. Sign out and verify that the next account sees no previous results.

## Library acceptance checks

- Use only the remote to enter Library. Open an album from the five-wide preview, play a track and return to the album tile. Check focus after opening a section by its heading, after a failed load and after switching to Now Playing.
- In Edit, move Recently added first, make Tracks heading-only and add Genres. Cancel, repeat and save. Relaunch. Verify a second listener, Discover, Home and the web app retain their layouts.
- Open Recently added and continue beyond the first page. Play from Favorites through the first page boundary. Try a recent listen with missing or ambiguous recording metadata and verify that the queue stays unchanged.
- On phones, switch to Downloaded only in airplane mode. Check same-name album artists with different IDs, playlist repeats, missing files and local artwork. Reconnect with an album open and check the selected group remains local.
- On a playlist with repeats, use More → Select tracks. Pick two occurrences out of order, move right to Actions and add to Up Next. Confirm the original playlist order and duplicate entries. Check Cancel and Back, an empty selection, Clear and Select all on a partially loaded list. On touch devices also try a long press on a track row.
- Cold start a paired phone in airplane mode and verify it opens the downloaded Library. Verify Home is still accessible, reconnecting does not force another screen change, and an explicit server sign-out never opens a cached profile.

## Record players and layered controls

Choose Use layout or cover in Playback visualizer. Try Record player and Halo turntable in both orientations. Wide keeps Up Next in view. Portrait places the top row of controls over the artwork. On TV, check initial Play focus, the entire remote path to every control and the focus highlight on text. On phones, tap and drag an overlaid control in the editor. Only that control should move. Confirm that two controls cannot overlap and disabling Allow controls over artwork requires moving the controls clear first.

Compare Follow player on Favorite, Repeat and Lyrics between a record player, cassette and portable CD. Set a button to Push with a Bronze finish. Change the deck and verify the explicit choice stays put. Compare the five text styles with a long title and tap the artist name. Check the time, shuffle indicator and lyrics. Save, reopen, undo and transfer by code. Verify that a layout saved before these options existed keeps its original controls.

## Cassette and CD players

Choose Use layout or cover in Playback visualizer. In the Now Playing layout editor, try Cassette deck, Pocket cassette, Portable cassette, Cassette recorder, Studio CD deck, Clear lid CD deck and Portable CD player. Preview the design and save. Wide includes Up Next. Portrait has a Queue button. Edit Artwork to switch between Original, Portable or Silver deck, turn the cassette horizontal or vertical, or switch between Clear lid and Portable CD. Test separate portrait and wide choices, undo, reopening drafts, and transferring the layout by code.

- In Artwork, switch Media label between Album artwork and Track details. Check long titles, a new song from the same album, and a missing cover. Look for a side A badge on the cassette and rotating title and artist on the CD. Switch to Turntable and compare Center label with Full record. Verify the spindle stays centered. Switch back and check the original label choice after export and import.
- Start playback, seek across a track, pause and resume. The cassette reels should slow as they fill. Check the title and artist on the tape. Check rotation, Stationary and the device Spin CD choice independently of record speed. Reduced motion should stop rotation without changing playback.
- Test Previous, Play or Pause and Next on each player with touch and the TV remote. Check the initial focus, especially when the cassette is vertical. Tap the disc on the phone. Verify that compact artwork under 208 points or dp and alternate visualizers retain a usable transport below the grid. On TV, open the full artwork display and check Select and Back without extra focus stops.
- A device visualizer override takes precedence over the layout. Select Use layout or cover to return to the saved artwork. Check that changing it does not erase the deck or speed from a shared layout.

## Turntable

Choose Walnut, Studio or Ivory from Playback visualizer. Reopen the menu to change Record speed. Check Stationary, 5 RPM, 33⅓ RPM, 45 RPM and Ludicrous. Confirm that the audio speed stays the same. Pause, resume and seek to the end. The label should stop on pause and the stylus should stay inside the grooves. Check reduced motion, downloaded albums, a missing cover, switching back to an audio visualizer and returning from the TV artwork panel.

## Playback visualizers

Open the expanded player or the current song’s More menu and choose Playback visualizer (Visuals on Android). Use layout or cover is the default. The choice stays on the device, including the TV artwork display. The seven audio visualizers use decoded audio only. The turntable reads the current position and artwork. No audio capture permission is necessary.

- With the remote, select each of the seven audio visualizers. Verify focus and Back, then relaunch. Check the saved selection on the phone separately.
- Try a stereo channel test and low and high tones. Check that stereo and history isolate each side and frequency displays move across the spectrum. Pause, seek, skip, silence the source and resume. Watch for stale traces or clipped art. Check reduced motion.
- Test originals, conversions, downloaded phone tracks, EQ, ReplayGain, fades and compatible external outputs. Verify uninterrupted audio while opening and leaving the display, unaffected output levels, artwork during pause and fallback when readings are unavailable.
- Confirm that backgrounding or selecting Use layout or cover stops sampling. Profile CPU, energy and dropped frames on actual devices.

## Mini-player

From Settings → Mini-player change cover art, song progress, the second line and both shortcuts. The defaults show the cover, artist and Next, with no progress line. Changes apply immediately on this device for the current listener. Choosing a shortcut from the opposite side swaps the buttons.

Start playback and return to a narrow phone list or the full-width TV Home shelves. Open Queue using a mini-player shortcut, edit an upcoming track, then use Back. Check the same source and position and TV focus on the Queue shortcut. Check an offline album cover, very long titles, hidden secondary text, both empty buttons, progress after seeking and resetting the layout. Change listeners and servers and confirm separate settings.

## Start screen

In Settings, select Home, Discover, Library or Now Playing, quit and reopen the preview. Now Playing waits for queue recovery and leaves restored music paused. Back opens Library, also the fallback for a missing queue. Automatic defaults to Home and keeps the offline Library fallback for remembered phones. Test a slow queue read while navigating away and confirm it cannot change the new page. Check that switching listeners restores separate choices.

### Headphone disconnection and sleep timers

1. Connect headphones and keep the speaker volume low. Delay the first Discover playback request, disconnect the headphones and let the response complete. Repeat with a paused queue at a known offset. Check that no music starts and the queue stays put. Reconnect, choose Play and verify the new request works.
2. Repeat during a delayed Daily Mix sample and while the clip is playing. Check that neither the sample nor the original song starts on the speaker. Verify the clip does not generate a song listen. Repeat on a TV with Bluetooth headphones. With playback on a separate Cast receiver, unplug headphones from the phone and check the remote song keeps playing.
3. During a song, interrupt audio with a call. Try normal system resume, then disconnect the headphones before ending a second call. Only the first call may resume the song. On iPhone also try a Bluetooth disconnect without a call.
4. Run a one-minute sleep timer during playback. Return from an interruption before expiry, then repeat with the screen asleep until after expiry. After the deadline check for silence and a cleared timer, even with Finish track selected. Repeat with a paused queue and a delayed preview. Confirm that explicit Play still works.

### Delayed playback and TV wake

1. On a test account, pause a queue at a known position. Delay the response to a saved mix in Mix Builder. Select Play, return to the TV home screen, reopen OtoHari, then let the response finish. Verify the original queue, position and paused state. There should be no new stream or start report. Choose Play again and check that only the requested mix starts.
2. Repeat with a Discover station, a weekly album, a recent song, a filtered song and a server shuffle. Try a second playback choice, Pause, and signing out while the response is pending. Check that the late result cannot replace the newer selection or start audio.
3. Leave the TV app during active playback with Now Playing open. Confirm that the system releases its controls. Reopen, check position and resume with the remote. Verify that the server sees only one start for the same play.
4. On a phone, switch apps during playback and verify music continues. Interrupt with a call while a mix is pending. Resume only the original song when allowed. Repeat and press Pause during the interruption, then verify playback stays paused after the call.

### Seeking before Play

1. Put the same short song in a saved queue twice. Choose the second occurrence, pause at two seconds and reopen with Now Playing as the start screen. Check the title, second position and total duration without pressing Play.
2. On a phone drag the timeline to the middle. On TV open Seek, move Right and cancel. Reopen Seek, move Right and confirm. Check that the new position appears immediately and survives restarting the app. Repeat for the rotary seek control. Confirm the player stays paused, with no audio transfer or listening event until Play.
3. Skip forward and back while paused, including two occurrences of the same song. Verify a new position starts at zero and that an earlier seek preview cannot seek the new occurrence. Selecting a row in the queue should still start that selection.
4. Repeat with a track missing duration metadata. Check that the original position survives, seek stays unavailable until playback supplies a valid timeline and there is no invented duration. Repeat with a non-seekable live source and check that its capabilities take priority. Verify the waveform appears after playback starts when enabled.

## Player layout checks

The built-in player stays active until the listener saves a device layout. Settings and the expanded player menu open the editor. Under **Now Playing layout**, Automatic uses the TV layout on TV. Otherwise, a window with a shorter side of at least 600 dp or points uses tablet layouts. A square window uses portrait. Select a target to lock it for this listener on this device. Choose Automatic to resume switching. Existing portrait and wide layouts remain the phone defaults.

- Try rotating, folding and resizing in split view. Save different layouts for portrait and landscape. Check that tablets use the matching phone layout when their own is absent. TV falls back to phone landscape. With neither available, expect the built-in player. Edit a fallback, rotate before saving, then reset that target. Check that the original phone layout and all unrelated drafts remain unchanged.
- In the editor, choose the intended target before importing a single gallery file or QR code. Verify that each group remains one editable item, its child controls remain individually usable during playback, and Back restores focus. Try an invalid color, an unknown field and a multi-layout builder backup. Each must leave the existing draft untouched.
- Compare the key labels, button orientation, hardware finish and fader background in Preview and Now Playing. Use only the remote to activate Previous, Play, Pause, Next, Shuffle and Repeat. Verify captions stay readable and small controls retain focus outlines.

- On TV, use only the remote to select a tile, edit its position, change the size, add a tile underneath, preview, undo and redo. Check Back through editing and preview. Save and check initial play focus, including a layout missing both Play and More. These controls should still be available below the grid when omitted.
- On phones, hold and drag to move, or hold the selected tile’s lower right corner to resize. Pinch, pan and reset zoom. Try an overlap and an edge. Rotate and check that edits stay with the chosen layout.
- Interrupt the app after applying an item, recover the draft, then cancel and verify that the saved layout is unchanged. Check a different listener and server. Restore the built-in layout for one orientation only.
- Share layout text from a phone, review a supported v2 or v3 layout, load into a draft and save. Confirm that unsupported tiles and unknown options are rejected without replacing the draft. Check both shipping defaults.
- Display a TV layout QR code, photograph it with a phone and open the PNG or JPEG from Files in the phone editor. Check the entire white border is visible. Share a layout code from the phone and paste it using the TV keyboard companion where supported. Confirm that both directions require review and Save. No pairing token, account details or media links are added to the code. Any custom text is shared.
- Save and reopen a JSON layout file on a phone. Try a damaged code and a layout that exceeds the 1,200-character QR limit. A large layout should still work via file or JSON up to 64 KiB. Verify a new layout survives restart. Check that sharing the recap image on Android still works after sharing a QR image.

## Playback bar checks

Use Settings → Playback bar for the built-in player or edit Playback position in either custom layout. The default is a standard line with elapsed and total time. Song waveform is opt-in. It measures 112 peaks across the track, can require extra streaming data, and caches up to 32 completed graphs in the current player session. A failed or oversized read leaves a normal seek bar available. Editor previews use sample peaks and never open a stream.

- Test all seven styles. Change the three time switches independently, including disabling all labels. Verify both custom layouts survive a QR round trip and built-in settings remain separate by listener.
- On a phone, scrub and check the preview time and accessible controls. On TV, use the remote to choose a position, cancel once with Back, then commit with Select. Check the buffer indicator and seek target while paused. Try changing tracks, including adjacent duplicates, during a drag or seek preview.
- On a saved track, verify waveform playback with the network disconnected. Try FLAC, MP3 and Opus streams. Skip during analysis, leave the player and sign out. Check that no old peaks appear and that temporary data is released. Test a timeout, then a working song.
- Check pause and reduced motion in Animated wave. Exercise Smart Fade and ReplayGain together with Song waveform and confirm no extra plays are reported.

## Device theme checks

- In playback settings open Theme and choose Edit or share theme. Try the eight color fields, RGB steps with a remote, typeface, spacing and corners. Cancel should leave the listener’s theme unchanged. Save & apply should update only the local custom slot. Change to a preset, restart and confirm the DN copy and the custom copy remain separate.
- Use Show QR or phone text sharing, then paste the full v1 document into Preview import on the other platform. Check a non-English name, invalid input and insufficient contrast. A low-contrast draft can be repaired before applying. Check focus and back navigation on TV. Base and role overrides are carried in the document. Native controls use the palette and support a subset of web typography and dimensions.

- Change the theme in playback settings during a song. Inspect the mini-player, album flames, lyrics, seek bar, settings and queue. On TV use only the remote and check that focus stays visible on each surface. Verify light and dark system appearance changes with System selected.
- Choose a DN theme, then use Import from DN profile. Check the same server account on the web and a second device. Import should leave both unchanged. Switch back to a preset, restart offline, then reapply the saved profile colors. A second listener or server should have an independent choice.
- Import reads only the current appearance. Flat html, :root and matching data-theme rules can supply three- or six-digit hex colors for the canvas, panel, text, muted text and accent. Try disabled CSS, low contrast, unsupported styling, cancellation and a server missing the endpoint. Verify errors preserve the current palette.

## Phone navigation checks

- On an online phone, use the Search tab directly, type a song title and open Play queue from the header. Return to music and verify the text and selected tab. Repeat with Requests and Back. Check the mini-player and its controls remain available after each return.
- Switch to offline mode. Confirm all four local tabs work with networking disabled. Check large text on the narrowest phone size and confirm each icon announces its action and each tab its selected state.
- On TV, move through the top row to Settings and back, use Search, then open a saved queue from Library. Check remote focus returns to Saved queues after cancelling a review.

## Album and artist navigation

- Open the last card of page one in a long contributor search without loading page two first. Watch for more results as you reach the last three items. Check that the same search and contributor scope remain active. Move forward through several artists and back once. On TV repeat with the remote using Previous and Next, then press Back and confirm focus lands on the last artist visited. On phone drag horizontally across an album or artist, then check that short and vertical gestures do not turn pages. Try reduced motion and swipe along the list of artist sections.
- Test Recently added, a sorted saved section, artist releases filtered to EPs, and Appears on. Check the next page, artwork, matching guest tracks and Back. Include overlapping pages and a slow page while moving back one position. Confirm no duplicate cards or unexpected jumps. A plus after the count means the server has more results.
- Go offline at a page boundary. Retry loading more after reconnecting. Check remote focus on Next after a successful read. Try Back while loading and immediately open another result with the same title. Sparse filters may offer Load more if a batch had no new matches.
- Repeat from Library previews, a custom multi-row Home grid, a mixed set of pins, a Discover shelf and an artist’s release-type results. Check same-name items and a standalone album link opened from a song. Only the selected type within the original visible group should be reachable. Back after a copy change should restore the correct shelf. Discover should keep its other recommendations.
- Open downloaded albums and artists with the phone offline. Check that swiping uses only saved songs. Reconnect, switch albums during a slow load and confirm titles, stars and notes belong to the final selection. Navigation should leave audio and queue order untouched.

### Player gestures and display sleep

- On a phone, swipe up from the mini-player. From the Now Playing header swipe up for the queue. Pull down on the queue header to return to Now Playing, then down again for the original library page. Try the same gestures on the main artwork when the player fits without scrolling. Check that diagonal swipes, scrolling a long queue, dragging the volume knob and seeking never change screens.
- From an artist or filtered collection, expand the TV player and choose Full queue. Check focus on the current song without starting it again. Try Back from queue search, queue editing and the queue itself. Confirm the remote returns to playback controls, then to the same collection. Verify the mini-player Queue shortcut still goes directly back to browsing.

- On a phone, swipe left or right over the mini-player, title or artwork. Check the first and last tracks, repeat all, consecutive duplicates, a single song and an automatic advance during a drag. A short drag should spring back. Try seeking, scrolling the queue vertically and reduced motion.
- In player settings or the current song menu, enable **Keep screen on**. It defaults to off. Use a short device idle timeout. Phones should stay awake with Now Playing open even while paused. On TV test Now Playing, lyrics, Artwork and its Up next panel during playback. Pause or stall the stream on TV and check that normal sleep resumes.
- Leave the player, background the app, sign out and disable the setting. Verify that browsing and the mini-player respect the system timeout. Repeat on a second launch and confirm that the setting stays local.

### Phone password sign-in

Use a test listener with a reverse proxy path. Test a server with only local password sign-in, one with Jellyfin, one offering both, and one offering neither. Changing method should clear both fields. Cancel and reopen, test an incorrect password, then sign in and browse. Relaunch twice without entering the password again. Sign out and verify that the next launch offers sign-in. Check session removal in DN. Confirm that a failed device approval never submits a password.

### Home and Discover previews

- In Edit Home, add This week, Dig further, Later, Past weeks, Followed artists, Releases from followed artists and Upcoming concerts. In Edit Discover, add a weekly preview and keep its shortcut. Move them independently. Save and reopen. Existing layouts should stay unchanged until edited.
- Check five columns on TV and two on phones. Change one preview to a list, then Heading only. Check that View all still opens the right list and the heading alone makes no preview request. Disable one endpoint on a test fixture and retry that section independently.
- Open a pick with the remote. Check Full list, Back, playback of an owned album, a sample of an unowned album, Save for later and removal from Later. Replace a pick on the server between loading the preview and opening it. An unavailable pick should offer the full list with no actions for the replacement.
- Open followed artists and concerts, return to the original row and check focus after an unfollow. Verify that a device with a previous layout code can import it, and an older build rejects codes that include new sections.

### Separate keys layout

Choose Separate keys in the Now Playing layout editor. Check the dedicated Play and Pause controls, including at the end of the queue with autoplay on. Press Play twice and verify playback continues. Open Track radio and browse the mix choices with a remote. Leave without replacing the queue, then test Play next and Start mix separately. Remove one transport key and verify the combined Play/Pause fallback appears. Undo and share to the other platform. Check that an outlined Play icon, Seek bar style and time labels survive transfer.

Use a grid with both Playback position and Seek bar set to Song waveform. Confirm a single waveform analysis per visible track, cancellation on leaving the player and no stale peaks after jumping between duplicate queue entries. Verify touch seeking and remote seek cancellation independently on both controls.

### Playlist recommendations

Under Edit Discover add the **For a playlist** shortcut. Verify that only owned, visible DN playlists appear. Try an ordinary playlist and a generated mix. Verify Back returns to the picker with focus on the selected playlist, then to Discover. Check a playable local recording, a remote preview, empty suggestions and a server without the suggestions endpoint. The playlist should stay unchanged.

### Dials and player volume

Choose Dials in the Now Playing layout editor. Check portrait and wide on phones and wide on TV. Select Volume on TV, use Left and Right for one percentage point or Down and Up for five. Done and Back keep the last level and return focus. Select Seek, move the cursor and try both Back to cancel and Select to commit. Confirm that changing tracks invalidates a pending seek. Verify that navigating past an unopened control never changes playback.

On phones, turn both knobs across the bottom of the circle, reverse at the limit, and cross the center. Check VoiceOver or TalkBack adjustment. Try the slider, resize the knobs, change time labels, toggle Listening room, and share the layout with the other platform. While listening at low device volume, change player volume during a Smart Fade and check mute through a handoff, pause, seek, preview, and app restart. Confirm the hardware volume stays independent. On iPhone check that external playback defers to the receiver and local playback restores the stored volume.

### Listening preferences

On a disposable account with no real external services connected, open Settings → Listening preferences · DN account. Cancel a change and confirm the web settings stayed the same. Change one supported setting, choose Save to DN and verify it on the web. Make a different edit on the web while the form is open, then verify that saving offers Reload. The API has no atomic version check, so a simultaneous web edit during the write can still race. Verify unsupported settings stay hidden on older servers. Cancel the separate confirmation for automatic mix requests and verify nothing was submitted.

### Home playback and chart checks

- In Edit Home, use Choose sections to add Library tracks, Recently played tracks and Recently played albums. Cancel once and verify the layout stayed unchanged. Save a second time with different preview styles. Try the order-only code on the other platform and confirm the section order transfers while pins and display choices stay local.
- Check a repeated listen, a recording with no local match and a recording shared by two copies. Only a unique recording should start. Cancel a slow lookup with Back or Cancel and check the current queue stays intact. Refresh Home and check the history changes.
- Expand Library tracks. Play through a page boundary and confirm title order. Load more and use More to queue selected tracks. Shuffle with at least one page still unloaded. Check that playback reaches other pages while the shelf stays in title order. Repeat with Favorite songs, Four stars and up and Library shuffle. Cancel a slow shuffle or start another queue before it returns. The late result should never take over. Keep unrelated albums and listening events out of that batch.
- Add each monthly chart to Home or Discover. Turn off one preview, verify its heading still opens the full chart and try changing the period. Verify Back with a remote, including after viewing an artist or unowned album. Check narrow phone widths and large type as well.

### Concerts, smart filters and Up Next

- On a disposable DN account, open Home and Discover with concert and release previews. Verify the badges on the web persist until opening the matching full list. Check Retry after a failed acknowledgment and make sure an older server can still show the list.
- In Concert cities, search with the remote keyboard, add a match, change its radius and cancel. Reopen to verify the draft was discarded. Save a change while another client edits a different city and verify both changes survive in server order. Edit the same city on both clients and check the reload notice. DN replaces this list without a revision token, so a change after the last read can still race the write.
- Filter Favorites by search text, then combine a genre and a year using Match any. Check that only matching favorites play, each appears once, and reopening the saved device playlist preserves the search. Reset the filters and check simple sorted paging. Advanced results share the smart playlist limit of 10,000 unique tracks.
- From TV artwork, press Down and open Edit on an upcoming song. Try Add to Up Next, Play next and Remove from queue. Verify focus after each change. Repeated current tracks, wrapped history and station rows should have no edit button here. Leave a menu open as a song ends and verify it cannot change a different occurrence.

### Recommendations and queue suggestions

- Add Weekly exploration, Gaps in artists you collect and Discover highlights to Home. On a server with older charts, try Top picks for you or Because you listened. Check that a chart appears only when the server sends it and that the combined row skips separately selected charts. Change Discover independently under Choose individual recommendations. Transfer an older Home order and a full 48-section order in both directions.
- On a single chart, compare a tile with View all. Verify the full list preserves ordering and reasons. Try a weekly track with one exact local recording and another with multiple copies. Only the unique match should play. Preview should still work independently.
- Open Suggestions from Now Playing on TV, or Queue suggestions from the current track menu on a phone. Also try Down from TV artwork, Queue suggestions, then Back. Select several songs with the remote, including the last one. Check focus after removal, the Up Next order and the current playback position. Try a refreshed list, a long paged queue and a queue replacement during a slow fetch. Check that station playback keeps its own controls.

### Smart playlist groups

- Open Favorites, search for an artist, then filter by five stars. Choose Add group, Match any, and add Genre twice with Rock and Punk. Apply the group, sort by date added and save the filter as a device playlist. Check for secondary genres and duplicates. Use Back while editing a nested group and make sure the previous rules survive.
- Limit the list to 12. Preview tracks should show the first ten without changing playback. Use the remote to reach the last row and return to the draft. Save, pin to Home, reopen and check that both Play and Shuffle use only those 12 songs.
- Try Exclude favorites, Exclude genre, Exact rating, Exact year and Exact play count. Compare Lossless with an explicit exclusion of WAV on DN 3.4. On phones, simulate a failed second page during automatic downloads and verify that previously saved tracks remain.
- Open a compatible device list and choose Review in DN editor, then Save to DN. Confirm the original stays pinned. Try a nested group or a format rule and check the copy action is hidden. A legacy server accepts only a minimum rating with default ordering and no limit.

### Saved filters on Home and Library

- In Library, open Filtered sections. Add a contributor search and a rated album section excluding MP3. Give each a different position and display on Home and Library. Check Cancel, Save, restart, a second listener, hiding a section and showing it again.
- From Favorites, search and add a group of song rules. Save filters as section. Open the heading with a remote, choose a result, then use Back twice. Check focus returns to the heading. Check remote selection from the preview starts the chosen song even after a reorder and rejects a song removed since preview.
- Compare heading only with a five-across TV preview. Check that heading only skips preview requests and that a failed shelf can retry without interrupting playback.
- On a phone, use Keep offline or Downloads → Download settings. Start with overlapping artists, edit the saved filter and refresh over an allowed connection. Check deduplication, exclusions, playback without networking and retention of manual files. Test a deleted section, an incomplete second page and over 100 parent matches. No partial snapshot should remove existing files. Remove a missing source explicitly in Automatic downloads.

### Past weeks and Kept picks

- Add Kept picks to Home and Discover on one listener. Verify the original layout for another listener. Check a shared layout from before Kept picks and a new layout including it on both platforms.
- Open Past weeks and filter by answer and an artist with a plus sign. Check Load more, Refresh, Cancel, Back and Reset with touch and remote. Compare the totals with all weeks, including weeks outside the current filter. No answer should be written.
- Check that Kept includes pending requests. In Choose music, check that only available albums have track folders and More can advance through a page of pending requests. Verify exact album matching on selection and play a track on the remote.
- With an existing queue, try each Queue album action on a multi-page album. Verify album order and the current song. Test a missing page, a stale library match and a changed queue during loading. None should insert tracks. Queue album reads up to ten pages of 100 tracks and rejects longer albums as a whole. Play album uses normal paged playback.

### Discover history and weekly album details

- Use a disposable DN listener. Compare a linked and an unlinked account on stable 3.3 or later. Dismiss the import prompt, reopen Discover and switch listeners. On 3.2 and unknown versions, verify no history status request before acknowledging that checking may trigger an export.
- In Settings, open Discover history. Check Back, cancelled actions, import progress while active and the account conflict message after an edit on web. Verify the upload link or TV QR keeps the proxy prefix and contains no credentials. Never test deletion on a personal account. Check refreshed recommendations and retained play totals after confirming removal.
- Show This week on Home and Discover. Scroll a pick halfway into view by touch and remote. Check one shown event per group per UTC day during the session. Background, offscreen and past-week cards must stay quiet. Open Details and browse editions, then play a sample. Verify opened and sampled events only for the corresponding action, with no scrobble. Check Back and focus return. Test an older server with no event endpoint.

### Exact queue and playlist moves

- On a phone, tap a grip for exact positioning and cancel. Drag in both directions and off the visible list to scroll. Check release outside the editable range, a track change during a drag, duplicate songs, stations and read-only playlists. Verify screen reader actions and hardware arrows on Android and iOS 17+.
- On TV, check that Edit opens the position editor without a touch grip or keyboard taking focus. Use the single steps and, for long lists, the ten-place steps. Check bounds, direction of the neighboring song preview and Back before confirming a move. A paused queue must stay paused and focus should return to the moved song.

- Use a queue with duplicate tracks, explicit picks and a playing prefix. Open Edit → Move to position from Queue and from the artwork Up Next panel. Check After current, Last, numeric input, Cancel and the remote Back action. Positions include played rows. The current and past rows must be protected. Let playback advance while entering a number and verify no stale edit is applied.
- On a disposable, editable DN playlist with duplicate tracks and an unavailable entry, move the second duplicate to position 1. Check the entry ID, new order, scroll position and unchanged playback. Repeat after a web edit and expect a reload prompt. Check portrait width, a TV software keyboard and a read-only playlist.

### Downloaded Library on phones

- Download a mixture of manual tracks and automatic filter matches. Disable networking, open Library → Downloaded only, and compare heading-only and preview sections. Check Play, Shuffle, selection and the order after choosing the second preview track.
- Edit a rating offline, then check nested favorite, rating and genre rules. Check that unknown ratings and missing genre data do not count as explicit negative matches. Album, artist and play-history filters show downloaded tracks from the last DN sync. Combine release years, lossless or lossy audio, explicit source formats and exclusions in Match any and Match all groups. If an older download lacks a necessary tag, check that a saved section uses its last confirmed membership for that song. Missing formats alone must never qualify as lossy or pass a format exclusion. Check an unconfigured filter, a missing file, an excluded track, shared albums and a refreshed section after reconnecting.

### Server downloads in Requests

- Use a disposable server queue with over 30 entries, including a long-running transfer. From Requests → DN downloads page through history. Check that older transfers stay visible once, progress updates in the foreground and Back from a confirmation leaves the transfer alone. Verify focus on static rows and horizontal actions using only the remote.
- Start a manual search for a failed album, back out of the match picker and reopen it without starting a second search. Choose a candidate on web while reviewing on the phone or TV. Confirm the stale pick is rejected. Try a queued source change after bytes start arriving. Check that a held task offers no transfer changes, only admins can retry import and no action changes a phone’s offline files.

### Artwork display controls

- Set the timeline to a waveform with only remaining time. On TV open Artwork, press Up to show lyrics and Down for controls. Check that the buffered range, times and waveform agree across both views. Try seek, Back to cancel, and volume. Change visuals, then check the lyrics are still visible when the panel closes. Repeat with all time labels hidden and an unseekable source.
- Check a song change during a seek preview and when visiting queue suggestions. Hardware Play/Pause should apply once per press. Check background pause and return. On iPhone and Apple TV, present full-screen details, a picker and the layout editor during playback. Check queue, sleep timer, play reporting and downloaded files survive returning from each cover. Signing out must still tear down the session.

### Now Playing links

- Play a guest song from a compilation. Test title actions, the credited artist and owning album from both the standard player and a layout with separate metadata fields. On TV start from Play and move focus to each label. On phones check a horizontal swipe changes songs without opening a detail page. Back should return to the originating list without affecting playback.
- Start with a sparse playlist entry and verify that opening a credit resolves only the matching local file. Check cancellation, missing artist IDs and another same-named song on a different album. Verify the track menu links work for a song other than the one playing.

### Home shortcuts and downloaded filters

- Add By ear, Your taste, For a playlist and Requests to Home while keeping them hidden on Discover. Reorder, save and reopen. On TV verify focus, activation and Back for each. Share with the other platform, then import an older layout and check that pins survive.
- On phones keep an album filter and a contributor filter offline. Sync two artists with a shared track, then disconnect and restart. Verify both credits open their own list, exclusions and missing audio stay hidden, and full-section Play queues the shared song just once. Check swipes between groups, Back to the selected group and a heading-only section. Older indexes should play their existing songs until refreshed.

### Downloaded Home and queue navigation

- On a remembered phone, open and pin a radio station and a Daily Mix. Download a subset of the songs, restart in airplane mode and open **Home → Downloaded only**. Check order, repeated songs and missing files. Play the station to the end and verify it does not request more songs. Reconnect and open a new mix in the same slot. Verify the old songs no longer appear under the new name. Repeat with an earlier station pin imported through Edit Home, once with Cancel and once with Save.
- On a remembered phone, save albums with identical names, a playlist containing repeats and a smart playlist. Pin a song, album, contributor, playlist and mix. Include a heading-only section and a filter between two online sections. Select Home as the start screen, disconnect and reopen. Verify Downloaded only preserves the listener’s order, hides unavailable rows, uses local covers and opens full downloaded groups. Test Back, swiping, edits, playback and Show all music after reconnecting. Automatic should still start in downloaded Library offline.
- Test a queue of at least 500 tracks including repeated songs. From Queue → Options → Find in queue, or Find on TV, try an album and artist, a numeric title, #421, First and Last. Selecting a result should scroll to the chosen occurrence and focus it on TV without seeking or playing. Back should preserve the current song. Repeat from the mini-player queue, then check that a queue change during search cannot activate a stale result.

### Artwork controls, saved waveforms and requests

- Use only the TV remote. In Artwork press Down and toggle shuffle twice, cycle repeat, pin an album and open Rate & favorite. Advance to the next track before saving a rating. The edit must apply to the displayed song. Verify Home reflects changes and Back returns to playback.
- On a phone with existing downloads, confirm Prepare waveforms defaults off. Enable it in Download settings, save a new track, restart offline and use the waveform bar. Check manual and automatic downloads. Cancel during analysis and confirm completed audio stays playable. A missing or damaged envelope should fall back to local decoding.
- Use a disposable DN server. Open Requests → Wanted on phone and TV. Check owner names as admin, retry dates, match badges and a partial album. Cancel a confirmation, then change a watch on another client before confirming. Verify a refresh instead of a write. Clearing finished watches has server-wide scope for admins.
- In Requests → Approvals → Playlist approvals, review a multi-album request. Test a partial selection, Select none and Back. Confirm the selected and declined counts. Change the pending set on another client and confirm stale decisions are refused. Verify an older server without grouped approvals still allows individual reviews.
- Open Discover → Your taste → What you told Discover. Add an artist by name on a disposable account. Check that Follow and downloads stay unchanged. Remove the entry on another device before confirming removal here. Expect a refresh warning. Repeat with an older server missing stated artists and verify answers and tuning still load.
- Enable What you told Discover and Listening groups in Home and Discover. Check heading-only mode, a card from later in the list, Back and remote focus. Transfer a layout with all 60 sections across platforms and undo it.
- Add Next Discover pick on Home and Discover. Check the reason and album against the first unanswered recommendation on the server. Open it and save for later. On return, check the new pick. After answering the last pick, check the next set date. Test Back, View all, heading-only mode and a set that rolls over while Home is open. Check that Past weeks shows dates.
- Save a queue with duplicate songs and explicit Up Next picks. Choose Review and back out while music plays. Confirm the current queue stays intact. Load paused at the second occurrence, then check the saved position is unchanged when reloading. On phones, enable downloaded-only with a partial set. Check the skipped count and cancel. Remove a download during review and check that a stale selection cannot replace playback.
- In Themes, try cover colors for playback and then for the entire app. Check the queue, Discover, Home and fullscreen artwork. Change albums rapidly, return to one with no cover and verify the base palette returns. Repeat offline on phones.
- Set the wide artwork tile to Walnut and the portrait tile to Brushed silver. Check preview, undo, save, transfer and reopen. Confirm a change to Frosted glass follows the cover even with global artwork colors off. Confirm TV focus stays visible across dark and bright covers and the finish ends on leaving playback.
- Use the display editor for Popular albums by period on both Home and Discover. Choose This week on one and All time on the other. Check View all, heading-only mode, retry, Cancel and reopening. Use standard should restore This month.
- Open Sleep timer from the main player, a custom timer tile and TV artwork controls. Switch between 45 minutes and 2 tracks, check each value is retained, and back out with an existing timer active. Start, replace and cancel a timer and check the return destination, including a track transition during editing.

### System controls and the phone car scene

- Play a song on each Apple target. Test system transport, seeking, rate, repeat and shuffle. Open a Discover sample and check the system title, duration, disabled queue settings and absence of the previous album cover. Cancel while loading, finish a sample, change tracks, close and sign out. Verify a TV Play/Pause press changes state once and leaving TV stops audio and clears metadata.
- Both iPhone hosts request CarPlay Audio. Use a profile with the CarPlay Audio capability for the actual app identifier. Check the exported host's signed entitlements as well as its provisioning profile. The widget host also requires its shared App Group. The extension only needs that group. Apple TV requests neither. An unsigned build or a USB profile without the capability cannot validate CarPlay. From `mobile/ios` run `python3 OtoHariNative/verify-signed.py /path/to/OtoHariNative.app` on the signed device app. Add `--widget` for the widget host and specify `--identifier` if using a different app ID. Before TestFlight, run the same check on the exported distribution app with `--identifier app.dnmusic.mobile --distribution VERSION BUILD`. This rejects a USB preview, a device or enterprise profile, mismatched versions, debugging entitlements and missing privacy manifests. It never uploads the app.
- In the CarPlay simulator, launch car-first with protected data unavailable and then unlock. Restore a queue with repeated tracks and verify the current position stays paused. Open the phone app and check both views use the same player. Select the current row to resume, then select a later duplicate. Reorder and sign out on the phone. Verify old car rows cannot start music, the dashboard clears, and disconnecting the car alone preserves the phone session.

### Phone playlist shortcuts

Use a remembered account. Open a regular playlist, a device smart playlist and a DN smart playlist. Add a launcher shortcut on a supported Android launcher or add an app shortcut and long-press the iPhone app icon. The playlist title will be visible outside OtoHari. The shortcut should open the list without playing it. Try cold start, switching from Now Playing, and an in-progress edit. Check rename, deletion and sign-out, then switch listeners and confirm a previously saved shortcut cannot open another account’s playlist.

### Home history and provider charts

- Put Recently played albums and Recently played tracks side by side. Check a DN 3.4 account with two songs from one release group. Expect one album card and both song entries. Open the album and use Back from both the preview and expanded list. Check remote focus and cancel a slow lookup before it opens.
- Try a local-only top albums list and a Popular albums chart with both library and catalog releases. Check the order, album previews and View all. Enable New from your artists alongside Discover highlights and check for duplicates.
- Compare Artists you love with the list in What you told Discover. Your favorites shows the provider's loved items. Check that either source can be absent independently.

### Review library matches

Open Weekly exploration or a track chart with at least two identifiable songs. Choose Find library songs. Verify that merely opening the guide does not fetch tracks, that Back cancels a lookup and that a failed lookup offers Retry. The playing queue should stay unchanged until you choose an action.

Try **Play if owned** on a weekly song with no recording ID. Check that the title, artist and supplied album identify a single library file. Repeat with an unrelated artist and check that Preview remains available. A conflicting recording ID, incomplete search or two matching files should leave playback alone. For an explicitly linked local album with a recording ID, require that recording on that album.

Use repeated songs, two files for one recording, another album and a missing recording. Check that only unique matches appear in order with repeats intact. Try deselecting one repeat, then Play next or Add to playlist. Check that a guide with more than 25 identifiable songs offers separate ranges. Repeat from Choose music with the remote and check that Play all includes songs beyond the first page of matches.

### TV controls during track changes

Open Artwork, press Down, then focus Sleep timer. Let the song finish. Check that the second song plays and that Sleep timer stays focused. Open the timer, change tracks with the remote and press Back. Focus should return to Sleep timer. Repeat with Full lyrics, Queue suggestions and Choose music. If a station replaces the queue while suggestions are open, check that Back to artwork is reachable when suggestions disappear.

While rating a song, skip to a different song. Check that the editor still names the original song and saves only its rating. Open Full lyrics and skip again. The words should follow playback. Selecting a new song in Choose music should return to the artwork display. Back from the controls should also return to the display.

### Choose music during playback

On a weekly album with an artist MusicBrainz ID, choose **Artist**. Check This week, Later and Past weeks on phones and TV. Open an artist with a common name and compare the releases to the credited artist on DN. Back should restore the same album and scroll position. On TV confirm the Artist button regains focus. A missing artist ID should leave Preview or Play album available without a guessed artist link.

On TV try **Choose music → Next Discover pick → Artist → Top songs**. Confirm the sample and library actions stay separate. Use Back twice to return to Artist on the pick. Verify the original queue position and repeat with a playable pick. Artist radio should be pinnable separately from the album. Browsing should never start a stream.

Add **Next Discover pick** to Home. Pause a song and press Down on the artwork screen. Open **Choose music → Next Discover pick**. Check the artist and album against This week. For an album outside the library, check that Preview has no queue actions. Back out before the audio starts and verify there is no sampled event. Try again, let the clip start and check for one sampled event and no listen. Back should return focus to the preview, then to the shortcut. Confirm the original queue stays paused at the same position.

Answer the pick on another device. Open the shortcut again. If the Home teaser is stale, check that an answered or replaced album is skipped even if a different album has its old slot. Also try a chart with a library match and a preview-only result. Check that the library match opens playable songs and that the preview stays out of the queue.

On TV, pause partway through a song. Open **Choose music → Search** and type a term shared by an artist, album and song. Check that typing only filters recent searches. Submit with the keyboard or select **Artists, albums and tracks**. Open a collection and go back. Verify the song queue contains only local track matches when playing a result. Check that browsing alone preserves the paused position.

Repeat a recent Contributors search from Library. Confirm it keeps the contributor scope, and Back returns to the same search even when the most recent entry moves to the top. Empty the input, choose **Clear history** and check the field regains focus. Verify Library history is also cleared for this listener, and a second listener’s history is unchanged.

On TV, arrange Library with Playlists first, a saved contributor filter second and Tracks third. Open **Choose music → Library** during playback. Verify that order, including filters placed after the last section. Look under **Other sections** for hidden categories and recently played albums. The car browser keeps its separate menu.

Use **Explore** beside a contributor. Check Songs, Albums, Appears on, Favorites, Rated and Similar artists. Pin the artist from Songs. A guest appearance should show only matching songs, even on a compilation. If a page has no matching files, use More to reach the next page. Check that artist and album radio only appear with a valid MusicBrainz seed. Verify pinning the station and the original collection creates two independent Home entries.

Select **Explore** beside a repeated song in a playlist without starting it. Check album, artist, similar songs and radio while the current song changes. Back should focus Explore on the same occurrence. Check **Play from here** uses that occurrence and retains the following songs. Try adding just the chosen song to Up Next, pinning it to Home and opening it from a search result. Verify the plus control stays hidden while a station is playing.

In Discover, put **For a playlist**, **Charts & following** and **By ear** first. Open **Choose music → Discover → My Discover** with the remote and check that order. Pick an owned playlist and check that only playable library matches open. Switch from monthly to yearly charts and go Back without changing the saved Home period or marking releases seen.

Add **By ear** to Home. Open the shortcut from Choose music. Try the current song, a favorite from a second page and a recently added song. Verify the selected song stays the same if playback advances. Check Play all, Shuffle and pinning a matched song. The seed and duplicates should be absent. Try a server without audio analysis, then use Back to return to the seeds.

On TV, open Artwork, press Down and choose **Choose music**. Put Rated and Daily mixes first on Home, then pin a playlist. Confirm the pinned folder leads the list and the two chosen sections follow it. Go into a playlist with repeated tracks, follow More and use Back. Check focus returns to More. Start the later copy of a song, verify the queue index and check the display returns to artwork. While a song ends, navigate through Library and confirm the selected folder stays open. Check loading cancellation, an empty shelf, retry, Back and the remote media keys. Test a radio station from its second song and verify the station keeps filling.

Add Recently played tracks, Recently played albums and Never played to Home. Confirm Choose music respects their order. With these sections hidden, open Library or its Other sections folder for history, or Discover for Rediscover, Never played, Kept picks, stations and daily mixes. Repeat from the car music browser under Library. Check that a missing recording ID or two different local files for the same recording never auto-select a song. Choose an album and confirm it opens its track list. Back should retain focus and the current queue.

Search the library for a term with punctuation. Select Albums and open a result from More. Check that the whole album appears even when no song titles contain the term. Check contributors under Artists, redacted lists under Playlists, local genre matching and favorites-only results. Repeat with short and very long names, cancel during loading and check focus on the remote.

With an ordinary queue playing, use Search inside Choose music. Check that typing or cancelling sends no query. Choose Tracks, navigate through More and use the plus beside a track. Test Play next, Add to Up Next and Add to queue with repeated songs. Check that the artwork browser stays open, focus returns to the same add button and music continues. Let the playing song advance before choosing Play next. The pick should follow the new current song. Replacing the queue or starting a station while choosing a position must prevent the insertion. Check that selecting the song itself still plays from the chosen occurrence.

In the CarPlay simulator choose **Music** on the queue, including when no track is playing. Try Library → Pinned to Home, Playlists, Favorites and Downloads. Check the Up and Cancel buttons on long lists. Select a track and compare Now Playing with the phone. Verify the host list limit, removal of a download while the list is open, and sign-out during a slow lookup. Test with a provisioned CarPlay target before release.


### DN 3.5 library and album checks

- Use a disposable library. Open an album with a failed pinned download. Choose DN downloads and cancel Retry pinned edition. Choose Retry any edition and confirm the new attempt permits another edition. Try manual search with a preferred edition and verify the search stays open to all editions. Change the task on the web during confirmation and check that OtoHari asks for a refresh.
- Dismiss that album’s settled notices. Check the account or server scope in the prompt. Confirm another album’s history, held files and pending retries remain. On an older DN server or with the public API description blocked, verify no clear request occurs.
- With an admin account open Artists, Albums, Tracks and Favorites. Toggle Server plays and reverse the ranking. On Tracks add a personal Never played rule, search, then load the next page. Compare with DN. Play, restart and let the queue refill. Shuffle should have an independent cursor. Save a playlist and check it retains its own sorting. Pin a result and verify the total does not travel with it. Confirm listeners and curators see no control.
- On a compact phone, open Library → Playlists. Confirm the active tab is fully visible even with Downloads available. Change categories, return from a detail and scroll to Search downloads.
- Under Copies & editions cancel a cover refresh, then try it again and confirm. Verify the archive result, local artwork preference and cached album after returning. Change the administrator role or album on DN during confirmation and verify there is no update.

### Review DN downloads and held files

Use disposable DN accounts and synthetic files only. Repeat on phone and TV using just the remote on TV.

- Open Wanted, choose Details for a watched album and open its tracks. Preview a sample, return to the same watch and check that the main queue position survived. Keep admin attribution out of sample queries.
- Under Requests → DN downloads, check Hide history on a later page. Check the warning for account versus server scope. Cancel first. Confirm with a disposable account and compare the server count across pages. Scheduled retries, held files, active transfers and local downloads must survive. Change the listener’s role during confirmation and verify the app stops the action.
- Open Review held files from an individual task containing files from two transfers. Check the selection is limited to that task. Return and open the full list. Verify that admins see the wider scope. Check an older server and a listener without curator access.
- With a large album, select two files and jump to Actions. Verify eligibility counts, the exact filenames and the permanent deletion warning for import folders. Cancel with Back. Try a preview, check a bounded range from the signed-in DN server and verify an invalid audio response leaves the queue usable. No held filename should reach a preview provider.
- Check import, replacement, fingerprint recheck, Get from album and Match to album. Change a file or role on the web before confirmation and check for a refresh instead of a stale edit. Compare the batch fingerprint result with DN.
- As a curator, check a held album edition. Review the proposed track list and unmatched library copies. Check the extra approval when no files match. Change a placement or edition on the web before committing. Verify a fresh review is required. Simulate a successful edition change followed by a failed import. Verify the app reports the partial outcome and sends neither write again automatically.

### Artist photos

- Open an artist photo from Library and catalog search. Use Back on TV to cancel editing, then close the viewer. Keep playing throughout.
- Choose a photo on a phone, check its orientation, cancel, then save. Only a static image up to 1024 pixels on the long side is kept locally. Check that photos over 12 MiB, 20 megapixels or 8192 pixels on either side fail without losing the previous photo.
- When DN supplies a Wikimedia portrait, verify that only an explicit preview contacts the image host and sends no DN credentials. Check a broken image, a redirect and a lost connection. Save on the device, reopen the artist and choose Use original. Apple TV may reclaim these cached photos.
- Compare the artist across lists with the same MusicBrainz ID. Test a different listener, a second server, a namesake and a downloaded group with no stable artist ID. Verify that photos remain separate. In downloaded mode check that the fallback uses cached album art without a network request.

### Select music

- In Library or local search, load a second page, choose Select music and pick two albums in reverse order. On a phone, also start from a long press. Try artist, genre and playlist rows. On the smart playlists screen, combine device and DN lists.
- Review tracks before acting. Check the chosen order, album track order and duplicate songs. Deselect one occurrence. Try Play, Shuffle, each queue placement, Add to playlist and phone downloads with synthetic music.
- Use only the TV remote. Reach the action column from a late row. Back should return through Actions, track review and the selected collections to the original list. Cancel a slow read, then retry. An empty collection, failed later page, cursor loop or selection above 10,000 tracks or 500 collection pages must leave playback unchanged.

### Playlist artwork

- Use synthetic music and disposable DN accounts. Open Artwork from a regular playlist. Choose an album with just the remote. On a phone try an oriented photo. Check the static square preview, then go Back without saving. Compare a second account and a second server.
- Save on this device. Check Home pins, Library, playlists and the matching downloaded group offline. Repeat for device and account smart playlists. Neither smart playlist type should offer uploading to DN. No network calls should be needed in downloaded mode. Apple TV may reclaim its local image cache.
- For an owned regular playlist, share the image and check the visibility warning. Confirm on the web and in a second client. Check that a collaborator can keep a device copy without changing the shared cover. Removing the local choice must restore DN artwork or a collage.
- Replace a cover in the web app during editing. Verify the pending edit stops even for a replacement within one second. Also test loss of ownership, an older server missing cover metadata, a bad receipt, and dropped connectivity after a write. Check for a single request and explicit reload. DN has no conditional cover write, so a simultaneous change after the preflight read is still possible.
- Reset the shared cover and check the collage on the web, the previous list and a Home pin. Check an empty playlist too. Verify no track order, play state, playlist metadata or unrelated artwork changes.

### Offline mode and TV collection controls

#### Reconnect checks on a remembered phone

Use a separate listener and one downloaded Daily Mix song with a known play count. Keep the same listener across player restarts.

- In offline mode, play the download to the end. Verify one pending listen and no live playback report. Disable offline history, turn off offline mode and reopen the player. The pending listen should remain on the phone. Enable history again and verify one new play on DN. Reconnecting again must leave that count unchanged.
- Repeat with history enabled and DN temporarily unreachable before the request can send. Restore connectivity before launching the app. Verify the unsent listen syncs on launch without toggling Wi-Fi. If the server received the request but its response was lost, verify the client does not resubmit it.
- While a submission is pending, recreate the player, discard pending listens and reopen again. The discarded listen must not return. Check a different account separately to verify isolation.

#### Offline controls

- On a remembered phone, download a song. With Wi-Fi still on, start streaming another song and enable Offline mode in playback settings. Check for paused playback, the same queue position and a stopped download batch. Manually restart interrupted transfers when back online. Check that new requests for streams, previews and DN data stop. Requests already sent may finish. Explicit sign-out still attempts revocation.
- Restart offline. Check Home pins, Library, Downloads, downloaded playback, car browsing and saved song ratings. Verify old online car selections cannot replace the queue. With listening history disabled, verify no new reports. Enable it and finish a downloaded song. Check for a pending play that syncs only after going online. Check that changing accounts does not carry over Offline mode.
- On TV, open Choose music during playback. Check Home shelf order and select an album and a pinned playlist with repeated tracks spanning two remote pages. Check Play all, Shuffle, Play next, Add to Up Next and Add to queue for the whole selection. Cancel a queue action and verify remote focus returns. Check that stations and later pages do not offer whole-list actions. When DN provides a continuation, the first page supports Play all and Shuffle but prevents adding the partial list to the queue.

### Saved queues and the DN account queue

- From TV Artwork, press Down and move past Up next to Saved queues. Open Review, then press Back twice. Check that focus returns first to Review and then to Saved queues. The current mix and the browser location should be unchanged.
- Save two queues with the same name, one with a repeated song saved at its second occurrence. Use Review and move right from Back to Load paused. Check that Artwork shows the saved name and the second occurrence with the saved time. Check that no stream starts.
- Reopen Saved queues. Only the loaded queue should be marked Current queue, with focus on its Review button. Choose Restore previous queue and check the original song, position and pause state. Repeat on phones from Library or Queue. Switch on downloaded-only filtering and check that the restore shortcut disappears.

- From Library with no current song, use a remote to open Saved queues. Review a long queue saved near the end and check that the saved occurrence is visible. Go Back twice. Check that focus returns to Review and then to Saved queues. Load the queue and check for a paused resume at the correct occurrence and time.
- In Library on a phone, enable Downloaded only while online. Open Saved queues and check the local filter is already on. Review a partly downloaded queue and cancel. Reopen from the regular Queue screen and verify that the Library filter did not change this screen. In Offline mode, verify that missing songs need confirmation and all saved entries are still present after reconnecting.

Named saves remain on this device. In Saved queues, Review → Options can find a song or position, insert the reviewed songs into an ordinary queue or send the selection to the DN playlist picker. Offline mode uses only downloaded songs. Recheck availability before loading or inserting a saved selection.

Shared play queue uses the single per-user resume slot from DroppedNeedle 3.5 beta 1 (`server/compat/src/play_queue.rs`). DN v3.4.0 lacks this v3 route. Only show the button after a valid authenticated GET of `me/play-queue` with the device online. There is no automatic load, remote playback control or periodic save. Explicitly saving replaces that account slot with 1–500 local track IDs in order, the occurrence index and milliseconds. Repeat mode, shuffle history, station state and names are device features. The server offers no atomic revision check. Re-read before loading or saving and verify the receipt and playable queue after a single PUT. Simultaneous writes can still race.

- In Queue → Shared play queue, check that Share on pause starts off. Load paused, press Play and pause. Check there was no write. Repeat with sharing enabled and check the saved position. Change the web queue before the next pause and check that sharing stops. Try a replacement queue and an offline restart and confirm sharing stays off.
- On an isolated DN 3.5 test server with sharing enabled, open Guest link as the host. Cancel creation, then confirm. Check the QR scans with the proxy path and no join code embedded. Verify the code hides after a minute and when backgrounded. Change the code on the web and confirm stale changes fail. On a third device join as a guest, request a song and check the host sees the right name. Remove that guest and verify the warning, code rotation and pending song removal. Turn off the test link before leaving.
- Queue one track twice. Move the second copy from the TV, then withdraw it with the requester account while checking the first still plays. Turn off member steering on the web and verify old move controls cannot change the queue. Try two identical display names, cancel an invitation and check the intended participant ID changed. Use only disposable accounts.
- In a disposable Jam, add a duplicate using Play next in Jam. On the hosting device choose the second copy from the live queue, then use Play now on another upcoming song in Jams. Check that other requests remain. Confirm the remote listener follows. Turn off member controls and check that the member cannot seek.
- Submit two playable requests and an unavailable song. Try Approve all, cancel, and repeat with confirmation. Only playable requests should move. Open Clear up next, change the list on the other device, then confirm. Refresh and verify the new addition remains. A fresh confirmation should remove only upcoming songs, leaving the current track and waiting requests.
- With two disposable listeners, start a paused Jam containing the same track twice. On the host choose Play Jam here with the remote. Check pause, quick resume, previous, next, a listener skip request and natural advance through both copies. Personal repeat should stay off during the Jam. On a second device signed into the host account cancel Move playback here, then confirm it. The original player must yield without pausing the new one. Stop hosting on the new player and check the Jam remains paused and the personal queue and repeat setting return. Repeat by touch.
- On the joined listener choose Listen along. Check host pause, headset Play during that pause, host resume and a repeated song. Pause here across a skip and rejoin. Disconnect the event stream and confirm timed reads still follow the host. Stop listening and verify the previous queue, title, order, repeat setting, position and undo are intact, with no personal queue write from the Jam. Repeat with the host ending the Jam.
- In Queue → Jams use two disposable accounts. Start paused, invite the other listener, join, request a track twice and decline only one occurrence. Change member controls, start playback in DN web and request a skip. Check that a stale request does not repeat. Leave and end the Jam, then check that both devices still have their local queues.
- Try one scan in both platform directions on the same Wi-Fi network and with the TV on Ethernet. Reject address sharing on the phone and verify that the TV received nothing. Reject on TV and check that no DN grant was requested. Verify the TV keyboard, Back, backgrounding, expired setup, retry with a fresh QR, wrong LAN and interrupted connection. A working manual path must remain when the nearby step fails.
- Enter the server on the TV and pair using its own device-session registration. On a signed-in phone open **Settings → Devices & services → Scan TV QR code**. Check the device, server and matching code on both screens before selecting **Allow**. Repeat with **Deny**, cancel, an expired code, a different base path and a listener at the device limit. A scan alone cannot grant access. Revoke the TV and verify the phone still works.
- Repeat with a phone signed in via App Connect. DN 3.5 beta 1 requires a standard session for approval. Confirm the phone offers a browser review on a 403. **Enter code in browser** should preserve the base path. Confirm the browser receives only the public approval link. Disable pairing and check legacy phone sign-in still works.
- From TV artwork controls, review a saved queue several screens down with downloaded tracks only enabled. Open Add to playlist. Try both Cancel and a successful add. Check that Review is focused on the same queue, the filter remains enabled and playback has not moved.
- On TV open the current song from artwork and add it to a playlist. Advance playback while the picker is open. Verify the original track is used. Check repeated entries, a conflicting playlist edit and reload, returning focus, and appending a saved queue without changing the playhead or starting playback.
- With a disposable listener on a supporting DN build, save A, B, A from the web player midway through the second A. Check the track, position and paused state on TV. Try Restore previous queue. Save from the phone, check the web queue, then verify a different listener was unaffected.
- Change the web queue after opening Saved queues. Confirm the stale action stops and requires a refresh. Check a timeout after PUT, a remapped or unavailable file, duplicate songs, an active radio station, an unfinished paged queue and more than 500 songs. Older DN and Offline mode should retain local queues.
- Review a long saved list with a remote. Find #3 and confirm the indicated position, then cancel. Test appending a filtered download selection, removing a file while reviewing it, changing the active queue from another control, and opening the playlist picker without starting playback.

## Choosing music from the artwork view

With a song that has a genre, open Choose music → Explore this song. Select Genre to open the songs directly, or move right to Explore. Check that Songs still offers the genre pin, Genre radio offers the station pin and Discover genre opens the library and popular sections. Also try Explore from a genre on Home or in Library.

- Open a popular artist, return and choose More. Only the first page should include In your library. Back should restore focus to More and then Discover genre.
- Confirm that a library album opens playable songs and that a catalog album offers Preview when the server supplies a title and artist. Browsing alone should leave the queue, playback state and listen count unchanged.

On a station with one song left, open Up next. Check that the controls reflect what the server returns.

- While the request is pending, let the song end. The next song should play automatically on success. Repeat after leaving TV playback. Returning should show the new song paused at the beginning.
- With a failed request, use Retry loading songs. With no matches, use Check for more songs. Focus should return to Back to artwork during the request. Retrying after the last song has ended should cue the first new song without playing or reporting it until Play.
- On phones, check the matching messages and Try again in the station controls. With sleep set to stop after this song, verify the sleep message takes precedence.

To check sound mixes, pause a song in a regular queue and open Choose music → Explore this song → Sound mix. Pick Artist rotation and verify the seed and matches. Back should return to Artist rotation. With By ear enabled on Home, also try Choose music → By ear, then move right from Now playing to Sound mix. Check that selecting a different favorite as the seed changes the preview.

- On Start mix, move right to + Mix and choose Play next. The current song should remain paused at the same position. Repeat to check that no song is added twice.
- Choose Start mix to play continuously from the seed. Try selecting a match to start there instead. Check that + Mix disappears during the station and that the station continues past the preview.
- For a song without matches, check the empty message and return to the patterns without disturbing playback.

Press Down on the artwork screen and open Choose music. Home filters follow their saved positions alongside the playable shelves. Discover → My Discover uses the listener’s Discover order. Library albums open their songs. Weekly picks and recommendations outside the library can offer Preview. A recording lookup tries the library first. Use the full Discover screen to request an album or answer a pick. Opening the browser or a chart does not change the queue or mark releases seen.

- With the remote, open an album from a mixed chart. Check that Back restores the chart position. Start a song, then try queuing a whole album. A section of recommendations must never offer Play all as though it were one album.
- Choose different chart periods on Home and Discover. Check each label and navigate past a page without local results. Switch profiles and verify that the previous listener’s filters and chart periods disappear.
- On a phone, check Library → Home and Discover → My Discover from the car browser. Verify a saved song filter, a contributor filter, a long list via More, and Downloads in offline mode. Check that unsupported sections leave the original shortcuts usable.

### Sign-in and devices

- Test both client registrations on a reverse proxy subpath. When both methods are advertised, expect a DN device code. Check cancellation and expiry. Neither should start Plex.
- With DN 3.4.0 offering only Plex, check the full server address before continuing. Test approval, cancellation, denial and timeout on a disposable account. Check TV Back before and after scanning. Only the public approval URL belongs in the QR. Confirm that the server issued a regular session. Never record a QR or credential in test logs.
- On phones try a dedicated device token with and without remembered sign-in. Confirm wrong tokens stay on the form. Check small screens with the keyboard open and sign out after testing.
- In **Devices & services** verify the current session is marked and has no revoke action. Cancel a confirmation, revoke a different test session, and verify disappearance on the web. Try signing out that session in the browser before confirming in the app. Refresh when status is uncertain.
- Verify the service list and the credential-free profile link or TV QR. Test an older server without each endpoint and ensure the other list stays usable. In offline mode neither list should appear.

### Explore this song on TV

- Open Choose music from the TV artwork view. Use **Pin song** on the first row and check that **Pinned to Home** appears immediately. Open **Explore this song** on a guest track. Check the distinct artist and album artist, and confirm a solo artist only appears once.
- Let playback advance while looking at that guest's albums, appearances, favorites, ratings and similar artists. The open list should stay with the original guest. Back should return focus to the previous row. The root should now offer the newer song.
- Pin the album, artist, similar list and both radio options. Check the saved items after reopening Home. Removing one station must leave the other intact. Opening the menu alone should never change playback. Start a station on the second track, check continuation and test Similar songs with sound analysis disabled.
- For a playlist entry with incomplete credits, choose **Look up credits**. Check that a different recording with the same title never supplies its credits. Browse and pin the genre. Start genre radio, album radio and artist radio when available. Check that artist radio uses the performing artist on compilations.

### TV playback across pages

- In Choose music, search Favorites with a term that matches multiple pages. Try Play all and skip past the last visible row. Check that playback continues with the next page of matching favorites. Repeat with Shuffle and check the new random order continues.
- Cancel a slow Shuffle with Back. The old queue should keep playing and focus should return to Shuffle. Replace the queue during the request and verify the late result cannot replace the new queue.
- Open More. Confirm that a later page never claims to be the entire list. Check that + Queue for the whole collection only appears for complete lists and that individual songs can still be queued.

### Restart and offline details

- On phone and TV, save a 10,000-song ordinary queue under 8 MiB with a repeated song. Skip rapidly, pause partway through its second occurrence, close and reopen the app. Verify the exact position, credits, queue name and previous queue. Check that signing out after skipping leaves no active checkpoint.
- On a remembered phone, open Downloads and choose **Refresh song details**. Confirm that only library metadata is requested. Interrupt the refresh, check that the saved audio, waveforms and manual or automatic status are intact, then retry. Change to downloaded-only mode and verify artist, album artist, genre and recently added groups from a cold start.


## Recently played downloads

With a remembered phone sign-in, choose **Downloads → Save recent plays**. This reads the listener’s DN play statistics for downloaded files, using the same album and song lookups as Refresh song details. The app keeps the local folder order for at most 100 distinct played downloads. It stores no play counts or timestamps in this list. New plays appear after DN receives them and the listener selects **Refresh recent plays**. The saved order and pending offline submissions are independent.

- Add Recently played tracks and Recently played albums to Home. Play two songs on the same album and a third on another client, refresh, then switch offline and restart. Check track order on downloaded Home, Library and in the car’s Downloads. Album cards should open all downloaded tracks from each album in disc and track order.
- Interrupt a refresh and test a server that omits play statistics. Both should leave the previous copy intact. Remove and download a track again. Its old entry should stay hidden until refreshed.
- Use **Clear saved play order** while offline. Check that the music remains available and that pending listens and DN history are unchanged. Sign in with another listener and verify separation.

## First-use Home and Discover checks

- Connect a new listener to a DN server with weekly picks. Expect recently added albums, recent plays and This week when enabled. Hide a supported section on DN before first use and verify the new profile honors it. An unavailable registry or an offline connection must leave a usable layout.
- Give a second listener a different layout. Empty the first listener’s optional Home sections, restart and check that neither profile changes the other. Change web preferences after connecting. Local edits must survive, and Restore default layout should use the initial local choices. Check pins, filters and mixes after saving.
- Open Top picks from Home and from Discover on a disposable account. Check Why this album, Tune artists and Back using only the remote. Cancel a feedback confirmation and verify the web app is unchanged. Save a choice, check it in the web app and verify the pick is absent when reopening the list. Undo from My answers. Change the same answer on the web with confirmation open and verify the app refuses to replace it.
- On a legacy queue, try an identified artist and a missing artist ID. Only the identified one can be dismissed. Check undo, then interrupt a feedback read and verify the list remains browsable with a notice. Check that a failed write never retries on another endpoint. No account writes should occur from browsing or playing.
- On an older server try Fresh releases and New from artists you follow separately. Add Discover queue to Home and Discover. Verify it requests the deck only when advertised and enabled. Test an unavailable deck alongside working recommendations. Modern servers should offer This week without fetching a legacy deck.
- On a test account on DN 3.0 or 3.1, start a Discover queue refresh on the web. Confirm Refresh queue on the native client and check that it joins the current build or sees the newer list without forcing another build. Check cancel, disabled builds, interrupted status reads and slow responses. Confirm the play queue and current track stay untouched.
- Use only the remote in the player quick browser. Try This week from Home and Later and Past weeks from My Discover. Check the order, a page containing only unowned picks, More, Back and opening a local album. Confirm no votes or other changes to Discover answers.
- Set Recently added, Library artists, Library albums, Genres and Playlists to Heading only. Confirm the headings appear without requesting previews. Select a heading, browse or search, open an album, then press Back twice. Check the list position and TV focus on the original heading. Try the same headings from the player quick browser and check that Recently added pages by date.

## Return to music in TV artwork mode

Press Down and open **Choose music**. Search for a track, select a category and start a result. Press Down and choose **Resume browsing**. Verify focus returns to the same result. Back should restore the search category and text, then the Search button. Repeat with the second occurrence of a song in a playlist, Play all, Shuffle and a cancelled queue action. Try Back during loading and check that a late reply cannot reopen the page.

Open **Full queue**, return to artwork and check **Resume browsing** again. **Start over** clears the search and returns to the shortcuts without stopping playback. Leaving artwork clears the browsing session. History stays in memory for up to 20 pages including the root.

## Full queue from TV artwork

From **Artwork**, open the controls and choose **Full queue**. Search a queue with repeated tracks, then open **Saved queues** on a remembered account. Back should close the active subpage first. Use **Back to artwork** to return to the current song. Opening the queue from ordinary Now Playing should still return to Now Playing. Repeat after changing tracks and after loading a saved queue paused.

## Optional iPhone Now Playing widget

Use the **OtoHariNativeWidgets** scheme for the native iPhone app with the shared Now Playing widget. This scheme uses the same app ID as the regular native preview and replaces that preview if installed. The shipping app is separate. The standard native scheme and Apple TV have no widget dependency. The host keeps CarPlay Audio when the widget is enabled.

From the iOS branch’s mobile directory, check the project wiring and run an unsigned simulator build on a Mac.

```sh
node ios/OtoHariNative/verify-widget.mjs
xcodebuild -project ios/OtoHariNative/OtoHariNative.xcodeproj -scheme OtoHariNativeWidgets -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Device testing needs App Group access for both `app.otohari.phone` and `app.otohari.phone.NowPlayingWidget` to `group.app.otohari.phone`. For a remembered listener, add Home Screen and Lock Screen widgets. Verify artwork, title, transport and opening the player from a cold start. Replace a queue with the same song at the same position and check that stale controls do nothing. Preview an album in Discover and sign out while the preview is playing. Check that the widget clears and stays empty, including after pairing a session without remembering it.

## Library genres on Home

In Edit Home, add **Library genres** from Library and **Genres** from Discover. The first uses the signed-in library with track counts. The second keeps the existing DN Home suggestions. Verify both headings open the genre browser, return focus after Back, and offer separate preview settings. With only **Library genres** set to Heading only, the home preview should skip the library genre request. Open it from the player’s quick browser and select a genre. On a phone, check Downloaded only with both sections enabled. It should show one list based on downloaded tracks.

## Proxy authentication on phones and TVs

For a protected server, enter the HTTPS address including its base path. Choose **Advanced settings → Proxy authentication**, check the address, enter a service token’s client ID and secret, and select **Use token**. Continue with the normal DN sign-in. Browser approval may require its own login. Changing the address clears the configured token. To replace or remove it before signing in, reopen **Proxy authentication**.

The native apps send the Cloudflare Access service-token headers only on requests to that server’s DN API. Proxy credentials are stored with the protected session. Signing out forgets the local copy. Revoking the service token itself is a separate action at the proxy.

For a live check, use an isolated test server and a short-lived token. Test an incorrect token first, then a working one. Verify the sign-in code, browse Home and Discover, seek in originals and converted tracks, and try an external preview. On a phone, download a track, go offline, record a play with offline listening enabled and reconnect. Confirm the report arrives once. Repeat after a remembered restart, then after signing out. Check header presence without recording credentials.

### Phone search in downloaded music

Open **Search downloads** from downloaded Home or Library. Search for an artist and release year together. Verify song and album matches, then repeat in Downloads with the Rated filter. Start playback from the second result. Check that the original format stays visible when streaming is set to MP3. On older downloads use **Refresh song details** while connected to fill in missing tags. With the server unreachable, search for words split between artist and album, omitting accents. Check all five categories and use **See all** with more than four results. Open a playlist with repeated songs and missing files. Only playable copies should appear, in playlist order. Go back and check the query, category and position. Remove the last matching download and check that the list updates. After a failed online search, try the same words in **Search downloads**, then return to the original search. Verify that the device query and artwork requests stay local.

### Viewed artwork and lyrics

With a remembered test sign-in, browse an album and open lyrics. Check **Media cache** in playback settings for separate usage and limits (64 MiB for artwork and 8 MiB for lyrics by default). Test the options and confirmation with the remote. Restart and disconnect the network. Revisit the same items from the restored queue. Check that new items still need a connection. Cache files can be reclaimed by the OS.

Clear one category during a slow request and check that it stays empty until the next visit. Turn the other off and restart. On phones, confirm downloaded songs retain their saved covers and lyrics. Sign out, pair as another listener and check that viewed media is isolated. Temporary sessions should have no disk cache controls.

## Layout library and theme checks

Use the community gallery’s `DEVICE-VARIANTS.md` and `dist/catalog.json` fixtures. Group schema 2 assets by design and revision. Select the layout for the current window or manual override first. TV takes precedence. Tablet portrait falls back to phone portrait, while tablet landscape and TV fall back to phone landscape. Keep existing phone saves intact when editing a fallback. Test split view and rotation. Resolve Standard, Cassette, Record or CD from that asset’s style or its artwork. Keep the theme separate. Verify asset length, SHA-256 and v3 format before saving. Accept individual 30 × 40 layouts and `OTOHARI1:` QR codes. Reject the builder-only `otohari-layout-variants` backup as a single layout.

1. With a remembered test listener, disconnect the network and cold launch. Open Settings → Edit TV → Layout library. Browse all 13 built-ins by remote. Check Standard (4), Cassette (4), Record (2) and CD (3), visible focus, readable text and square album covers.
2. Save a named copy. Preview another design, go Back and confirm the draft is untouched. Apply to draft and undo. Keep a draft when leaving, reopen and recover it. Save layout, exit, restart and verify that removing a named copy never clears the active player. Switch listeners and check isolation.
3. Reconnect and open Community. Verify only public gallery requests leave the device. Expect scaled phone landscape previews without an exact TV variant. Interrupt a refresh, return to On device and apply a saved layout. Download two revisions, make a local edit and verify each remains independently available offline. Reject wrong digests, redirects and unsupported options.
4. Open Themes, compare the Home and mini-player samples in light and dark modes and with a custom serif font. Change themes offline, then confirm the player layout and downloads remain unchanged.

## Mixed queues on phones

1. Download A and C. Queue A, B, A, C and pause halfway through the second A. Turn on offline mode and relaunch. The queue should still contain all four tracks.
2. Choose Queue → Options → Keep downloaded tracks. Cancel and confirm nothing changed. Reopen, accept and check that A, A, C is paused on the second A at the saved time. Verify that Restore previous queue brings back the full list paused, including after a restart within the recovery limits. Check that named saves stay intact.
3. Repeat with B selected. The filtered queue should pause on the following A at zero. With no later download it should wrap to the first download. Switch tracks via system controls during confirmation and check that the edit is refused.
4. Check that the action is hidden for all-online, fully downloaded, still-paging and station queues, in online mode and on TV. In offline mode, restoring a previously playing queue should never restart streaming.

## Earlier phone downloads

The native previews use separate application identifiers. They cannot access the installed shipping app's data. Test this path with synthetic data inside the preview sandbox or a separately authorized same-identifier upgrade on a disposable device. Never transfer account credentials or restore a whole sandbox to another listener.

1. Seed the shipping offline index and audio files in their original locations. Use two listeners on the same server and a second server under another base path. Include manual saves, an automatic save, a cached stream, an excluded ID, a duplicate already saved natively and a broken file.
2. In Downloads, choose Check for earlier downloads. Confirm that only the current listener's missing, valid saves count toward the storage estimate. The app checks identity and download access with DN when reviewing and confirming. No audio transfer from DN is needed. Test denial and account changes before confirmation. Cancel without writing anything.
3. Accept the import. Imported audio becomes manual saves so a later automatic sync cannot remove it. Check local playback, seeking, ReplayGain, titles, artist and album navigation after an offline restart. Verify the old index and files are unchanged. Check cancellation during the second copy, retry, low storage, logout and a changed index.
4. Available artwork, lyrics and waveforms are copied with newly imported songs. Automatic rules have their own review. Cached streams and earlier offline feedback remain in their original storage. Check that existing native exclusions and newer marks survive. No removal of the earlier app's data is part of this operation.

### Automatic download settings on phones

1. Use the same disposable installation as the earlier audio test. Seed an encoded playlist, a repeated selection, a recent or favorites pin, an artist, a matching saved filter, a standalone filter, a conflicting filter and an unsupported condition. Remove a song in the earlier app.
2. In Download settings, choose Review earlier settings. Check the preview and skipped count. Apply to draft, inspect the merged list and cancel. Verify that no preferences or downloads changed. Attempt a merge above the 32 collection limit and verify that no selections are silently dropped.
3. Review again. Change listeners, deny download permission or alter the earlier rules before Save. Verify that no draft is written. Repeat without changes and save. Confirm the audio limit, network choice, waveform setting and existing background preference. Verify the earlier quality choice in the draft and after a restart. Use Check for earlier downloads separately for files and paused requests.
4. Restart and refresh. Check the standalone filter without Home placement and the linked filter after a native edit. Verify a removed song stays excluded until explicitly saved again. Confirm that existing local files and the earlier app's preferences are intact.

### Download quality on phones

1. In Downloads → Download settings, choose Original, MP3 or Opus. Verify the default is Original on an existing native installation. Change bitrate independently of streaming quality. Cancel and reopen, then save and restart. Try the same listener on another device and a different listener on this one.
2. Manually save a track, then fetch another via automatic refresh. Check the stored audio format, duration, seeking and metadata offline. Try Opus on an iPhone without Ogg Opus support and verify MP3. Changing the preference must leave existing copies intact.
3. With conversion unavailable, verify a single retry for the original after a fresh permission check. Deny permission before retry. Test 401, 403, partial responses, redirects, mismatched sizes, loss of connectivity, cancellation, storage pressure and an automatic budget smaller than the converted file. Verify no partial song appears. A conversion without a known size should show indeterminate progress and count the actual file bytes toward the limit.

### Earlier artwork, lyrics, waveforms and paused downloads

1. With an isolated listener on a same-identifier test installation, prepare songs with a shared cover, synced and plain lyrics, and 112 waveform peaks. Include one corrupt sidecar. In Check for earlier downloads, verify the audio estimate, skipped count, completed file count and unfinished count before confirming. The estimate excludes optional artwork, lyrics and waveforms.
2. Compare Files only and Import all. Check previews again after changing the source queue or withdrawing download access. Confirm earlier files stay unchanged. Restart offline and check art, timed lyrics and waveform playback. A malformed extra must leave the song playable.
3. Include failed and pending requests, a duplicate already in the native queue, a completed song, an excluded song and a different listener. Test an installation with pending requests only. Check that the merged list keeps native entries first, preserves order and shows Resume without starting a transfer. Resume on a permitted network and verify the current sign-in and quality are used. Confirm Clear unfinished leaves earlier data intact.
4. On Android, check the private per-account companions.db and the owner-filtered dn-manual-downloads.db with a missing or damaged database. On iPhone, check library.json and UUID-named sidecars including a symbolic link and an oversized artwork file. Verify that an unreadable earlier queue cannot overwrite the native list.

## Player layout controls

1. On a turntable, set the artwork finish to Silver and the background to Walnut. Extend Silver across the player. Change the background to Graphite, then turn off the link. The artwork should stay Graphite and the background should return to Theme. Reopen a saved linked pair and check that choosing Berry or Frosted separates the finishes. Confirm a cover has no link control.
2. On a portable CD backdrop, add Visuals with Follow player. Compare the recessed key to explicit Outline in preview and playback. Change to cassette and check that only inherited keys change. Check focus and activation with the remote.
3. Try both fixed and fill sizing in tall and wide tiles. Change Seek from Fader to Rotary knob and back. Check for a stray fader panel, confirm time settings survive, and verify the knob stays circular. Compare all seven styles, especially Meter, against the shipping app on hardware.
4. Add Up next beside Queue panel. Toggle the track preview, select a song and open the full queue. Check queue changes, repeat, sleep and end of queue. On a phone, manage a download, skip tracks with the dialog open and check that removal requires confirmation for the correct song. Import that layout on TV and verify the unavailable download shortcut survives export.

## Earlier phone sign-in

The separate preview app cannot reach the shipping app’s storage. Use a disposable listener in a future authorized upgrade with the same application identity. Do not move credentials between installs. The older app’s secure storage remains read-only. Existing pending sign-outs are excluded from transfer and retrying them remains a separate release check.

1. On 1.8, save an active HTTPS login. Test a reverse proxy base path, saved proxy authentication and a pending sign-out for a different token. Update in place. The foreground phone should verify the original listener at the original server and open Home automatically. A new install, side-by-side preview and both TV apps should go to their normal sign-in screens. On iPhone, a leftover Keychain entry alone cannot restore a login.
2. With 1.8 offline-only mode enabled, verify there is no network request until **Go online**. Block the server, then reconnect and choose **Retry**. Try **Sign in another way** during a slow lookup. Late responses must never replace the manual sign-in form or send saved credentials to its address.
3. Confirm that an expired token, mismatched user ID, malformed proxy, revoking session or login changed during verification cannot transfer. A sign-in record containing only pending sign-outs should skip reconnect entirely.
4. Relaunch and test earlier queues and downloads. Android should still open encrypted queues with the original session. Sign out offline and restart. The 1.8 login must stay retired, including after switching to a temporary native login. If the server could not revoke the session, remove it from the disposable listener’s DN profile.

## Earlier phone pins, mixes and smart playlists

Use a disposable upgrade fixture with the same app identity and storage container. A separately installed preview cannot see the original app's data. TV uses its own Home. A remembered phone needs a live listener lookup before it can review previous data.

1. Pin a track, a local album, a genre with a slash, an artist, a station, a saved playlist, a DN smart playlist and a Mix Builder mix. Save another mix without pinning it. Play the first mix to save its track order. Pin a device smart playlist for four stars or higher and either Jazz or Rock. Sort by artist descending and limit it to two tracks. Save a second device playlist without pinning it. Include a third with a device availability restriction.
2. Open **Edit Home → Pinned → Review earlier pins**. Check new, existing and skipped counts. Expect both compatible device playlists and just the one pin. Expect the availability-restricted definition, catalog entries without a library ID and pins without a matching definition to be skipped. Never drop an unsupported condition to make a list fit. Check that **Add to draft** followed by **Cancel** leaves both stores unchanged.
3. Repeat and choose **Save layout**. Check existing pin positions, mix edits, headings and new pin order after restart. Check that the first mix uses its saved order offline when its tracks are downloaded. Confirm the unpinned mix and playlist are still unpinned. Open the restored pin and verify both songs, their order and the limit against current library results. Rename the list in the native app and repeat the review. Check the new name survives and there are no duplicates.
4. Repeat with an empty store, malformed data, a second listener and another server path. Check that a failed or cancelled read makes no changes. Repeat with no Home key and only an unpinned playlist. The reader should load only a local page and use the exact listener key in the earlier WebView origin. Check that cached match IDs and other listeners’ playlists are ignored. No source data should leave the device.

## Earlier phone sound settings

The phone reads the earlier player's native settings in the same app sandbox. Existing native settings take priority, including zero volume, disabled autoplay and a reset to default fades. The preview has a different app identity. Use isolated fixtures until a same-identifier upgrade is authorized. Keep the original stores intact.

1. Set mute, 1.25× speed, Album ReplayGain, different intro and outro durations and a Smart Fade limit. Reopen with the native player, start a sample and check actual volume, rate and normalization. Repeat using the older single-duration setting. Change the settings in the native player and reopen twice.
2. On two test accounts on the same DN server, use opposite autoplay settings and different fade overrides for a shared song ID. Also test the same user ID on a different reverse proxy base path. Verify the correct settings after each online sign-in. An offline cached profile alone must never select a new source for import.
3. Mark one song Off and another with custom durations. Verify Smart Fade skips both incoming and outgoing transitions for these songs. Clear one override, restart, and check it inherits the defaults without the earlier rule returning. On iPhone, rules are keyed by a hash of the server, listener and song. Open each song online before checking its copied rule on an offline restart.
4. On Android, choose MP3 on Wi-Fi and Opus on cellular and check each request independently. Repeat after setting just one profile in the native player. On iPhone use **Streaming quality → Review earlier streaming quality**. Test the single v1 setting and the separate v2 networks. Check fallback for one malformed v2 network. Apply only one profile and restart. A manually selected Original must be protected. Ensure the other network and download quality are unchanged.

## Earlier phone playback queues

Use an authorized upgrade test with a disposable listener and the same app identity. Separate preview installs cannot see the shipping sandbox. Verify sign-in recovery first. Android needs the original device session to open its encrypted archives. iPhone uses the original server and listener folder.

1. In the shipping player, create a previous queue and a current queue with a repeated track. Shuffle, pick a song to play next, set repeat and seek within the second occurrence. Allow the position to save.
2. After upgrading, connect to the same server and listener. In Saved queues, choose Check for earlier play queues. Review both entries. Cancel once, then save each copy separately. Verify the original files, active playback and server queue stay unchanged. A paged queue should identify that only the loaded tracks can be copied.
3. Choose Load paused. Verify the occurrence, latest matching position, repeat, upcoming picks and restored order after unshuffling. Restart and check the saved copies again.
4. Try a stale or damaged position checkpoint and verify recovery from the queue’s own position. Reject damaged queues, mismatched accounts and changed snapshots between review and confirmation. Check that a different Android token cannot read the old queue. Confirm TV never offers phone recovery.

### Long queue playback

Use a disposable library with over 2,000 tracks. Start a paged selection, pause near the end of the loaded songs, and choose **Load more songs**. Repeat with shuffle and a manual Up Next pick. Once a page takes the queue over 2,000, verify that the current song, its absolute number, position and upcoming picks stay unchanged. The first retained number should be 50 songs before the current one. A failed page or Repeat All should leave history intact. Repeat during uninterrupted playback and a transition. Check that DN counts each qualifying play once.

Restart, search for the current number with **#**, and move a later song by number. Try an earlier number outside the window. A local save should copy only the retained songs and restart numbering at one. Check that account saves remain unavailable after the final page if earlier songs have been dropped.

### TV Discover shortcuts during playback

1. Put Requests on Home and add Weekly settings, Your Year and Requests to Discover. Rename a shortcut. Pause a song halfway through and open **Choose music**. Check Home, then **Discover → My Discover**. Verify the order, names and remote focus after Back.
2. On an isolated account, change the weekly day and cancel. Reopen to check the earlier selection. Save a day on a second device while the first is editing. Check that the first device asks for a reload. Open Requests and check the personal list. Try opening an album from Your Year and playing a song. The original queue should stay paused until a playback action.
3. Fail a Discover read with at least one recommendation section enabled. Open an independent shortcut, go back and select **Retry recommendations**. While DN is building, select **Check again**. After a failed retry, Back must keep the previous menu. After a successful retry, Back should go to Discover without stepping through earlier results. No rebuild should be sent.

### Discover while DN is building recommendations

Open Discover with a new listener on a DN 3.5 test server. While DN is building, check for **Updating recommendations…** and confirm the empty-state prompt stays hidden. Wait for songs or a listening-history hint without selecting Refresh. Use a saved mix and repeat during a rebuild. The mix and remote focus should stay available while waiting. Leave the page or background the app before a delayed response and confirm it cannot replace another screen. Try a failed read and a build that never finishes. Check that reads stop after five attempts and the listener can still refresh manually.

### Home during a background rebuild

Choose a mix, a popular albums section and a paged song list for Home. Start a song and open Home while DN prepares recommendations. Check for **Updating Home…**. Use the remote to load more songs while waiting. Keep focus on a mix while a second section finishes, then move to the new section. Check that playback continued, the extra songs are still there and Back returns focus. Repeat while disconnecting the network and verify the previous mix stays available. Reconnect and retry just the affected sections. Turn off the previews and check that heading-only shortcuts no longer cause follow-up reads.

### Converted songs and recent plays

Use a test mix with missing track lengths on a server with conversion enabled. Check MP3 and Opus. Seek beyond the buffer and back while paused, resume and listen for changes in speed or pitch. Check duration and position again after reopening the queue. Repeat on TV with the remote.

On a phone with offline reporting enabled, download a song, go offline and play it to the end. Reopen the app before reconnecting. Reconnect twice. On TV, open Recently played tracks on the same account, expand the list and check for one play at the original local time. Play it again and check both entries. Each song should take one focus stop including the time.
