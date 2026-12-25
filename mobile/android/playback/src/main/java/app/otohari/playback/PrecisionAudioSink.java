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
    private boolean bitPerfectActive, directRejected, nativeDirectPass;
    private Format source, standardFormat;
    private int[] channelMap;
    private int bufferSize, outputEncoding, standardChannels;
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

    private void evaluateUsbBitPerfect(Format format, int resolvedChannels, int outEncoding) {
        directRejected = false;
        nativeDirectPass = false;
        if (!gain.usbExclusiveMode) {
            bitPerfectActive = false;
            gain.bitPerfectBypass = false;
            gain.usbFallbackReason = null;
            gain.activeSampleRate = format.sampleRate;
            gain.activeBitDepth = bitDepthOf(outEncoding);
            gain.activeEncodingLabel = encodingLabel(outEncoding);
            gain.notifyUsbState();
            return;
        }
        UsbDirectProbe probe = directSupport.probe(format.sampleRate, resolvedChannels, format.pcmEncoding);
        gain.usbDacConnected = probe.usbConnected;
        gain.usbDeviceName = probe.deviceName;
        if (!probe.usbConnected) {
            bitPerfectActive = false;
            gain.bitPerfectBypass = false;
            gain.usbFallbackReason = "No USB DAC connected";
            gain.activeSampleRate = format.sampleRate;
            gain.activeBitDepth = bitDepthOf(outEncoding);
            gain.activeEncodingLabel = encodingLabel(outEncoding);
            gain.notifyUsbState();
            return;
        }
        if (!PlaybackParameters.DEFAULT.equals(parameters) || skipSilence) {
            bitPerfectActive = false;
            gain.bitPerfectBypass = false;
            gain.usbFallbackReason = "Playback speed must be 1.0× for bit-perfect mode";
            gain.activeSampleRate = format.sampleRate;
            gain.activeBitDepth = bitDepthOf(outEncoding);
            gain.activeEncodingLabel = encodingLabel(outEncoding);
            gain.notifyUsbState();
            return;
        }
        if (!probe.supported) {
            bitPerfectActive = false;
            gain.bitPerfectBypass = false;
            gain.usbFallbackReason = probe.fallbackReason;
            gain.activeSampleRate = format.sampleRate;
            gain.activeBitDepth = bitDepthOf(outEncoding);
            gain.activeEncodingLabel = encodingLabel(outEncoding);
            gain.notifyUsbState();
            return;
        }
        bitPerfectActive = true;
        gain.bitPerfectBypass = true;
        gain.usbFallbackReason = null;
        gain.activeSampleRate = format.sampleRate;
        gain.activeBitDepth = bitDepthOf(format.pcmEncoding);
        gain.activeEncodingLabel = encodingLabel(format.pcmEncoding);
        gain.notifyUsbState();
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
        int resolvedChannels = channels == null ? format.channelCount : channels.length;
        if (!MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) || !Util.isEncodingHighResolutionPcm(format.pcmEncoding)) {
            standardFormat = format;
            standardChannels = Math.max(1, resolvedChannels);
            lastUsbExclusive = gain.usbExclusiveMode;
            evaluateUsbBitPerfect(format, standardChannels, format.pcmEncoding);
            super.configure(format, specifiedBufferSize, channels);
            source = null;
            forwardProcessingSettings();
            return;
        }
        standardFormat = null;
        lastUsbExclusive = gain.usbExclusiveMode;
        if (format.channelCount <= 0) throw new ConfigurationException("Invalid PCM channel count.", format);
        source = format;
        channelMap = channels;
        bufferSize = specifiedBufferSize;
        if (frameBuf.length < format.channelCount) frameBuf = new double[format.channelCount];
        // A speed or silence-skip change can reconfigure the output partway through a track.
        // Keep trimmed streams in the standard pipeline so that never reapplies encoder padding.
        floatAvailable = format.encoderDelay == 0 && format.encoderPadding == 0
                && floatSupport.supports(format.sampleRate, resolvedChannels);
        evaluateUsbBitPerfect(format, resolvedChannels, desiredEncoding());
        if (bitPerfectActive && format.encoderDelay == 0 && format.encoderPadding == 0
                && super.getFormatSupport(format) == SINK_FORMAT_SUPPORTED_DIRECTLY) {
            try {
                dsp.reset();
                super.configure(format, bufferSize, channelMap);
                outputEncoding = format.pcmEncoding;
                nativeDirectPass = true;
                forwardProcessingSettings();
                return;
            } catch (ConfigurationException ignored) {
                nativeDirectPass = false;
            }
        }
        try {
            configureOutput(desiredEncoding());
        } catch (ConfigurationException failure) {
            if (!bitPerfectActive) throw failure;
            fallbackFromBitPerfect("USB DAC rejected direct PCM configuration");
            configureOutput(desiredEncoding());
        }
    }

    private void fallbackFromBitPerfect(String reason) {
        directRejected = true;
        bitPerfectActive = false;
        nativeDirectPass = false;
        gain.bitPerfectBypass = false;
        gain.usbFallbackReason = reason;
        gain.notifyUsbState();
    }

    private int desiredEncoding() {
        boolean bypassForBitPerfect = gain.usbExclusiveMode && !directRejected && bitPerfectActive;
        return floatAvailable && !floatRejected && (bypassForBitPerfect || !standardProcessingNeeded())
                ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
    }

    private void configureOutput(int encoding) throws ConfigurationException {
        Format format = source.buildUpon().setPcmEncoding(encoding).build();
        dsp.reset();
        super.configure(format, bufferSize, channelMap);
        outputEncoding = encoding;
        gain.activeSampleRate = source.sampleRate;
        gain.activeBitDepth = bitDepthOf(bitPerfectActive ? source.pcmEncoding : encoding);
        gain.activeEncodingLabel = encodingLabel(bitPerfectActive ? source.pcmEncoding : encoding);
        gain.notifyUsbState();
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
        if (source == null) {
            if (standardFormat != null && lastUsbExclusive != gain.usbExclusiveMode) {
                lastUsbExclusive = gain.usbExclusiveMode;
                evaluateUsbBitPerfect(standardFormat, standardChannels, standardFormat.pcmEncoding);
            }
            return super.handleBuffer(buffer, timeUs, units);
        }
        if (nativeDirectPass) {
            try {
                return super.handleBuffer(buffer, timeUs, units);
            } catch (InitializationException rejected) {
                fallbackFromBitPerfect("USB DAC rejected direct PCM playback");
                changeOutput(desiredEncoding());
                return handleBuffer(buffer, timeUs, units);
            }
        }
        if (pending == null) {
            if (!gain.usbExclusiveMode && bitPerfectActive) {
                bitPerfectActive = false;
                gain.bitPerfectBypass = false;
                gain.usbFallbackReason = null;
                gain.notifyUsbState();
            } else if (gain.usbExclusiveMode && !bitPerfectActive && !directRejected && source != null) {
                int resolvedChannels = channelMap == null ? source.channelCount : channelMap.length;
                evaluateUsbBitPerfect(source, resolvedChannels, outputEncoding);
            }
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
            if (bitPerfectActive) fallbackFromBitPerfect("USB DAC rejected float PCM handoff");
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
        boolean bypass = bitPerfectActive || gain.bitPerfectBypass;
        boolean runDsp = floats && dsp.prepare(gain.currentSettings(), source.sampleRate, channels, bypass);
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
        pending = null;
        dsp.reset();
        super.flush();
    }

    @Override public void reset() {
        pending = null;
        source = null;
        standardFormat = null;
        dsp.reset();
        super.reset();
    }
}
