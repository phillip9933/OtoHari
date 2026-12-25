package app.otohari.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.GuestDJMode
import app.otohari.core.WearCommand
import app.otohari.core.WearPlaybackSnapshot

@Composable
fun WearNowPlayingScreen(
    snapshot: WearPlaybackSnapshot,
    nowMs: Long,
    connection: WearConnectionState,
    onCommand: (WearCommand) -> Unit,
    onOpenQuickMix: () -> Unit,
) {
    var showRatingPicker by remember { mutableStateOf(false) }
    val hasTrack = snapshot.trackId.isNotEmpty()
    val progress = snapshot.progress(nowMs)
    val projectedMs = snapshot.projectedPositionMs(nowMs)
    val activeDj = GuestDJMode.restore(snapshot.guestDj)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WearColors.Canvas),
    ) {
        // Bezel-hugging circular progress ring for round watches.
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
        ) {
            val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = WearColors.Raised,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke,
            )
            if (hasTrack && progress > 0f) {
                drawArc(
                    color = WearColors.Accent,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    style = stroke,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(wearRoundSafeInsets(extraVertical = 2.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top status + Track title / artist
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val badgeText = when {
                    activeDj.active -> activeDj.label
                    connection == WearConnectionState.Connected -> "OtoHari"
                    connection == WearConnectionState.Syncing -> "Syncing…"
                    else -> "Phone Idle"
                }
                Text(
                    text = badgeText,
                    color = if (activeDj.active) WearColors.Accent else WearColors.Muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (hasTrack) snapshot.title.ifBlank { "Untitled" } else "Nothing Playing",
                    color = WearColors.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (hasTrack) snapshot.artist.ifBlank { snapshot.album } else "Tap Sync or start on phone",
                    color = WearColors.Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }

            // Linear progress bar + timestamp readout
            if (hasTrack && snapshot.durationMs > 0L) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = WearColors.Accent,
                        trackColor = WearColors.Raised,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${formatWearTime(projectedMs)} / ${formatWearTime(snapshot.durationMs)}",
                        color = WearColors.Muted,
                        fontSize = 9.sp,
                    )
                }
            }

            // Primary transport: Previous · Play/Pause · Next
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WearCircleButton(
                    label = "Previous",
                    enabled = snapshot.canPrevious,
                    background = WearColors.Raised,
                    sizeDp = 38,
                    onClick = { onCommand(WearCommand.Previous) },
                ) {
                    WearGlyph(
                        kind = WearIconKind.Previous,
                        tint = if (snapshot.canPrevious) WearColors.Text else WearColors.Line,
                        modifier = Modifier.size(18.dp),
                    )
                }

                WearCircleButton(
                    label = if (snapshot.isPlaying) "Pause" else "Play",
                    enabled = hasTrack,
                    background = if (hasTrack) WearColors.Accent else WearColors.Raised,
                    sizeDp = 50,
                    onClick = { onCommand(WearCommand.PlayPause) },
                ) {
                    WearGlyph(
                        kind = if (snapshot.isPlaying) WearIconKind.Pause else WearIconKind.Play,
                        tint = if (hasTrack) WearColors.OnAccent else WearColors.Muted,
                        modifier = Modifier.size(22.dp),
                    )
                }

                WearCircleButton(
                    label = "Next",
                    enabled = snapshot.canNext,
                    background = WearColors.Raised,
                    sizeDp = 38,
                    onClick = { onCommand(WearCommand.Next) },
                ) {
                    WearGlyph(
                        kind = WearIconKind.Next,
                        tint = if (snapshot.canNext) WearColors.Text else WearColors.Line,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Secondary row: Favorite · Rating · Radio/DJ
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WearCircleButton(
                    label = if (snapshot.isFavorite) "Remove favorite" else "Favorite",
                    enabled = hasTrack,
                    background = if (snapshot.isFavorite) WearColors.Accent else WearColors.Surface,
                    borderColor = if (snapshot.isFavorite) WearColors.Accent else WearColors.Line,
                    sizeDp = 32,
                    onClick = { onCommand(WearCommand.ToggleFavorite) },
                ) {
                    WearGlyph(
                        kind = if (snapshot.isFavorite) WearIconKind.HeartFilled else WearIconKind.HeartOutline,
                        tint = if (snapshot.isFavorite) WearColors.OnAccent else WearColors.Text,
                        modifier = Modifier.size(15.dp),
                    )
                }

                Surface(
                    onClick = { if (hasTrack) showRatingPicker = true },
                    enabled = hasTrack,
                    shape = RoundedCornerShape(16.dp),
                    color = if (snapshot.rating > 0) WearColors.Raised else WearColors.Surface,
                    modifier = Modifier
                        .height(32.dp)
                        .border(
                            1.dp,
                            if (snapshot.rating > 0) WearColors.Accent else WearColors.Line,
                            RoundedCornerShape(16.dp),
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WearGlyph(
                            kind = if (snapshot.rating > 0) WearIconKind.StarFilled else WearIconKind.StarOutline,
                            tint = if (snapshot.rating > 0) WearColors.Accent else WearColors.Text,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = if (snapshot.rating > 0) "${snapshot.rating}" else "Rate",
                            color = WearColors.Text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                WearCircleButton(
                    label = if (hasTrack) "Start radio" else "Quick mix",
                    enabled = true,
                    background = if (activeDj.active) WearColors.Raised else WearColors.Surface,
                    borderColor = if (activeDj.active) WearColors.Accent else WearColors.Line,
                    sizeDp = 32,
                    onClick = {
                        if (hasTrack) onCommand(WearCommand.StartRadio) else onOpenQuickMix()
                    },
                ) {
                    WearGlyph(
                        kind = if (hasTrack) WearIconKind.Radio else WearIconKind.Sync,
                        tint = if (activeDj.active) WearColors.Accent else WearColors.Text,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        if (showRatingPicker) {
            WearRatingOverlay(
                trackTitle = snapshot.title,
                currentRating = snapshot.rating,
                onSelect = { stars ->
                    onCommand(WearCommand.SetRating(stars))
                    showRatingPicker = false
                },
                onDismiss = { showRatingPicker = false },
            )
        }
    }
}

@Composable
private fun WearRatingOverlay(
    trackTitle: String,
    currentRating: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WearColors.Canvas.copy(alpha = 0.96f))
            .padding(wearRoundSafeInsets()),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Rate Track",
                color = WearColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (trackTitle.isNotBlank()) {
                Text(
                    text = trackTitle,
                    color = WearColors.Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (star in 1..5) {
                    val lit = star <= currentRating
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (lit) WearColors.Raised else WearColors.Surface)
                            .clickable { onSelect(star) }
                            .semantics {
                                role = Role.Button
                                contentDescription = "$star stars"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        WearGlyph(
                            kind = if (lit) WearIconKind.StarFilled else WearIconKind.StarOutline,
                            tint = if (lit) WearColors.Accent else WearColors.Muted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (currentRating > 0) {
                    Surface(
                        onClick = { onSelect(0) },
                        shape = RoundedCornerShape(14.dp),
                        color = WearColors.Raised,
                    ) {
                        Text(
                            text = "Clear",
                            color = WearColors.Text,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                Surface(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    color = WearColors.Surface,
                    modifier = Modifier.border(1.dp, WearColors.Line, RoundedCornerShape(14.dp)),
                ) {
                    Text(
                        text = "Cancel",
                        color = WearColors.Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WearCircleButton(
    label: String,
    enabled: Boolean,
    background: androidx.compose.ui.graphics.Color,
    sizeDp: Int,
    borderColor: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = background,
        modifier = Modifier
            .size(sizeDp.dp)
            .let { mod ->
                if (borderColor != null) mod.border(1.dp, borderColor, CircleShape) else mod
            }
            .semantics {
                role = Role.Button
                contentDescription = label
            },
    ) {
        Box(contentAlignment = Alignment.Center, content = content)
    }
}
