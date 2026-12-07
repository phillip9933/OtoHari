package app.droppedneedle.mobile;

import java.io.IOException;
import java.net.InetAddress;

/** Blocking transport commands used only by the playback service's route executor. */
abstract class NetworkRenderer {
    final InetAddress local, peer;
    final String name, key;
    // Stored only as a visibility preference. Routing still requires a freshly discovered endpoint.
    static String visibilityKey(String protocol, String identity) {
        return protocol + ":" + java.util.UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    NetworkRenderer(InetAddress local, InetAddress peer, String name, String key) {
        this.key = key;
        this.local = local; this.peer = peer;
        String label = name == null ? "" : name.trim();
        this.name = label.isEmpty() ? "Network speaker" : label.substring(0, Math.min(96, label.length()));
    }
    static final class Reading {
        final String state, uri;
        final long position, duration;
        Reading(String state, String uri, long position, long duration) {
            this.state = state; this.uri = uri; this.position = position; this.duration = duration;
        }
    }
    /** Optional receiver volume, read and written on the player application thread. */
    interface VolumeControl {
        Volume readVolume();
        void setLevel(double level) throws IOException;
        void setMuted(boolean muted) throws IOException;
        void watchVolume(Runnable listener);
    }
    record Volume(double level, boolean muted) {
        int percent() { return (int) Math.round(level * 100); }
    }
    VolumeControl volumeControl() { return null; }

    abstract void load(String url, String mime, String title, String artist, String album) throws IOException;
    abstract void play() throws IOException;
    abstract void pause() throws IOException;
    abstract void seek(long milliseconds) throws IOException;
    abstract void stop() throws IOException;
    abstract Reading read() throws IOException;
    void leave() {}
}
