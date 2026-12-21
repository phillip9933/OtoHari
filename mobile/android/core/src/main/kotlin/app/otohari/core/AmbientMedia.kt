package app.otohari.core

private const val ambientReleaseBase = "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/"
private const val smoothReleaseBase = "https://github.com/phillip9933/OtoHari/releases/download/android-v2.0.0-beta.16/"

enum class AmbientScene(
    val id: String,
    val title: String,
    val filename: String,
    val expectedBytes: Long,
    val sha256: String,
) {
    HearthRoom(
        id = "hearth_room",
        title = "Hearth Room",
        filename = "oh_hearth_room.mp4",
        expectedBytes = 6_546_430L,
        sha256 = "ead43fcf066c8093affeb59a0e1f90333434b811c92446f0db421e25a9213acd",
    ),
    Winter(
        id = "winter",
        title = "Winter Fireplace",
        filename = "oh_winter.mp4",
        expectedBytes = 6_561_172L,
        sha256 = "eba25713bc0764592f225db0a8ddf11ea6b82cb89a227b41a4373461b30be158",
    ),
    HearthRoom60(
        id = "hearth_room_60",
        title = "Hearth Room · 60 fps",
        filename = "oh_hearth_room_60.mp4",
        expectedBytes = 33_737_642L,
        sha256 = "c35efd7e23358d05d779e6c9b7ce4c26187bae4151e16075479309e5d2b5a523",
    ),
    Winter60(
        id = "winter_60",
        title = "Winter Fireplace · 60 fps",
        filename = "oh_winter_60.mp4",
        expectedBytes = 19_468_650L,
        sha256 = "da4defd16ba0cf7fc2e7467b30cd943ef31ad40a2d0d73abdc8ad4a544a9a542",
    );

    val smooth: Boolean get() = this == HearthRoom60 || this == Winter60
    // The 60 fps loops are already encoded at their intended speed.
    val playbackRate: Float get() = if (smooth) 1f else 0.5f
    val downloadUrl: String get() = (if (smooth) smoothReleaseBase else ambientReleaseBase) + filename

    // These are the exact bundled files from before the move to on-demand media.
    fun archiveFor(status: Int): String? = if (!smooth && status == 404)
        "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + filename
    else null

    fun matchesDigest(bytes: Long, digestHex: String): Boolean =
        bytes == expectedBytes && digestHex.equals(sha256, ignoreCase = true)

    fun isAllowedRedirect(location: String): Boolean =
        if (smooth) smoothAsset.matches(location) else galleryRedirect(location)

    companion object {
        // Only the new videos are hosted in OtoHari. Keep gallery downloads scoped to Community.
        private val smoothAsset = Regex(
            """https://release-assets\.githubusercontent\.com/github-production-release-asset/1468177428/[a-fA-F0-9-]{36}\?[^#\\\s]+"""
        )

        fun forFireplace(festive: Boolean, downloaded: (AmbientScene) -> Boolean = { false }): AmbientScene {
            val preferred = if (festive) Winter60 else HearthRoom60
            return if (downloaded(preferred)) preferred else if (festive) Winter else HearthRoom
        }
    }
}

sealed interface AmbientDownloadState {
    data object NotDownloaded : AmbientDownloadState
    data class Downloading(val bytes: Long, val total: Long) : AmbientDownloadState {
        val fraction: Float get() = if (total <= 0L) 0f else (bytes.toFloat() / total).coerceIn(0f, 1f)
    }
    data object Downloaded : AmbientDownloadState
    data class Failed(val message: String) : AmbientDownloadState
}
