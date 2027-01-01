# OtoHari Android Tasker Intent API

OtoHari exposes a local Android broadcast API so automation apps (**Tasker**, **MacroDroid**, **Automate**, or `adb shell am broadcast`) can control playback and react to track and state changes without exposing server URLs or credentials.

---

## 1. Opt-In & Security Model

- Enable **Settings → Account → Devices & services → Services → Tasker automation** on the phone. This grants any installed app access to the commands and listening events, including changes to ratings and favorites. Turn the switch off to revoke access.
- **Disabled by default:** Both inbound command execution and outbound event broadcasts are gated by an opt-in preference (`SharedPreferences("tasker-api")`, boolean key `enabled`, default `false`). When disabled, `TaskerIntentReceiver` immediately ignores all broadcasts and no outbound events are emitted.
- **Strict input sanitization:**
  - Any `Intent` with `data` (`Uri`) or `clipData` attached is rejected.
  - Any `Intent` containing forbidden extra keys (`url`, `uri`, `file`, `path`, `server`, `server_url`, `base_url`, `endpoint`, `stream_url`, `token`, `access_token`, `auth_token`, `auth`, `authorization`, `bearer`, `password`, `secret`, `cookie`, `header`, `headers`, `api_key`, `apikey`) is rejected.
  - `PLAY_QUERY` queries are trimmed, limited to **128 characters**, cannot contain ISO control characters, URI schemes (`https://`, `file://`, `content://`, `otohari://`, etc.), `SongLink` references, or credential fragments (`Bearer ...`, `token=...`, `authorization:...`).
- **No credential leakage:** Outbound broadcasts include only track metadata, playback status, favorite/rating state, and Guest DJ mode key—never server addresses, stream URLs, tokens, or local file paths.
- **Background wake behavior:** Playback-initiating commands (`PLAY`, `PLAY_PAUSE`, `PLAY_QUERY`, `START_RADIO`) can wake `PlaybackService` after first device unlock when a remembered listener session exists in `DeviceVault`. State-only commands (`PAUSE`, `NEXT`, `PREVIOUS`, `STOP`, `SET_MUSIC_EQ`, `SET_GUEST_DJ`, `TOGGLE_FAVORITE`, `SET_RATING`, `SET_SLEEP_TIMER`) run when `PlaybackService` is already active.

---

## 2. Inbound Command Broadcasts

Send explicit broadcasts targeting package `app.otohari.phone` (or `app.droppedneedle.mobile` on Direct/Play release builds) with receiver `app.otohari.phone.TaskerIntentReceiver`.

| Action | Extras | Behavior |
| :--- | :--- | :--- |
| `app.otohari.action.PLAY_PAUSE` | *(none)* | Toggles play/pause on the active queue (or restores remembered session). |
| `app.otohari.action.PLAY` | *(none)* | Resumes playback (or restores remembered session). |
| `app.otohari.action.PAUSE` | *(none)* | Pauses playback and cancels any pending play request. |
| `app.otohari.action.NEXT` | *(none)* | Skips to the next track in the queue. |
| `app.otohari.action.PREVIOUS` | *(none)* | Skips to the previous track / restarts current track. |
| `app.otohari.action.STOP` | *(none)* | Pauses and stops playback. |
| `app.otohari.action.PLAY_QUERY` | `query` (`String`, required, ≤ 128 chars)<br>`kind` (`String`, optional: `"track"` *(default)*, `"artist"`, `"album"`, `"playlist"`) | Searches the library (or downloads when offline) and plays the best match. |
| `app.otohari.action.START_RADIO` | *(none)* | Starts track radio from the currently playing song. Falls back to `offline_local` Guest DJ when offline with downloads. |
| `app.otohari.action.SET_MUSIC_EQ` | `preset` (required String) | Sets music EQ for the current listener on this device. Use Off, Flat, Rock, Pop, Jazz, Classical, Bass Boost, Treble Boost, Vocal, Electronic or Acoustic. Case is ignored. Off keeps the existing output calibration. |
| `app.otohari.action.SET_GUEST_DJ` | `mode` (`String`, required: `"off"`, `"twofer"`, `"stretch"`, `"deep_cuts"`, `"artist_mix"`, `"offline_local"`) | Sets the Guest DJ mode. Network modes fall back to `"offline_local"` when offline with downloads. |
| `app.otohari.action.TOGGLE_FAVORITE` | *(none)* | Toggles favorite (heart) state on the current track (synced via download feedback ledger when cached/downloaded, or server API when online). |
| `app.otohari.action.SET_RATING` | `stars` (`Int` or numeric `String`, required, `0..5`) | Sets the current track's star rating (`0` clears the rating; values outside `0..5` are clamped). |
| `app.otohari.action.SET_SLEEP_TIMER` | `minutes` (`Int` or numeric `String`, `0..240`)<br>`end_of_track` (`Boolean` or `"true"`/`"false"`) | If `end_of_track=true`, pauses at the end of the current track. Otherwise `minutes=0` cancels the timer and `1..240` sets a countdown in minutes. |

