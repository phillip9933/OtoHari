package app.otohari.playback;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioMixerAttributes;
import android.media.AudioTrack;
import android.os.Build;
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
 * skips custom processors, so apply DSP to high-resolution PCM before handing it over, or pass
 * untouched samples when USB DAC bit-perfect mode is active.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PrecisionAudioSink extends ForwardingAudioSink {
    interface FloatSupport {
        boolean supports(int rate, int channels);
    }

    static final class UsbDirectProbe {
        final boolean supported;
        final boolean usbConnected;
        final String deviceName;
        final String fallbackReason;

        UsbDirectProbe(boolean supported, boolean usbConnected, String deviceName, String fallbackReason) {
            this.supported = supported;
            this.usbConnected = usbConnected;
            this.deviceName = deviceName;
            this.fallbackReason = fallbackReason;
        }
    }

    interface DirectSupport {
        UsbDirectProbe probe(int rate, int channels, int pcmEncoding);
    }

    private final PlaybackSound.GainProcessor gain;
    private final PlaybackSound.DspChain dsp = new PlaybackSound.DspChain();
    private double[] frameBuf = new double[2];
    private final FloatSupport floatSupport;
    private final DirectSupport directSupport;
    private PlaybackParameters parameters = PlaybackParameters.DEFAULT;
    private boolean skipSilence, floatAvailable, floatRejected;
    private boolean nativeDirectPass, directPending, lastNeedsProcessing, lastTrackFades;
    private long lastUsbRoute;
    private UsbDirectProbe usbProbe;
    private String usbFallback;
    private Format source, standardFormat;
    private int[] channelMap;
    private int bufferSize, outputEncoding;
    private boolean lastUsbExclusive;
    private ByteBuffer pending;
    private int pendingStart;
    private ByteBuffer converted = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN);

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain) {
        this(sink, gain, PrecisionAudioSink::canOpenFloatTrack, (r, c, e) -> new UsbDirectProbe(false, false, null, null));
    }

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain, Context context) {
        this(sink, gain, PrecisionAudioSink::canOpenFloatTrack, androidDirectSupport(context));
    }

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain, FloatSupport floatSupport) {
        this(sink, gain, floatSupport, (r, c, e) -> new UsbDirectProbe(false, false, null, null));
    }

    PrecisionAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain,
                       FloatSupport floatSupport, DirectSupport directSupport) {
        super(sink);
        this.gain = gain;
        this.floatSupport = floatSupport;
        this.directSupport = directSupport;
    }

    private static DirectSupport androidDirectSupport(Context context) {
        if (context == null) return (r, c, e) -> new UsbDirectProbe(false, false, null, null);
        final Context app = context.getApplicationContext();
        return (rate, channels, pcmEncoding) -> probeAndroidUsb(app, rate, channels, pcmEncoding);
    }

    static UsbDirectProbe probeAndroidUsb(Context context, int rate, int channels, int pcmEncoding) {
        AudioManager manager = context.getSystemService(AudioManager.class);
        if (manager == null) return new UsbDirectProbe(false, false, null, "AudioManager unavailable");
        AudioDeviceInfo usb = findUsbDevice(manager);
        if (usb == null) return new UsbDirectProbe(false, false, null, "No USB DAC connected");
        CharSequence rawName = usb.getProductName();
        String name = rawName != null && !rawName.toString().trim().isEmpty()
                ? rawName.toString().trim() : "USB Audio DAC";
        if (Build.VERSION.SDK_INT < 33) {
            return new UsbDirectProbe(false, true, name, "Direct USB PCM handoff requires Android 13 or newer");
        }
        int androidEncoding = toAndroidEncoding(pcmEncoding);
        int mask = channelMask(channels);
        if (rate <= 0 || androidEncoding == AudioFormat.ENCODING_INVALID || mask == AudioFormat.CHANNEL_INVALID) {
            return new UsbDirectProbe(false, true, name, "Unsupported PCM format for direct USB handoff");
        }
        try {
            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .setEncoding(androidEncoding)
                    .build();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            int direct = AudioManager.getDirectPlaybackSupport(format, attrs);
            boolean mixerBitPerfect = false;
            if (Build.VERSION.SDK_INT >= 34) {
                mixerBitPerfect = trySetBitPerfectMixer(manager, attrs, usb, rate, androidEncoding);
            }
            if (direct != AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED || mixerBitPerfect) {
                return new UsbDirectProbe(true, true, name, null);
            }
            return new UsbDirectProbe(false, true, name,
                    "Device/DAC does not support direct PCM for " + encodingLabel(pcmEncoding));
        } catch (Throwable error) {
            return new UsbDirectProbe(false, true, name, "Direct USB mode unavailable on this device");
        }
    }

    @androidx.annotation.RequiresApi(34)
    private static boolean trySetBitPerfectMixer(AudioManager manager, AudioAttributes attrs,
                                                 AudioDeviceInfo usb, int rate, int encoding) {
        try {
            for (AudioMixerAttributes candidate : manager.getSupportedMixerAttributes(usb)) {
                if (candidate.getMixerBehavior() != AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT) continue;
                AudioFormat mf = candidate.getFormat();
                if ((mf.getSampleRate() == 0 || mf.getSampleRate() == rate)
                        && (mf.getEncoding() == 0 || mf.getEncoding() == encoding)) {
                    if (manager.setPreferredMixerAttributes(attrs, usb, candidate)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static AudioDeviceInfo findUsbDevice(AudioManager manager) {
        if (manager == null) return null;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if (type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return device;
            }
        }
        return null;
    }

    private static int toAndroidEncoding(int pcmEncoding) {
        switch (pcmEncoding) {
            case C.ENCODING_PCM_16BIT: return AudioFormat.ENCODING_PCM_16BIT;
            case C.ENCODING_PCM_24BIT:
            case C.ENCODING_PCM_24BIT_BIG_ENDIAN: return AudioFormat.ENCODING_PCM_24BIT_PACKED;
            case C.ENCODING_PCM_32BIT:
            case C.ENCODING_PCM_32BIT_BIG_ENDIAN: return AudioFormat.ENCODING_PCM_32BIT;
            case C.ENCODING_PCM_FLOAT: return AudioFormat.ENCODING_PCM_FLOAT;
            default: return AudioFormat.ENCODING_INVALID;
        }
    }

    static int bitDepthOf(int pcmEncoding) {
        switch (pcmEncoding) {
            case C.ENCODING_PCM_16BIT:
            case C.ENCODING_PCM_16BIT_BIG_ENDIAN: return 16;
            case C.ENCODING_PCM_24BIT:
            case C.ENCODING_PCM_24BIT_BIG_ENDIAN: return 24;
            case C.ENCODING_PCM_32BIT:
            case C.ENCODING_PCM_32BIT_BIG_ENDIAN:
            case C.ENCODING_PCM_FLOAT: return 32;
            default: return 0;
        }
    }

    static String encodingLabel(int pcmEncoding) {
        switch (pcmEncoding) {
            case C.ENCODING_PCM_16BIT:
            case C.ENCODING_PCM_16BIT_BIG_ENDIAN: return "16-bit PCM";
            case C.ENCODING_PCM_24BIT:
            case C.ENCODING_PCM_24BIT_BIG_ENDIAN: return "24-bit PCM";
            case C.ENCODING_PCM_32BIT:
            case C.ENCODING_PCM_32BIT_BIG_ENDIAN: return "32-bit PCM";
            case C.ENCODING_PCM_FLOAT: return "32-bit float PCM";
            default: return "PCM";
        }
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
        return skipSilence || gain.currentSettings().skipSilence || !PlaybackParameters.DEFAULT.equals(parameters);
    }

    private boolean canUseDirect(Format format) {
        lastUsbExclusive = gain.usbExclusiveMode;
        lastUsbRoute = gain.usbRouteRevision;
        lastNeedsProcessing = standardProcessingNeeded();
        usbProbe = null;
        usbFallback = null;
        if (!lastUsbExclusive) return false;
        lastTrackFades = gain.hasTrackFades();
        int channels = channelMap == null ? format.channelCount : channelMap.length;
        usbProbe = directSupport.probe(format.sampleRate, channels, format.pcmEncoding);
        if (!usbProbe.usbConnected) usbFallback = "No USB DAC connected";
        else if (!usbProbe.supported) usbFallback = usbProbe.fallbackReason != null
                ? usbProbe.fallbackReason : "Direct PCM unavailable";
        else if (lastTrackFades) usbFallback = "Track fades require standard PCM processing";
        else if (lastNeedsProcessing) usbFallback = "Direct PCM requires normal speed and silence skipping off";
        else if (format.encoderDelay != 0 || format.encoderPadding != 0)
            usbFallback = "Encoder trimming requires standard PCM processing";
        else if (channelMap != null || !MimeTypes.AUDIO_RAW.equals(format.sampleMimeType)
                || super.getFormatSupport(format) != SINK_FORMAT_SUPPORTED_DIRECTLY)
            usbFallback = "Audio output requires PCM conversion";
        return usbFallback == null;
    }

    private void publishOutput(Format format, boolean direct) {
        gain.publishUsbOutput(new UsbDacState(
                usbProbe != null && usbProbe.usbConnected, usbProbe == null ? null : usbProbe.deviceName,
                lastUsbExclusive, direct, usbFallback, format.sampleRate,
                bitDepthOf(format.pcmEncoding), encodingLabel(format.pcmEncoding)));
    }

    private void clearOutput() {
        nativeDirectPass = directPending = false;
        gain.publishUsbOutput(new UsbDacState());
    }

    @Override public int getFormatSupport(Format format) {
        if (MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) && format.pcmEncoding == C.ENCODING_PCM_FLOAT
                && (floatRejected || (standardProcessingNeeded() && !gain.usbExclusiveMode)
                        || !floatSupport.supports(format.sampleRate, format.channelCount)))
            return SINK_FORMAT_SUPPORTED_WITH_TRANSCODING;
        return super.getFormatSupport(format);
    }

    @Override public void configure(Format format, int specifiedBufferSize, int[] channels)
            throws ConfigurationException {
        gain.bind(format);
        channelMap = channels;
        bufferSize = specifiedBufferSize;
        nativeDirectPass = directPending = false;
        try {
            if (!MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) || !Util.isEncodingHighResolutionPcm(format.pcmEncoding)) {
                source = null;
                standardFormat = format;
                boolean direct = canUseDirect(format);
                super.configure(format, bufferSize, channels);
                forwardProcessingSettings();
                publishOutput(format, direct);
                return;
            }
            standardFormat = null;
            if (format.channelCount <= 0) throw new ConfigurationException("Invalid PCM channel count.", format);
            source = format;
            if (frameBuf.length < format.channelCount) frameBuf = new double[format.channelCount];
            // Keep padded streams in the same processing pipeline throughout the track.
            floatAvailable = format.encoderDelay == 0 && format.encoderPadding == 0
                    && floatSupport.supports(format.sampleRate, channels == null ? format.channelCount : channels.length);
            configurePrecisionOutput();
        } catch (ConfigurationException | RuntimeException failure) {
            clearOutput();
            throw failure;
        }
    }

    private void configurePrecisionOutput() throws ConfigurationException {
        nativeDirectPass = false;
        if (canUseDirect(source)) {
            try {
                dsp.reset();
                super.configure(source, bufferSize, channelMap);
                outputEncoding = source.pcmEncoding;
                forwardProcessingSettings();
                nativeDirectPass = true;
                publishOutput(source, true);
                return;
            } catch (ConfigurationException rejected) {
                usbFallback = "USB DAC rejected direct PCM configuration";
            }
        }
        configureOutput(desiredEncoding());
    }

    private int desiredEncoding() {
        return floatAvailable && !floatRejected && !standardProcessingNeeded()
                ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
    }

    private void configureOutput(int encoding) throws ConfigurationException {
        Format format = source.buildUpon().setPcmEncoding(encoding).build();
        dsp.reset();
        super.configure(format, bufferSize, channelMap);
        outputEncoding = encoding;
        forwardProcessingSettings();
        publishOutput(format, false);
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
        // Never reconfigure a partially consumed buffer. Probe once per route or
        // processing change, not on every buffer when the DAC rejects a format.
        if (pending == null && !directPending && (lastUsbExclusive != gain.usbExclusiveMode
                || (gain.usbExclusiveMode && (lastUsbRoute != gain.usbRouteRevision
                        || lastNeedsProcessing != standardProcessingNeeded() || lastTrackFades != gain.hasTrackFades())))) {
            if (source != null) {
                try {
                    configurePrecisionOutput();
                } catch (ConfigurationException failure) {
                    clearOutput();
                    throw initializationFailure(desiredEncoding(), failure);
                }
            } else if (standardFormat != null) {
                publishOutput(standardFormat, canUseDirect(standardFormat));
            }
        }
        if (source == null || nativeDirectPass) {
            try {
                directPending = !super.handleBuffer(buffer, timeUs, units);
                return !directPending;
            } catch (InitializationException rejected) {
                boolean retry = nativeDirectPass && !directPending;
                clearOutput();
                if (!retry) throw rejected;
                usbFallback = "USB DAC rejected direct PCM playback";
                if (source.pcmEncoding == C.ENCODING_PCM_FLOAT) floatRejected = true;
                changeOutput(desiredEncoding());
            } catch (WriteException failure) {
                clearOutput();
                throw failure;
            }
        }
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
            clearOutput();
            throw initializationFailure(encoding, error);
        }
    }

    private InitializationException initializationFailure(int encoding, ConfigurationException error) {
        return new InitializationException(AudioTrack.STATE_UNINITIALIZED, source.sampleRate,
                channelMask(channelMap == null ? source.channelCount : channelMap.length),
                encoding, bufferSize, source, false, error);
    }

    private void prepare(ByteBuffer buffer) {
        int encoding = source.pcmEncoding;
        int channels = source.channelCount;
        int inputBytes = Util.getPcmFrameSize(encoding, 1);
        if (buffer.remaining() % (channels * inputBytes) != 0)
            throw new IllegalArgumentException("Incomplete PCM frame.");
        boolean floats = outputEncoding == C.ENCODING_PCM_FLOAT;
        int size = Math.multiplyExact(buffer.remaining() / inputBytes, floats ? 4 : 2);
        if (converted.capacity() < size) converted = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
        converted.clear();
        ByteBuffer samples = buffer.duplicate().order(
                encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
                        ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        // In standard mode the existing 16-bit processor applies the DSP chain.
        boolean runDsp = floats && dsp.prepare(gain.currentSettings(), source.sampleRate, channels, false);
        if (frameBuf.length < channels) frameBuf = new double[channels];
        int frameBytes = channels * inputBytes;
        while (samples.remaining() >= frameBytes) {
            for (int c = 0; c < channels; c++) {
                float sample = readSample(samples, encoding);
                sample = Float.isNaN(sample) ? 0f : Math.max(-1f, Math.min(1f, sample));
                frameBuf[c] = sample;
            }
            if (runDsp) {
                dsp.processFrame(frameBuf);
            }
            for (int c = 0; c < channels; c++) {
                if (floats) converted.putFloat((float) frameBuf[c]);
                else converted.putShort((short) Math.min(Short.MAX_VALUE, Math.round(frameBuf[c] * 32768.0)));
            }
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
        directPending = false;
        pending = null;
        dsp.reset();
        super.flush();
    }

    @Override public void reset() {
        clearOutput();
        pending = null;
        source = null;
        standardFormat = null;
        dsp.reset();
        super.reset();
    }
}
