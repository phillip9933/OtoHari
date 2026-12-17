package app.droppedneedle.mobile

import app.otohari.playback.SpeakerChoice
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeakerSettingsTest {
    @Test fun hiddenSpeakersUseStableIdentitiesAndDoNotRestoreEndpoints() {
        val first = SpeakerChoice(NetworkRenderer.visibilityKey("cast", "first"), "Office", "Google Cast")
        val second = SpeakerChoice(NetworkRenderer.visibilityKey("dlna", "second"), "Office", "DLNA")
        val hidden = SpeakerVisibility.encode(listOf(first, first, second, second.copy(key = "http://stale.invalid")))
        assertEquals(listOf(first, second), SpeakerVisibility.read(hidden))
        assertTrue(SpeakerVisibility.read("bad-data").isEmpty())
    }

    @Test fun roomCommandsVerifyCurrentGroupAndChooserBeforeWriting() {
        val left = "RINCON_00112233445501400"
        val right = "RINCON_11223344556601400"
        SyntheticSpeaker(left).use { a ->
            SyntheticSpeaker(right).use { b ->
                val first = "<ZoneGroupMember UUID='$left' ZoneName='Office' Location='" + a.location() + "'/>"
                val second = "<ZoneGroupMember UUID='$right' ZoneName='Kitchen' Location='" + b.location() + "'/>"
                fun reports(joined: Boolean) {
                    val group = "<ZoneGroups><ZoneGroup Coordinator='$left'>" + first +
                        (if (joined) second else "</ZoneGroup><ZoneGroup Coordinator='$right'>" + second) +
                        "</ZoneGroup></ZoneGroups>"
                    a.groups = group
                    b.groups = group
                }
                reports(false)
                var active = true
                val speakers = listOf(a.describe(), b.describe())
                val controls = PhoneRooms(SpeakerDirectory(speakers)) { active }
                val (office, kitchen) = runBlocking { controls.list() }
                assertEquals(kitchen.key, kitchen.group)
                assertTrue(office.key in kitchen.leaders)
                runBlocking { controls.volume(kitchen, 21) }
                assertEquals(21, speakers.last().volume())
                runBlocking { controls.group(kitchen, office) }
                assertEquals("x-rincon:$left", b.uri)
                reports(true)
                assertThrows(IOException::class.java) { runBlocking { controls.group(kitchen, null) } }
                assertEquals("x-rincon:$left", b.uri)
                val grouped = runBlocking { controls.list().last() }
                assertEquals(office.key, grouped.group)
                runBlocking { controls.group(grouped, null) }
                assertEquals("", b.uri)
                active = false
                assertThrows(IOException::class.java) { runBlocking { controls.volume(kitchen, 60) } }
                assertEquals(21, speakers.last().volume())
            }
        }
    }
}
