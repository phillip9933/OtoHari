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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import app.otohari.core.CrossfeedMode;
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
                return gain.levels.observe(new PrecisionAudioSink(new FadingAudioSink(builder.build(), gain), gain, app));
            }
        });
    }

    // Short samples and held files need the same codec choices without the queue's gain and fades.
    static DefaultRenderersFactory withDecoders(DefaultRenderersFactory factory) {
        return factory.setMediaCodecSelector((mime, secure, tunneling) -> preferPlatformFlac(mime,
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)))
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
    }

    /**
     * Render-thread DSP chain shared between 16-bit AudioProcessor and float PrecisionAudioSink:
     * 10-band EQ + ReplayGain/Preamp -> Headphone Crossfeed -> Mono Downmix -> L/R Balance ->
     * Soft-Knee Limiter (when preventClipping is on) -> In-processor Silence Skipping.
     */
    static final class DspChain {
        private static final double LIMITER_THRESHOLD = 0.8912509381337456; // -1.0 dBFS
        private static final double LIMITER_HEADROOM = 1.0 - LIMITER_THRESHOLD;

        private final FilterBank bank = new FilterBank();
        private FilterSettings settings;
        private FilterSettings bankSettings;
        private int channels, rate;
        private long occurrence;

        // Post-bank positive gain ramp when preventClipping soft-limiter is active
        private double postScale = 1.0, targetPostScale = 1.0, postStep = 0.0;
        private int postRemaining = 0;

        // First-order IIR + ITD delay crossfeed state
        private CrossfeedMode crossfeedMode = CrossfeedMode.Off;
        private double cfDecay = 0.0, cfNorm = 1.0, cfCrossGain = 0.0;
        private double lpL = 0.0, lpR = 0.0;
        private double[] delayL = new double[0], delayR = new double[0];
        private int delayPos = 0;

        // Silence skipper state
        private boolean skipSilence = false;
        private double silenceAmpThreshold = 0.0;
        private int minSilentFrames = 0, rampFrames = 1;
        private int silentCount = 0, fadeInRemaining = 0;
        private boolean skippingSilence = false;
        private long skippedFrames = 0L;

        private boolean active = false;

        void reset() {
            bank.reset();
            settings = null;
            bankSettings = null;
            postScale = targetPostScale = 1.0;
            postStep = 0.0;
            postRemaining = 0;
            resetCrossfeed();
            resetSilence();
        }

        private void resetCrossfeed() {
            lpL = lpR = 0.0;
            Arrays.fill(delayL, 0.0);
            Arrays.fill(delayR, 0.0);
            delayPos = 0;
        }

        private void resetSilence() {
            silentCount = 0;
            fadeInRemaining = 0;
            skippingSilence = false;
        }

        long getSkippedFrames() {
            return skippedFrames;
        }

        boolean prepare(FilterSettings value, int sampleRate, int channelCount, boolean bypass) {
            if (bypass || sampleRate <= 0 || channelCount <= 0) {
                active = false;
                return false;
            }
            boolean formatChanged = settings == null || occurrence != value.occurrence
                    || rate != sampleRate || channels != channelCount;
            if (formatChanged || settings != value) {
                rate = sampleRate;
                channels = channelCount;
                occurrence = value.occurrence;

                double bankScale = (value.preventClipping && value.scale > 1.0) ? 1.0 : value.scale;
                double nextPostScale = (value.preventClipping && value.scale > 1.0) ? value.scale : 1.0;
                if (formatChanged) {
                    postScale = targetPostScale = nextPostScale;
                    postRemaining = 0;
                } else if (nextPostScale != targetPostScale) {
                    targetPostScale = nextPostScale;
                    postRemaining = Math.max(1, rate / 10);
                    postStep = (targetPostScale - postScale) / postRemaining;
                }
                if (bankSettings == null || bankSettings.occurrence != value.occurrence
                        || !java.util.Objects.equals(bankSettings.parametric, value.parametric)
                        || bankSettings.scale != bankScale || !bankSettings.levels.equals(value.levels)) {
                    bankSettings = value.withScale(bankScale);
                }

                CrossfeedMode targetCf = (channels == 2 && !value.monoDownmix) ? value.crossfeed : CrossfeedMode.Off;
                if (formatChanged || crossfeedMode != targetCf) {
                    crossfeedMode = targetCf;
                    if (targetCf != CrossfeedMode.Off) {
                        cfDecay = Math.exp(-2.0 * Math.PI * targetCf.getCutoffHz() / rate);
                        double k = Math.pow(10.0, targetCf.getFeedDb() / 20.0);
                        cfNorm = 1.0 / (1.0 + k);
                        cfCrossGain = k * cfNorm;
                        int delayLen = Math.max(1, (int) Math.round(targetCf.getDelayUs() * 1e-6 * rate));
                        if (delayL.length != delayLen) {
                            delayL = new double[delayLen];
                            delayR = new double[delayLen];
                        }
                    }
                    resetCrossfeed();
                }

                boolean nextSkip = value.skipSilence;
                double nextThresh = Math.pow(10.0, value.silenceThresholdDb / 20.0);
                int nextMinFrames = Math.max(1, (int) Math.round(rate * (value.silenceMinMs / 1000.0)));
                int nextRamp = Math.max(1, Math.min(nextMinFrames / 2, (int) Math.round(rate * 0.010)));
                if (formatChanged || skipSilence != nextSkip) {
                    resetSilence();
                }
                skipSilence = nextSkip;
                silenceAmpThreshold = nextThresh;
                minSilentFrames = nextMinFrames;
                rampFrames = nextRamp;

                settings = value;
            }

            boolean bankActive = bank.prepare(bankSettings, rate, channels);
            boolean gainActive = postScale != 1.0 || postRemaining > 0;
            boolean cfActive = crossfeedMode != CrossfeedMode.Off;
            boolean balanceActive = channels >= 2 && Math.abs(settings.balance) > 1e-4f;
            active = bankActive || gainActive || cfActive || settings.monoDownmix || balanceActive || skipSilence;
            return active;
        }

        /**
         * Processes one frame in-place in [frame] (length >= channels).
         * Returns true if the frame should be emitted, false if dropped by silence skipping.
         */
        boolean processFrame(double[] frame) {
            if (!active) return true;
            for (int c = 0; c < channels; c++) {
                double s = frame[c];
                if (!Double.isFinite(s)) s = 0.0;
                s = bank.sample(s);
                if (postScale != 1.0) s *= postScale;
                frame[c] = s;
            }
            if (postRemaining > 0) {
                postScale = --postRemaining == 0 ? targetPostScale : postScale + postStep;
            }

            if (channels == 2 && crossfeedMode != CrossfeedMode.Off) {
                double l = frame[0];
                double r = frame[1];
                double oneMinusDecay = 1.0 - cfDecay;
                lpL = oneMinusDecay * l + cfDecay * lpL;
                lpR = oneMinusDecay * r + cfDecay * lpR;
                double delayedL = delayL[delayPos];
                double delayedR = delayR[delayPos];
                delayL[delayPos] = lpL;
                delayR[delayPos] = lpR;
                delayPos = (delayPos + 1) % delayL.length;
                frame[0] = cfNorm * lpL + cfCrossGain * delayedR + (l - lpL);
                frame[1] = cfNorm * lpR + cfCrossGain * delayedL + (r - lpR);
            }

            if (settings.monoDownmix && channels >= 2) {
                double sum = 0.0;
                for (int c = 0; c < channels; c++) sum += frame[c];
                double mono = sum / channels;
                for (int c = 0; c < channels; c++) frame[c] = mono;
            }

            if (channels >= 2 && Math.abs(settings.balance) > 1e-4f) {
                double bal = settings.balance;
                if (bal > 0.0) frame[0] *= (1.0 - bal);
                else frame[1] *= (1.0 + bal);
            }

            for (int c = 0; c < channels; c++) {
                frame[c] = settings.preventClipping ? softLimit(frame[c]) : hardClamp(frame[c]);
            }

            if (skipSilence) {
                double peak = 0.0;
                for (int c = 0; c < channels; c++) {
                    double a = Math.abs(frame[c]);
                    if (a > peak) peak = a;
                }
                if (peak < silenceAmpThreshold) {
                    silentCount++;
                    int fadeStart = minSilentFrames - rampFrames;
                    if (silentCount <= fadeStart) {
                        if (fadeInRemaining > 0) applyFadeIn(frame);
                        return true;
                    } else if (silentCount <= minSilentFrames) {
                        int pos = silentCount - fadeStart; // 1..rampFrames
                        double u = (double) pos / rampFrames;
                        double fadeOut = 0.5 * (1.0 + Math.cos(Math.PI * u));
                        for (int c = 0; c < channels; c++) frame[c] *= fadeOut;
                        fadeInRemaining = 0;
                        return true;
                    } else {
                        skippingSilence = true;
                        skippedFrames++;
                        return false;
                    }
                } else {
                    if (skippingSilence) {
                        skippingSilence = false;
                        fadeInRemaining = rampFrames;
                    } else if (silentCount > minSilentFrames - rampFrames) {
                        int partial = silentCount - (minSilentFrames - rampFrames);
                        if (partial > fadeInRemaining) fadeInRemaining = partial;
                    }
                    silentCount = 0;
                    if (fadeInRemaining > 0) applyFadeIn(frame);
                }
            }
            return true;
        }

        private void applyFadeIn(double[] frame) {
            double u = (double) (rampFrames - fadeInRemaining + 1) / rampFrames;
            double gain = 0.5 * (1.0 - Math.cos(Math.PI * u));
            for (int c = 0; c < channels; c++) frame[c] *= gain;
            fadeInRemaining--;
        }

        static double softLimit(double x) {
            if (!Double.isFinite(x)) return 0.0;
            double ax = Math.abs(x);
            if (ax <= LIMITER_THRESHOLD) return x;
            double excess = (ax - LIMITER_THRESHOLD) / LIMITER_HEADROOM;
            double limited = LIMITER_THRESHOLD + LIMITER_HEADROOM * (excess / (1.0 + excess));
            return x < 0.0 ? -limited : limited;
        }

        private static double hardClamp(double x) {
            if (!Double.isFinite(x)) return 0.0;
            return Math.max(-1.0, Math.min(1.0, x));
        }
    }

    static final class GainProcessor extends BaseAudioProcessor {
        final app.droppedneedle.mobile.NativeLevels levels = new app.droppedneedle.mobile.NativeLevels();
        volatile FilterSettings settings = new FilterSettings(new SoundSettings().getActive(), 1, 0);
        private final DspChain dsp = new DspChain();
        private double[] frameBuf = new double[2];
        volatile SoundFrame frame;
        volatile AlbumJoins joins = new AlbumJoins();
        volatile app.otohari.core.FadeProfile fades = new app.otohari.core.FadeProfile();

        // The application supplies preferences and route changes. Only the renderer
        // publishes the accepted sink format. StateFlow conflates updates across loopers.
        volatile boolean usbExclusiveMode;
        volatile long usbRouteRevision;
        final kotlinx.coroutines.flow.MutableStateFlow<UsbDacState> usbOutput =
                kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow(new UsbDacState());
        boolean bitPerfectBypass;

        private SoundFrame applied;
        private app.otohari.core.ReplayGain renderedMode;
        private float renderedRgPreamp;
        private float renderedUntaggedPreamp;
        private boolean renderedPreventClipping;
        private StreamSound stream;
        private Loudness tags = new Loudness();

        void bind(androidx.media3.common.Format format) {
            stream = format.customData instanceof StreamSound ? (StreamSound) format.customData : null;
            Map<String, String> values = new HashMap<>();
            if (format.metadata != null) collect(values, format.metadata);
            tags = Loudness.Companion.fromTags(values);
            applied = null;
        }

        // Manual track fades sit outside the DSP bypass. A user-selected fade
        // needs the normal PCM path, even if the DAC supports the source format.
        boolean hasTrackFades() {
            if (stream == null) return false;
            app.otohari.core.TrackFades pair = fades.resolve(stream.getTrack().getId());
            AlbumJoins boundaries = joins;
            return (pair.getInput() > 0 && !boundaries.keepIntro(stream.getEntry()))
                    || (pair.getOutput() > 0 && stream.getDurationUs() > 0 && !boundaries.keepTail(stream.getEntry()));
        }

        void publishUsbOutput(UsbDacState state) {
            bitPerfectBypass = state.getBitPerfectActive();
            usbOutput.setValue(state);
        }

        long skippedFramesCount() {
            return dsp.getSkippedFrames();
        }

        // Called only on the render thread. Never allocate or look up metadata per sample.
        FilterSettings currentSettings() {
            SoundFrame next = frame;
            if (next != null && applied != next) {
                FilterSettings candidate = next.resolve(stream, tags);
                // A late server or embedded tag belongs to the next play. EQ edits and sink
                // reconfiguration must not move the level underneath an audible transition,
                // unless the listener explicitly changed ReplayGain mode or preamp/clipping settings.
                if (settings.occurrence == candidate.occurrence
                        && renderedMode == next.getMode()
                        && renderedRgPreamp == next.getReplayGainPreampDb()
                        && renderedUntaggedPreamp == next.getUntaggedPreampDb()
                        && renderedPreventClipping == next.getPreventClipping()) {
                    candidate = candidate.withScale(settings.scale);
                }
                settings = candidate;
                renderedMode = next.getMode();
                renderedRgPreamp = next.getReplayGainPreampDb();
                renderedUntaggedPreamp = next.getUntaggedPreampDb();
                renderedPreventClipping = next.getPreventClipping();
                applied = next;
            }
            return settings;
        }

        @Override protected void onFlush() { dsp.reset(); }

        @Override protected AudioFormat onConfigure(AudioFormat input) {
            if (input.encoding != C.ENCODING_PCM_16BIT) return AudioFormat.NOT_SET;
            if (frameBuf.length < input.channelCount) frameBuf = new double[input.channelCount];
            return input;
        }

        @Override public void queueInput(ByteBuffer input) {
            if (!input.hasRemaining()) return;
            if (input.remaining() % 2 != 0) throw new IllegalArgumentException("Incomplete PCM sample.");
            int channels = inputAudioFormat.channelCount;
            int frameBytes = channels * 2;
            if (channels <= 0 || input.remaining() % frameBytes != 0) {
                throw new IllegalArgumentException("Incomplete PCM frame.");
            }
            if (frameBuf.length < channels) frameBuf = new double[channels];
            ByteBuffer out = replaceOutputBuffer(input.remaining());
            if (!dsp.prepare(currentSettings(), inputAudioFormat.sampleRate, channels, bitPerfectBypass)) {
                out.put(input);
            } else {
                while (input.remaining() >= frameBytes) {
                    for (int c = 0; c < channels; c++) {
                        frameBuf[c] = input.getShort() / 32768.0;
                    }
                    if (dsp.processFrame(frameBuf)) {
                        for (int c = 0; c < channels; c++) {
                            long quantized = Math.round(frameBuf[c] * 32768.0);
                            short s = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, quantized));
                            out.putShort(s);
                        }
                    }
                }
            }
            out.flip();
        }
    }
}
