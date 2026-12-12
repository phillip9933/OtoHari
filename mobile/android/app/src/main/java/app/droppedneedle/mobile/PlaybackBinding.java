package app.droppedneedle.mobile;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import androidx.annotation.MainThread;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** One main-thread binding per player plugin. Closing it never stops background playback. */
final class PlaybackBinding {
    private final Predicate<ServiceConnection> bind;
    private final Consumer<ServiceConnection> unbind;
    private final ArrayList<Consumer<Boolean>> waiting = new ArrayList<>();
    private ServiceConnection active;
    private boolean connected;
    private boolean closed;

    PlaybackBinding(Supplier<Context> context) {
        this(listener -> {
            Context owner = context.get();
            return owner.bindService(PlaybackService.bindIntent(owner), listener, Context.BIND_AUTO_CREATE);
        }, listener -> context.get().unbindService(listener));
    }

    PlaybackBinding(Predicate<ServiceConnection> bind, Consumer<ServiceConnection> unbind) {
        this.bind = bind;
        this.unbind = unbind;
    }

    @MainThread void whenReady(Consumer<Boolean> command) {
        if (closed || connected) {
            command.accept(!closed && connected);
            return;
        }
        waiting.add(command);
        if (active != null) return;

        // A callback queued by Android for a dead binding must not drain a later attempt.
        active = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (active != this) return;
                connected = true;
                flush();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (active == this) connected = false; // Android reconnects this binding.
            }
            @Override public void onBindingDied(ComponentName name) { if (active == this) disconnect(); }
            @Override public void onNullBinding(ComponentName name) { if (active == this) disconnect(); }
        };
        try {
            if (bind.test(active)) return;
        } catch (SecurityException | IllegalStateException unavailable) {
            // Android requires releasing the registration even when permission is denied.
        }
        disconnect();
    }

    private void flush() {
        var pending = new ArrayList<>(waiting);
        waiting.clear();
        for (var command : pending) command.accept(connected);
    }

    private void disconnect() {
        ServiceConnection release = active;
        active = null;
        connected = false;
        try {
            if (release != null) unbind.accept(release);
        } catch (IllegalArgumentException unregistered) {
            // Binding can fail before Android records the listener.
        } finally {
            flush();
        }
    }

    @MainThread void close() {
        closed = true;
        disconnect();
    }
}
