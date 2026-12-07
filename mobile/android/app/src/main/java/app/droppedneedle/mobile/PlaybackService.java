package app.droppedneedle.mobile;

import static app.droppedneedle.mobile.PlaybackQueueItems.items;
import static app.droppedneedle.mobile.PlaybackQueueItems.remember;
import static app.droppedneedle.mobile.PlaybackQueueItems.trackIdentity;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaLibraryService;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import androidx.media3.session.MediaStyleNotificationHelper;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class PlaybackService extends MediaLibraryService {
    // The UI holds a normal Media3 binding and accesses the instance on the main thread.
    private static PlaybackService running;

    static Intent bindIntent(Context context) {
        return new Intent(context, PlaybackService.class).setAction(MediaLibraryService.SERVICE_INTERFACE);
    }

    @Nullable static PlaybackService running() { return running; }

    private volatile PlaybackAccess access;
    private RoutedPlayer player;
    private MediaLibrarySession session;
    private CarSession car;
    private Object pendingCarTrack;
    private final Runnable stopEmptyExternalPlay = () -> {
        if (player.getMediaItemCount() == 0 && !car.isSelecting()) stopForeground(STOP_FOREGROUND_REMOVE);
    };
    private PlaybackReporter reporter;
    private PlaybackEqualizer equalizer;
    private PlaybackSound sound;
    private PlaybackFades fades;
    private PlaybackSleepTimer sleep;
    private final TrackWaveform waveforms = new TrackWaveform();
    private final QueueReadAhead readAhead = new QueueReadAhead();
    private Runnable stopReadAheadWatch;
    private OkHttpClient playbackHttp;
    private ExoPlayer localPlayback;
    private ConversionSource audioSource;
    private Object missingAudio;
    private PlaybackCastSource castSource;
    private Runnable stopFadeProfileWatch, stopFadeOfflineWatch;
    private ConnectivityManager connectivity;
    private StreamProfiles.Path playbackNetwork;
    private final StreamRecovery reconnect = new StreamRecovery();
    private final ConnectivityManager.NetworkCallback playbackConnectivity = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { networkChanged(); }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) { networkChanged(); }
        @Override public void onLost(Network network) { networkChanged(); }
        private void networkChanged() {
            main.post(() -> {
                if (connectivity == null) return;
                StreamProfiles.Path now = StreamProfiles.active(PlaybackService.this);
                reconnect.network(connectivity.getActiveNetwork(), now);
                recoverInterruptedStream();
                updateReadAhead();
                if (playbackNetwork != now) {
                    playbackNetwork = now;
                    updateLoudness();
                    if (now == StreamProfiles.Path.OFFLINE && autoplay.waiting()) autoplay.unavailable();
                    fades.sourceChanged();
                }
            });
        }
    };
    private LibraryQueuePager pager;
    private boolean changingWindow, repeatLibrary, wasPlaying;
    private SavedQueue saved;
    private final QueueOrder order = new QueueOrder();
    private PlaybackQueueArchive queueArchive;
    private PlaybackAutoplay autoplay;
    private long generation;
    private SettableFuture<MediaSession.MediaItemsWithStartPosition> headsetPlay;
    private boolean restoringCarQueue;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable checkpoint = this::checkpoint;

    private void checkpoint() {
        save(false);
        main.removeCallbacks(checkpoint);
        if (player.isPlaying()) main.postDelayed(checkpoint, 5000);
    }

    private void save(boolean includeTracks) {
        queueArchive.save(access, pager, repeatMode(), showsPauseControl() || pager.waiting() || autoplay.waiting(),
                changingWindow, includeTracks);
    }

    private JSObject archive() {
        return queueArchive.capture(access, pager, repeatMode(),
                showsPauseControl() || pager.waiting() || autoplay.waiting(), true);
    }

    @Override public void onCreate() {
        super.onCreate();
        setMediaNotificationProvider(new PlaybackNotification(this));
        OkHttpClient http = PlaybackAccess.mediaClient(() -> access);
        playbackHttp = http;
        autoplay = new PlaybackAutoplay(this, main::post);
        ExoPlayer local = createLocalPlayer(http);
        castSource = new PlaybackCastSource(() -> access, http);
        player = new RoutedPlayer(this, local, castSource);
        sleep = createSleepTimer(local);
        player.remoteAdvance = item -> sleep.changedTrack(trackIdentity(item), true);
        pager = createQueuePager(http);
        player.setQueueContinuation(this::canContinueQueue, this::continueQueue);
        fades = new PlaybackFades(this, local, () -> SmartFadeAudio.library(access, http),
                () -> player.destination().isEmpty() && !sleep.active(), this::queueShuffled, sound);
        watchPlaybackNetwork();
        configureAudioSession(local);
        saved = new SavedQueue(this);
        queueArchive = new PlaybackQueueArchive(player, order, saved);
        reporter = new PlaybackReporter(this, player);
        observeLocalPlayback(local);
        observeQueue();
        car = new CarSession(this) {
            @Override public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onPlaybackResumption(
                    MediaSession mediaSession, MediaSession.ControllerInfo controller) {
                return resumeHeadset(controller);
            }
        };
        session = new MediaLibrarySession.Builder(this, player, car)
                .setSessionActivity(NotificationRoute.Destination.PLAYER.pendingIntent(this))
                .setBitmapLoader(new PlaybackArtwork(() -> access, http))
                .build();
        addSession(session);
        running = this;
    }

    private ExoPlayer createLocalPlayer(OkHttpClient http) {
        OkHttpDataSource.Factory source = new OkHttpDataSource.Factory(http);
        audioSource = new ConversionSource(timeline -> {
            PlaybackAccess current = access;
            DataSource.Factory stream = current == null ? source : new OkHttpDataSource.Factory(http)
                    .setDefaultRequestProperties(Collections.singletonMap("Authorization", "Bearer " + current.token));
            return new OfflineDataSource(current, stream, timeline, current == null ? null : current.profiles.track());
        });
        sound = new PlaybackSound(this);
        equalizer = new PlaybackEqualizer(this);
        ExoPlayer local = new ExoPlayer.Builder(this, PlaybackSound.renderers(this, sound.primary, track -> main.post(() -> equalizer.monitor(track))))
                .setMediaSourceFactory(audioSource)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build();
        localPlayback = local;
        return local;
    }

    private PlaybackSleepTimer createSleepTimer(ExoPlayer local) {
        return new PlaybackSleepTimer(new PlaybackSleepTimer.Host() {
            @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
            @Override public void schedule(Runnable task, long ms) { main.postDelayed(task, ms); }
            @Override public void unschedule(Runnable task) { main.removeCallbacks(task); }
            @Override public void pause() {
                wasPlaying = false;
                autoplay.cancel();
                pager.cancelAdvance();
                player.pause();
            }
            @Override public void pauseAtEnd(boolean enabled) {
                local.setPauseAtEndOfMediaItems(enabled);
                player.pauseRemoteAtEnd(enabled);
                if (fades != null) fades.refresh();
            }
            @Override public Object playingTrack() {
                return showsPauseControl() ? trackIdentity(player.getCurrentMediaItem()) : null;
            }
        });
    }

    private LibraryQueuePager createQueuePager(OkHttpClient http) {
        return new LibraryQueuePager(new LibraryQueuePager.Host() {
            @Override public JSArray tracks() { return PlaybackQueueItems.tracks(player, order, true); }
            @Override public int index() { return player.getCurrentMediaItemIndex(); }
            @Override public int count() { return player.getMediaItemCount(); }
            @Override public boolean active() { return showsPauseControl(); }
            @Override public boolean offlineOnly() { return access == null || access.offline != null && access.offline.offlineOnly(); }
            @Override public void readSmart(LibraryWindow cursor, java.util.function.Consumer<LibraryWindow.Batch> done, Runnable failed) {
                PlaybackAccess owner = access;
                SavedQueue.io(() -> {
                    try {
                        done.accept(new SmartQueueStore(PlaybackService.this).read(owner.base.toString(),
                                owner.token, owner.userId, cursor));
                    } catch (Exception unavailable) { failed.run(); }
                });
            }
            @Override public void apply(LibraryWindow.Batch batch, boolean restart, boolean resume) throws JSONException {
                applyPage(batch, restart, resume);
            }
        }, new LibraryQueuePager.Dispatch() {
            @Override public void post(Runnable task) { main.post(task); }
            @Override public void later(Runnable task, long delay) { main.postDelayed(task, delay); }
            @Override public void cancel(Runnable task) { main.removeCallbacks(task); }
        }, http);
    }

    private void watchPlaybackNetwork() {
        connectivity = getSystemService(ConnectivityManager.class);
        playbackNetwork = StreamProfiles.active(this);
        if (connectivity != null) {
            reconnect.network(connectivity.getActiveNetwork(), playbackNetwork);
            connectivity.registerDefaultNetworkCallback(playbackConnectivity);
        }
    }

    private void configureAudioSession(ExoPlayer local) {
        local.setPlaybackSpeed(sound.speed());
        int audioSession = local.getAudioSessionId();
        if (audioSession <= 0) {
            try {
                AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
                int allocated = audio == null ? 0 : audio.generateAudioSessionId();
                if (allocated > 0) {
                    local.setAudioSessionId(allocated);
                    audioSession = allocated;
                }
            } catch (RuntimeException ignored) {
                // Playback can still use the framework-selected session when one becomes available.
            }
        }
        equalizer.setSession(audioSession);
    }

    private void observeLocalPlayback(ExoPlayer local) {
        local.addListener(new Player.Listener() {
            @Override public void onEvents(Player source, Player.Events events) {
                if (!source.getPlayWhenReady()) {
                    reconnect.follow(null);
                    return;
                }
                reconnect.follow(trackIdentity(source.getCurrentMediaItem()));
                if (source.getPlaybackState() == Player.STATE_READY) reconnect.ready();
                if (events.containsAny(Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAYBACK_STATE_CHANGED))
                    recoverInterruptedStream();
                if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    MediaItem item = source.getCurrentMediaItem();
                    if (item != null && audioNeedsRecovery(source))
                        main.post(() -> recoverUnusableAudio(item));
                }
            }
            @Override public void onPlayWhenReadyChanged(boolean ready, int reason) {
                if (!ready && autoplay.waiting()) autoplay.cancel();
                if (!ready && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && sleep.afterTrack()) {
                    wasPlaying = false;
                    pager.cancelAdvance();
                    sleep.finishedTrack();
                }
            }
            @Override public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                missingAudio = null;
                updateLoudness();
                sleep.changedTrack(trackIdentity(item), reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                        || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT || fades.automaticAdvance(item));
            }
            @Override public void onTracksChanged(androidx.media3.common.Tracks tracks) {
                sound.remember(local.getCurrentMediaItem(),tracks);
                fades.gainChanged();
            }
            @Override public void onAudioSessionIdChanged(int id) { equalizer.setSession(id); }
        });
    }

    private void observeQueue() {
        player.addListener(new Player.Listener() {
            @Override public void onEvents(Player source, Player.Events events) {
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) updateReadAhead();
                if (events.containsAny(Player.EVENT_DEVICE_INFO_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED))
                    updateLoudness();
                sleep.check();
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queueArchive.invalidate();
                if (!changingWindow && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) consumePriority();
                if (pendingCarTrack != null && events.contains(Player.EVENT_TIMELINE_CHANGED)
                        && source.getMediaItemCount() > 0 && pendingCarTrack == trackIdentity(source.getMediaItemAt(0))) {
                    pendingCarTrack = null;
                    save(true);
                }
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED))
                    PlayerWidget.render(PlaybackService.this, source);
                if (autoplay.waiting() && (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY,Player.EVENT_REPEAT_MODE_CHANGED)
                        || source.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE)) autoplay.cancel();
                boolean ended = source.getPlaybackState() == Player.STATE_ENDED;
                boolean sleepBoundary = sleep.afterTrack() && ended;
                if (ended && (sleepBoundary || !autoplay.enabled() && (!pager.attached() || !pager.hasNext() && !repeatLibrary))) sleep.finishedTrack();
                if (!changingWindow) {
                    if (pager.attached() && events.contains(Player.EVENT_REPEAT_MODE_CHANGED) && source.getRepeatMode() == Player.REPEAT_MODE_ALL)
                        setRepeat(Player.REPEAT_MODE_ALL);
                    if (ended && wasPlaying) {
                        wasPlaying = false;
                        if (!sleepBoundary && pager.attached() && (pager.hasNext() || repeatLibrary)) pager.end(false);
                        else if (!sleepBoundary && autoplay.enabled() && source.getPlayWhenReady()) startRadio();
                    } else if (!ended) {
                        wasPlaying = showsPauseControl();
                        if (wasPlaying && pager.attached()) pager.load(false);
                    }
                }
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) checkpoint();
            }
        });
    }

    @Override public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null && !PlaybackNotification.consumesAuthorizedButton(intent)) {
            if (!isPlaybackOngoing() && !player.isPlaying() && headsetPlay == null && !car.isSelecting())
                stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        // Media3 starts its own service when posting a playback notification. A quick stop can
        // deliver that actionless start to a replacement instance with no player to promote.
        if (Build.VERSION.SDK_INT >= 26 && intent != null && intent.getAction() == null
                && player.getMediaItemCount() == 0) {
            if (!showStartingNotification()) {
                stopSelfResult(startId);
                return START_NOT_STICKY;
            }
            if (headsetPlay == null && !car.isSelecting()) {
                if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE);
                return START_NOT_STICKY;
            }
        }
        return super.onStartCommand(intent, flags, startId);
    }

    @Override public MediaLibrarySession onGetSession(MediaSession.ControllerInfo controller) { return session; }

    long carGeneration() { return generation; }
    void prepareExternalPlay() {
        if (Build.VERSION.SDK_INT < 35 || player.isPlaying() || !HeadsetAccount.unlocked(this)) return;
        // Android 15 requires foreground playback before ExoPlayer can request audio focus for a user tap.
        if (showStartingNotification()) {
            main.removeCallbacks(stopEmptyExternalPlay);
            main.postDelayed(stopEmptyExternalPlay, 15000);
        }
    }

    @RequiresApi(26)
    private boolean showStartingNotification() {
        String channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID;
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(channel,
                getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID),
                NotificationManager.IMPORTANCE_LOW));
        Notification notice = new NotificationCompat.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(getString(R.string.app_name))
                .setOnlyAlertOnce(true).setSilent(true)
                .setStyle(new MediaStyleNotificationHelper.MediaStyle(session)).build();
        try {
            ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                    notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            return true;
        } catch (IllegalStateException error) {
            // A regular background start or a controller without a user gesture may lack the allowance.
            if (Build.VERSION.SDK_INT >= 31 && error instanceof ForegroundServiceStartNotAllowedException) return false;
            throw error;
        }
    }
    MediaSession.MediaItemsWithStartPosition prepareCarQueue(HeadsetAccount login, JSArray queue, int index, LibraryWindow window, long position)
            throws JSONException {
        PlaybackAccess next = new PlaybackAccess(this, login.server.toString(), login.token, login.userId);
        ArrayList<MediaItem> checked = items(next, queue);
        boolean same = next.sameSession(access);
        queueArchive.previous(same && player.getMediaItemCount() > 0 ? archive() : null);
        queueArchive.clearHistory();
        generation++;
        cancelHeadset();
        autoplay.cancel();
        detachWindow();
        order.reset();
        sleep.changedTrack(null);
        remember(next, checked);
        attach(next);
        if (window != null) {
            PlaybackQueueItems.assignSmartIndices(window, checked);
            pager.attach(window, next.base, next.apiPath, next.token);
        }
        pendingCarTrack = trackIdentity(checked.get(0));
        return new MediaSession.MediaItemsWithStartPosition(checked, index, position);
    }

    private boolean queueShuffled() {
        LibraryWindow smart = pager.smartWindow();
        return player.getShuffleModeEnabled() || order.shuffled()
                || smart != null && smart.smartOrder != null && smart.smartOrder.shuffled;
    }

    private int repeatMode() { return repeatLibrary ? Player.REPEAT_MODE_ALL : player.getRepeatMode(); }

    private void setRepeat(int mode) {
        repeatLibrary = pager.attached() && mode == Player.REPEAT_MODE_ALL;
        if (!repeatLibrary && !pager.hasNext()) pager.cancelAdvance();
        player.setRepeatMode(repeatLibrary ? Player.REPEAT_MODE_OFF : mode);
        player.refreshQueueCommands();
    }

    private void detachWindow() {
        int repeat = repeatMode();
        pager.detach();
        wasPlaying = false;
        setRepeat(repeat);
    }

    private void shuffleSmartUpcoming(LibraryWindow cursor) {
        int count = player.getMediaItemCount(), current = player.getCurrentMediaItemIndex();
        int[] displayed = new int[count];
        boolean[] keep = new boolean[count];
        for (int i = 0; i < count; i++) {
            MediaItem item = player.getMediaItemAt(i);
            displayed[i] = order.isExtra(item) ? -1 : ((JSONObject)trackIdentity(item)).optInt("smartIndex", -1);
            keep[i] = order.isPending(item) || order.isExtra(item);
        }
        LibraryWindow replacement = SmartQueueOrder.toggle(cursor, displayed, keep, current);
        for (int end = count; end > current + 1;) {
            if (keep[end - 1]) { end--; continue; }
            int from = end - 1;
            while (from > current + 1 && !keep[from - 1]) from--;
            order.remove(player, from, end);
            player.removeMediaItems(from, end);
            end = from;
        }
        pager.switchSmartOrder(replacement);
    }

    private void applyPage(LibraryWindow.Batch batch, boolean restart, boolean resume) throws JSONException {
        PlaybackAccess owner = access;
        int before = player.getMediaItemCount();
        int prefix = restart ? before : Math.max(0, player.getCurrentMediaItemIndex() - LibraryWindow.HISTORY);
        JSArray incoming = new JSArray(batch.tracks.toString());
        ArrayList<MediaItem> newItems = items(owner, incoming);
        int bytes = 2;
        java.util.HashSet<String> retained = new java.util.HashSet<>();
        for (int i = prefix; i < before; i++) {
            MediaItem item = player.getMediaItemAt(i);
            bytes += trackIdentity(item).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
            retained.add(item.mediaId);
        }
        bytes += incoming.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (bytes > LibraryWindow.MAX_BYTES || before - prefix + incoming.length() > 300)
            throw new IllegalArgumentException("The library queue is too large.");
        changingWindow = true;
        try {
            remember(owner, newItems);
            queueArchive.rememberPruned(prefix);
            if (restart) order.reset();
            else {
                order.remove(player, 0, prefix);
                order.insert(newItems, null);
                if (order.shuffled()) FreshShuffle.refill(newItems);
            }
            for (MediaItem item : newItems) retained.add(item.mediaId);
            if (restart) {
                player.setMediaItems(newItems, 0, 0);
            } else {
                player.addMediaItems(newItems);
                if (prefix > 0) player.removeMediaItems(0, prefix);
            }
            owner.metadata.keySet().retainAll(retained);
            if (resume) {
                int nextIndex = restart ? 0 : before - prefix;
                sleep.changedTrack(trackIdentity(player.getMediaItemAt(nextIndex)), true);
                player.seekTo(nextIndex, 0);
                player.prepare();
                player.play();
            }
        } finally { changingWindow = false; }
        save(true);
    }

    void setQueue(PlaybackQueueRequest request) throws JSONException {
        double positionSeconds = request.positionSeconds();
        JSArray queue = request.tracks();
        int index = request.index();
        String placement = request.placement();
        JSONObject continuation = request.continuation();
        JSONArray ranks = request.ranks();
        String savedRepeat = request.savedRepeat();
        boolean playing = request.playing();
        if (!Double.isFinite(positionSeconds) || positionSeconds < 0) throw new IllegalArgumentException("Invalid playback position.");
        if (queue == null || index < 0 || index >= queue.length()) {
            throw new IllegalArgumentException("Choose a track to play.");
        }
        if (placement != null && !placement.equals("next") && !placement.equals("upNext") && !placement.equals("end"))
            throw new IllegalArgumentException("Unknown queue placement.");
        cancelHeadset();
        generation++;
        PlaybackAccess next = new PlaybackAccess(this, request.address(), request.token(), request.userId());
        next.profiles.migrate(request.profiles());
        boolean append = placement != null && player.getMediaItemCount() > 0;
        if (append && !next.sameSession(access)) {
            throw new IllegalArgumentException("This queue belongs to a different session.");
        }
        PlaybackAccess owner = append ? access : next;
        ArrayList<MediaItem> items = items(owner, queue);
        int repeat = repeatMode();
        if (savedRepeat != null) {
            if (placement != null || continuation != null && !continuation.has("smartSnapshot")) throw new IllegalArgumentException("Invalid saved queue.");
            switch (savedRepeat) {
                case "off": repeat = Player.REPEAT_MODE_OFF; break;
                case "one": repeat = Player.REPEAT_MODE_ONE; break;
                case "all": repeat = Player.REPEAT_MODE_ALL; break;
                default: throw new IllegalArgumentException("Invalid repeat mode.");
            }
        }
        if (ranks != null) {
            QueueOrder checked = new QueueOrder();
            checked.restore(items, ranks);
            if (savedRepeat == null || !checked.shuffled()) throw new IllegalArgumentException("Invalid saved shuffle order.");
        }
        LibraryWindow window = LibraryWindow.parse(continuation, items.size());
        if (window != null && window.smartSnapshot != null) {
            PlaybackQueueItems.assignSmartIndices(window, items);
        }
        if (window != null && placement != null) throw new IllegalArgumentException("Invalid initial library queue.");
        remember(owner, items);
        if (append) {
            int at = order.insertion(player, placement);
            autoplay.cancel();
            boolean priority = !"end".equals(placement);
            boolean resume = priority && pager.waiting() && at == player.getMediaItemCount();
            if (!priority) detachWindow();
            else if (pager.attached()) {
                if (resume) pager.cancelAdvance();
                order.markExtras(items);
            }
            order.insert(items, priority ? player.getMediaItemAt(at - 1) : null);
            if (priority) order.mark(items);
            player.addMediaItems(at, items);
            if (resume) {
                sleep.changedTrack(trackIdentity(items.get(0)), true);
                player.seekTo(at, 0);
                player.prepare();
                player.play();
            }
            save(true);
            return;
        }
        boolean same = next.sameSession(access);
        queueArchive.previous(same && player.getMediaItemCount() > 0 ? archive() : null);
        autoplay.cancel();
        order.reset();
        if (ranks != null) order.restore(items, ranks);
        order.restorePending(items, index, request.savedUpNext());
        if (placement != null && !"end".equals(placement)) order.mark(items.subList(index + 1, items.size()));
        changingWindow = true;
        try {
            detachWindow();
            if (savedRepeat != null) player.setShuffleModeEnabled(false);
            sleep.changedTrack(null);
            attach(next);
            pager.attach(window, next.base, next.apiPath, next.token);
            setRepeat(repeat);
            player.pause();
            player.stop();
            player.setMediaItems(items, index, (long) (positionSeconds * 1000));
            if (playing) { player.prepare(); player.play(); }
        } finally { changingWindow = false; }
        wasPlaying = showsPauseControl();
        if (playing) pager.load(false);
        save(true);
    }

    private void attach(PlaybackAccess next) {
        if (access != null && !next.sameSession(access)) {
            sleep.cancel();
            player.disconnect(true, "");
        }
        queueArchive.attach(next);
        authorizeReports(next);
        sound.loudness.reset();
        access = next;
        fades.setOwner(next.base.toString(), next.userId);
        equalizer.account(next.base.toString(), next.userId);
        autoplay.attach(next);
        stopFadeWatches();
        stopFadeProfileWatch = next.profiles.watch(() -> { fades.sourceChanged(); updateReadAhead(); });
        if (next.offline != null) {
            stopReadAheadWatch = next.offline.watchReadAhead(this::updateReadAhead);
            boolean[] online = {next.allowsOnlineMedia()};
            stopFadeOfflineWatch = next.offline.watchOfflineMode(() -> {
                boolean enabled = next.allowsOnlineMedia();
                if (enabled != online[0]) {
                    online[0] = enabled;
                    if (!enabled) autoplay.cancel();
                    updateLoudness();
                    fades.sourceChanged();
                }
            });
        }
        fades.sourceChanged();
    }
    private void recoverInterruptedStream() {
        if (access == null || !access.allowsOnlineMedia() || !player.destination().isEmpty()
                || !localPlayback.getPlayWhenReady() || localPlayback.getPlaybackState() != Player.STATE_IDLE
                || localPlayback.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE
                || !StreamRecovery.transportError(localPlayback.getPlayerError())) return;
        reconnect.follow(trackIdentity(localPlayback.getCurrentMediaItem()));
        if (reconnect.retry(localPlayback.getCurrentPosition(), SystemClock.elapsedRealtime())) {
            // A fresh MediaPeriod seeks by playback time using the current stream profile. An old
            // byte offset can refer to different audio when Wi-Fi and cellular use different formats.
            localPlayback.prepare();
        }
    }

    static boolean audioNeedsRecovery(Player source) {
        if (!source.getPlayWhenReady()
                || source.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false;
        PlaybackException error = source.getPlayerError();
        if (error != null) {
            switch (error.errorCode) {
                case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
                case PlaybackException.ERROR_CODE_DECODING_FAILED:
                case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                    return true;
                default:
                    return false;
            }
        }
        Tracks tracks = source.getCurrentTracks();
        return source.getPlaybackState() == Player.STATE_READY && !tracks.isEmpty()
                && !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
    }

    private void recoverUnusableAudio(MediaItem item) {
        if (item != localPlayback.getCurrentMediaItem() || !player.destination().isEmpty()
                || !audioNeedsRecovery(localPlayback)) return;
        Object occurrence = trackIdentity(item);
        PlaybackAccess owner = access;
        JSObject delivery = audioSource.delivery(occurrence);
        if (occurrence == null || ConversionSource.isAudioRetry(item)
                || owner == null || !owner.allowsOnlineMedia() || StreamProfiles.active(this) == StreamProfiles.Path.OFFLINE
                || !owner.permits(HttpUrl.parse(item.localConfiguration.uri.toString()), "stream/local/")
                || (delivery != null && "converted".equals(delivery.optString("response")))) {
            missingAudio = occurrence;
            localPlayback.pause();
            return;
        }

        String fileFormat = occurrence instanceof JSONObject ? ((JSONObject) occurrence).optString("format") : "";
        int index = localPlayback.getCurrentMediaItemIndex();
        long position = localPlayback.getPlayerError() == null ? 0 : localPlayback.getCurrentPosition();
        localPlayback.replaceMediaItem(index, ConversionSource.audioRetry(item, recoveryFormat(localPlayback, fileFormat)));
        localPlayback.seekTo(index, position);
        localPlayback.prepare();
    }

    private static String recoveryFormat(Player player, String fileFormat) {
        if (player.getPlayerError() instanceof ExoPlaybackException) {
            Format format = ((ExoPlaybackException) player.getPlayerError()).rendererFormat;
            if (format != null && MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType)) return "alac";
        }
        // A playlist may omit codec metadata, even when the extractor identified the stream.
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < group.length; i++) {
                String mime = group.getTrackFormat(i).sampleMimeType;
                if (MimeTypes.AUDIO_ALAC.equals(mime)) return "alac";
                if (MimeTypes.AUDIO_MPEG.equals(mime)) return "mp3";
                if (MimeTypes.AUDIO_FLAC.equals(mime)) return "flac";
            }
        }
        return fileFormat;
    }

    private void updateLoudness() {
        PlaybackAccess owner = access;
        Set<String> ids = new HashSet<>(2);
        if (owner != null && owner.allowsOnlineMedia() && playbackNetwork != StreamProfiles.Path.OFFLINE
                && player.destination().isEmpty() && !"off".equals(sound.replayGainMode())) {
            addLoudnessTrack(ids, owner, localPlayback.getCurrentMediaItem());
            int next = localPlayback.getNextMediaItemIndex();
            if (next != C.INDEX_UNSET) addLoudnessTrack(ids, owner, localPlayback.getMediaItemAt(next));
        }
        sound.loudness.select(ids, id -> playbackHttp.newCall(PlaybackLoudness.request(owner.base, id, owner.token)
                .newBuilder().tag(PlaybackAccess.class, owner).build()), main::post, fades::gainChanged);
    }

    private static void addLoudnessTrack(Set<String> ids, PlaybackAccess owner, @Nullable MediaItem item) {
        if (item != null && owner.metadata.containsKey(item.mediaId) && OfflineStore.validTrackId(item.mediaId))
            ids.add(item.mediaId);
    }
    private void updateReadAhead() {
        if (player != null && playbackHttp != null) readAhead.update(this, access, player, playbackHttp);
    }
    private void stopFadeWatches() {
        readAhead.cancel();
        if (stopReadAheadWatch != null) { stopReadAheadWatch.run(); stopReadAheadWatch = null; }
        if (stopFadeProfileWatch != null) { stopFadeProfileWatch.run(); stopFadeProfileWatch = null; }
        if (stopFadeOfflineWatch != null) { stopFadeOfflineWatch.run(); stopFadeOfflineWatch = null; }
    }
    private void authorizeReports(PlaybackAccess account) {
        reporter.connect(account.base.newBuilder().encodedPath(account.apiPath + "playback").build(),
                account.token, account.offline);
    }

    private MediaSession.MediaItemsWithStartPosition restoreArchive(PlaybackAccess next, PlaybackQueueArchive.Restore restored) {
        remember(next, restored.tracks());
        attach(next);
        pager.attach(restored.window(), next.base, next.apiPath, next.token);
        setRepeat(restored.repeat());
        order.restore(restored.tracks(), restored.shuffleOrder());
        order.restorePending(restored.tracks(), restored.index(), restored.upNext());
        order.restoreExtras(restored.tracks(), restored.window() == null ? null : restored.extras());
        queueArchive.restored(restored);
        return new MediaSession.MediaItemsWithStartPosition(restored.tracks(), restored.index(), restored.position());
    }
    void restoreCarQueue() {
        if (access != null || restoringCarQueue || headsetPlay != null || car.isSelecting()
                || !HeadsetAccount.unlocked(this) || !SavedQueue.exists(this)) return;
        long request = generation;
        restoringCarQueue = true;
        saved.forHeadset(this, (owner, record) -> {
            restoringCarQueue = false;
            if (request != generation || access != null || headsetPlay != null || car.isSelecting()
                    || player.getMediaItemCount() != 0 || owner == null || record == null) return;
            try {
                PlaybackAccess next = new PlaybackAccess(this, owner.server.toString(), owner.token, owner.userId);
                MediaSession.MediaItemsWithStartPosition restored = restoreArchive(next, PlaybackQueueArchive.validate(this, next, record, true));
                player.setPausedQueue(restored.mediaItems, restored.startIndex, restored.startPositionMs);
            } catch (JSONException | IllegalArgumentException unavailable) {
                Log.w("DNPlayback", "The saved queue is unavailable for the car session.");
            }
        });
    }

    private ListenableFuture<MediaSession.MediaItemsWithStartPosition> resumeHeadset(MediaSession.ControllerInfo controller) {
        if ((!controller.isTrusted() && !car.mayBrowse(session, controller))
                || !HeadsetAccount.unlocked(this) || !SavedQueue.exists(this) || headsetPlay != null)
            return Futures.immediateFailedFuture(new IllegalStateException("No eligible playback session."));
        SettableFuture<MediaSession.MediaItemsWithStartPosition> result = SettableFuture.create();
        headsetPlay = result;
        saved.forHeadset(this, (owner, record) -> {
            if (headsetPlay != result) return;
            headsetPlay = null;
            try {
                if (owner == null || record == null || !HeadsetAccount.unlocked(this) || player.getMediaItemCount() != 0)
                    throw new IllegalArgumentException("No eligible playback session.");
                PlaybackAccess next = new PlaybackAccess(this, owner.server.toString(), owner.token, owner.userId);
                PlaybackQueueArchive.Restore restored = PlaybackQueueArchive.validate(this, next, record, true);
                if (!result.isCancelled()) result.set(restoreArchive(next, restored));
            } catch (JSONException | IllegalArgumentException unavailable) {
                result.setException(new IllegalStateException("No eligible playback session."));
                if (player.getMediaItemCount() == 0) player.pause();
            }
        });
        return result;
    }
    private void cancelHeadset() {
        if (headsetPlay == null) return;
        SettableFuture<MediaSession.MediaItemsWithStartPosition> old = headsetPlay;
        headsetPlay = null;
        old.cancel(false);
        // Media3 1.8 forwards Play to the player after a failed resumption, even for an empty queue.
        if (player.getMediaItemCount() == 0) player.pause();
    }

    void restore(String address, String token, @Nullable String userId, @Nullable JSONObject profiles,
            Runnable complete, Runnable superseded) throws JSONException {
        cancelHeadset();
        PlaybackAccess next = new PlaybackAccess(this, address, token, userId);
        next.profiles.migrate(profiles);
        long version = ++generation;
        if (access != null) {
            if (!next.sameSession(access)) {
                command("clear", -1, -1);
                long cleared = generation;
                saved.afterWrite(() -> {
                    if (generation == cleared) { authorizeReports(next); complete.run(); } else superseded.run();
                });
            } else {
                reporter.retryOfflineHistory();
                complete.run();
            }
            return;
        }
        saved.load(SavedQueue.key(next.base.toString(), next.token), record -> {
            if (version != generation) { superseded.run(); return; }
            // The signed-in restore takes precedence over a pending headset request.
            cancelHeadset();
            if (record != null) {
                try {
                    PlaybackQueueArchive.Restore checked = PlaybackQueueArchive.validate(this, next, record, false);
                    player.pause();
                    MediaSession.MediaItemsWithStartPosition restored = restoreArchive(next, checked);
                    player.setPausedQueue(restored.mediaItems, restored.startIndex, restored.startPositionMs);
                    // An older queue gets its verified owner only through a normal signed-in app restore.
                    if (!record.has("userId") && next.userId != null) save(true);
                    // Preparing a paused restoration would fetch audio before the listener presses play.
                } catch (JSONException | IllegalArgumentException e) {
                    Log.w("DNPlayback", "The saved queue could not be restored.");
                }
            }
            // A fresh credential can submit saved listens even when it has no restorable player queue.
            if (access == null) authorizeReports(next);
            complete.run();
        });
    }

    JSObject soundSettings(@Nullable Double speed, @Nullable String mode) {
        JSObject result = sound.configure(speed, mode);
        if (speed != null)
            localPlayback.setPlaybackSpeed(sound.speed());
        if (mode != null) {
            updateLoudness();
            fades.gainModeChanged();
        }
        return result;
    }

    PlaybackEqualizer equalizer() { return equalizer; }

    boolean playbackOwner(String server, String user) {
        return access != null && server != null && user != null && user.equals(access.userId)
                && access.base.equals(HttpUrl.parse(server));
    }

    PlaybackFades fades() { return fades; }
    RoutedPlayer output() { return player; }

    void afterWrite(Runnable complete) { saved.afterWrite(complete); }

    boolean autoplaySetting(String server, String user, @Nullable Boolean enabled) {
        return autoplay.setting(server, user, enabled, access, player::refreshQueueCommands);
    }

    private void startRadio() {
        PlaybackAccess owner = access;
        if (autoplay.waiting() || owner == null || !autoplay.enabled() || repeatMode() != Player.REPEAT_MODE_OFF
                || pager.hasNext() || player.getMediaItemCount() == 0
                || player.getCurrentMediaItemIndex() != player.getMediaItemCount() - 1)
            return;
        if (!owner.allowsOnlineMedia() || playbackNetwork == StreamProfiles.Path.OFFLINE) {
            autoplay.unavailable();
            return;
        }
        JSArray tracks = PlaybackQueueItems.tracks(player, order, false);
        Object last = trackIdentity(player.getCurrentMediaItem());
        autoplay.start(playbackHttp, owner, tracks, queueArchive.heard(),
                () -> access == owner && owner.allowsOnlineMedia() && last == trackIdentity(player.getCurrentMediaItem()),
                additions -> appendRadio(owner, tracks, additions));
    }

    private void appendRadio(PlaybackAccess owner, JSArray tracks, JSArray additions) throws JSONException {
        int trim = PlaybackQueueItems.pruneForRadio(tracks, additions);
        ArrayList<MediaItem> items = items(owner, additions);
        int start = player.getMediaItemCount() - trim;
        changingWindow = true;
        try {
            detachWindow();
            queueArchive.rememberPruned(trim);
            order.remove(player, 0, trim);
            if (trim > 0) {
                player.removeMediaItems(0, trim);
                java.util.HashSet<String> retained = new java.util.HashSet<>();
                for (int i = 0; i < player.getMediaItemCount(); i++)
                    retained.add(player.getMediaItemAt(i).mediaId);
                owner.metadata.keySet().retainAll(retained);
            }
            remember(owner, items);
            order.insert(items, null);
            player.addMediaItems(items);
            sleep.changedTrack(trackIdentity(items.get(0)), true);
            player.seekTo(start, 0);
            player.prepare();
            player.play();
        } finally {
            changingWindow = false;
        }
        wasPlaying = showsPauseControl();
        save(true);
    }

    private boolean canContinueQueue() {
        return pager.hasNext() || repeatLibrary || autoplay.enabled() && localPlayback.getRepeatMode() == Player.REPEAT_MODE_OFF;
    }

    private void continueQueue() {
        if (pager.hasNext() || repeatLibrary) pager.end(true);
        else startRadio();
    }

    private void restorePrevious() {
        if (access == null || queueArchive.previous() == null)
            return;
        PlaybackQueueArchive.Restore checked;
        try {
            checked = PlaybackQueueArchive.validate(this, access, queueArchive.previous(), false);
        } catch (JSONException | IllegalArgumentException failure) {
            throw new IllegalArgumentException("The previous queue could not be restored.", failure);
        }
        JSONObject current = archive();
        generation++;
        cancelHeadset();
        autoplay.cancel();
        changingWindow = true;
        try {
            MediaSession.MediaItemsWithStartPosition next = restoreArchive(access, checked);
            queueArchive.previous(current);
            sleep.cancel();
            player.pause();
            player.stop();
            player.setMediaItems(next.mediaItems, next.startIndex, next.startPositionMs);
            if (checked.playing()) {
                player.prepare();
                player.play();
            }
        } finally {
            changingWindow = false;
        }
        wasPlaying = showsPauseControl();
        if (wasPlaying)
            pager.load(false);
        save(true);
    }

    CompletableFuture<Boolean> command(String name, double value, int target) {
        PlaybackCommand action = PlaybackCommand.from(name);
        CompletableFuture<Boolean> persisted = CompletableFuture.completedFuture(true);
        if (action == PlaybackCommand.RESTORE_PREVIOUS_QUEUE) {
            restorePrevious();
            return persisted;
        }
        cancelHeadset();
        sleep.check();
        int count = player.getMediaItemCount();
        int item = (int) value;
        if (action == PlaybackCommand.RETRY_AUTOPLAY) {
            startRadio();
            return persisted;
        }
        if (action == PlaybackCommand.SET_AUTOPLAY) {
            if (access != null) autoplaySetting(access.base.toString(), access.userId, value != 0);
            return persisted;
        }

        boolean waitingRadio = autoplay.waiting();
        if (action == PlaybackCommand.SET_PLAYING) {
            if (value != 0 && (showsPauseControl() || pager.waiting() || waitingRadio)) return persisted;
            if (value == 0) {
                autoplay.cancel();
                pauseAndCancelAdvance();
                return persisted;
            }
        }
        autoplay.cancel();
        if (action == PlaybackCommand.CLEAR || (action == PlaybackCommand.REMOVE && count == 1 && item == 0)) {
            clearQueue();
            return persisted;
        }
        if (action == PlaybackCommand.CANCEL_SLEEP_TIMER) {
            sleep.cancel();
            fades.refresh();
            return persisted;
        }
        if (action == PlaybackCommand.SET_SLEEP_MINUTES || action == PlaybackCommand.SLEEP_AFTER_TRACK) {
            if (count == 0) throw new IllegalStateException("Choose a track first.");
            if (action == PlaybackCommand.SET_SLEEP_MINUTES) sleep.minutes(value, target == 1);
            else sleep.afterTracks(trackIdentity(player.getCurrentMediaItem()), value < 1 ? 1 : value);
            fades.refresh();
            return persisted;
        }
        if (count == 0) return persisted;
        if (action == PlaybackCommand.PRIORITIZE && (value != item || item <= player.getCurrentMediaItemIndex() || item >= count))
            throw new IllegalArgumentException("Choose an upcoming track.");

        boolean itemInQueue = item >= 0 && item < count;
        boolean validMove = itemInQueue && target >= 0 && target < count;
        boolean edit = switch (action) {
            case CLEAR_UPCOMING, SHUFFLE_UPCOMING, PRIORITIZE -> true;
            case MOVE -> validMove;
            case REMOVE -> itemInQueue;
            default -> false;
        };
        if (edit && switch (action) {
            case CLEAR_UPCOMING -> true;
            case REMOVE -> !order.isExtra(player.getMediaItemAt(item));
            case MOVE -> !order.isExtra(player.getMediaItemAt(item)) || !order.isExtra(player.getMediaItemAt(target));
            default -> false;
        }) detachWindow();
        generation++;
        switch (action) {
            case CYCLE_REPEAT -> cycleRepeat();
            case CLEAR_UPCOMING -> order.clearUpcoming(player);
            case SHUFFLE_UPCOMING -> persisted = shuffleUpcoming(persisted);
            case MOVE -> { if (validMove) order.move(player, item, target); }
            case PRIORITIZE -> order.prioritize(player, item);
            case REMOVE -> { if (itemInQueue) order.removeItem(player, item); }
            case RETRY_LIBRARY_WINDOW -> pager.load(true);
            case TOGGLE, SET_PLAYING -> togglePlayback(waitingRadio);
            case PREVIOUS -> {
                pager.cancelAdvance();
                player.seekToPrevious();
            }
            case NEXT -> player.seekToNextMediaItem();
            case SEEK -> {
                pager.cancelAdvance();
                if (Double.isFinite(value)) player.seekTo((long) (Math.max(0, value) * 1000));
            }
            case SKIP_TO -> skipTo(value, item, count);
            default -> throw new IllegalArgumentException("Unknown playback command.");
        }
        save(edit);
        return persisted;
    }

    private void clearQueue() {
        generation++;
        queueArchive.clear();
        order.reset();
        autoplay.detach();
        sleep.cancel();
        detachWindow();
        saved.clear();
        reporter.disconnect();
        player.disconnect(true, "");
        player.pause();
        player.stop();
        player.clearMediaItems();
        stopFadeWatches();
        sound.loudness.reset();
        access = null;
        fades.setOwner(null, null);
        equalizer.account("", null);
        player.setRepeatMode(Player.REPEAT_MODE_OFF);
        stopSelf();
    }

    private void cycleRepeat() {
        int repeat = repeatMode();
        setRepeat(repeat == Player.REPEAT_MODE_OFF ? Player.REPEAT_MODE_ALL
                : repeat == Player.REPEAT_MODE_ALL ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
    }

    private CompletableFuture<Boolean> shuffleUpcoming(CompletableFuture<Boolean> persisted) {
        changingWindow = true;
        try {
            LibraryWindow window = pager.smartWindow();
            if (window != null) {
                shuffleSmartUpcoming(window);
                return persisted;
            }
            SavedQueue.ShuffleHistory history = access == null || order.shuffled() ? null
                    : SavedQueue.shuffleHistory(this, access.base.toString(), access.token, access.userId);
            order.toggle(player, history);
            if (history != null) persisted = SavedQueue.flushShuffle(history);
        } finally {
            changingWindow = false;
        }
        fades.refresh();
        return persisted;
    }

    private void pauseAndCancelAdvance() {
        pager.cancelAdvance();
        wasPlaying = false;
        player.pause();
    }

    private void togglePlayback(boolean waitingRadio) {
        if (pager.waiting() || waitingRadio) {
            pauseAndCancelAdvance();
        } else if (showsPauseControl()) {
            wasPlaying = false;
            player.pause();
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
            if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
            player.play();
        }
    }

    private void skipTo(double value, int item, int count) {
        if (value != item || item < 0 || item >= count)
            throw new IllegalArgumentException("Choose a track in the queue.");
        pager.cancelAdvance();
        player.seekTo(item, 0);
        if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
        player.play();
    }

    private boolean showsPauseControl() {
        // Buffering can still be paused. An audio-focus interruption has stopped output.
        return player.getPlayWhenReady()
                && player.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                && player.getPlayerError() == null && player.getPlaybackState() != Player.STATE_ENDED;
    }

    void readWaveform(String trackId, String request, java.util.function.Consumer<JSObject> result) {
        MediaItem item = player.getCurrentMediaItem();
        PlaybackAccess owner = access;
        if (request.isEmpty() || owner == null || item == null || item.localConfiguration == null
                || !item.mediaId.equals(trackId)) {
            JSObject empty = new JSObject();
            empty.put("peaks", new JSArray());
            result.accept(empty);
            return;
        }
        double seconds = player.getDuration() == C.TIME_UNSET ? 0 : player.getDuration() / 1000.0;
        waveforms.read(request, getCacheDir(), owner, item.localConfiguration.uri, seconds, playbackHttp, result);
    }

    void cancelWaveform(String request) { waveforms.cancel(request); }

    @Nullable
    private JSObject currentQuality() {
        if (!player.destination().isEmpty()) return null;
        androidx.media3.common.Format format = localPlayback.getAudioFormat();
        if (format == null || format.sampleMimeType == null) return null;
        String codec;
        switch (format.sampleMimeType) {
            case "audio/raw": codec = "PCM"; break;
            case "audio/mp4a-latm": codec = "AAC"; break;
            case "audio/mpeg": codec = "MP3"; break;
            case "audio/opus": codec = "Opus"; break;
            case "audio/vorbis": codec = "Vorbis"; break;
            default: codec = format.sampleMimeType.replace("audio/", "").toUpperCase(java.util.Locale.ROOT);
        }
        JSObject out = new JSObject();
        out.put("format", codec);
        if (format.sampleRate > 0) out.put("sampleRate", format.sampleRate);
        if (format.channelCount > 0) out.put("channels", format.channelCount);
        if (format.averageBitrate > 0) out.put("bitrate", Math.round(format.averageBitrate / 1000f));
        int depth = PlaybackStreamDepth.bits(format);
        if (depth > 0) out.put("bitDepth", depth);
        return out;
    }

    JSObject playbackLevels(boolean active, boolean spectrum) {
        JSObject result = new JSObject();
        if (!active || !player.destination().isEmpty() || !localPlayback.isPlaying()) {
            sound.primary.meter.stop();
        } else {
            long now = System.nanoTime();
            long levels = sound.primary.meter.read(now);
            int[] bands = sound.primary.meter.spectrum(spectrum, now);
            if (bands != null) {
                JSArray values = new JSArray();
                for (int band : bands) values.put(band);
                result.put("bands", values);
            }
            if (levels >= 0) {
                result.put("left", DecodedLevelMeter.left(levels));
                result.put("right", DecodedLevelMeter.right(levels));
            }
        }
        return result;
    }

    JSObject signalPath() {
        JSObject result = new JSObject();
        MediaItem current = player.getCurrentMediaItem();
        if (current == null) return result;
        result.put("id", current.mediaId);
        if (!player.destination().isEmpty()) {
            result.put("remote", true);
            result.put("destination", player.destination());
            result.put("delivery", castSource.delivery(current));
            return result;
        }
        equalizer.describeOutput(result);
        result.put("delivery", audioSource.delivery(trackIdentity(current)));
        result.put("speed", localPlayback.getPlaybackParameters().speed);
        result.put("replayGain", sound.replayGainMode());
        return result;
    }

    private void consumePriority() {
        if (order.consume(player)) queueArchive.invalidate();
    }

    private JSArray bufferedRanges(@Nullable JSONObject track, double duration) {
        JSArray ranges = new JSArray();
        if (track == null || !(duration > 0) || !Double.isFinite(duration) || !player.destination().isEmpty()) return ranges;
        if (trackIdentity(localPlayback.getCurrentMediaItem()) != track) return ranges;
        boolean complete = audioSource.hasCompleteFile(track);
        // After a seek, Media3 only guarantees the continuous buffer ahead of the playhead.
        double start = complete ? 0 : Math.max(0, localPlayback.getCurrentPosition() / 1000.0);
        double end = complete ? duration : Math.min(duration, localPlayback.getBufferedPosition() / 1000.0);
        if (end > start) {
            JSObject range = new JSObject();
            range.put("start", start);
            range.put("end", end);
            ranges.put(range);
        }
        return ranges;
    }

    JSObject snapshot() { return snapshot(null); }

    JSObject snapshot(@Nullable String knownQueue) {
        sleep.check();
        int count = player.getMediaItemCount();
        int index = count == 0 ? -1 : player.getCurrentMediaItemIndex();
        Object current = trackIdentity(player.getCurrentMediaItem());
        JSONObject track = current instanceof JSONObject ? (JSONObject) current : null;
        boolean includeQueue = !queueArchive.version().equals(knownQueue);
        double duration = player.getDuration() == C.TIME_UNSET
                ? (track == null ? 0 : track.optDouble("duration", 0)) : player.getDuration() / 1000.0;
        if (player.remoteDuration() > 0) duration = player.remoteDuration() / 1000.0;
        JSObject result = new JSObject();
        int repeat = repeatMode();
        if (pager.attached()) {
            JSObject window = pager.status(count - order.extraCount());
            if (includeQueue && order.extraCount() > 0) window.put("extras", order.extraIndices(player));
            result.put("libraryWindow", window);
        }
        JSObject timer = new JSObject();
        long remaining = sleep.remaining();
        if (sleep.tracks() > 0) {
            timer.put("mode", "track");
            timer.put("remaining", sleep.tracks());
        } else if (remaining > 0) {
            timer.put("mode", "minutes");
            timer.put("endsAt", System.currentTimeMillis() + remaining);
            timer.put("finishTrack", sleep.finishLast());
        }
        result.put("sleepTimer", timer.length() > 0 ? timer : JSONObject.NULL);
        result.put("quality", currentQuality());
        result.put("queueVersion", queueArchive.version());
        if (includeQueue) {
            result.put("tracks", PlaybackQueueItems.tracks(player, order, false));
            if (access != null) {
                result.put("queueServer", access.base.toString());
                result.put("queueUser", access.userId);
            }
            if (order.shuffled()) result.put("shuffleOrder", order.save(player));
            LibraryWindow smart = pager.smartWindow();
            if (smart != null && !order.shuffled() && order.extraCount() == 0) {
                JSObject source = new JSObject();
                source.put("snapshot", smart.smartSnapshot);
                source.put("total", smart.total);
                source.put("loaded", smart.loaded);
                source.put("shuffled", smart.smartOrder != null && smart.smartOrder.shuffled);
                if (smart.smartOrder != null) source.put("order", smart.smartOrder.packed);
                result.put("savedQueueSource", source);
            }
            result.put("upNext", order.pending(player));
        }
        result.put("repeat", repeat == Player.REPEAT_MODE_ONE ? "one" : repeat == Player.REPEAT_MODE_ALL ? "all" : "off");
        result.put("shuffled", queueShuffled());
        result.put("hasPreviousQueue", queueArchive.previous() != null);
        result.put("autoplay", autoplay.enabled());
        if (autoplay.problem() != null) result.put("autoplayProblem", autoplay.problem());
        result.put("index", index);
        result.put("playing", index >= 0 && (showsPauseControl() || pager.waiting() || autoplay.waiting()));
        result.put("bufferedRanges", bufferedRanges(track, duration));
        result.put("position", player.getCurrentPosition() / 1000.0);
        result.put("duration", duration);
        MediaItem item = player.getCurrentMediaItem();
        String audioError = player.routeError();
        if (audioError.isEmpty() && current != null && current == missingAudio)
            audioError = "No playable audio was found for this track.";
        if (audioError.isEmpty() && player.getPlayerError() != null)
            audioError = item != null && ConversionSource.isAudioRetry(item)
                    ? "Could not play this track using DroppedNeedle conversion."
                    : "This track could not be played.";
        result.put("error", audioError.isEmpty() ? JSONObject.NULL : audioError);
        return result;
    }

    @Override public void onDestroy() {
        if (running == this) running = null;
        readAhead.close();
        if (connectivity != null) connectivity.unregisterNetworkCallback(playbackConnectivity);
        connectivity = null;
        stopFadeWatches();
        waveforms.close();
        autoplay.cancel();
        cancelHeadset();
        generation++;
        save(false);
        queueArchive.detach();
        main.removeCallbacks(checkpoint);
        pager.detach();
        reporter.close();
        sleep.cancel();
        fades.release();
        equalizer.close();
        sound.loudness.reset();
        access = null;
        PlayerWidget.render(this, null);
        main.removeCallbacks(stopEmptyExternalPlay);
        car.close();
        session.release();
        player.release();
        super.onDestroy();
    }
}
