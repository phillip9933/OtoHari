package app.droppedneedle.mobile;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "DNPlayer")
public final class DNPlayerPlugin extends Plugin {
    private PlaybackService service;
    private boolean bound;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Runnable> waiting = new ArrayList<>();
    private final HashMap<String, DlnaRenderer> outputs = new HashMap<>();
    private final ExecutorService discovery = Executors.newSingleThreadExecutor();
    private boolean looking;
    private boolean destroyed;
    private GoogleCastPicker googlePicker;
    private GoogleCastDiscovery castDiscovery;
    private final HashMap<String, String> castKeys = new HashMap<>();
    private android.app.AlertDialog castConfirmation;
    private long castVisit;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = PlaybackService.running();
            flush();
        }
        @Override public void onServiceDisconnected(ComponentName name) { service = null; }
        @Override public void onBindingDied(ComponentName name) { disconnect(); }
        @Override public void onNullBinding(ComponentName name) { disconnect(); }
    };

    private void flush() {
        for (Runnable run : waiting) run.run();
        waiting.clear();
    }

    private void disconnect() {
        if (bound) getContext().unbindService(connection);
        bound = false;
        service = null;
        flush();
    }

    private interface Action { void run(PlaybackService playback) throws Exception; }

    private void execute(PluginCall call, Action action) {
        main.post(() -> {
            Runnable run = () -> {
                if (service == null) {
                    call.reject("The playback service is unavailable.");
                    return;
                }
                try {
                    action.run(service);
                } catch (Exception e) {
                    call.reject("OtoHari could not complete this playback command.");
                }
            };
            if (service != null) { run.run(); return; }
            waiting.add(run);
            if (!bound) {
                Intent intent = PlaybackService.bindIntent(getContext());
                bound = getContext().bindService(intent, connection, Context.BIND_AUTO_CREATE);
                if (!bound) flush();
            }
        });
    }

    @PluginMethod
    public void shuffleSelection(PluginCall call) {
        SavedQueue.shuffleSelection(getContext(), call.getString("serverUrl"), call.getString("userId"),
                call.getArray("ids"), call.getBoolean("serverOrder", false), (indices, error) -> {
                    if (error != null) {
                        call.reject(error.getMessage(), error);
                        return;
                    }
                    JSObject result = new JSObject();
                    result.put("indices", indices);
                    call.resolve(result);
                });
    }

    @PluginMethod public void storeSmartPage(PluginCall call) {
        SavedQueue.io(() -> {
            try {
                new SmartQueueStore(getContext()).write(call.getString("serverUrl"), call.getString("token"),
                        call.getString("userId"), call.getString("snapshot"), call.getInt("start", -1),
                        call.getInt("total", -1), call.getArray("tracks"));
                call.resolve();
            } catch (Exception error) {
                call.reject("Could not store this smart playlist page.", error);
            }
        });
    }

    @PluginMethod public void discardSmartQueue(PluginCall call) {
        SavedQueue.io(() -> {
            try {
                new SmartQueueStore(getContext()).discard(call.getString("snapshot"));
                call.resolve();
            } catch (IOException error) {
                call.reject("Could not discard this staged playlist.", error);
            }
        });
    }

    @PluginMethod public void readSmartQueuePage(PluginCall call) {
        SavedQueue.io(() -> {
            try {
                JSObject result = new JSObject();
                result.put("tracks", new SmartQueueStore(getContext()).readSavedPage(call.getString("serverUrl"),
                        call.getString("token"), call.getString("userId"), call.getString("snapshot"),
                        call.getInt("start", -1), call.getInt("total", -1)));
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Could not read the saved queue page.", error);
            }
        });
    }

    @PluginMethod public void setQueue(PluginCall call) {
        execute(call, p -> {
            p.setQueue(new PlaybackQueueRequest(
                    call.getString("serverUrl"), call.getString("token"), call.getString("userId"),
                    call.getArray("tracks"), call.getInt("index", -1), call.getString("placement"),
                    call.getObject("profiles"), call.getObject("continuation"),
                    call.getDouble("positionSeconds", 0.0), call.getBoolean("playing", true),
                    call.getArray("savedOrder"), call.getString("savedRepeat"), call.getArray("savedUpNext")));
            JSObject result = p.snapshot();
            p.afterWrite(() -> call.resolve(result));
        });
    }

    @PluginMethod public void autoplaySetting(PluginCall call) {
        execute(call, p -> {
            boolean enabled = p.autoplaySetting(call.getString("serverUrl"), call.getString("userId"), call.getBoolean("enabled"));
            JSObject result = new JSObject();
            result.put("enabled", enabled);
            call.resolve(result);
        });
    }

    @PluginMethod public void command(PluginCall call) {
        execute(call, p -> {
            java.util.concurrent.CompletableFuture<Boolean> persisted =
                    p.command(call.getString("action", ""), call.getDouble("value", -1d), call.getInt("to", -1));
            JSObject result = p.snapshot();
            p.afterWrite(() -> {
                if (persisted.getNow(false)) call.resolve(result);
                else call.reject("The shuffled order could not be saved.");
            });
        });
    }

    @PluginMethod public void restore(PluginCall call) {
        execute(call, p -> p.restore(call.getString("serverUrl"), call.getString("token"), call.getString("userId"), call.getObject("profiles"),
                () -> call.resolve(p.snapshot()), () -> call.reject("The playback session changed.")));
    }

    @PluginMethod public void setStreamProfiles(PluginCall call) {
        try {
            StreamProfiles profiles = new StreamProfiles(getContext(), call.getString("serverUrl"),
                    call.getString("userId"), () -> StreamProfiles.active(getContext()));
            profiles.set(call.getObject("wifi"), call.getObject("cellular"));
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not save streaming profiles for this account.");
        }
    }

    @PluginMethod public void getStreamNetwork(PluginCall call) {
        JSObject result = new JSObject();
        result.put("network", StreamProfiles.active(getContext()).value);
        call.resolve(result);
    }

    @PluginMethod public void songTransition(PluginCall call) {
        execute(call, service -> {
            if (!service.playbackOwner(call.getString("serverUrl"), call.getString("userId")))
                throw new IllegalStateException("Playback account changed.");
            call.resolve(service.fades().songTransition(call.getString("trackId"), call.getString("mode"),
                    call.getInt("fadeInMs", 0), call.getInt("fadeOutMs", 0)));
        });
    }

    @PluginMethod public void getTrackFade(PluginCall call) {
        execute(call, p -> call.resolve(p.fades().settings()));
    }

    @PluginMethod public void setTrackFade(PluginCall call) {
        execute(call, p -> {
            Integer legacy = call.getInt("milliseconds");
            p.fades().configure(call.getInt("fadeInMs", legacy), call.getInt("fadeOutMs", legacy),
                    call.getBoolean("smart"), call.getInt("smartMaxMs"));
            call.resolve();
        });
    }

    @PluginMethod public void deckFeedback(PluginCall call) {
        String strength = call.getString("strength");
        String kind = call.getString("kind");
        if (!"soft".equals(strength) && !"firm".equals(strength)) {
            call.reject("Invalid feedback strength.");
            return;
        }
        if (!"key".equals(kind) && !"dial".equals(kind)) {
            call.reject("Invalid feedback kind.");
            return;
        }
        main.post(() -> {
            var view = getBridge().getWebView();
            if (view.isShown() && view.hasWindowFocus()) {
                int feedback = "firm".equals(strength)
                    ? HapticFeedbackConstants.KEYBOARD_TAP : HapticFeedbackConstants.CLOCK_TICK;
                view.performHapticFeedback(feedback);
            }
            call.resolve();
        });
    }

    @PluginMethod public void soundSettings(PluginCall call) {
        execute(call, p -> call.resolve(p.soundSettings(call.getDouble("speed"),call.getString("replayGain"))));
    }

    @PluginMethod public void setEqualizerOutput(PluginCall call) {
        execute(call, p -> call.resolve(p.equalizer().assign(call.getString("outputId"),call.getBoolean("assigned",false))));
    }

    @PluginMethod public void setMusicEqualizer(PluginCall call) {
        execute(call, p -> call.resolve(p.equalizer().configureMusic(call.getString("owner"),
                call.getString("preset"), call.getArray("levels"))));
    }

    @PluginMethod public void getEqualizer(PluginCall call) {
        execute(call, p -> call.resolve(p.equalizer().read()));
    }

    @PluginMethod public void setEqualizer(PluginCall call) {
        execute(call, p -> call.resolve(p.equalizer().configure(call.getBoolean("enabled", false),
                call.getString("preset"), call.getArray("centers"), call.getArray("levels"), call.getString("outputId"))));
    }

    @PluginMethod public void getState(PluginCall call) { execute(call, p -> call.resolve(p.snapshot(call.getString("knownQueue")))); }
    @PluginMethod public void playbackVolume(PluginCall call) {
        execute(call, p -> {
            RoutedPlayer output = p.output();
            String route = output.volumeRoute();
            // A queued slider write must not reach the phone or a different receiver after switching.
            Double requested = route.equals(call.getString("route", route)) ? call.getDouble("volume") : null;
            JSObject result = new JSObject();
            result.put("route", route);
            if (output.destination().isEmpty()) {
                result.put("volume", p.fades().volume(requested));
                result.put("adjustable", true);
            } else {
                try {
                    NetworkRenderer.Volume volume = output.playbackCastVolume(requested);
                    result.put("volume", volume == null ? 0 : volume.level());
                    result.put("adjustable", volume != null);
                } catch (IOException error) {
                    call.reject("Could not change the Chromecast volume.", error);
                    return;
                }
            }
            call.resolve(result);
        });
    }
    @PluginMethod public void signalPath(PluginCall call) { execute(call, p -> call.resolve(p.signalPath())); }

    @PluginMethod public void playbackLevels(PluginCall call) {
        execute(call, p -> call.resolve(p.playbackLevels(call.getBoolean("active", false), call.getBoolean("spectrum", false))));
    }

    @PluginMethod public void waveform(PluginCall call) {
        execute(call, p -> p.readWaveform(call.getString("trackId", ""), call.getString("request", ""), call::resolve));
    }

    @PluginMethod public void cancelWaveform(PluginCall call) {
        execute(call, p -> { p.cancelWaveform(call.getString("request", "")); call.resolve(); });
    }

    private static JSObject outputState(RoutedPlayer player) {
        JSObject result = new JSObject();
        result.put("destination", player.destination());
        result.put("key", player.destinationKey());
        return result;
    }

    @PluginMethod public void outputState(PluginCall call) {
        execute(call, p -> call.resolve(outputState(p.output())));
    }

    @PluginMethod public void findOutputs(PluginCall call) {
        main.post(() -> {
            if (looking || destroyed) { call.reject("A speaker search is already in progress."); return; }
            looking = true;
            outputs.clear();
            discovery.execute(() -> {
                try {
                    List<DlnaRenderer> found = DlnaDiscovery.find(getContext());
                    main.post(() -> {
                        looking = false;
                        if (destroyed) return;
                        JSArray devices = new JSArray();
                        for (DlnaRenderer device : DlnaDiscovery.uniqueOutputs(found)) {
                            String id = UUID.randomUUID().toString();
                            outputs.put(id, device);
                            JSObject entry = new JSObject();
                            entry.put("id", id);
                            entry.put("key", device.key);
                            entry.put("name", device.name);
                            entry.put("sonos",device.hasGroups());
                            devices.put(entry);
                        }
                        JSObject result = new JSObject();
                        result.put("devices", devices);
                        call.resolve(result);
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        looking = false;
                        if (!destroyed) call.reject("Could not search this network. Connect to Wi-Fi and try again.");
                    });
                }
            });
        });
    }

    private interface RoomAction {
        JSObject run(java.util.Map<String, DlnaRenderer> rooms) throws Exception;
    }
    private void roomCommand(PluginCall call, RoomAction action) {
        main.post(() -> {
            if (destroyed || looking) {
                call.reject("Wait for speaker discovery to finish.");
                return;
            }
            HashMap<String, DlnaRenderer> rooms = new HashMap<>(outputs);
            discovery.execute(() -> {
                try {
                    call.resolve(action.run(rooms));
                } catch (Exception e) {
                    call.reject(
                            e instanceof java.io.IOException ? e.getMessage() : "Sonos room controls are unavailable.");
                }
            });
        });
    }
    private static DlnaRenderer speaker(java.util.Map<String, DlnaRenderer> rooms, String id)
            throws java.io.IOException {
        DlnaRenderer room = rooms.get(id);
        if (room == null)
            throw new java.io.IOException("Find the speaker again before connecting.");
        return room;
    }
    @PluginMethod
    public void sonosRooms(PluginCall call) {
        roomCommand(call, rooms -> {
            JSObject result = new JSObject();
            result.put("rooms", SonosRooms.list(rooms));
            return result;
        });
    }
    @PluginMethod
    public void setSonosGroup(PluginCall call) {
        roomCommand(call, rooms -> {
            String target = call.getString("coordinator");
            SonosRooms.group(speaker(rooms, call.getString("id")), target == null ? null : speaker(rooms, target));
            return new JSObject();
        });
    }
    @PluginMethod
    public void setSonosVolume(PluginCall call) {
        roomCommand(call, rooms -> {
            speaker(rooms, call.getString("id")).setVolume(call.getInt("volume", -1));
            return new JSObject();
        });
    }
    @PluginMethod
    public void castTo(PluginCall call) {
        main.post(() -> {
            if (destroyed || looking || castConfirmation != null) {
                call.reject("Finish the current speaker selection first.");
                return;
            }
            DlnaRenderer room = outputs.get(call.getString("id"));
            if (room == null) { call.reject("Find the speaker again before connecting."); return; }
            resolveCast(call, room, null, ++castVisit);
        });
    }

    // Confirmation belongs to this call and the exact discovered renderer.
    // Re-read membership after the listener accepts a transfer to a coordinator.
    private void resolveCast(PluginCall call, DlnaRenderer room, DlnaRenderer approved, long visit) {
        HashMap<String, DlnaRenderer> rooms = new HashMap<>(outputs);
        discovery.execute(() -> {
            try {
                DlnaRenderer target = SonosRooms.route(rooms, room);
                boolean confirm = SonosRooms.needsConfirmation(room, target, approved);
                main.post(() -> {
                    if (visit != castVisit || destroyed || looking || getActivity().isFinishing() || getActivity().isDestroyed()
                            || !outputs.containsValue(target) || !outputs.containsValue(room)) {
                        call.reject("Speaker selection changed. Find the speaker and try again.");
                        return;
                    }
                    if (castConfirmation != null) {
                        call.reject("Finish the current speaker selection first.");
                        return;
                    }
                    if (confirm) {
                        String message = getContext().getString(R.string.sonos_route_message,
                                room.name.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", " "), room.peer.getHostAddress(),
                                target.name.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", " "), target.peer.getHostAddress());
                        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(getActivity())
                                .setTitle(R.string.sonos_route_title)
                                .setMessage(message)
                                .setPositiveButton(R.string.sonos_route_accept, (d, button) -> {
                                    castConfirmation = null;
                                    resolveCast(call, room, target, visit);
                                })
                                .setNegativeButton(android.R.string.cancel, (d, button) -> call.reject("Cast cancelled."))
                                .setOnCancelListener(d -> call.reject("Cast cancelled.")).create();
                        castConfirmation = dialog;
                        dialog.setOnDismissListener(d -> { if (castConfirmation == dialog) castConfirmation = null; });
                        dialog.show();
                        return;
                    }
                    execute(call, p -> p.output().connect(target, error -> {
                        if (error.isEmpty()) call.resolve(outputState(p.output()));
                        else call.reject(error);
                    }));
                });
            } catch (Exception error) { call.reject(error.getMessage()); }
        });
    }

    @PluginMethod public void stopCasting(PluginCall call) {
        execute(call, p -> { p.output().disconnect(true, ""); call.resolve(outputState(p.output())); });
    }

    @PluginMethod public void findCastOutputs(PluginCall call) {
        main.post(() -> {
            if (destroyed || castDiscovery != null) {
                call.reject("A Cast search is already in progress.");
                return;
            }
            castKeys.clear();
            castDiscovery = new GoogleCastDiscovery(getActivity(), (routes, error) -> {
                castDiscovery = null;
                if (!error.isEmpty()) { call.reject(error); return; }
                JSArray devices = new JSArray();
                for (GoogleCastDiscovery.Receiver route : routes) {
                    castKeys.put(route.id, route.key);
                    JSObject device = new JSObject();
                    device.put("id", route.id);
                    device.put("name", route.name);
                    device.put("key", route.key);
                    devices.put(device);
                }
                JSObject result = new JSObject();
                result.put("devices", devices);
                call.resolve(result);
            });
            castDiscovery.start();
        });
    }

    @PluginMethod public void googleCast(PluginCall call) {
        execute(call, p -> {
            if (googlePicker != null || !p.output().destination().isEmpty()) {
                call.reject("Stop the current cast before choosing a new receiver.");
                return;
            }
            String id = call.getString("id");
            String key = castKeys.get(id);
            if (id != null && key == null) {
                call.reject("Refresh the list and select the Cast device again.");
                return;
            }
            googlePicker = new GoogleCastPicker(getActivity(), p.output(), error -> {
                googlePicker = null;
                if (error.isEmpty()) call.resolve(outputState(p.output())); else call.reject(error);
            });
            googlePicker.show(id, key);
        });
    }

    @PluginMethod public void castScreen(PluginCall call) {
        main.post(() -> {
            try {
                getActivity().startActivity(new Intent(Settings.ACTION_CAST_SETTINGS));
                call.resolve();
            } catch (android.content.ActivityNotFoundException e) {
                call.reject("Cast display settings are unavailable on this phone.");
            }
        });
    }

    @Override protected void handleOnDestroy() {
        main.post(() -> {
            destroyed = true;
            if (castDiscovery != null) castDiscovery.cancel();
            castKeys.clear();
            if (googlePicker != null) googlePicker.cancel();
            if (castConfirmation != null) castConfirmation.cancel();
            outputs.clear();
            discovery.shutdownNow();
            disconnect();
        });
        super.handleOnDestroy();
    }
}
