package app.otohari.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** OtoHari Dark palette tokens matching mobile/scripts/check-design.mjs and DeviceTheme.kt. */
object WearColors {
    val Canvas = Color(0xFF090E0B)
    val Surface = Color(0xFF121913)
    val Raised = Color(0xFF263128)
    val Text = Color(0xFFF3F5EF)
    val Muted = Color(0xFFBAC9B8)
    val Accent = Color(0xFFB8EF64)
    val OnAccent = Color(0xFF121A12)
    val Line = Color(0xFF4D604D)
}

private val OtoHariWearScheme = darkColorScheme(
    primary = WearColors.Accent,
    onPrimary = WearColors.OnAccent,
    secondary = WearColors.Raised,
    onSecondary = WearColors.Text,
    background = WearColors.Canvas,
    onBackground = WearColors.Text,
    surface = WearColors.Surface,
    onSurface = WearColors.Text,
    surfaceVariant = WearColors.Raised,
    onSurfaceVariant = WearColors.Muted,
    outline = WearColors.Line,
)

@Composable
fun OtoHariWearTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OtoHariWearScheme,
        content = content,
    )
}

@Composable
fun wearRoundSafeInsets(extraVertical: Dp = 0.dp): PaddingValues {
    val isRound = LocalConfiguration.current.isScreenRound
    return if (isRound) {
        PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = 18.dp + extraVertical,
            bottom = 18.dp + extraVertical,
        )
    } else {
        PaddingValues(
            start = 10.dp,
            end = 10.dp,
            top = 10.dp + extraVertical,
            bottom = 10.dp + extraVertical,
        )
    }
}

fun formatWearTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}

enum class WearIconKind {
    Play,
    Pause,
    Previous,
    Next,
    HeartOutline,
    HeartFilled,
    StarOutline,
    StarFilled,
    Radio,
    Sync,
}

@Composable
fun WearGlyph(
    kind: WearIconKind,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        fun pt(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, stroke: Float = 2f) {
            drawLine(tint, pt(x1, y1), pt(x2, y2), stroke * unit, StrokeCap.Round)
        }

        val mirrored = kind == WearIconKind.Previous
        scale(if (mirrored) -1f else 1f, 1f) {
            when (kind) {
                WearIconKind.Play -> {
                    drawPath(
                        path = Path().apply {
                            moveTo(7f * unit, 4.5f * unit)
                            lineTo(19.5f * unit, 12f * unit)
                            lineTo(7f * unit, 19.5f * unit)
                            close()
                        },
                        color = tint,
                        style = Fill,
                    )
                }
                WearIconKind.Pause -> {
                    line(8f, 5.5f, 8f, 18.5f, stroke = 3.6f)
                    line(16f, 5.5f, 16f, 18.5f, stroke = 3.6f)
                }
                WearIconKind.Previous, WearIconKind.Next -> {
                    drawPath(
                        path = Path().apply {
                            moveTo(5f * unit, 5f * unit)
                            lineTo(15.5f * unit, 12f * unit)
                            lineTo(5f * unit, 19f * unit)
                            close()
                        },
                        color = tint,
                        style = Fill,
                    )
                    line(18.5f, 5.5f, 18.5f, 18.5f, stroke = 2.4f)
                }
                WearIconKind.HeartOutline, WearIconKind.HeartFilled -> {
                    val heart = Path().apply {
                        moveTo(12f * unit, 20.5f * unit)
                        cubicTo(-6f * unit, 9f * unit, 7f * unit, 0f * unit, 12f * unit, 7.2f * unit)
                        cubicTo(17f * unit, 0f * unit, 30f * unit, 9f * unit, 12f * unit, 20.5f * unit)
                        close()
                    }
                    drawPath(
                        path = heart,
                        color = tint,
                        style = if (kind == WearIconKind.HeartFilled) Fill else Stroke(2f * unit),
                    )
                }
                WearIconKind.StarOutline, WearIconKind.StarFilled -> {
                    val star = Path()
                    val cx = 12f * unit
                    val cy = 12f * unit
                    val outer = 9.5f * unit
                    val inner = 4.2f * unit
                    for (i in 0 until 10) {
                        val radius = if (i % 2 == 0) outer else inner
                        val angle = (-PI / 2.0) + i * (PI / 5.0)
                        val x = cx + (radius * cos(angle)).toFloat()
                        val y = cy + (radius * sin(angle)).toFloat()
                        if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
                    }
                    star.close()
                    drawPath(
                        path = star,
                        color = tint,
                        style = if (kind == WearIconKind.StarFilled) Fill else Stroke(1.8f * unit),
                    )
                }
                WearIconKind.Radio -> {
                    drawCircle(tint, 2.5f * unit, pt(12f, 12f))
                    for (r in listOf(6f, 9.5f)) {
                        for (angle in listOf(-45f, 135f)) {
                            drawArc(
                                color = tint,
                                startAngle = angle,
                                sweepAngle = 90f,
                                useCenter = false,
                                topLeft = pt(12f - r, 12f - r),
                                size = Size(r * 2f * unit, r * 2f * unit),
                                style = Stroke(1.8f * unit, cap = StrokeCap.Round),
                            )
                        }
                    }
                }
                WearIconKind.Sync -> {
                    drawArc(
                        color = tint,
                        startAngle = -55f,
                        sweepAngle = 295f,
                        useCenter = false,
                        topLeft = pt(4f, 4f),
                        size = Size(16f * unit, 16f * unit),
                        style = Stroke(2f * unit, cap = StrokeCap.Round),
                    )
                    line(13.5f, 4f, 17f, 4f, stroke = 2f)
                    line(17f, 4f, 17f, 7.5f, stroke = 2f)
                }
            }
        }
    }
}
