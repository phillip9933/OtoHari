package app.otohari.playback;

import android.media.AudioFormat;
import android.media.AudioTrack;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Keeps Media3 in charge of the audio clock, trimming and Android effect session. Its float path
 * skips custom processors, so apply ReplayGain to high-resolution PCM before handing it over.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PrecisionAudioSink extends ForwardingAudioSink {
    interface FloatSupport {
        boolean supports(int rate, int channels);
    }

    private final PlaybackSound.GainProcessor gain;
    private final FilterBank bank = new FilterBank();
    private final FloatSupport floatSupport;
    private PlaybackParameters parameters = PlaybackParameters.DEFAULT;
    private boolean skipSilence, floatAvailable, floatRejected;
    private Format source;
    private int[] channelMap;
    private int bufferSize, outputEncoding;
    private ByteBuffer pending;
    private int pendingStart;
    private ByteBuffer converted = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN);

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain) {
        this(sink, gain, PrecisionAudioSink::canOpenFloatTrack);
    }

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain, FloatSupport floatSupport) {
        super(sink);
        this.gain = gain;
        this.floatSupport = floatSupport;
    }

    private static int channelMask(int channels) {
        return DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrackChannelConfig(channels);
    }

    private static boolean canOpenFloatTrack(int rate, int channels) {
        int mask = channelMask(channels);
        return rate > 0 && mask != AudioFormat.CHANNEL_INVALID
                && AudioTrack.getMinBufferSize(rate, mask, C.ENCODING_PCM_FLOAT) > 0;
    }

    private boolean standardProcessingNeeded() {
        return skipSilence || !PlaybackParameters.DEFAULT.equals(parameters);
    }

    @Override public int getFormatSupport(Format format) {
        if (MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) && format.pcmEncoding == C.ENCODING_PCM_FLOAT
                && (floatRejected || standardProcessingNeeded()
                        || !floatSupport.supports(format.sampleRate, format.channelCount)))
            return SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
        return super.getFormatSupport(format);
    }

    @Override public void configure(Format format, int specifiedBufferSize, int[] channels)
            throws ConfigurationException {
        gain.bind(format);
        if (!MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) || !Util.isEncodingHighResolutionPcm(format.pcmEncoding)) {
            super.configure(format, specifiedBufferSize, channels);
            source = null;
            forwardProcessingSettings();
            return;
        }
        if (format.channelCount <= 0) throw new ConfigurationException("Invalid PCM channel count.", format);
        source = format;
        channelMap = channels;
        bufferSize = specifiedBufferSize;
        // A speed or silence-skip change can reconfigure the output partway through a track.
        // Keep trimmed streams in the standard pipeline so that never reapplies encoder padding.
        floatAvailable = format.encoderDelay == 0 && format.encoderPadding == 0
                && floatSupport.supports(format.sampleRate, channels == null ? format.channelCount : channels.length);
        configureOutput(desiredEncoding());
    }

    private int desiredEncoding() {
        return floatAvailable && !floatRejected && !standardProcessingNeeded()
                ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
    }

    private void configureOutput(int encoding) throws ConfigurationException {
        Format format = source.buildUpon().setPcmEncoding(encoding).build();
        bank.reset();
        super.configure(format, bufferSize, channelMap);
        outputEncoding = encoding;
        forwardProcessingSettings();
    }

    private void forwardProcessingSettings() {
        if (!parameters.equals(super.getPlaybackParameters())) super.setPlaybackParameters(parameters);
        if (skipSilence != super.getSkipSilenceEnabled()) super.setSkipSilenceEnabled(skipSilence);
    }

    @Override public void setPlaybackParameters(PlaybackParameters value) {
        parameters = value;
        if (source == null || outputEncoding != C.ENCODING_PCM_FLOAT) super.setPlaybackParameters(value);
    }

    @Override public PlaybackParameters getPlaybackParameters() {
        return source == null ? super.getPlaybackParameters() : parameters;
    }

    @Override public void setSkipSilenceEnabled(boolean enabled) {
        skipSilence = enabled;
        if (source == null || outputEncoding != C.ENCODING_PCM_FLOAT) super.setSkipSilenceEnabled(enabled);
    }

    @Override public boolean handleBuffer(ByteBuffer buffer, long timeUs, int units)
            throws InitializationException, WriteException {
        if (source == null) return super.handleBuffer(buffer, timeUs, units);
        if (pending == null) {
            int desired = desiredEncoding();
            if (desired != outputEncoding) changeOutput(desired);
            prepare(buffer);
        } else if (pending != buffer) {
            throw new IllegalStateException("The audio sink is still consuming the previous buffer.");
        }
        boolean consumed;
        try {
            consumed = writeConverted(buffer, timeUs, units);
        } catch (InitializationException | WriteException failure) {
            // A recoverable write can accept part of the PCM before throwing. Match
            // FadingAudioSink's position in whole input frames and release this buffer.
            advanceInput(buffer);
            pending = null;
            throw failure;
        }
        if (consumed) {
            buffer.position(buffer.limit());
            pending = null;
        } else {
            advanceInput(buffer);
        }
        return consumed;
    }

    private void advanceInput(ByteBuffer buffer) {
        int acceptedFrames = converted.position() / Util.getPcmFrameSize(outputEncoding, source.channelCount);
        buffer.position(pendingStart + acceptedFrames * Util.getPcmFrameSize(source.pcmEncoding, source.channelCount));
    }

    private boolean writeConverted(ByteBuffer buffer, long timeUs, int units)
            throws InitializationException, WriteException {
        try {
            return super.handleBuffer(converted, timeUs, units);
        } catch (InitializationException rejected) {
            // Initialization failed before the sink accepted samples. Retry those same samples once.
            if (outputEncoding != C.ENCODING_PCM_FLOAT || converted.position() != 0) throw rejected;
            floatRejected = true;
            try {
                changeOutput(C.ENCODING_PCM_16BIT);
                prepare(buffer);
                return super.handleBuffer(converted, timeUs, units);
            } catch (InitializationException failed) {
                if (failed != rejected) failed.addSuppressed(rejected);
                throw failed;
            }
        }
    }

    private void changeOutput(int encoding) throws InitializationException {
        try {
            configureOutput(encoding);
        } catch (ConfigurationException error) {
            throw new InitializationException(AudioTrack.STATE_UNINITIALIZED, source.sampleRate,
                    channelMask(channelMap == null ? source.channelCount : channelMap.length),
                    encoding, bufferSize, source, false, error);
        }
    }

    private void prepare(ByteBuffer buffer) {
        int encoding = source.pcmEncoding;
        int inputBytes = Util.getPcmFrameSize(encoding, 1);
        if (buffer.remaining() % (source.channelCount * inputBytes) != 0)
            throw new IllegalArgumentException("Incomplete PCM frame.");
        boolean floats = outputEncoding == C.ENCODING_PCM_FLOAT;
        int size = Math.multiplyExact(buffer.remaining() / inputBytes, floats ? 4 : 2);
        if (converted.capacity() < size) converted = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
        converted.clear();
        ByteBuffer samples = buffer.duplicate().order(
                encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
                        ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        // In standard mode the existing 16-bit processor still applies the gain.
        if (floats) bank.prepare(gain.currentSettings(), source.sampleRate, source.channelCount);
        while (samples.hasRemaining()) {
            float sample = readSample(samples, encoding);
            sample = Float.isNaN(sample) ? 0 : Math.max(-1, Math.min(1, sample));
            if (floats) converted.putFloat(bank.sample(sample));
            else converted.putShort((short) Math.min(Short.MAX_VALUE, Math.round(sample * 32768)));
        }
        converted.flip();
        pending = buffer;
        pendingStart = buffer.position();
    }

    private static float readSample(ByteBuffer samples, int encoding) {
        switch (encoding) {
            case C.ENCODING_PCM_FLOAT: return samples.getFloat();
            case C.ENCODING_PCM_24BIT: return ((samples.getShort() & 0xffff) | (samples.get() << 16)) * 0x1p-23f;
            case C.ENCODING_PCM_24BIT_BIG_ENDIAN: return ((samples.get() << 16) | (samples.getShort() & 0xffff)) * 0x1p-23f;
            default: return samples.getInt() * 0x1p-31f;
        }
    }

    @Override public void flush() {
        pending = null;
        bank.reset();
        super.flush();
    }

    @Override public void reset() {
        pending = null;
        source = null;
        bank.reset();
        super.reset();
    }
}
