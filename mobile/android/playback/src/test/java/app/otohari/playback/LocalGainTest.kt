package app.otohari.playback

import android.media.AudioFormat
import androidx.media3.common.Format
import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sin

class LocalGainTest {
    @get:Rule val directory = TemporaryFolder()
    private val song = Track("a", "Title", "", "", "")
    private var enabled = true
    private val store = LocalGain { enabled }
    private fun saved(): SavedTrack {
        val file = File(directory.newFolder("song-" + UUID.randomUUID()), "audio")
        file.writeBytes(byteArrayOf(1, 2, 3))
        return SavedTrack(song, file, 3)
    }
    private fun meter(copy: SavedTrack): LocalGain.Scan {
        val signal = ByteBuffer.allocate(44100 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(44100) { signal.putShort((4000 * sin(it * 2 * Math.PI * 1000 / 44100)).toInt().toShort()) }
        signal.flip()
        val scan = checkNotNull(store.begin(copy, ReplayGain.Track))
        scan.append(signal, 1, 44100, AudioFormat.ENCODING_PCM_16BIT, 0)
        assertEquals(0, signal.position())
        return scan
    }

    @Test fun localMeasurementRequiresCompleteSourceAndCurrentSession() {
        val copy = saved()
        enabled = false
        assertNull(store.begin(copy, ReplayGain.Track))
        enabled = true
        assertNull(store.begin(copy, ReplayGain.Album))
        assertNull(store.begin(copy.copy(bytes = 1), ReplayGain.Track))
        assertNull(store.begin(copy.copy(track = song.copy(loudness = Loudness(albumGain = 0.0))), ReplayGain.Track))
        meter(copy).finish(false, 1000000)
        meter(copy).finish(true, 980000)
        assertNull(store.lookup(copy))
        val stale = meter(copy)
        store.clear()
        stale.finish(true, 1000000)
        assertNull(store.lookup(copy))
        meter(copy).finish(true, 1000000)
        assertNotNull(store.lookup(copy))
        assertNull(store.lookup(saved()))
        assertNull(store.begin(copy, ReplayGain.Track))
    }

    @Test fun playbackOnlyUsesTheSnapshotForANewOccurrenceAndExistingTagsWin() {
        val copy = saved()
        val options = SoundSettings(gain = ReplayGain.Track)
        val source = StreamSound(song)
        val frame = SoundFrame(options, emptyMap(), song, Loudness(), 42)
        meter(copy).finish(true, 1000000)
        assertEquals(1.0, frame.resolve(source, Loudness()).scale, 0.0)
        val next = StreamSound(song)
        next.entry.localMeasurement = store.lookup(copy)
        assertTrue(frame.resolve(next, Loudness()).scale in 1.05..2.0)
        assertEquals(1.0, frame.resolve(next, Loudness(trackGain = 0.0)).scale, 0.0)
        assertEquals(1.0, frame.resolve(next, Loudness(albumGain = 0.0)).scale, 0.0)
        assertEquals(1.0, SoundFrame(options.copy(gain = ReplayGain.Album), emptyMap(), song, Loudness(), 43)
            .resolve(next, Loudness()).scale, 0.0)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun optOutRevokesPreparedGainWithoutChangingAnAudibleOccurrence() {
        val copy = saved()
        meter(copy).finish(true, 1000000)
        val options = SoundSettings(gain = ReplayGain.Track, untaggedPreampDb = -4f)
        fun frame() = SoundFrame(options, emptyMap(), song, Loudness(), 42)
        fun prepare() = StreamSound(song).also { it.entry.localMeasurement = checkNotNull(store.lookup(copy)) }
        val playing = prepare()
        val queued = prepare()
        val processor = PlaybackSound.GainProcessor()
        processor.frame = frame()
        processor.bind(Format.Builder().setCustomData(playing).build())
        val held = processor.currentSettings().scale
        assertTrue(held in 1.05..2.0)

        enabled = false
        store.clear()
        assertNull(store.lookup(copy))
        processor.frame = frame()
        assertEquals(held, processor.currentSettings().scale, 0.0)
        processor.bind(Format.Builder().setCustomData(queued).build())
        val fallback = Loudness().factor(options)
        assertEquals(fallback, processor.currentSettings().scale, 0.0)

        enabled = true
        meter(copy).finish(true, 1000000)
        assertEquals(fallback, frame().resolve(queued, Loudness()).scale, 0.0)
        assertEquals(held, frame().resolve(prepare(), Loudness()).scale, 0.0)
    }
}
