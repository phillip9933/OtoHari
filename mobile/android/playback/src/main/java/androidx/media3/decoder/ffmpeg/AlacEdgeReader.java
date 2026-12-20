package androidx.media3.decoder.ffmpeg;

import android.media.MediaDataSource;
import android.media.MediaFormat;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.MediaExtractorCompat;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.mp4.Mp4Extractor;
import app.otohari.playback.AnalysisJob;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;

/** Hardware extractors can omit the entire ALAC track. Reuse playback's MP4 parser
 * and bundled decoder, keeping the same cancellation, time and byte limits. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class AlacEdgeReader {
    public interface Sink {
        void accept(ByteBuffer pcm, int rate, int channels, int encoding, long timeUs) throws IOException;
    }

    private final MediaExtractorCompat source = new MediaExtractorCompat(
            () -> new Extractor[]{new Mp4Extractor()}, new FileDataSource.Factory());

    public long open(File file, MediaDataSource data, long fallback) throws IOException {
        if (file != null) source.setDataSource(Uri.fromFile(file), 0);
        else source.setDataSource(data);
        for (int index = 0; index < source.getTrackCount(); index++) {
            MediaFormat format = source.getTrackFormat(index);
            if (!MimeTypes.AUDIO_ALAC.equals(format.getString(MediaFormat.KEY_MIME))) continue;
            source.selectTrack(index);
            long duration = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            return duration > 0 ? duration / 1000 : fallback;
        }
        throw new IOException("No Apple Lossless track.");
    }

    public void close() { source.release(); }

    public void read(long startUs, long endUs, long budget, AnalysisJob job, Sink sink) throws IOException {
        read(startUs, endUs, budget, 4_000_000L, job, sink);
    }

    public void read(long startUs, long endUs, long budget, long maxFrames, AnalysisJob job, Sink sink) throws IOException {
        job.check();
        if (startUs > 0) source.seekTo(startUs, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);
        int index = source.getSampleTrackIndex();
        if (index < 0) throw new IOException("No ALAC samples.");
        MediaFormat track = source.getTrackFormat(index);
        int rate = track.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channels = track.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        ByteBuffer cookie = track.getByteBuffer("csd-0");
        if (cookie == null || cookie.remaining() != 24 || rate < 8000 || rate > 192000 || channels < 1 || channels > 8)
            throw new IOException("Unsupported ALAC track.");
        byte[] setup = new byte[24];
        cookie.get(setup);
        Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_ALAC)
                .setInitializationData(Collections.singletonList(setup)).setSampleRate(rate)
                .setChannelCount(channels).build();
        try {
            FfmpegAudioDecoder decoder = new FfmpegAudioDecoder(format, 3, 3, 32768, true);
            try {
                boolean sentEnd = false;
                long frames = maxFrames;
                while (true) {
                    job.check();
                    SimpleDecoderOutputBuffer output = decoder.dequeueOutputBuffer();
                    if (output != null) {
                        try {
                            if (output.isEndOfStream()) return;
                            int bytes = output.data.remaining();
                            budget -= bytes;
                            frames -= bytes / (channels * 4);
                            if (bytes > 4 * 1024 * 1024 || budget < 0 || frames < 0 ||
                                    decoder.getSampleRate() != rate || decoder.getChannelCount() != channels)
                                throw new IOException("Invalid ALAC output.");
                            sink.accept(output.data, rate, channels, decoder.getEncoding(), output.timeUs);
                        } finally { output.release(); }
                        continue;
                    }
                    DecoderInputBuffer input = sentEnd ? null : decoder.dequeueInputBuffer();
                    if (input == null) {
                        android.os.SystemClock.sleep(1);
                        continue;
                    }
                    long time = source.getSampleTime();
                    if (time < 0 || time >= endUs) {
                        input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                        sentEnd = true;
                    } else {
                        long bytes = source.getSampleSize();
                        if (bytes <= 0 || bytes > 4 * 1024 * 1024) throw new IOException("Invalid ALAC sample.");
                        input.ensureSpaceForWrite((int) bytes);
                        if (source.readSampleData(input.data, 0) != bytes) throw new IOException("Short ALAC sample.");
                        input.data.position(0).limit((int) bytes);
                        input.timeUs = time;
                        source.advance();
                    }
                    decoder.queueInputBuffer(input);
                }
            } finally { decoder.release(); }
        } catch (FfmpegDecoderException failure) {
            throw new IOException("Unable to analyze ALAC.", failure);
        }
    }
}
