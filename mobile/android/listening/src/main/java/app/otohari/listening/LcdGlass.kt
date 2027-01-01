package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.otohari.core.*

@Composable
internal fun LcdGlass(tiles: List<PlayerTile>) {
    if (tiles.none { it.lcd != null }) return
    val faces = remember(tiles) {
        tiles.groupBy { it.lcd }.mapNotNull { (tint, parts) ->
            tint?.let { Triple(it, parts, lcdEdges(parts)) }
        }
    }
    Canvas(Modifier.fillMaxSize().zIndex(-50.1f)) {
        val dx = size.width / 30
        val dy = size.height / 40
        for ((tint, parts, edges) in faces) {
            val base = rgb(tint.surface)
            val light = rgb(tint.ink)
            val shape = Path()
            for (t in parts) shape.addRect(Rect(dx*t.x, dy*t.y, dx*(t.x+t.w), dy*(t.y+t.h)))
            drawPath(shape, Brush.linearGradient(listOf(base, lerp(base, light, .075f), base)))
            clipPath(shape) {
                val shadow = Path()
                val highlight = Path()
                for (e in edges) {
                    val path = if (e.shadow) shadow else highlight
                    path.moveTo(dx*e.x, dy*e.y)
                    path.lineTo(dx*e.right, dy*e.bottom)
                }
                val w = minOf(3.dp.toPx(), dx * .35f, dy * .35f)
                drawPath(shadow, Color.Black.copy(.52f), style = Stroke(w*2, cap = StrokeCap.Square))
                drawPath(highlight, Color.White.copy(.19f), style = Stroke(w, cap = StrokeCap.Square))
                val step = maxOf(2f, 3.dp.toPx())
                var line = 0f
                while (line < size.height) {
                    drawLine(light.copy(.04f), Offset(0f, line), Offset(size.width, line), 1f)
                    line += step
                }
            }
        }
    }
}
