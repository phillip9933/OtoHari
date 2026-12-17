package app.droppedneedle.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import com.getcapacitor.JSObject;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** The service owns one queue. A short second audio sink can finish its measured outgoing tail. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackFades implements Player.Listener {
    private static final long PREPARE_AHEAD_MS = 45_000;
    private final Player player;
    private final PlaybackSound sound;
    private final Context context;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::refresh;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Supplier<SmartFadeAudio.Reader> analysis;
    private final BooleanSupplier permitsMix, shuffledQueue;
    private SharedPreferences songRules;
    private String ownerKey;
    private int fadeIn, fadeOut, smartMaxMs;
    private float playbackVolume;
    private boolean smart, advancing, closed, updating;
    private Boundary upcoming, mixing;
    private MediaItem gaplessIntro;
    private boolean holdCurrentGain;
    private long smartIntroEnd;

    private static final class Boundary {
        final MediaItem from, to;
        TrackWaveform.Job job;
        ExoPlayer tail;
        final PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
        SmartFadePlan.Handoff handoff;
        int overlap, start, tailMs, headMs;
        long outgoingDuration;
        float outgoingPeak, incomingPeak;
        boolean measured, tailStarted;
        Boundary(MediaItem from, MediaItem to) { this.from = from; this.to = to; }
        void close() {
            if (job != null) { job.cancel(); job = null; }
            if (tail != null) { ExoPlayer previous = tail; tail = null; previous.release(); }
        }
    }

    PlaybackFades(Context context, Player player, Supplier<SmartFadeAudio.Reader> analysis, BooleanSupplier permitsMix) {
        this(context, player, analysis, permitsMix, player::getShuffleModeEnabled, new PlaybackSound(context));
    }

    PlaybackFades(Context context, Player player, Supplier<SmartFadeAudio.Reader> analysis, BooleanSupplier permitsMix,
            BooleanSupplier shuffledQueue, PlaybackSound sound) {
        this.sound = sound;
        this.player = player;
        this.context = context.getApplicationContext();
        this.analysis = analysis;
        this.permitsMix = permitsMix;
        this.shuffledQueue = shuffledQueue;
        preferences = context.getSharedPreferences("dn_track_fades", Context.MODE_PRIVATE);
        float savedVolume = preferences.getFloat("playbackVolume", 1f);
        playbackVolume = Float.isFinite(savedVolume) && savedVolume >= 0 && savedVolume <= 1 ? savedVolume : 1f;
        int previous = allowed(preferences.getInt("milliseconds", 0));
        fadeIn = allowed(preferences.getInt("fadeInMs", previous));
        fadeOut = allowed(preferences.getInt("fadeOutMs", previous));
        smart = preferences.getBoolean("smart", false);
        smartMaxMs = SmartFadePlan.limit(preferences.getInt("smartMaxMs", SmartFadePlan.DEFAULT_LIMIT_MS));
        player.addListener(this);
        refresh();
    }

    private static int allowed(int value) {
        switch (value) {
            case 500: case 2000: case 4000: case 8000: return value;
            default: return 0;
        }
    }

    JSObject settings() {
        JSObject settings = new JSObject();
        settings.put("fadeInMs", fadeIn);
        settings.put("fadeOutMs", fadeOut);
        settings.put("smart", smart);
        settings.put("smartMaxMs", smartMaxMs);
        if (fadeIn == fadeOut) settings.put("milliseconds", fadeIn);
        return settings;
    }

    void configure(Integer in, Integer out, Boolean automatic, Integer maximum) {
        if (in != null) fadeIn = allowed(in);
        if (out != null) fadeOut = allowed(out);
        if (automatic != null && smart != automatic) {
            smart = automatic;
            discardUpcoming();
            finishMix();
            gaplessIntro = null;
        }
        if (maximum != null) {
            int limit = SmartFadePlan.limit(maximum);
            if (limit != smartMaxMs) {
                smartMaxMs = limit;
                discardUpcoming();
            }
        }
        preferences.edit().remove("milliseconds").putInt("fadeInMs", fadeIn)
                .putInt("fadeOutMs", fadeOut).putBoolean("smart", smart).putInt("smartMaxMs", smartMaxMs).apply();
        refresh();
    }

    void setOwner(String server, String user) {
        String nextKey = user == null || server == null ? null : OfflineStore.digest(server + "\n" + user);
        if (java.util.Objects.equals(ownerKey, nextKey)) return;
        ownerKey = nextKey;
        songRules = nextKey == null ? null : context.getSharedPreferences("dn_song_fades_" + nextKey, Context.MODE_PRIVATE);
        discardUpcoming();
        finishMix();
        holdCurrentGain = false;
        gainChanged();
    }

    private int songRule(MediaItem item) {
        return songRules == null || item == null ? -1 : songRules.getInt(item.mediaId, -1);
    }
    // -1 inherits the playback profile, 0 opts out, positive values store two independent times.
    static int encodeSongRule(String mode, int in, int out) {
        switch (mode) {
            case "inherit": return -1;
            case "off": return 0;
            case "custom":
                if (allowed(in) == in && allowed(out) == out) return 1 + in * 10000 + out;
                break;
            default: break;
        }
        throw new IllegalArgumentException("Invalid song fade settings.");
    }
    static int songEdge(int rule, boolean intro, int fallback) {
        if (rule < 0) return fallback;
        if (rule == 0) return 0;
        return intro ? (rule - 1) / 10000 : (rule - 1) % 10000;
    }
    JSObject songTransition(String id, String mode, int in, int out) {
        if (songRules == null || id == null || id.isEmpty() || id.length() > 256)
            throw new IllegalArgumentException("Song fade settings are unavailable.");
        if (mode != null) {
            int rule = encodeSongRule(mode, in, out);
            SharedPreferences.Editor editor = songRules.edit();
            if (rule < 0) editor.remove(id); else editor.putInt(id, rule);
            editor.apply();
            discardUpcoming(); finishMix(); refresh();
        }
        int rule = songRules.getInt(id, -1);
        JSObject result = new JSObject();
        result.put("mode", rule < 0 ? "inherit" : rule == 0 ? "off" : "custom");
        result.put("fadeInMs", songEdge(rule, true, fadeIn));
        result.put("fadeOutMs", songEdge(rule, false, fadeOut));
        return result;
    }

    private static boolean same(MediaItem a, MediaItem b) { return a == b || a != null && a.equals(b); }

    boolean automaticAdvance(MediaItem item) { return advancing && mixing != null && same(item, mixing.to); }

    @Override public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
        smartIntroEnd = 0;
        if (automaticAdvance(item)) { gaplessIntro = item; return; }
        holdCurrentGain = false;
        boolean natural = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
        int index = player.getCurrentMediaItemIndex();
        boolean album = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && orderedAlbumBoundary(index - 1, index);
        gaplessIntro = album || natural && upcoming != null && upcoming.measured && same(upcoming.to, item)
                ? item : null;
        discardUpcoming();
        finishMix();
        gainChanged();
    }

    @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK && !advancing) {
            gaplessIntro = null;
            smartIntroEnd = 0;
            finishMix();
        }
    }

    @Override public void onEvents(Player source, Player.Events events) {
        if (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) refresh();
    }

    private void discardUpcoming() {
        Boundary old = upcoming;
        upcoming = null;
        if (old != null) old.close();
    }

    private void finishMix() {
        Boundary old = mixing;
        mixing = null;
        if (old != null) old.close();
    }

    void sourceChanged() {
        if (closed) return;
        discardUpcoming();
        main.removeCallbacks(update);
        main.post(update);
    }

    private boolean orderedAlbumBoundary(int from, int to) {
        if (from < 0 || to != from + 1 || to >= player.getMediaItemCount()
                || player.getRepeatMode() == Player.REPEAT_MODE_ONE || shuffledQueue.getAsBoolean()
                || !permitsMix.getAsBoolean()) return false;
        return SmartFadePlan.albumOrder(SmartFadeAudio.metadata(player.getMediaItemAt(from)),
                SmartFadeAudio.metadata(player.getMediaItemAt(to)));
    }

    private void prepare(Boundary pair) {
        TrackWaveform.Job job = new TrackWaveform.Job("transition", 32_000);
        pair.job = job;
        SmartFadeAudio.Reader reader = analysis.get(); // captures this queue's authenticated account
        int limit = smartMaxMs;
        worker.execute(() -> {
            try {
                SmartFadeAudio.Edge outgoing = reader.read(pair.from, true, limit, job);
                job.check();
                SmartFadeAudio.Edge incoming = reader.read(pair.to, false, limit, job);
                job.check();
                int overlap = SmartFadePlan.overlap(outgoing.rms, incoming.rms, outgoing.duration, incoming.duration,
                        Math.min(limit, outgoing.windowMs));
                float outgoingPeak = SmartFadePlan.peak(outgoing.peaks, overlap);
                float incomingPeak = SmartFadePlan.peak(incoming.peaks, overlap);
                int tailMs = SmartFadePlan.quiet(outgoing.rms), headMs = SmartFadePlan.quiet(incoming.rms);
                main.post(() -> measured(pair, outgoing, overlap, outgoingPeak, incomingPeak, tailMs, headMs));
            } catch (IOException | RuntimeException ignored) {
                // Independent fades continue when an edge cannot be measured.
            }
        });
    }

    private void measured(Boundary pair, SmartFadeAudio.Edge edge, int overlap,
            float outgoingPeak, float incomingPeak, int tailMs, int headMs) {
        if (closed || upcoming != pair || !permitsMix.getAsBoolean()) return;
        pair.job = null;
        pair.overlap = overlap;
        pair.tailMs = tailMs;
        pair.headMs = headMs;
        pair.outgoingDuration = edge.duration;
        pair.outgoingPeak = outgoingPeak;
        pair.incomingPeak = incomingPeak;
        if (overlap == 0) {
            acceptPlan(pair);
        } else {
            try {
                pair.start = edge.windowMs - overlap;
                pair.gain.factor = sound.primary.factor;
                ExoPlayer tail = new ExoPlayer.Builder(context, PlaybackSound.renderers(context,pair.gain,null)).setAudioAttributes(AudioAttributes.DEFAULT, false).build();
                pair.tail = tail;
                if (player instanceof ExoPlayer) {
                    int id = ((ExoPlayer) player).getAudioSessionId();
                    if (id > 0) tail.setAudioSessionId(id);
                }
                tail.setVolume(0);
                tail.setPlaybackParameters(player.getPlaybackParameters());
                tail.addListener(new Player.Listener() {
                    @Override public void onPlaybackStateChanged(int state) {
                        if (upcoming == pair && state == Player.STATE_READY && !pair.measured) {
                            acceptPlan(pair);
                            refresh();
                        }
                        if (mixing == pair && state == Player.STATE_ENDED) refresh();
                    }
                    @Override public void onPlayerError(PlaybackException error) {
                        if (upcoming == pair) {
                            pair.overlap = 0;
                            pair.close();
                        } else if (mixing != pair) return;
                        refresh();
                    }
                });
                byte[] pcm = edge.wave;
                ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(() -> new ByteArrayDataSource(pcm))
                        .createMediaSource(MediaItem.fromUri("memory:///transition.wav"));
                tail.setMediaSource(source, pair.start);
                tail.prepare();
            } catch (RuntimeException unavailable) { pair.close(); }
        }
        refresh();
    }

    private void acceptPlan(Boundary pair) {
        long duration = duration(pair.from);
        long position = player.getCurrentPosition();
        int in = same(gaplessIntro, pair.from) ? 0 : fadeIn;
        if (SmartFadePlan.manualTailStarted(position, duration, in, manualFadeOut(-1, duration))) {
            // Finishing the fade already in progress avoids a dip followed by a return to full level.
            pair.close();
            return;
        }
        pair.measured = true;
    }

    private long duration(MediaItem item) {
        long duration = player.getDuration();
        return duration > 0 ? duration : SmartFadeAudio.durationMs(item);
    }

    private int manualFadeOut(int rule, long duration) {
        return SmartFadePlan.fadeOutAfterIntro(songEdge(rule, false, fadeOut), duration, smartIntroEnd);
    }

    void refresh() {
        if (closed) return;
        main.removeCallbacks(update);
        if (updating) { main.post(update); return; }
        updating = true;
        try { tick(); } finally { updating = false; }
    }

    private void tick() {
        MediaItem item = player.getCurrentMediaItem();
        long duration = duration(item);
        if (item != null && player.isPlaying()) holdCurrentGain = true;
        long position = player.getCurrentPosition();
        int rule = songRule(item);
        boolean mayMix = rule < 0 && smart && permitsMix.getAsBoolean() && item != null && player.getPlayWhenReady()
                && player.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                && player.getPlayerError() == null && player.getPlaybackState() != Player.STATE_IDLE;
        long delay = Long.MAX_VALUE;

        if (mixing != null && updateMix(item, position, mayMix)) {
            if (player.isPlaying() || mixing.tail != null) schedule(24);
            return;
        }

        int current = player.getCurrentMediaItemIndex();
        int next = player.getNextMediaItemIndex();
        boolean album = orderedAlbumBoundary(current, next);
        MediaItem nextItem = mayMix && !album && next != C.INDEX_UNSET && next != current
                && player.getRepeatMode() != Player.REPEAT_MODE_ONE ? player.getMediaItemAt(next) : null;
        if (songRule(nextItem) >= 0) nextItem = null;
        if (upcoming != null && (!same(item, upcoming.from) || !same(nextItem, upcoming.to))) discardUpcoming();
        if (nextItem != null && duration > 0 && upcoming == null && player.isPlaying()) {
            long beforePrepare = duration - position - PREPARE_AHEAD_MS;
            if (beforePrepare <= 0) {
                upcoming = new Boundary(item, nextItem);
                prepare(upcoming);
            } else delay = beforePrepare;
        }
        int in = same(gaplessIntro, item) ? 0 : songEdge(rule, true, fadeIn);
        int out = album || upcoming != null && upcoming.measured ? 0 : manualFadeOut(rule, duration);
        if (upcoming != null && upcoming.measured && upcoming.overlap > 0 && player.isPlaying()) {
            long beforeMix = upcoming.outgoingDuration - position - upcoming.overlap;
            // The excerpt is timed against its decoded duration, which may differ from the active stream.
            boolean aligned = Math.abs(upcoming.outgoingDuration - duration) <= SmartFadePlan.BIN_MS;
            if (aligned && beforeMix > 0) delay = Math.min(delay, beforeMix);
            else if (aligned && beforeMix >= -SmartFadePlan.BIN_MS && upcoming.tail != null
                    && upcoming.tail.getPlaybackState() == Player.STATE_READY) {
                beginMix(upcoming, next, (int) -beforeMix);
                return;
            } else {
                // Keep a measured boundary at its settled level if the excerpt cannot play in sync.
                upcoming.overlap = 0;
                upcoming.close();
            }
        }
        level(player, item == null ? 1 : SmartFadePlan.manual(position, duration, in, out));
        if (item == null || !player.isPlaying()) return;
        if (in > 0 && position < in) delay = Math.min(delay, 40);
        if (out > 0 && duration > 0) {
            long beforeFade = duration - position - out;
            delay = Math.min(delay, beforeFade <= 0 ? 40 : beforeFade);
        }
        if (delay < Long.MAX_VALUE) schedule(delay);
    }

    private void beginMix(Boundary pair, int next, int elapsed) {
        upcoming = null;
        mixing = pair;
        advancing = true;
        try {
            if (elapsed > 0) {
                // Start the excerpt at the same audio position as the original stream.
                pair.start += elapsed;
                pair.overlap -= elapsed;
                pair.tail.seekTo(pair.start);
            }
            pair.handoff = new SmartFadePlan.Handoff(pair.overlap, pair.tailMs, pair.headMs);
            pair.tail.setPlaybackParameters(player.getPlaybackParameters());
            pair.gain.factor = sound.primary.factor;
            level(player, 0);
            sound.primary.factor = sound.factor(pair.to);
            // Late metadata must not change the incoming track after it becomes audible.
            holdCurrentGain = true;
            player.seekTo(next, 0);
            level(pair.tail, 1);
            pair.tail.play();
        } finally { advancing = false; }
        main.post(update);
    }

    private boolean updateMix(@Nullable MediaItem item, long position, boolean mayMix) {
        Boundary pair = mixing;
        int previous = player.getPreviousMediaItemIndex();
        if (!mayMix || !same(item, pair.to) || previous == C.INDEX_UNSET
                || !same(player.getMediaItemAt(previous), pair.from)) {
            finishMix();
            return false;
        }
        ExoPlayer tail = pair.tail;
        if (tail != null && (tail.getPlaybackState() == Player.STATE_ENDED || tail.getPlayerError() != null)) tail = null;
        boolean incomingPlaying = player.isPlaying();
        boolean tailAvailable = false;
        if (tail != null) {
            boolean tailPlaying = tail.isPlaying();
            pair.tailStarted |= tailPlaying;
            // The alignment seek can briefly buffer even a ready PCM excerpt.
            boolean starting = !pair.tailStarted && tail.getPlaybackState() == Player.STATE_BUFFERING
                    && position < SmartFadePlan.BIN_MS;
            tailAvailable = tailPlaying || starting || !incomingPlaying;
        }
        long elapsed = 0;
        if (tailAvailable) {
            tail.setPlaybackParameters(player.getPlaybackParameters());
            elapsed = tail.getCurrentPosition() - pair.start;
        }
        SmartFadePlan.Levels levels = pair.handoff.blend(elapsed, tailAvailable, incomingPlaying,
                peakAtOutput(pair.outgoingPeak, pair.gain.factor),
                peakAtOutput(pair.incomingPeak, sound.primary.factor));
        if (tail != null) level(tail, levels.outgoing);
        level(player, levels.incoming);
        if (levels != SmartFadePlan.Levels.INCOMING_ONLY) return true;
        // Start any manual fade-out from full level even if its original window has already begun.
        smartIntroEnd = position;
        finishMix();
        return false;
    }

    private float peakAtOutput(float peak, float gain) {
        return Math.min(1, peak * gain) * playbackVolume;
    }

    private void schedule(long ms) {
        main.postDelayed(update, Math.max(10, (long) (ms / player.getPlaybackParameters().speed)));
    }
    private void level(Player deck, float factor) {
        float volume = playbackVolume * factor;
        if (deck.getVolume() != volume) deck.setVolume(volume);
    }

    float volume(Double value) {
        if (value != null) {
            if (!Double.isFinite(value) || value < 0 || value > 1)
                throw new IllegalArgumentException("Choose a valid playback volume.");
            playbackVolume = value.floatValue();
            preferences.edit().putFloat("playbackVolume", playbackVolume).apply();
            refresh();
        }
        return playbackVolume;
    }

    void gainChanged() {
        if (!holdCurrentGain) sound.primary.factor = sound.factor(player.getCurrentMediaItem());
        if (upcoming != null) upcoming.gain.factor = sound.primary.factor;
    }

    void gainModeChanged() {
        sound.primary.factor = sound.factor(player.getCurrentMediaItem());
        if (mixing != null && mixing.tail != null) mixing.gain.factor = sound.factor(mixing.from);
        gainChanged();
    }

    void release() {
        closed = true;
        main.removeCallbacks(update);
        discardUpcoming();
        finishMix();
        worker.shutdownNow();
        player.removeListener(this);
    }
}
