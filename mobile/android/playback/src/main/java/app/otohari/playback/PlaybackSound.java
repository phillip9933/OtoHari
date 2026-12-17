package app.otohari.playback;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Tracks;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.extractor.metadata.flac.VorbisComment;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import app.otohari.core.Loudness;
import app.otohari.core.SoundSettings;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PlaybackSound {
    static Loudness embedded(Tracks tracks) {
        Map<String, String> values = new HashMap<>();
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_AUDIO)
                continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSelected(i))
                    continue;
                Metadata metadata = group.getTrackFormat(i).metadata;
                if (metadata == null)
                    continue;
                collect(values, metadata);
            }
        }

        return Loudness.Companion.fromTags(values);
    }

    private static void collect(Map<String, String> values, Metadata metadata) {
        for (int j = 0; j < metadata.length(); j++) {
            Metadata.Entry entry = metadata.get(j);
            if (entry instanceof VorbisComment) {
                VorbisComment comment = (VorbisComment) entry;
                parseTag(values, comment.key, comment.value);
            } else if (entry instanceof TextInformationFrame) {
                TextInformationFrame text = (TextInformationFrame) entry;
                if (("TXXX".equals(text.id) || "TXX".equals(text.id)) && !text.values.isEmpty())
                    parseTag(values, text.description, text.values.get(0));
            }
        }
    }

    private static void parseTag(Map<String, String> values, String key, String value) {
        if (key == null || value == null || value.length() > 64) return;
        String name = key.toUpperCase(Locale.ROOT);
        if (name.startsWith("REPLAYGAIN_")) values.put(name, value);
    }

    // Some Samsung FLAC codecs can deliver 16-bit samples while advertising float PCM,
    // making the sink consume two frames as one. Prefer Android's decoder when available.
    static List<MediaCodecInfo> preferPlatformFlac(String mime, List<MediaCodecInfo> decoders) {
        if (!MimeTypes.AUDIO_FLAC.equals(mime) || decoders.size() < 2) return decoders;
        String first = decoders.get(0).name.toLowerCase(Locale.ROOT);
        if (!first.startsWith("c2.sec.") && !first.startsWith("omx.sec.")) return decoders;
        for (int i = 1; i < decoders.size(); i++) {
            String name = decoders.get(i).name.toLowerCase(Locale.ROOT);
            if (name.startsWith("c2.android.") || name.startsWith("omx.google.")) {
                List<MediaCodecInfo> preferred = new ArrayList<>(decoders);
                preferred.add(0, preferred.remove(i));
                return preferred;
            }
        }
        return decoders;
    }

    static DefaultRenderersFactory renderers(
            Context context, GainProcessor gain) {
        return renderers(context, gain, null);
    }

    static DefaultRenderersFactory renderers(
            Context context, GainProcessor gain, OutputMonitor output) {
        return withDecoders(new DefaultRenderersFactory(context) {
            @Override
            protected AudioSink buildAudioSink(Context app, boolean floatOutput, boolean playbackParams) {
                DefaultAudioSink.Builder builder = new DefaultAudioSink.Builder(app)
                                                           .setEnableFloatOutput(true)
                                                           .setEnableAudioTrackPlaybackParams(playbackParams)
                                                           .setAudioProcessors(new AudioProcessor[] {gain});
                if (output != null) {
                    builder.setAudioTrackProvider((config, attributes, id, trackContext) -> {
                        android.media.AudioTrack track = DefaultAudioSink.AudioTrackProvider.DEFAULT
                                .getAudioTrack(config, attributes, id, trackContext);
                        if (track.getState() == android.media.AudioTrack.STATE_INITIALIZED) output.attach(track);
                        return track;
                    });
                }
                return gain.levels.observe(new PrecisionAudioSink(new FadingAudioSink(builder.build(), gain), gain));
            }
        });
    }

    // Short samples and held files need the same codec choices without the queue's gain and fades.
    static DefaultRenderersFactory withDecoders(DefaultRenderersFactory factory) {
        return factory.setMediaCodecSelector((mime, secure, tunneling) -> preferPlatformFlac(mime,
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)))
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
    }

    static final class GainProcessor extends BaseAudioProcessor {
        final app.droppedneedle.mobile.NativeLevels levels = new app.droppedneedle.mobile.NativeLevels();
        volatile FilterSettings settings = new FilterSettings(new SoundSettings().getActive(), 1, 0);
        private final FilterBank bank = new FilterBank();
        volatile SoundFrame frame;
        volatile AlbumJoins joins = new AlbumJoins();
        volatile app.otohari.core.FadeProfile fades = new app.otohari.core.FadeProfile();
        private SoundFrame applied;
        private app.otohari.core.ReplayGain renderedMode;
        private StreamSound stream;
        private Loudness tags = new Loudness();

        void bind(androidx.media3.common.Format format) {
            stream = format.customData instanceof StreamSound ? (StreamSound) format.customData : null;
            Map<String, String> values = new HashMap<>();
            if (format.metadata != null) collect(values, format.metadata);
            tags = Loudness.Companion.fromTags(values);
            applied = null;
        }

        // Called only on the render thread. Never allocate or look up metadata per sample.
        FilterSettings currentSettings() {
            SoundFrame next = frame;
            if (next != null && applied != next) {
                FilterSettings candidate = next.resolve(stream, tags);
                // A late server or embedded tag belongs to the next play. EQ edits and sink
                // reconfiguration must not move the level underneath an audible transition.
                if (settings.occurrence == candidate.occurrence && renderedMode == next.getMode()) {
                    candidate = new FilterSettings(candidate.levels, settings.scale, candidate.occurrence);
                }
                settings = candidate;
                renderedMode = next.getMode();
                applied = next;
            }
            return settings;
        }

        @Override protected void onFlush() { bank.reset(); }

        @Override protected AudioFormat onConfigure(AudioFormat input) {
            return input.encoding == C.ENCODING_PCM_16BIT ? input : AudioFormat.NOT_SET;
        }

        @Override public void queueInput(ByteBuffer input) {
            if (!input.hasRemaining()) return;
            if (input.remaining() % 2 != 0) throw new IllegalArgumentException("Incomplete PCM sample.");
            ByteBuffer out = replaceOutputBuffer(input.remaining());
            if (!bank.prepare(currentSettings(), inputAudioFormat.sampleRate, inputAudioFormat.channelCount)) {
                out.put(input);
            } else {
                while (input.remaining() >= 2) {
                    float sample = bank.sample(input.getShort() / 32768.0);
                    out.putShort((short) Math.min(Short.MAX_VALUE, Math.round(sample * 32768)));
                }
            }
            out.flip();
        }
    }
}
