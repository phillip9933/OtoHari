package app.otohari.playback;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/** Bounded decoder for waveform analysis and short track excerpts. All reads in one transition share a deadline. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class EdgeDecoder {
    static final long MAX_DURATION_US = 3600_000_000L;
    static final long EDGE_PCM_BYTES = 48L * 1024 * 1024;

    interface PcmSink {
        boolean accept(ByteBuffer data, MediaFormat decoded, long timeUs) throws IOException;
    }

    // Waveforms and Smart Fade must decode the same FLAC samples as playback.
    // Leave unrelated codecs on the platform default path.
    private static MediaCodec decoder(String mime) throws IOException {
        if (MimeTypes.AUDIO_FLAC.equals(mime)) {
            try {
                List<MediaCodecInfo> codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false);
                List<MediaCodecInfo> ordered = PlaybackSound.preferPlatformFlac(mime, codecs);
                if (!ordered.isEmpty() && ordered.get(0) != codecs.get(0))
                    return MediaCodec.createByCodecName(ordered.get(0).name);
            } catch (MediaCodecUtil.DecoderQueryException unavailable) {
                throw new IOException("Cannot verify the FLAC analysis decoder.", unavailable);
            }
        }
        return MediaCodec.createDecoderByType(mime);
    }

    private static long framesIn(int size, MediaFormat format) throws IOException {
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        if (rate < 1 || rate > 192000 || channels < 1 || channels > 8)
            throw new IOException("Unsupported decoded audio layout.");
        int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING) ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        return size / (channels * sampleBytes(encoding));
    }

    static boolean readPcm(MediaExtractor source, MediaFormat format, String mime, long endUs, long budget, AnalysisJob job,
                           PcmSink sink) throws IOException {
        return readPcm(source, format, mime, endUs, budget, 4_000_000L, false, job, sink);
    }

    static boolean readWaveformPcm(MediaExtractor source, MediaFormat format, String mime, long endUs,
                                   AnalysisJob job, PcmSink sink) throws IOException {
        return readPcm(source, format, mime, endUs, Long.MAX_VALUE, Long.MAX_VALUE, true, job, sink);
    }

    private static boolean readPcm(MediaExtractor source, MediaFormat format, String mime, long endUs, long budget,
                                   long framesLeft, boolean waveform, AnalysisJob job, PcmSink sink) throws IOException {
        int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        if (rate <= 0 || rate > 192000 || channels < 1 || channels > 8)
            throw new IOException("Audio layout exceeds analysis limits.");
        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) && format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) > 4 * 1024 * 1024)
            throw new IOException("Audio packets exceed analysis limits.");
        if ("audio/raw".equals(mime)) {
            int max = format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 0;
            ByteBuffer buffer = ByteBuffer.allocateDirect(Math.max(65536, Math.min(4 * 1024 * 1024, max)));
            boolean sampled = false;
            while (source.getSampleTime() >= 0 && source.getSampleTime() < endUs) {
                job.check();
                buffer.clear();
                int size = source.readSampleData(buffer, 0);
                if (size < 0) break;
                framesLeft -= framesIn(size, format);
                if (framesLeft < 0 || size > budget) throw new IOException("Audio exceeds analysis limits.");
                budget -= size;
                buffer.position(0).limit(size);
                sampled |= sink.accept(buffer, format, source.getSampleTime());
                source.advance();
            }
            return sampled;
        }
        MediaCodec codec = decoder(mime);
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean sampled = false;
            MediaFormat decoded = null;
            int decodedChannels = 0;
            int decodedRate = 0;
            int decodedStride = 0;
            while (true) {
                job.check();
                boolean progress = false;
                if (waveform) {
                    // Keep the codec's input queue saturated so hardware/software
                    // decoders run at full throughput instead of one packet per turn.
                    while (!inputDone) {
                        int index = codec.dequeueInputBuffer(0);
                        if (index < 0) break;
                        ByteBuffer in = codec.getInputBuffer(index);
                        if (in == null) throw new IOException("Decoder input unavailable.");
                        long timeUs = source.getSampleTime();
                        int size = timeUs >= endUs ? -1 : source.readSampleData(in, 0);
                        inputDone = size < 0;
                        codec.queueInputBuffer(index, 0, Math.max(size, 0), inputDone ? 0 : timeUs,
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        progress = true;
                        if (!inputDone) source.advance();
                    }
                    // Drain every ready output buffer before polling input again.
                    while (true) {
                        int out = codec.dequeueOutputBuffer(info, progress ? 0 : 1000);
                        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            decoded = null;
                            progress = true;
                            continue;
                        }
                        if (out < 0) break;
                        progress = true;
                        ByteBuffer pcm = codec.getOutputBuffer(out);
                        if (pcm != null && info.size > 0) {
                            if (decoded == null) {
                                decoded = codec.getOutputFormat(out);
                                decodedChannels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                                decodedRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                                if (decodedRate < 1 || decodedRate > 192000 || decodedChannels < 1 || decodedChannels > 8)
                                    throw new IOException("Unsupported decoded audio layout.");
                                int enc = decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                        ? decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                                decodedStride = decodedChannels * sampleBytes(enc);
                            }
                            framesLeft -= info.size / decodedStride;
                            if (framesLeft < 0 || info.size > budget || info.size > 4 * 1024 * 1024)
                                throw new IOException("Audio exceeds analysis limits.");
                            budget -= info.size;
                            pcm.position(info.offset).limit(info.offset + info.size);
                            sampled |= sink.accept(pcm, decoded, info.presentationTimeUs);
                        }
                        codec.releaseOutputBuffer(out, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return sampled;
                    }
                } else {
                    if (!inputDone) {
                        int index = codec.dequeueInputBuffer(5000);
                        if (index >= 0) {
                            ByteBuffer in = codec.getInputBuffer(index);
                            if (in == null) throw new IOException("Decoder input unavailable.");
                            long timeUs = source.getSampleTime();
                            int size = timeUs >= endUs ? -1 : source.readSampleData(in, 0);
                            inputDone = size < 0;
                            codec.queueInputBuffer(index, 0, Math.max(size, 0), inputDone ? 0 : timeUs,
                                    inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                            if (!inputDone) source.advance();
                        }
                    }
                    int out = codec.dequeueOutputBuffer(info, 5000);
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) decoded = null;
                    if (out >= 0) {
                        ByteBuffer pcm = codec.getOutputBuffer(out);
                        if (pcm != null && info.size > 0) {
                            decoded = codec.getOutputFormat(out);
                            framesLeft -= framesIn(info.size, decoded);
                            if (framesLeft < 0 || info.size > budget || info.size > 4 * 1024 * 1024)
                                throw new IOException("Audio exceeds analysis limits.");
                            budget -= info.size;
                            pcm.position(info.offset).limit(info.offset + info.size);
                            sampled |= sink.accept(pcm, decoded, info.presentationTimeUs);
                        }
                        codec.releaseOutputBuffer(out, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return sampled;
                    }
                }
            }
        } finally { codec.release(); }
    }

    static int sampleBytes(int encoding) {
        return encoding == AudioFormat.ENCODING_PCM_8BIT ? 1 : encoding == AudioFormat.ENCODING_PCM_16BIT ? 2
                : encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED ? 3 : 4;
    }

    static float sampleValue(ByteBuffer data, int encoding) throws IOException {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return ((data.get() & 255) - 128) / 128f;
            case AudioFormat.ENCODING_PCM_16BIT: return data.getShort() / 32768f;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                return ((data.get() & 255) | ((data.get() & 255) << 8) | (data.get() << 16)) / 8388608f;
            case AudioFormat.ENCODING_PCM_32BIT: return data.getInt() / 2147483648f;
            case AudioFormat.ENCODING_PCM_FLOAT: return data.getFloat();
            default: throw new IOException("Unsupported PCM format.");
        }
    }
}
