package app.otohari.core

private const val ambientReleaseBase = "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/"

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
    );

    val downloadUrl: String get() = ambientReleaseBase + filename

    // These are the exact bundled files from before the move to on-demand media.
    fun archiveFor(status: Int): String? = if (status == 404)
        "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + filename
    else null

    fun matchesDigest(bytes: Long, digestHex: String): Boolean =
        bytes == expectedBytes && digestHex.equals(sha256, ignoreCase = true)

    companion object {
        fun forFireplace(festive: Boolean): AmbientScene = if (festive) Winter else HearthRoom

        fun isAllowedRedirect(location: String): Boolean = galleryRedirect(location)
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
