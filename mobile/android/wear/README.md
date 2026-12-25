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

## Wiring Google Play Services Wear DataLayer (`MessageClient` / `DataClient`)

To connect physical Wear OS watches over Bluetooth/Cloud without changing the UI or `WearBridge` logic:

1. Add `com.google.android.gms:play-services-wearable` to a DataLayer adapter flavor or plugin module.
2. **Phone side (`WearHost.setTransport(...)`)**:
   - Implement `WearTransport.publishSnapshot(json)` using `DataClient.putDataItem(PutDataMapRequest.create(WearCodec.SNAPSHOT_PATH)...)` or `MessageClient.sendMessage(nodeId, WearCodec.SNAPSHOT_PATH, json.toByteArray())`.
   - Implement `WearableListenerService.onMessageReceived` for `WearCodec.COMMAND_PATH` and forward `String(messageEvent.data)` to the listener registered via `WearTransport.setCommandListener(...)` (or directly `WearHost.bridge.dispatchJson(json)`).
3. **Watch side (`WearClientRegistry.client`)**:
   - On `WearableListenerService.onDataChanged` / `onMessageReceived` for `WearCodec.SNAPSHOT_PATH`, call `WearClientRegistry.client.onSnapshotJson(json)`.
   - Wire `WearClientRegistry.defaultClient.setOutgoingCommandSender { json -> messageClient.sendMessage(phoneNodeId, WearCodec.COMMAND_PATH, json.toByteArray()) }`.
4. Update `<meta-data android:name="com.google.android.wearable.standalone" android:value="true" />` in `AndroidManifest.xml` only if standalone watch streaming is added later.
