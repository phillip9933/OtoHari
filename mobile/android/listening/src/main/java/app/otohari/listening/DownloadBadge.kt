package app.otohari.listening

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.DownloadState

internal const val GRID_CODEC_BADGES_KEY = "interface.grid_codec_badges"

private val BadgeBackdrop = Color(0xD9090E0B)
private val BadgeRingTrack = Color(0xFF263128)
private val BadgeLime = Color(0xFFB8EF64)
private val BadgeBorder = Color(0xFF4D604D)
private val BadgeTextLight = Color(0xFFF3F5EF)

internal fun showGridCodecBadges(context: Context): Boolean =
    context.getSharedPreferences("install", Context.MODE_PRIVATE)
        .getBoolean(GRID_CODEC_BADGES_KEY, true)

internal fun setShowGridCodecBadges(context: Context, enabled: Boolean) {
    context.getSharedPreferences("install", Context.MODE_PRIVATE)
        .edit()
        .putBoolean(GRID_CODEC_BADGES_KEY, enabled)
        .apply()
}

@Composable
internal fun rememberShowCodecBadges(): State<Boolean> {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("install", Context.MODE_PRIVATE) }
    val state = remember(prefs) { mutableStateOf(prefs.getBoolean(GRID_CODEC_BADGES_KEY, true)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == null || key == GRID_CODEC_BADGES_KEY) {
                state.value = sp.getBoolean(GRID_CODEC_BADGES_KEY, true)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}

internal fun albumDownloadRingState(
    downloadState: DownloadState?,
    albumId: String,
    tracks: List<Track> = emptyList()
): DownloadRingState? {
    if (downloadState == null || !downloadState.ready || albumId.isBlank()) return null
    val savedCount = downloadState.songs.count { it.track.albumId == albumId }
    val current = downloadState.current?.takeIf { downloadState.busy && it.albumId == albumId }
    val activeProgress = if (current != null) downloadState.progress.coerceIn(0f, 1f) else null
    val pendingCount = downloadState.unfinished.count { it.albumId == albumId && it.id != current?.id }
    val knownTotal = when {
        tracks.isNotEmpty() -> tracks.distinctBy { it.id }.size
        else -> downloadState.index?.members?.get("Album:$albumId")?.distinct()?.size ?: 0
    }
    return computeDownloadRingState(savedCount, knownTotal, activeProgress, pendingCount)
}

internal fun artistDownloadRingState(
    downloadState: DownloadState?,
    artistId: String,
    artistName: String = "",
    tracks: List<Track> = emptyList()
): DownloadRingState? {
    if (downloadState == null || !downloadState.ready || (artistId.isBlank() && artistName.isBlank())) return null
    fun Track.matchesArtist(): Boolean =
        (artistId.isNotBlank() && (this.artistId == artistId || this.albumArtistId == artistId)) ||
            (artistName.isNotBlank() && (this.artist.equals(artistName, ignoreCase = true) ||
                this.albumArtistName.equals(artistName, ignoreCase = true)))

    val savedCount = downloadState.songs.count { it.track.matchesArtist() }
    val current = downloadState.current?.takeIf { downloadState.busy && it.matchesArtist() }
    val activeProgress = if (current != null) downloadState.progress.coerceIn(0f, 1f) else null
    val pendingCount = downloadState.unfinished.count { it.matchesArtist() && it.id != current?.id }
    val knownTotal = when {
        tracks.isNotEmpty() -> tracks.distinctBy { it.id }.size
        artistId.isNotBlank() -> downloadState.index?.members?.get("Artist:$artistId")?.distinct()?.size ?: 0
        else -> 0
    }
    return computeDownloadRingState(savedCount, knownTotal, activeProgress, pendingCount)
}

internal fun collectionDownloadRingState(
    downloadState: DownloadState?,
    pin: Pin,
    tracks: List<Track> = emptyList()
): DownloadRingState? = when (pin.kind) {
    Kind.Album -> albumDownloadRingState(downloadState, pin.id, tracks)
    Kind.Artist -> artistDownloadRingState(downloadState, pin.id, pin.title, tracks)
    else -> null
}

internal fun codecBadgeForPick(
    pick: Pick,
    downloadState: DownloadState?,
    compact: Boolean = true
): String? {
    formatCodecBadge(pick.tracks, compact)?.let { return it }
    formatCodecBadge(
        pick.pin.format,
        pick.pin.sourceAudio?.depth,
        pick.pin.sourceAudio?.sampleRate,
        pick.pin.sourceAudio?.bitrate,
        compact
    )?.let { return it }
    if (downloadState != null && pick.pin.kind == Kind.Album && pick.pin.id.isNotBlank()) {
        val localTracks = downloadState.songs.asSequence()
            .filter { it.track.albumId == pick.pin.id }
            .map { it.track }
            .toList()
        return formatCodecBadge(localTracks, compact)
    }
    return null
}

internal fun codecBadgeForTrack(track: Track, compact: Boolean = false): String? =
    formatCodecBadge(
        track.format,
        track.sourceAudio?.depth,
        track.sourceAudio?.sampleRate,
        track.sourceAudio?.bitrate,
        compact
    )

private fun isLosslessBadge(label: String): Boolean {
    val upper = label.uppercase()
    return "FLAC" in upper || "ALAC" in upper || "PCM" in upper || "AIFF" in upper || "DSD" in upper || "24-BIT" in upper || "32-BIT" in upper
}

@Composable
internal fun DownloadProgressRing(
    state: DownloadRingState,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    val animatedFraction by animateFloatAsState(
        targetValue = state.fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 240),
        label = "downloadRing"
    )
    val label = when {
        state.complete -> "Downloaded"
        state.active -> "Downloading ${(animatedFraction * 100).toInt()}%"
        else -> "Partially downloaded ${(animatedFraction * 100).toInt()}%"
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(BadgeBackdrop)
            .then(
                if (state.complete) Modifier.border(1.25.dp, BadgeLime.copy(alpha = 0.85f), CircleShape)
                else Modifier
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        if (state.complete) {
            Icon(
                painter = painterResource(R.drawable.oh_check),
                contentDescription = null,
                modifier = Modifier.size(size * 0.56f),
                tint = BadgeLime
            )
        } else {
            Canvas(Modifier.fillMaxSize().padding(2.5.dp)) {
                val stroke = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                drawArc(
                    color = BadgeRingTrack,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = stroke
                )
                drawArc(
                    color = BadgeLime,
                    startAngle = -90f,
                    sweepAngle = (360f * animatedFraction).coerceAtLeast(10f),
                    useCenter = false,
                    style = stroke
                )
            }
        }
    }
}

@Composable
internal fun CodecBadgePill(
    label: String,
    modifier: Modifier = Modifier,
    subtle: Boolean = false
) {
    val lossless = remember(label) { isLosslessBadge(label) }
    val borderColor = if (lossless) BadgeLime.copy(alpha = if (subtle) 0.35f else 0.55f)
    else BadgeBorder.copy(alpha = 0.7f)
    val textColor = if (lossless) BadgeLime else BadgeTextLight
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = BadgeBackdrop,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
            color = textColor,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun BoxScope.ArtDownloadAndCodecBadges(
    ring: DownloadRingState?,
    codec: String?,
    modifier: Modifier = Modifier
) {
    if (ring == null && codec == null) return
    Row(
        modifier = modifier
            .align(Alignment.TopStart)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (ring != null) DownloadProgressRing(ring, size = 22.dp)
        if (codec != null) CodecBadgePill(codec)
    }
}
