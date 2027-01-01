# OtoHari Wear OS Companion (`:wear`)

Circular-safe Jetpack Compose companion app for Wear OS watches, styled with the **OtoHari Dark** palette (`#090e0b` canvas, `#121913` surface, `#263128` raised, `#b8ef64` lime accent).

## Build

The `:wear` module is opt-in so default `:phone` and `:tv` builds stay untouched:

```bash
cd mobile/android
./gradlew -Potohari.wearOnly=true :wear:assembleDebug
```

## Architecture

- **`core` (`WearCompanion.kt`)**: Shared wire contract (`WearPlaybackSnapshot`, `WearQueueItem`, `WearCommand`, `WearCodec`, and `WearTransport`). Snapshots clamp ratings to `0..5`, bound queues to 25 items, and sanitize text/control characters.
- **`listening` (`WearHost.kt` + `PlaybackService.kt`)**: Singleton `WearHost.bridge` attaches to `LibraryPlayer` + `DroppedNeedle.Session`, publishes sanitized snapshot JSON via `WearTransport`, and executes incoming `WearCommand` payloads (including `GuestDJMode.OfflineLocal` fallback when offline).
- **`wear` (`WearMainActivity.kt`, `WearApp.kt`, screens)**: 3-page `HorizontalPager` (`Now Playing`, `Queue`, `Quick Mix`) using only cached Compose BOM / Material3 / Foundation dependencies already present in the workspace.

## Library

Open **Quick Mix → Library** on the watch to start an album, playlist or smart playlist on the paired phone. Pinned Home collections appear first, followed by recently played library albums, up to twelve distinct choices. Phone offline mode leaves downloaded playback and the existing queue controls available, but disables new collection requests.

The phone replies only to the requesting watch. Each row contains a title and collection type. The phone retains IDs locally and checks a two-minute, single-use ticket before opening the selected collection. Background playback updates leave the list intact. Returning to Quick Mix, disconnecting or signing out clears the visible page.

## Pairing and verification

The watch and phone must have matching application IDs and signing certificates. Pair the debug watch with the debug phone. Only use `-Potohari.wearDistribution=true` for a separately authorized build matching the Direct/Play phone identity.

Open OtoHari on the phone and start playback. Open the watch app, check the current title, pause, resume, skip and select a queued song. Check that leaving the watch app clears the local snapshot and disconnecting the phone stops updates. Reconnect and verify that playback state refreshes without replaying commands.

Open **Quick Mix → Library**. Compare the first titles with the Home pins on the phone and play one of them. Check that playback starts on the phone and the watch returns to Now Playing. Repeat with a smart playlist and recent album. Disconnect the phone while the list is open and verify that the entries disappear.

The watch uses live Wear Data Layer messages while visible. It requests a new snapshot every 15 seconds. The phone only replies to recently subscribed nodes. Leaving the phone session clears the snapshot. Standalone watch playback is outside this preview.