---

## 3. Outbound Event Broadcasts

When enabled, OtoHari emits standard broadcasts whenever the active track or playback snapshot changes:

- `app.otohari.event.TRACK_CHANGED` — emitted when `track_id` changes to a non-empty track.
- `app.otohari.event.PLAYBACK_STATE_CHANGED` — emitted whenever any field in the snapshot below changes.

### Outbound Extras

All string extras are capped at **256 characters**.

| Extra Key | Type | Description |
| :--- | :--- | :--- |
| `track_id` | `String` | Library ID of the current track (empty string when no track is loaded). |
| `title` | `String` | Track title. |
| `artist` | `String` | Artist name. |
| `album` | `String` | Album title. |
| `duration_ms` | `Long` | Track duration in milliseconds (`>= 0`). |
| `is_playing` | `Boolean` | `true` when playback is active/intended without a fatal error. |
| `is_favorite` | `Boolean` | `true` when the current track is favorited. |
| `rating` | `Int` | Current track star rating (`0..5`, `0` if unrated). |
| `guest_dj` | `String` | Active Guest DJ mode key (`"off"`, `"twofer"`, `"stretch"`, `"deep_cuts"`, `"artist_mix"`, `"offline_local"`). |

---

## 4. Tasker Setup Examples

### Example A: Start Playback & Enable Guest DJ When Connecting to Car Bluetooth

1. Create a **Profile**: **State → Net → BT Connected** (Name: your car stereo).
2. Add a **Task** with two **System → Send Intent** actions:
   - **Action 1 (Resume playback):**
     - **Action:** `app.otohari.action.PLAY`
     - **Package:** `app.otohari.phone` *(or `app.droppedneedle.mobile`)*
     - **Class:** `app.otohari.phone.TaskerIntentReceiver`
     - **Target:** `Broadcast Receiver`
   - **Action 2 (Enable DJ Stretch):**
     - **Action:** `app.otohari.action.SET_GUEST_DJ`
     - **Extra:** `mode:stretch`
     - **Package:** `app.otohari.phone`
     - **Class:** `app.otohari.phone.TaskerIntentReceiver`
     - **Target:** `Broadcast Receiver`

### Example B: Bedtime Sleep Timer + Play a Specific Playlist

1. **Send Intent** (`PLAY_QUERY`):
   - **Action:** `app.otohari.action.PLAY_QUERY`
   - **Extra:** `query:Rainy Evening`
   - **Extra:** `kind:playlist`
   - **Target:** `Broadcast Receiver`
2. **Send Intent** (`SET_SLEEP_TIMER`):
   - **Action:** `app.otohari.action.SET_SLEEP_TIMER`
   - **Extra:** `minutes:30`
   - **Target:** `Broadcast Receiver`

### Example C: React to Now Playing Changes in Tasker

1. Create a **Profile**: **Event → System → Intent Received**.
2. **Action:** `app.otohari.event.TRACK_CHANGED`
3. In the linked **Task**, Tasker automatically populates local variables matching the extra names:
   - `%title`, `%artist`, `%album`, `%track_id`, `%duration_ms`, `%is_playing`, `%is_favorite`, `%rating`, `%guest_dj`
   - Example: **Alert → Flash** `%title — %artist (★%rating)` when `%is_playing ~ true`.
