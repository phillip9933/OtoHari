package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class AmbientMediaTest {
    @Test fun pinnedManifestMatchesCommunityReleaseAndDigests() {
        assertEquals(
            "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/oh_hearth_room.mp4",
            AmbientScene.HearthRoom.downloadUrl,
        )
        assertEquals(
            "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/oh_winter.mp4",
            AmbientScene.Winter.downloadUrl,
        )
        assertTrue(AmbientScene.HearthRoom.matchesDigest(6_546_430L, AmbientScene.HearthRoom.sha256.uppercase()))
        assertFalse(AmbientScene.HearthRoom.matchesDigest(6_546_429L, AmbientScene.HearthRoom.sha256))
        assertFalse(AmbientScene.HearthRoom.matchesDigest(6_546_430L, "0".repeat(64)))
        assertEquals(AmbientScene.Winter, AmbientScene.forFireplace(festive = true))
        assertEquals(AmbientScene.HearthRoom, AmbientScene.forFireplace(festive = false))
    }

    @Test fun onlyMissingReleasesUseThePinnedOriginals() {
        for (scene in AmbientScene.entries) {
            assertEquals("https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + scene.filename, scene.archiveFor(404))
            for (status in listOf(200, 301, 302, 403, 500)) assertNull(scene.archiveFor(status))
        }
    }

    @Test fun redirectOnlyAllowsCommunityReleaseAssets() {
        assertTrue(
            AmbientScene.isAllowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc?sig=1"
            )
        )
        assertFalse(
            AmbientScene.isAllowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/9999999999/12345678-1234-1234-1234-123456789abc"
            )
        )
        assertFalse(AmbientScene.isAllowedRedirect("https://example.com/oh_winter.mp4"))
        assertFalse(AmbientScene.isAllowedRedirect("http://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc"))
    }
}
