package app.droppedneedle.mobile;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.view.KeyEvent;
import androidx.media3.common.Player;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.LibraryResult;
import com.google.common.util.concurrent.ListenableFuture;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.aparajita.capacitor.securestorage.SecureStorage;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class HeadsetResumeTest {
    private static final String SERVER = "https://127.0.0.1:1/headset", USER = "fixture-user", TOKEN = "fixture-token";
    private final Instrumentation instrument = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrument.getTargetContext();
    private final SavedQueue archive = new SavedQueue(context);
    private final SecretKey key = SavedQueue.key(SERVER, TOKEN);
    private final SecureStorage signedIn = new SecureStorage() {
        @Override public Context getContext() { return context; }
    };
    private boolean fixture;
    private OfflineStore local;
    private JSONObject previous;
    private boolean previouslyRecording;

    private PluginCall call(JSObject values, CompletableFuture<JSObject> answer) {
        values.put("prefixedKey", HeadsetAccount.SESSION_KEY);
        return new PluginCall(null, "SecureStorage", "-1", "fixture", values) {
            @Override public void resolve(JSObject data) { answer.complete(data); }
            @Override public void resolve() { answer.complete(new JSObject()); }
            @Override public void reject(String message, String code, Exception cause, JSObject details) {
                answer.completeExceptionally(new IllegalStateException("Fixture secure storage failed."));
            }
        };
    }
    private void login(String address, String token, String user) throws Exception {
        JSONObject session = new JSONObject().put("serverUrl", address).put("token", token).put("displayName", "Fixture");
        if (user != null) session.put("userId", user);
        JSObject args = new JSObject();
        // SecureStorage.set(key, JSON.stringify(session)) uses JSON encoding for its string argument.
        args.put("data", JSONObject.quote(session.toString()));
        CompletableFuture<JSObject> answer = new CompletableFuture<>();
        signedIn.internalSetItem(call(args, answer));
        answer.get(5, TimeUnit.SECONDS);
    }
    private void logout() throws Exception {
        CompletableFuture<JSObject> answer = new CompletableFuture<>();
        signedIn.internalRemoveItem(call(new JSObject(), answer));
        answer.get(5, TimeUnit.SECONDS);
    }
    private JSONObject track(String id) throws Exception {
        return new JSONObject().put("id", id).put("title", "Tone " + id).put("artist", "Fixture")
                .put("album", "Silence").put("duration", 8).put("streamUrl", SERVER + "/api/v3/stream/local/" + id);
    }
    private void savedQueue(boolean stamped) throws Exception {
        savedQueue(stamped, 1);
    }
    private void savedQueue(boolean stamped, int currentIndex) throws Exception {
        String revision = UUID.randomUUID().toString();
        JSONObject saved = new JSONObject().put("revision", revision).put("tracks", new JSONArray().put(track("one")).put(track("two")))
                .put("index", 0).put("position", 0).put("repeat", Player.REPEAT_MODE_ONE);
        if (stamped) saved.put("userId", USER);
        archive.write(key, saved, true);
        archive.write(key, new JSONObject().put("revision", revision).put("index", currentIndex)
                .put("position", 1600).put("repeat", Player.REPEAT_MODE_ONE), false);
        written();
    }
    private void written() throws Exception {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        archive.afterWrite(() -> done.complete(true));
        assertTrue(done.get(5, TimeUnit.SECONDS));
    }
    private JSONObject requestStoredQueue() throws Exception {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        archive.forHeadset(context, (owner, record) -> result.complete(record));
        return result.get(5, TimeUnit.SECONDS);
    }
    @Before public void isolate() throws Exception {
        // Never replace an installed listener's secure login or their playback checkpoint.
        assumeTrue(context.getPackageName().endsWith(".devicetest") || context.getPackageName().endsWith(".headsettest"));
        assumeTrue(HeadsetAccount.unlocked(context));
        CompletableFuture<JSObject> prior = new CompletableFuture<>();
        signedIn.internalGetItem(call(new JSObject(), prior));
        assumeTrue(prior.get(5, TimeUnit.SECONDS).isNull("data") && !SavedQueue.exists(context));
        fixture = true;
        local = OfflineStore.forUser(context, SERVER, USER);
        previous = local.options();
        previouslyRecording = local.recordsHistory();
        local.configure(new JSONObject(previous.toString()).put("offlineOnly", true));
        local.recordHistory(false);
    }
    @After public void cleanup() throws Exception {
        if (!fixture) return;
        logout();
        // A system controller can still be bound after stopService. Clear this fixture's in-memory queue too.
        instrument.runOnMainSync(() -> {
            PlaybackService service = PlaybackService.running();
            if (service != null) service.command("clear", -1, -1);
        });
        context.stopService(new Intent(context, PlaybackService.class));
        archive.clear();
        written();
        local.remove(new JSONArray().put("two"));
        local.recordHistory(previouslyRecording);
        local.configure(previous);
    }
    private void retainTone() throws Exception {
        int bytes = 8 * 8000 * 2;
        ByteBuffer audio = ByteBuffer.allocate(bytes + 44).order(ByteOrder.LITTLE_ENDIAN);
        audio.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(bytes + 36);
        audio.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(8000).putInt(16000).putShort((short) 2).putShort((short) 16);
        audio.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        try (OfflineStore.Capture file = local.begin(track("two"), true, audio.capacity())) {
            file.write(audio.array(), 0, audio.capacity());
            file.finish();
        }
    }
    @Test public void carCanReadAnOfflineCoverThroughContentResolverOnlyForTheActiveLogin() throws Exception {
        login(SERVER, TOKEN, USER);
        String path = "/api/v3/library/albums/cover-test/artwork";
        android.graphics.Bitmap pixel = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888);
        pixel.eraseColor(android.graphics.Color.GREEN);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        pixel.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bytes);
        String key = OfflineStore.digest("two");
        retainTone();
        try {
            local.companions().put(key, path, new OfflineCompanions.Image("image/png",bytes.toByteArray()),null,null);
            HeadsetAccount account = HeadsetAccount.read(context);
            android.net.Uri uri = CarArtworkProvider.uri(context.getPackageName() + ".car-art",
                    CarArtworkProvider.scope(account),account.server,track("two").put("artworkUrl", SERVER + path));
            try (android.content.res.AssetFileDescriptor art = context.getContentResolver()
                    .openTypedAssetFileDescriptor(uri, "image/*", null)) {
                assertNotNull(art);
                android.os.ParcelFileDescriptor image = art.getParcelFileDescriptor();
                assertTrue(image.getStatSize() > 0);
                assertEquals(0L, android.system.Os.lseek(image.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET));
                android.graphics.Bitmap cover = android.graphics.BitmapFactory.decodeFileDescriptor(image.getFileDescriptor());
                assertNotNull(cover);
                assertTrue(android.graphics.Color.green(cover.getPixel(0,0)) > 240);
            }
            assertNull(CarArtworkProvider.relative(account.server,"https://outside.invalid" + path));
            assertNull(CarArtworkProvider.relative(account.server,SERVER + "/api/v3/admin/users"));
            logout();
            assertThrows(java.io.FileNotFoundException.class, () -> context.getContentResolver().openInputStream(uri));
        } finally { local.companions().forget(key); }
    }
    @Test public void coldControllerPlayUsesTheSavedAccountSelectionAndLatestPositionWithoutAWebView() throws Exception {
        login(SERVER, TOKEN, USER);
        savedQueue(true);
        retainTone();
        ComponentName entry = new ComponentName(context, HeadsetPlayReceiver.class);
        ActivityInfo receiver = context.getPackageManager().getReceiverInfo(entry, 0);
        assertTrue(receiver.exported);
        assertFalse("Android must not expose headset resume before first unlock", receiver.directBootAware);
        Context afterFirstUnlock = new ContextWrapper(context) {
            @Override public Object getSystemService(String name) {
                if (Context.KEYGUARD_SERVICE.equals(name)) throw new AssertionError("A relocked screen must permit headset Play");
                return super.getSystemService(name);
            }
        };
        assertTrue(HeadsetAccount.unlocked(afterFirstUnlock));
        assertEquals("android.permission.MEDIA_CONTENT_CONTROL", receiver.permission);
        HeadsetPlayReceiver hardware = new HeadsetPlayReceiver();
        assertTrue(hardware.shouldStartForegroundService(context, button(KeyEvent.KEYCODE_MEDIA_PLAY)));
        assertFalse(hardware.shouldStartForegroundService(context, button(KeyEvent.KEYCODE_MEDIA_PAUSE)));
        assertFalse(hardware.shouldStartForegroundService(context, button(KeyEvent.KEYCODE_MEDIA_NEXT)));
        SessionToken service = new SessionToken(context, new ComponentName(context, PlaybackService.class));
        MediaController controller = new MediaController.Builder(context, service).buildAsync().get(8, TimeUnit.SECONDS);
        CompletableFuture<Long> audible = new CompletableFuture<>();
        try {
            instrument.runOnMainSync(() -> {
                assertNull(controller.getCurrentMediaItem());
                controller.addListener(new Player.Listener() {
                    @Override public void onEvents(Player player, Player.Events events) {
                        if (!player.isPlaying()) return;
                        if (player.getCurrentMediaItemIndex() == 1 && player.getCurrentMediaItem() != null
                                && "two".equals(player.getCurrentMediaItem().mediaId)
                                && player.getRepeatMode() == Player.REPEAT_MODE_ONE)
                            audible.complete(player.getCurrentPosition());
                    }
                });
                controller.play();
            });
            assertTrue("Resumes at the saved cursor", audible.get(10, TimeUnit.SECONDS) >= 1550);
            // A controller can report audible playback before Media3 posts its foreground notification.
            awaitForegroundPlayback();
        } finally { instrument.runOnMainSync(() -> { controller.pause(); controller.release(); }); }
    }
    @SuppressWarnings("deprecation") // Android still exposes a caller's own running services.
    private void awaitForegroundPlayback() {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ComponentName expected = new ComponentName(context, PlaybackService.class);
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            for (ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
                if (expected.equals(service.service) && service.foreground) return;
            }
            SystemClock.sleep(25);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("The resumed media service must reach the foreground before test teardown");
    }
    private Intent button(int code) {
        return new Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, code));
    }
    @Test public void playbackStartsRequireProofFromTheApplication() {
        Intent inApp = button(KeyEvent.KEYCODE_MEDIA_PLAY);
        assertFalse(PlaybackNotification.consumesAuthorizedButton(inApp));
        PlaybackNotification.authorize(inApp);
        assertTrue(PlaybackNotification.consumesAuthorizedButton(inApp));
        assertFalse(PlaybackNotification.consumesAuthorizedButton(inApp));
    }
    @Test public void lateNotificationStartStopsAnEmptyServiceWithoutResumingTheSavedQueue() throws Exception {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 26);
        login(SERVER, TOKEN, USER);
        savedQueue(true);
        // Media3 posts this actionless foreground start when updating a notification. It can reach
        // a fresh instance after the original player and its last controller have already stopped.
        ComponentName expected = new ComponentName(context, PlaybackService.class);
        assertEquals(expected, context.startForegroundService(new Intent().setComponent(expected)));
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        long deadline = SystemClock.elapsedRealtime() + 3000;
        while (manager.getRunningServices(Integer.MAX_VALUE).stream().anyMatch(s -> expected.equals(s.service))) {
            assertTrue("An empty notification restart must deescalate and stop itself", SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(20);
        }
        assertEquals(1600, archive.inspect(key).getLong("position"));
    }
    private <T> T browserCall(java.util.function.Supplier<ListenableFuture<T>> send) throws Exception {
        CompletableFuture<ListenableFuture<T>> pending = new CompletableFuture<>();
        instrument.runOnMainSync(() -> pending.complete(send.get()));
        return pending.get(3, TimeUnit.SECONDS).get(8, TimeUnit.SECONDS);
    }
    @Test public void browserRootLimitKeepsOfflineShelvesReachable() throws Exception {
        login(SERVER, TOKEN, USER);
        CarHomePins pins = new CarHomePins(context, HeadsetAccount.read(context));
        pins.replace(new JSONArray().put(new JSONObject().put("kind", "track").put("id", "two")
                .put("title", "Pinned track")));
        SessionToken token = new SessionToken(context, new ComponentName(context, PlaybackService.class));
        MediaBrowser browser = browserCall(() -> new MediaBrowser.Builder(context, token).buildAsync());
        try {
            Bundle hints = new Bundle();
            hints.putInt(androidx.media3.session.MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 1);
            var params = new androidx.media3.session.MediaLibraryService.LibraryParams.Builder().setExtras(hints).build();
            MediaItem root = browserCall(() -> browser.getLibraryRoot(params)).value;
            var tabs = browserCall(() -> browser.getChildren(root.mediaId, 0, 10, null)).value;
            assertEquals(1, tabs.size());
            MediaItem more = tabs.get(0);
            assertEquals(context.getString(R.string.car_more), more.mediaMetadata.title.toString());
            var shelves = browserCall(() -> browser.getChildren(more.mediaId, 0, 10, null)).value;
            assertEquals(2, shelves.size());
            assertEquals(context.getString(R.string.car_device), shelves.get(0).mediaMetadata.title.toString());
            assertEquals(context.getString(R.string.car_home_pins), shelves.get(1).mediaMetadata.title.toString());
        } finally {
            instrument.runOnMainSync(browser::release);
            pins.replace(new JSONArray());
        }
    }
    @Test public void legacyCarBrowserShowsPausedTrackAndCanResumeWithoutOpeningThePhoneApp() throws Exception {
        login(SERVER, TOKEN, USER);
        savedQueue(true);
        retainTone();
        assertLegacyCarResume(1600);
    }
    @Test public void legacyCarBrowserResumesTheNextSavedSongWhenTheCurrentSongIsUnavailable() throws Exception {
        login(SERVER, TOKEN, USER);
        savedQueue(true, 0);
        retainTone();
        JSONObject available = requestStoredQueue();
        assertEquals(1, available.getInt("index"));
        assertEquals(0, available.getLong("position"));
        assertEquals(2, available.getJSONArray("tracks").length());
        assertEquals(0, archive.inspect(key).getInt("index"));
        assertLegacyCarResume(0);
    }
    private void assertLegacyCarResume(long savedPosition) throws Exception {
        CompletableFuture<android.media.session.MediaController> connected = new CompletableFuture<>();
        android.media.browse.MediaBrowser[] browser = new android.media.browse.MediaBrowser[1];
        instrument.runOnMainSync(() -> {
            browser[0] = new android.media.browse.MediaBrowser(context, new ComponentName(context, PlaybackService.class),
                    new android.media.browse.MediaBrowser.ConnectionCallback() {
                        @Override public void onConnected() {
                            connected.complete(new android.media.session.MediaController(context, browser[0].getSessionToken()));
                        }
                        @Override public void onConnectionFailed() {
                            connected.completeExceptionally(new IllegalStateException("Car browser connection failed."));
                        }
                    }, null);
            browser[0].connect();
        });
        try {
            android.media.session.MediaController car = connected.get(5, TimeUnit.SECONDS);
            CompletableFuture<PlaybackState> paused = new CompletableFuture<>();
            CompletableFuture<PlaybackState> playing = new CompletableFuture<>();
            class CarPlayback extends android.media.session.MediaController.Callback {
                void check() {
                    MediaMetadata metadata = car.getMetadata();
                    PlaybackState state = car.getPlaybackState();
                    if (state == null || metadata == null
                            || !"Tone two".equals(metadata.getString(MediaMetadata.METADATA_KEY_TITLE))) return;
                    if (state.getState() == PlaybackState.STATE_PAUSED) paused.complete(state);
                    if (state.getState() == PlaybackState.STATE_PLAYING) playing.complete(state);
                }
                @Override public void onMetadataChanged(MediaMetadata metadata) { check(); }
                @Override public void onPlaybackStateChanged(PlaybackState state) { check(); }
            }
            CarPlayback listener = new CarPlayback();
            try {
                instrument.runOnMainSync(() -> {
                    car.registerCallback(listener);
                    listener.check();
                });
                PlaybackState initial = paused.get(5, TimeUnit.SECONDS);
                assertEquals(savedPosition, initial.getPosition());
                assertFalse("Connecting must not start playback", playing.isDone());
                instrument.runOnMainSync(() -> car.getTransportControls().play());
                long position = playing.get(8, TimeUnit.SECONDS).getPosition();
                assertTrue("Resumes at the displayed position", Math.abs(position - savedPosition) < 500);
                awaitForegroundPlayback();
            } finally { instrument.runOnMainSync(() -> {
                car.unregisterCallback(listener);
                if (playing.isDone()) car.getTransportControls().pause();
            }); }
        } finally { instrument.runOnMainSync(() -> browser[0].disconnect()); }
    }
    @Test public void carBrowserUsesOfflineSearchAndVoicePlaybackAndTheWidgetPausesIt() throws Exception {
        login(SERVER, TOKEN, USER);
        retainTone();
        SessionToken token = new SessionToken(context, new ComponentName(context, PlaybackService.class));
        MediaBrowser browser = browserCall(() -> new MediaBrowser.Builder(context, token).buildAsync());
        try {
            MediaItem root = browserCall(() -> browser.getLibraryRoot(null)).value;
            assertNotNull(root);
            assertEquals(CarLibrary.ROOT, root.mediaId);
            MediaItem device = browserCall(() -> browser.getChildren(root.mediaId, 0, 10, null)).value.get(0);
            assertEquals("On this device", device.mediaMetadata.title);
            assertEquals("Tone two", browserCall(() -> browser.getChildren(device.mediaId, 0, 10, null)).value.get(0).mediaMetadata.title);
            assertEquals(LibraryResult.RESULT_SUCCESS, browserCall(() -> browser.search("Tone", null)).resultCode);
            assertEquals("Tone two", browserCall(() -> browser.getSearchResult("Tone", 0, 20, null)).value.get(0).mediaMetadata.title);
            CompletableFuture<Boolean> started = new CompletableFuture<>(), stopped = new CompletableFuture<>();
            instrument.runOnMainSync(() -> {
                browser.addListener(new Player.Listener() {
                    @Override public void onIsPlayingChanged(boolean playing) {
                        if (playing) started.complete(true); else if (started.isDone()) stopped.complete(true);
                    }
                });
                browser.setMediaItem(new MediaItem.Builder().setRequestMetadata(
                        new MediaItem.RequestMetadata.Builder().setSearchQuery("Tone").build()).build());
                browser.prepare(); browser.play();
            });
            assertTrue(started.get(8, TimeUnit.SECONDS));
            awaitForegroundPlayback();
            context.sendBroadcast(new Intent(context, PlayerWidget.class).setAction("app.droppedneedle.mobile.WIDGET.TOGGLE"));
            assertTrue(stopped.get(4, TimeUnit.SECONDS));
            logout();
            assertEquals(androidx.media3.session.SessionError.ERROR_SESSION_SETUP_REQUIRED,
                    browserCall(() -> browser.getChildren(device.mediaId, 0, 11, null)).resultCode);
        } finally { instrument.runOnMainSync(() -> { browser.pause(); browser.release(); }); }
    }
    @Test public void wrongTenantRotatedTokenChangedUserMissingOwnerAndSignOutPreserveTheSavedQueue() throws Exception {
        savedQueue(true);
        assertNull(requestStoredQueue());
        for (String[] denied : new String[][]{{SERVER, TOKEN, "different"}, {SERVER, "rotated", USER},
                {SERVER + "/other", TOKEN, USER}, {SERVER, TOKEN, null}}) {
            login(denied[0], denied[1], denied[2]);
            assertNull(requestStoredQueue());
            assertEquals(1600, archive.inspect(key).getLong("position"));
        }
        login(SERVER, TOKEN, USER);
        assertEquals(1, requestStoredQueue().getInt("index"));
        savedQueue(false);
        assertNull(requestStoredQueue());
        assertEquals(1600, archive.inspect(key).getLong("position"));
        logout();
        assertNull(requestStoredQueue());
    }
}
