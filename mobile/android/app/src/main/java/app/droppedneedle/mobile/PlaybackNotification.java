package app.droppedneedle.mobile;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import androidx.core.app.NotificationCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.media3.common.Player;
import androidx.media3.session.CommandButton;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.MediaNotification;
import androidx.media3.session.MediaSession;
import com.google.common.collect.ImmutableList;
import java.util.UUID;

/** Only our immutable notification intents and the protected headset receiver can start playback. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackNotification implements MediaNotification.Provider {
    private static final String PROOF = "app.droppedneedle.mobile.PLAYBACK_START_PROOF";
    private static final String PROCESS_PROOF = UUID.randomUUID().toString();
    private static final String DISMISSED = "androidx.media3.session.NOTIFICATION_DISMISSED_EVENT_KEY";
    private final Context context;
    private final DefaultMediaNotificationProvider provider;

    PlaybackNotification(Context context) {
        this.context = context;
        provider = new DefaultMediaNotificationProvider(context);
    }

    static void authorize(Intent intent) { intent.putExtra(PROOF, PROCESS_PROOF); }

    static boolean consumesAuthorizedButton(Intent intent) {
        if (!Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) return false;
        try {
            if (!PROCESS_PROOF.equals(intent.getStringExtra(PROOF))) return false;
            intent.removeExtra(PROOF);
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private PendingIntent button(int key, boolean foreground, boolean dismissed) {
        Intent intent = new Intent(context, PlaybackService.class).setAction(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, key));
        authorize(intent);
        if (dismissed) intent.putExtra(DISMISSED, true);
        int request = dismissed ? KeyEvent.getMaxKeyCode() + 1 : key;
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        return foreground && Build.VERSION.SDK_INT >= 26
                ? PendingIntent.getForegroundService(context, request, intent, flags)
                : PendingIntent.getService(context, request, intent, flags);
    }

    private static int mediaKey(long command) {
        switch ((int) command) {
            case Player.COMMAND_PLAY_PAUSE: return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            case Player.COMMAND_SEEK_TO_NEXT:
            case Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM: return KeyEvent.KEYCODE_MEDIA_NEXT;
            case Player.COMMAND_SEEK_TO_PREVIOUS:
            case Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM: return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            case Player.COMMAND_SEEK_BACK: return KeyEvent.KEYCODE_MEDIA_REWIND;
            case Player.COMMAND_SEEK_FORWARD: return KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
            case Player.COMMAND_STOP: return KeyEvent.KEYCODE_MEDIA_STOP;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    @Override public MediaNotification createNotification(MediaSession session, ImmutableList<CommandButton> buttons,
            MediaNotification.ActionFactory factory, MediaNotification.Provider.Callback callback) {
        return provider.createNotification(session, buttons, new MediaNotification.ActionFactory() {
            @Override public NotificationCompat.Action createMediaAction(MediaSession s, IconCompat icon,
                    CharSequence title, int command) {
                return new NotificationCompat.Action(icon, title, createMediaActionPendingIntent(s, command));
            }
            @Override public PendingIntent createMediaActionPendingIntent(MediaSession s, long command) {
                return button(mediaKey(command), command == Player.COMMAND_PLAY_PAUSE && !s.getPlayer().getPlayWhenReady(), false);
            }
            @Override public PendingIntent createNotificationDismissalIntent(MediaSession s) {
                return button(KeyEvent.KEYCODE_MEDIA_STOP, false, true);
            }
            @Override public NotificationCompat.Action createCustomAction(MediaSession s, IconCompat icon,
                    CharSequence title, String action, Bundle extras) {
                return factory.createCustomAction(s, icon, title, action, extras);
            }
            @Override public NotificationCompat.Action createCustomActionFromCustomCommandButton(MediaSession s, CommandButton b) {
                return factory.createCustomActionFromCustomCommandButton(s, b);
            }
        }, callback);
    }

    @Override public boolean handleCustomCommand(MediaSession session, String action, Bundle extras) {
        return provider.handleCustomCommand(session, action, extras);
    }
}
