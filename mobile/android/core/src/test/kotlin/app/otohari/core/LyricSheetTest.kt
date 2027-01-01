package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class LyricSheetTest {
    @Test fun nativeCuePartsRetainTextSeparatorsAndExplicitEnds() {
        val lines = lyricLines(org.json.JSONObject("""
            {"lines":[{"text":"Hé llo (hi)","start_seconds":1,"end_seconds":2,
              "cue_lines":[{"agent":0,"text":"Hé llo","words":[
                {"text":"Hé","start_seconds":1,"end_seconds":1.5},
                {"text":" ","start_seconds":1.5,"end_seconds":1.5},
                {"text":"llo","start_seconds":1.5,"end_seconds":2}]},
                {"agent":1,"text":"(hi)","words":[{"text":"(hi)","start_seconds":2,"end_seconds":2.5}]}]},
              {"text":"Fallback","start_seconds":4,"end_seconds":5,
               "cue_lines":[{"text":"Fallback","words":[{"text":"Fallback","start_seconds":4,"end_seconds":3}]}]}]}
        """))
        val rows = lines.lyricSheet()
        assertEquals("Hé llo (hi)", rows.first().phrases.joinToString("") { it.text })
        assertTrue(rows.last().phrases.isEmpty())
        val timeline = LyricTimeline(rows)
        assertEquals(InterfaceLabel.WordSynced, timeline.syncLabel)
        assertEquals(2, timeline.frame(1500, 1.0).word)
        assertEquals(4, timeline.frame(2010, 1.0).word)
        assertNull(timeline.frame(2500, 1.0).current)
        assertEquals(1, timeline.frame(4250, 1.0).current)
        assertNull(timeline.frame(5000, 1.0).current)
    }

    @Test fun syncLabelRequiresRealWordChangesAndFallsBackToSuppliedLineTiming() {
        val line = LyricLine("Alpha beta", 1000)
        val enhanced = LyricLine("<00:01.00>Alpha <00:01.50>beta<00:01.90>", 1000)
        val rows = listOf(enhanced, LyricLine("Gamma delta", 2000)).lyricSheet()
        val timeline = LyricTimeline(rows)
        assertEquals(InterfaceLabel.WordSynced, timeline.syncLabel)
        assertEquals(0, timeline.frame(1499, 1.0).word)
        assertEquals(1, timeline.frame(1500, 1.0).word)
        assertNull(timeline.frame(1900, 1.0).word)
        assertEquals(1, timeline.frame(2200, 1.0).current)
        assertNull(timeline.frame(2200, 1.0).word)

        val regular = LyricTimeline(listOf(line).lyricSheet())
        assertEquals(InterfaceLabel.LineSynced, regular.syncLabel)
        assertEquals(0, regular.frame(1500, 1.0).current)
        assertNull(regular.frame(1500, 1.0).word)
        for (text in listOf("<00:01>Alpha beta<00:02>", "<00:01>Alpha <00:01>beta", "<00:02>Alpha <00:01>beta")) {
            assertEquals(InterfaceLabel.LineSynced, LyricTimeline(listOf(LyricLine(text, 1000)).lyricSheet()).syncLabel)
        }
        val plain = LyricTimeline(listOf(LyricLine(line.text)).lyricSheet())
        assertEquals(InterfaceLabel.PlainLyrics, plain.syncLabel)
        assertNull(plain.frame(1500, 1.0).current)
    }

    @Test fun browseUsesTimedRowsAndCannotSeekPastAnEarlierEndingEdition() {
        val rows = listOf(LyricLine("translation"), LyricLine("late", 12000),
            LyricLine("first", 2500), LyricLine("second", 5600)).lyricSheet()
        val clock = LyricTimeline(rows)
        assertEquals(2, clock.browseIndex(0))
        assertEquals(3, clock.browseIndex(5700))
        assertEquals(2, clock.browseIndex(2500))
        assertNull(LyricTimeline(rows.take(1)).browseIndex(0))
        assertNull(rows.first().seekTarget(12000))
        assertNull(rows[1].seekTarget(12000))
        assertNull(rows[1].seekTarget(11000))
        assertEquals(12000L, rows[1].seekTarget(12001))
        assertEquals(2500L, rows[2].seekTarget(-1))
        assertEquals("歌詞を全画面表示", AppLanguage.ja[InterfaceLabel.FullLyrics])
    }

    @Test fun clockFollowsWordAndLineBoundariesAcrossChangesOfSpeedAndSeeks() {
        val timeline = LyricTimeline(listOf(LyricLine("<00:01.120>two <00:01.200>words<00:01.280>", 1000),
            LyricLine("line", 1400)).lyricSheet())
        assertEquals(LyricTimeline.Frame(null, 0, null, 50), timeline.frame(900, 2.0))
        assertEquals(LyricTimeline.Frame(0, 1, null, 120), timeline.frame(1000, 1.0))
        assertEquals(LyricTimeline.Frame(0, 1, 0, 40), timeline.frame(1120, 2.0))
        assertEquals(LyricTimeline.Frame(0, 1, 1, 160), timeline.frame(1200, .5))
        assertEquals(16, timeline.frame(1279, 1.0).waitMs)
        assertEquals(LyricTimeline.Frame(0, 1, null, 120), timeline.frame(1280, 1.0))
        assertNull(timeline.frame(1500, 1.0).next)
        assertEquals(0, timeline.frame(1130, 1.0).word)
        assertEquals(200, timeline.frame(1150, 0.0).waitMs)
        assertEquals(200, timeline.frame(1150, Double.NaN).waitMs)
    }

    @Test fun timelineSupportsIntroTranslationTiedCuesAndReverseSeek() {
        val timeline = LyricTimeline(listOf(LyricLine("later", 6000), LyricLine("first", 1000),
            LyricLine("note"), LyricLine("echo", 1000)).lyricSheet())
        assertEquals(LyricTimeline.Window(null, 1), timeline.at(900))
        assertEquals(LyricTimeline.Window(3, 0), timeline.at(1000))
        assertEquals(LyricTimeline.Window(0, null), timeline.at(6100))
        assertEquals(3, timeline.at(5999).current)
        assertFalse(LyricTimeline(listOf(LyricLine("note")).lyricSheet()).timed)
    }

    @Test fun absoluteTimesStopAtTheNextTimedLineOrEmptyStamp() {
        val sheet = listOf(LyricLine("🎵 <00:02.5>one <00:02.55>two", 2000), LyricLine("translation"),
            LyricLine("<00:03.100>三<00:04>", 3000), LyricLine("<00:05>", 5000)).lyricSheet()
        assertEquals(listOf("🎵 one two", "translation", "三"), sheet.map { it.text })
        val words = sheet.first().phrases
        assertTrue(words[0].active(2499))
        assertFalse(words[0].active(2500))
        assertTrue(words[1].active(2500))
        assertTrue(words.last().active(2999))
        assertFalse(words.last().active(3000))
        assertFalse(sheet.last().phrases.single().active(4000))
    }

    @Test fun wordOnlyTimestampsCanDriveFollowingAndSeeking() {
        val rows = listOf(LyricLine("<00:01.2>One <00:01.5>two"), LyricLine("<00:03>Three"),
            LyricLine("<00:07>bad<00:06>order")).lyricSheet()
        val clock = LyricTimeline(rows)
        assertNull(clock.frame(1199, 1.0).current)
        assertEquals(1200L, rows.first().seekTarget(5000))
        assertEquals(0, clock.frame(1200, 1.0).word)
        assertEquals(1, clock.frame(1500, 1.0).word)
        assertEquals(3000L, rows.first().phrases.last().endMs)
        assertEquals(1, clock.frame(3000, 1.0).current)
        assertNull(rows.last().startMs)
    }

    @Test fun badStampsKeepPlainWordsButNeverHighlightAcrossLines() {
        val rows = listOf(LyricLine("<00:04>A<00:03>B", 2000), LyricLine("C<00:09>D", 5000),
            LyricLine("E <00:72>F", 8000)).lyricSheet()
        assertEquals(listOf("AB", "CD", "E <00:72>F"), rows.map { it.text })
        assertTrue(rows.all { it.phrases.isEmpty() })
    }
}
