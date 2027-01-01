package app.otohari.playback;

import android.media.AudioFormat;
import androidx.media3.decoder.ffmpeg.AlacEdgeReader;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import okhttp3.Request;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Response;

/** Measure only the two edges. Retain the outgoing PCM so playback never opens an extra full track. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SmartFadeAudio {
    static Edge online(Request request, long duration, boolean tail,
                       int limitMs, OkHttpClient http, AnalysisJob job) throws IOException {
        Uri selected = Uri.parse(request.url().toString());
        if (ConversionSource.requested(selected) && duration > 0) {
            if (duration > EdgeDecoder.MAX_DURATION_US / 1000) throw new IOException("Track exceeds fade analysis limits.");
            int window = window(duration, limitMs);
            long start = tail ? duration - window : 0;
            Uri excerpt = start > 0 ? ConversionSource.streamAt(selected, start) : selected;
            try (Response response = job.open(http, request.newBuilder().url(excerpt.toString()).build(), null)) {
                if (response.isSuccessful() && response.body() != null && ConversionSource.converted(response.headers().toMultimap())) {
                    // Live conversions don't support byte seeks. Ask DN for its normal time seek and
                    // consume at most a few seconds with headroom for VBR/FLAC and container headers.
                    String format = selected.getQueryParameter("format");
                    int kbps = "flac".equals(format) ? 4096 : 320;
                    try {
                        String bitrate = selected.getQueryParameter("max_bitrate");
                        if (bitrate != null) kbps = Math.max(64, Math.min(320, Integer.parseInt(bitrate)));
                    } catch (NumberFormatException ignored) { }
                    int effectiveKbps = "flac".equals(format) ? Math.max(kbps, 3500) : Math.max(kbps * 2, 384);
                    int budget = Math.min(16 * 1024 * 1024, (window + 4000) * effectiveKbps / 8 + 256 * 1024);
                    ByteArrayOutputStream excerptStream = new ByteArrayOutputStream(Math.min(budget, 262144));
                    byte[] chunk = new byte[32768];
                    int length = 0;
                    InputStream body = response.body().byteStream();
                    while (length < budget) {
                        job.check();
                        int count = body.read(chunk, 0, Math.min(chunk.length, budget - length));
                        if (count < 0) break;
                        excerptStream.write(chunk, 0, count);
                        length += count;
                    }
                    byte[] excerptBytes = excerptStream.toByteArray();
                    return decode(new Bytes(excerptBytes, excerptBytes.length), duration, tail, true, limitMs, job);
                }
                // The server can pass a matching original through a requested conversion.
                if (response.code() == 409) selected = ConversionSource.original(selected);
                else if (!response.isSuccessful()) throw new IOException("Audio excerpt is unavailable (HTTP " + response.code() + ").");
            }
        }
        try (Ranges ranges = new Ranges(request.newBuilder().url(selected.toString()).build(), http, job)) {
            return decode(ranges, duration, tail, false, limitMs, job);
        }
    }

    static Edge local(File file, long duration, boolean tail, int limitMs, AnalysisJob job) throws IOException {
        MediaExtractor source = new MediaExtractor();
        try {
            source.setDataSource(file.getAbsolutePath());
            return decode(source, duration, tail, false, limitMs, job);
        } catch (IOException | IllegalArgumentException unsupported) {
            try (InputStream raw = new java.io.FileInputStream(file)) {
                byte[] header = new byte[8];
                if (raw.read(header) != header.length || !isMp4(header)) throw unsupported;
            }
            return alac(file, null, duration, tail, limitMs, job);
        } finally { source.release(); }
    }

    static Edge decode(MediaDataSource data, long duration, boolean tail, boolean excerpt,
                               int limitMs, AnalysisJob job) throws IOException {
        MediaExtractor source = new MediaExtractor();
        try {
            source.setDataSource(data);
            return decode(source, duration, tail, excerpt, limitMs, job);
        } catch (IOException | IllegalArgumentException unsupported) {
            byte[] header = new byte[8];
            if (excerpt || data.readAt(0, header, 0, 8) != 8 || !isMp4(header)) throw unsupported;
            return alac(null, data, duration, tail, limitMs, job);
        } finally { source.release(); }
    }

    private static boolean isMp4(byte[] header) {
        return header[4] == 'f' && header[5] == 't' && header[6] == 'y' && header[7] == 'p';
    }

    static Edge alac(File file, MediaDataSource data, long duration, boolean tail, int limitMs,
                     AnalysisJob job) throws IOException {
        job.check();
        AlacEdgeReader reader = new AlacEdgeReader();
        try {
            duration = reader.open(file, data, duration);
            if (duration <= 0 || duration > EdgeDecoder.MAX_DURATION_US / 1000)
                throw new IOException("Track exceeds fade analysis limits.");
            int window = window(duration, limitMs);
            if (window < SmartFadePlan.BIN_MS) throw new IOException("Track is too short to measure.");
            long start = tail ? (duration - window) * 1000 : 0;
            Edge edge = new Edge(duration, window, start, tail);
            reader.read(start, start + window * 1000L, EdgeDecoder.EDGE_PCM_BYTES, job, edge::sample);
            edge.finish();
            return edge;
        } finally { reader.close(); }
    }

    private static int window(long duration, int limitMs) {
        return (int) (Math.min(limitMs, duration / 2) / SmartFadePlan.BIN_MS * SmartFadePlan.BIN_MS);
    }

    private static Edge decode(MediaExtractor source, long duration, boolean tail, boolean excerpt,
                               int limitMs, AnalysisJob job) throws IOException {
        for (int track = 0; track < source.getTrackCount(); track++) {
            MediaFormat format = source.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null || !mime.startsWith("audio/")) continue;
            if (androidx.media3.common.MimeTypes.AUDIO_ALAC.equals(mime))
                throw new IOException("Use the ALAC software decoder.");
            if (!excerpt && format.containsKey(MediaFormat.KEY_DURATION)) duration = format.getLong(MediaFormat.KEY_DURATION) / 1000;
            if (duration <= 0 || duration > EdgeDecoder.MAX_DURATION_US / 1000) throw new IOException("Track exceeds fade analysis limits.");
            int window = window(duration, limitMs);
            if (window < SmartFadePlan.BIN_MS) throw new IOException("Track is too short to measure.");
            long start = tail && !excerpt ? (duration - window) * 1000 : 0;
            long seekUs = start > 0 ? Math.max(0L, start - 1_000_000L) : 0;
            source.selectTrack(track);
            if (seekUs > 0) source.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            Edge edge = new Edge(duration, window, start, tail);
            EdgeDecoder.readPcm(source, format, mime, seekUs, start + window * 1000L, EdgeDecoder.EDGE_PCM_BYTES, job, edge::sample);
            edge.finish();
            return edge;
        }
        throw new IOException("No audio track.");
    }

    static final class Edge {
        final long duration, startUs;
        final int windowMs;
        final float[] rms, peaks, pulse;
        private final int[] pulseCount;
        final boolean tail;
        private final double[] energy;
        private final int[] counts;
        private int rate, channels, frames;
        private long previousTimeUs = Long.MIN_VALUE;
        private boolean repeatedBuffer;
        byte[] wave;

        Edge(long duration, int window, long startUs, boolean tail) {
            this.duration = duration;
            this.startUs = startUs;
            windowMs = window;
            this.tail = tail;
            rms = new float[window / SmartFadePlan.BIN_MS];
            peaks = new float[rms.length];
            pulse = new float[rms.length * 10];
            pulseCount = new int[pulse.length];
            energy = new double[rms.length];
            counts = new int[rms.length];
        }

        private void format(int hz, int count) throws IOException {
            if (rate != 0) {
                if (rate != hz || channels != count) throw new IOException("Audio format changed.");
                return;
            }
            if (hz < 8000 || hz > 192000 || count < 1 || count > (tail ? 2 : 8)) throw new IOException("Unsupported audio layout.");
            rate = hz;
            channels = count;
            frames = (int) Math.round(windowMs * rate / 1000d);
            if (tail) {
                int length = frames * channels * 2;
                wave = new byte[44 + length];
                ByteBuffer header = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN);
                header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + length);
                header.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1);
                header.putShort((short) channels).putInt(rate).putInt(rate * channels * 2);
                header.putShort((short) (channels * 2)).putShort((short) 16);
                header.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(length);
            }
        }

        private boolean sample(ByteBuffer data, MediaFormat decoded, long timeUs) throws IOException {
            int encoding = decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            return sample(data, decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT), encoding, timeUs);
        }

        boolean sample(ByteBuffer data, int hz, int count, int encoding, long timeUs) throws IOException {
            format(hz, count);
            int frameBytes = channels * EdgeDecoder.sampleBytes(encoding);
            if (data.remaining() % frameBytes != 0) throw new IOException("Truncated PCM frame.");
            long first = Math.round((timeUs - startUs) * rate / 1000000d);
            int size = data.remaining() / frameBytes;
            if (first >= frames || first + size <= 0) return false;
            // A repeated 20 ms packet still fits inside the per-bin tolerance.
            if (size > 0) {
                if (timeUs <= previousTimeUs) repeatedBuffer = true;
                previousTimeUs = timeUs;
            }
            data.order(ByteOrder.LITTLE_ENDIAN);
            if (first < 0) data.position(data.position() + (int) -first * frameBytes);
            int end = (int) Math.min(frames, first + size);
            for (int frame = (int) Math.max(0, first); frame < end; frame++) {
                int tick = (int) ((long) frame * pulse.length / frames);
                int fromBoundary = tail ? frames - 1 - frame : frame;
                int bin = (int) ((long) fromBoundary * rms.length / frames);
                for (int c = 0; c < channels; c++) {
                    float value = EdgeDecoder.sampleValue(data, encoding);
                    if (!Float.isFinite(value)) throw new IOException("Invalid PCM sample.");
                    energy[bin] += (double) value * value;
                    pulse[tick] += value * value;
                    pulseCount[tick]++;
                    peaks[bin] = Math.max(peaks[bin], Math.abs(value));
                    counts[bin]++;
                    if (tail) {
                        int sample = Math.max(-32768, Math.min(32767, Math.round(value * 32768)));
                        int at = 44 + (frame * channels + c) * 2;
                        wave[at] = (byte) sample;
                        wave[at + 1] = (byte) (sample >> 8);
                    }
                }
            }
            return true;
        }

        void finish() throws IOException {
            int expected = frames * channels / rms.length;
            if (expected == 0 || repeatedBuffer) throw new IOException("Audio edge is incomplete.");
            for (int i = 0; i < pulse.length; i++) {
                pulse[i] = pulseCount[i] > 0 ? (float) Math.sqrt(pulse[i] / pulseCount[i]) : 0;
            }
            // Real-world MP3/AAC/Opus/FLAC containers often report a header duration
            // longer than the final decoded PCM sample (frame padding / priming).
            // Allow contiguous outermost boundary bins to be partial/empty while still
            // rejecting interior gaps or duplicates.
            int eofSlack = rms.length >= 20 ? (tail ? 5 : 2) : (rms.length >= 10 ? (tail ? 2 : 1) : 0);
            boolean atBoundary = true;
            for (int i = 0; i < rms.length; i++) {
                if (counts[i] > expected * 1.25) throw new IOException("Audio edge is incomplete.");
                if (counts[i] < expected * 0.75) {
                    // A short bin after non-empty PCM is an interior gap, not EOF padding.
                    if (i < eofSlack && atBoundary) {
                        rms[i] = counts[i] > 0 ? (float) Math.sqrt(energy[i] / expected) : 0f;
                        if (counts[i] > 0) atBoundary = false;
                        continue;
                    }
                    throw new IOException("Audio edge is incomplete.");
                }
                atBoundary = false;
                rms[i] = (float) Math.sqrt(energy[i] / counts[i]);
            }
        }
    }

    private static final class Bytes extends MediaDataSource {
        final byte[] bytes;
        final int length;
        Bytes(byte[] bytes, int length) { this.bytes = bytes; this.length = length; }
        @Override public long getSize() { return length; }
        @Override public int readAt(long position, byte[] dest, int off, int size) {
            if (size == 0) return 0;
            if (position < 0 || position >= length) return -1;
            int n = (int) Math.min(size, length - position);
            System.arraycopy(bytes, (int) position, dest, off, n);
            return n;
        }
        @Override public void close() {}
    }

    /** Android's extractor may seek to container metadata. Serve validated DN ranges within a per-edge budget. */
    private static final class Ranges extends MediaDataSource {
        private static final int BLOCK = 256 * 1024;
        private static final int MAX_CACHED_BLOCKS = 8;
        private static final int MAX_FULL_FALLBACK = 8 * 1024 * 1024;
        private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
        private final Request request;
        private final OkHttpClient http;
        private final AnalysisJob job;
        private final LinkedHashMap<Long, byte[]> blocks = new LinkedHashMap<Long, byte[]>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
                return size() > MAX_CACHED_BLOCKS;
            }
        };
        private int requests;
        private long total = -1, used;
        Ranges(Request request, OkHttpClient http, AnalysisJob job) {
            this.request = request; this.http = http; this.job = job;
        }
        private byte[] fill(long blockStart) throws IOException {
            job.check();
            if (++requests > 128 || used >= 24L * 1024 * 1024) throw new IOException("Range budget unavailable.");
            try (Response response = job.open(http, request, "bytes=" + blockStart + "-" + (blockStart + BLOCK - 1))) {
                if (blockStart == 0 && response.code() == 200 && response.body() != null) {
                    long contentLength = response.body().contentLength();
                    if (contentLength > MAX_FULL_FALLBACK) {
                        throw new IOException("Track cannot be ranged (HTTP 200).");
                    }
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream(
                            contentLength > 0 ? (int) contentLength : 65536);
                    byte[] chunk = new byte[32768];
                    int readTotal = 0;
                    InputStream stream = response.body().byteStream();
                    while (readTotal <= MAX_FULL_FALLBACK) {
                        job.check();
                        int n = stream.read(chunk, 0, Math.min(chunk.length, MAX_FULL_FALLBACK - readTotal + 1));
                        if (n < 0) break;
                        readTotal += n;
                        if (readTotal > MAX_FULL_FALLBACK) throw new IOException("Track cannot be ranged (HTTP 200).");
                        buffer.write(chunk, 0, n);
                    }
                    byte[] full = buffer.toByteArray();
                    if (full.length == 0 || (contentLength > 0 && full.length != contentLength)) {
                        throw new IOException("Incomplete audio response.");
                    }
                    total = full.length;
                    used += full.length;
                    for (int pos = 0; pos < full.length; pos += BLOCK) {
                        int len = Math.min(BLOCK, full.length - pos);
                        byte[] slice = new byte[len];
                        System.arraycopy(full, pos, slice, 0, len);
                        blocks.put((long) pos, slice);
                    }
                    byte[] first = blocks.get(0L);
                    if (first == null) throw new IOException("Audio stream empty.");
                    return first;
                }
                Matcher range = RANGE.matcher(response.header("Content-Range", ""));
                if (response.code() != 206 || response.body() == null || !range.matches()) {
                    throw new IOException("Audio range request failed (HTTP " + response.code() + ").");
                }
                long start = Long.parseLong(range.group(1)), end = Long.parseLong(range.group(2)), length = Long.parseLong(range.group(3));
                if (start != blockStart || end < start || end - start >= BLOCK || end >= length || total > 0 && total != length)
                    throw new IOException("Invalid audio range.");
                byte[] bytes = response.body().source().readByteArray(end - start + 1);
                blocks.put(blockStart, bytes);
                total = length;
                used += bytes.length;
                return bytes;
            }
        }
        @Override public synchronized long getSize() throws IOException {
            if (total < 0) fill(0L);
            return total;
        }
        @Override public synchronized int readAt(long position, byte[] dest, int off, int size) throws IOException {
            job.check();
            if (size == 0) return 0;
            if (position < 0 || position >= getSize()) return -1;
            long blockStart = (position / BLOCK) * BLOCK;
            byte[] bytes = blocks.get(blockStart);
            if (bytes == null) bytes = fill(blockStart);
            int inBlock = (int) (position - blockStart);
            if (inBlock < 0 || inBlock >= bytes.length) return -1;
            int n = Math.min(size, bytes.length - inBlock);
            System.arraycopy(bytes, inBlock, dest, off, n);
            return n;
        }
        @Override public void close() { blocks.clear(); }
    }
    private SmartFadeAudio() {}
}
