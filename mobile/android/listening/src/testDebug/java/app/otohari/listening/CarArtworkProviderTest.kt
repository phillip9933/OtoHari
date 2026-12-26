package app.otohari.listening

import android.graphics.Bitmap
import androidx.media3.session.MediaConstants
import android.net.Uri
import app.otohari.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarArtworkProviderTest {
    @Test fun opaqueUrisCannotBeRedirectedOrOpenedByOtherApps() {
        val app = "app.otohari.phone"
        val id = CarRows().publish(QuickMusic.carRoots(4, true)).first().first
        val uri = CarArtworkProvider.uri(app, id)
        assertEquals("content://$app.car-art/$id", uri.toString())
        assertEquals(id, CarArtworkProvider.resolve(app, uri))
        assertNull(CarArtworkProvider.resolve("another.app", uri))
        for (bad in listOf("$uri?token=ignored", "$uri#fragment", "$uri/x", "file:///$id",
            "content://$app.car-art/extra/$id", "content://$app.car-art/42", "$uri%2F")) {
            assertNull(CarArtworkProvider.resolve(app, Uri.parse(bad)))
        }
        val provider = Robolectric.buildContentProvider(CarArtworkProvider::class.java).create().get()
        assertThrows(SecurityException::class.java) { provider.openFile(uri, "r") }
    }

    private fun account() = DroppedNeedle.restore(
        """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(), "test")

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun rootTabsAndNestedMenusUseResolvableIconsEvenWithCoversOff() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val handles = CarRows()
        val layout = CarLayout(tabs = listOf(CarTab.Playlists, CarTab.Pinned, CarTab.Library, CarTab.Discover))
        val roots = handles.publish(QuickMusic.carRoots(4, true, layout = layout), root = true)
        val names = listOf("oh_list_music", "oh_pin", "oh_library_big", "oh_compass")
        for ((index, pair) in roots.withIndex()) {
            val (id, row) = pair
            val tab = app.carMediaItem(id, row, layout)
            assertTrue(tab.isBrowsable)
            assertEquals(id, tab.mediaId)
            val uri = requireNotNull(tab.description.iconUri)
            assertEquals("android.resource://${app.packageName}/drawable/${names[index]}", uri.toString())
            assertNotNull(app.contentResolver.openInputStream(uri)?.use { it.read() })
            assertNull(CarArtworkProvider.resolve(app.packageName, CarArtworkProvider.uri(app.packageName, id)))
            if (row.folder === QuickMusic.Pins) continue
            val parent = requireNotNull(row.folder)
            val children = parent.load(account(), HomeLayout.restore())
            assertTrue(children.isNotEmpty())
            for ((key, child) in handles.publish(children)) {
                val item = app.carMediaItem(key, child, layout.copy(showArtwork = false), parent)
                val icon = requireNotNull(item.description.iconUri)
                assertEquals("android.resource", icon.scheme)
                assertNotNull(app.contentResolver.openInputStream(icon)?.use { it.read() })
                val grid = parent !== QuickMusic.Library
                assertEquals(if (grid) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_GRID_ITEM
                    else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM,
                    item.description.extras?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM))
            }
        }
    }

    @Test fun pinCoversUseLiveHandlesAndFallbackToLocalArtWhileKeepingPlaybackFlags() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val home = HomeLayout.restore(listOf(
            Pin(Kind.Playlist, "personal-id", "Favorites"),
            Pin(Kind.Smart, "smart-id", "My mix"),
            Pin(Kind.Album, "album-id", "Album"),
            Pin(Kind.Artist, "artist-id", "Artist")))
        val rows = CarRows()
        val pins = rows.publish(QuickMusic.Pins.load(account(), home))
        assertEquals(4, pins.size)
        val scope = CoroutineScope(SupervisorJob())
        val covers = CarArtwork(scope, rows) { app.carPlaceholder(it) }
        try {
            for ((id, row) in pins) {
                val entry = app.carMediaItem(id, row, CarLayout(), QuickMusic.Pins)
                assertTrue(entry.isBrowsable)
                assertFalse(entry.isPlayable)
                val uri = requireNotNull(entry.description.iconUri)
                assertEquals(id, CarArtworkProvider.resolve(app.packageName, uri))
                assertFalse(uri.toString().contains(requireNotNull(row.homePin).id))
                val jpeg = requireNotNull(covers.jpeg(id))
                assertTrue(jpeg.size in 1..65536)
                val disabled = app.carMediaItem(id, row, CarLayout(showArtwork = false), QuickMusic.Pins)
                assertEquals("android.resource", disabled.description.iconUri?.scheme)
            }
            val track = QuickMusic.queueRows(listOf(Track("track", "Song", "Artist", "Album", "album")), 0).single()
            val id = rows.publish(listOf(track)).single().first
            val playing = app.carMediaItem(id, track, CarLayout())
            assertTrue(playing.isPlayable)
            assertEquals(CarArtworkProvider.uri(app.packageName, id), playing.description.iconUri)
            rows.clear()
            assertNull(covers.jpeg(id))
            assertNull(covers.jpeg(pins.first().first))
        } finally { scope.cancel() }
    }

    @Test fun onlyLiveMusicRowsResolveAndLogoutInvalidatesReadsInFlight() = runBlocking {
        val account = DroppedNeedle.restore(
            """{"server":"https://example.invalid","token":"fixture","device":"QA","client":"test"}""".toByteArray(), "test")
        val song = Track("song", "Track", "Artist", "Album", "album")
        val album = QuickMusic.fromSong(song).folder!!.load(account, HomeLayout.restore())
            .single { it.homePin?.kind == Kind.Album }
        val saved = DownloadedLibrary(listOf(song), null, FeedbackLedger())
        val track = QuickMusic.Files(LibraryBlock.Tracks).load(account, HomeLayout.restore(), saved).single()
        assertEquals(song.id, track.selection?.song?.id)
        val rows = CarRows()
        val trackId = rows.publish(listOf(track)).single().first
        val id = rows.publish(listOf(album)).single().first
        val menu = rows.publish(QuickMusic.carRoots(4, true)).first().first
        val scope = CoroutineScope(SupervisorJob())
        var calls = 0
        var size = 160
        var signOut = false
        val covers = CarArtwork(scope, rows) {
            assertSame(if (calls == 0) track else album, it)
            calls++
            if (signOut) rows.clear()
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        }
        try {
            assertNull(covers.jpeg(menu))
            assertNull(covers.jpeg("album"))
            assertEquals(0, calls)
            assertNotNull(covers.jpeg(trackId))
            assertTrue(checkNotNull(covers.jpeg(id)).size in 1..65536)
            size = 161
            assertNull(covers.jpeg(id))
            size = 160
            signOut = true
            assertNull(covers.jpeg(id))
            assertNull(covers.jpeg(id))
            assertEquals(4, calls)
        } finally { scope.cancel() }
    }

    @Test fun nowPlayingContentUriResolvesUpTo512pxAndRejectsMalformedPaths() = runBlocking {
        val app = "app.otohari.phone"
        val handle = "12345678-1234-1234-1234-123456789abc.1"
        val uri = CarArtworkProvider.nowPlayingUri(app, handle)
        assertEquals("content://$app.car-art/now/$handle", uri.toString())
        assertEquals(handle, CarArtworkProvider.resolveNowPlaying(app, uri))
        assertNull(CarArtworkProvider.resolve(app, uri))
        assertNull(CarArtworkProvider.resolveNowPlaying("other.app", uri))
        assertNull(CarArtworkProvider.resolveNowPlaying(app, Uri.parse("$uri?x=1")))
        assertNull(CarArtworkProvider.resolveNowPlaying(app, Uri.parse("content://$app.car-art/now/bad")))

        val scope = CoroutineScope(SupervisorJob())
        var size = 512
        val art = NowPlayingArtwork(scope) { requested ->
            assertEquals(handle, requested)
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        }
        try {
            val jpeg = art.jpeg(handle)
            assertNotNull(jpeg)
            assertTrue(checkNotNull(jpeg).size in 1..524_288)
            size = 513
            assertNull(art.jpeg(handle))
        } finally { scope.cancel() }
    }
}
