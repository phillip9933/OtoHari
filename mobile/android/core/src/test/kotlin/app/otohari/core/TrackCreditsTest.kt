package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrackCreditsTest {
    private fun sessionWith(handler: (Request) -> Reply): DroppedNeedle.Session {
        val client = DroppedNeedle(
            address = "https://dn.example",
            clientID = "otohari",
            request = { req, _ -> handler(req) },
            clock = { 1000L },
            wait = {}
        )
        return client.Session("test-token", "Pixel")
    }

    @Test fun parsesCreditsBookletsAndNotesAndGroupsByRole() {
        val json = JSONObject(
            """
            {
              "credits": [
                {"name": "Miles Davis", "role": "Trumpet"},
                {"name": "Bill Evans", "role": "Piano", "detail": "Acoustic piano"},
                {"name": "Teo Macero", "role": "Producer"},
                {"name": "Fred Plaut", "role": "Recording Engineer"},
                {"name": "Mark Wilder", "role": "Mastering"},
                {"name": "John Coltrane", "role": "Performer", "detail": "Tenor saxophone"},
                {"name": "Bill Evans", "role": "Composer"}
              ],
              "liner_notes": "Recorded in 1959 at Columbia 30th Street Studio.",
              "label": "Columbia Records",
              "catalog_number": "CL 1355",
              "copyright": "℗ 1959 Columbia",
              "booklets": [
                {
                  "id": "booklet-1",
                  "title": "50th Anniversary Liner Notes.pdf",
                  "mime_type": "application/pdf",
                  "file_size_bytes": 2457600,
                  "path": "/api/v3/library/albums/alb1/booklets/booklet-1"
                }
              ]
            }
            """.trimIndent()
        )

        val payload = TrackCreditsPayload.parse(json, albumId = "alb1")
        assertTrue(payload.supported)
        assertFalse(payload.isEmpty)
        assertEquals("Recorded in 1959 at Columbia 30th Street Studio.", payload.linerNotes)
        assertEquals("Columbia Records", payload.label)
        assertEquals("CL 1355", payload.catalogNumber)
        assertEquals("℗ 1959 Columbia", payload.copyright)

        assertEquals(1, payload.booklets.size)
        val booklet = payload.booklets.single()
        assertEquals("booklet-1", booklet.id)
        assertEquals("50th Anniversary Liner Notes.pdf", booklet.title)
        assertEquals("application/pdf", booklet.mime)
        assertEquals(2457600L, booklet.bytes)
        assertTrue(booklet.isPdf)

        val grouped = payload.groupedByRole()
        assertEquals(
            listOf(
                CreditRole.Performer,
                CreditRole.Instrument,
                CreditRole.Producer,
                CreditRole.Engineer,
                CreditRole.Mastering,
                CreditRole.Composer
            ),
            grouped.keys.toList()
        )
        assertEquals("Tenor saxophone", grouped[CreditRole.Performer]?.single()?.detail)
        assertEquals(2, grouped[CreditRole.Instrument]?.size)
        assertEquals("Trumpet", grouped[CreditRole.Instrument]?.first()?.detail)
        assertEquals("Acoustic piano", grouped[CreditRole.Instrument]?.last()?.detail)
    }

    @Test fun parsesRoleKeyedCreditsAndRejectsUnsafeBookletPaths() {
        val json = JSONObject(
            """
            {
              "credits": {
                "vocals": ["Beth Gibbons"],
                "mixing": [{"name": "Adrian Utley", "detail": "Analog mix"}]
              },
              "booklets": [
                {"id": "bad", "title": "Evil", "path": "https://evil.example/a.pdf"},
                {"id": "bad2", "title": "Traversal", "path": "../secret.pdf"},
                {"id": "good", "title": "Booklet"}
              ]
            }
            """.trimIndent()
        )
        val payload = TrackCreditsPayload.parse(json, albumId = "album-42")
        val grouped = payload.groupedByRole()
        assertEquals("Beth Gibbons", grouped[CreditRole.Vocals]?.single()?.name)
        assertEquals("Adrian Utley", grouped[CreditRole.Mixing]?.single()?.name)
        assertEquals("Analog mix", grouped[CreditRole.Mixing]?.single()?.detail)
        assertEquals(1, payload.booklets.size)
        assertEquals("library/albums/album-42/booklets/good", payload.booklets.single().path)
    }

    @Test fun emptyFallbackWhenServerReturns404OrSessionOffline() = runBlocking {
        val track = Track("trk-1", "So What", "Miles Davis", "Kind of Blue", "alb-1")
        val olderServer = sessionWith { Reply(404, """{"error":"not found"}""".toByteArray()) }
        val result = olderServer.trackCredits(track)
        assertFalse(result.supported)
        assertTrue(result.isEmpty)
        assertTrue(result.groupedByRole().isEmpty())

        val offlineSession = sessionWith {
            Reply(200, """{"credits":[{"name":"Test","role":"Producer"}]}""".toByteArray())
        }.apply { offlineOnly = true }
        val offlineResult = offlineSession.trackCredits(track)
        assertFalse(offlineResult.supported)
        assertTrue(offlineResult.isEmpty)
    }

    @Test fun expandedPlaybackCacheGbTiersRoundTripAndPreserveBackwardsCompatibility() {
        assertTrue(16384 in DownloadPolicy.limits)
        assertTrue(32768 in DownloadPolicy.limits)
        assertEquals(listOf(128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768), DownloadPolicy.limits)

        val policy16 = DownloadPolicy(cachePlayback = true, cacheMiB = 16384)
        assertEquals(16384L * 1048576L, policy16.cacheBytes)
        val decoded16 = DownloadIndex.decode(DownloadIndex(policy16).encode())
        assertEquals(policy16, decoded16.policy)

        val policy32 = DownloadPolicy(cachePlayback = true, cacheMiB = 32768, limitMiB = 32768)
        assertEquals(32768L * 1048576L, policy32.cacheBytes)
        assertEquals(32768L * 1048576L, policy32.bytes)
        val decoded32 = DownloadIndex.decode(DownloadIndex(policy32).encode())
        assertEquals(policy32, decoded32.policy)
    }
}
