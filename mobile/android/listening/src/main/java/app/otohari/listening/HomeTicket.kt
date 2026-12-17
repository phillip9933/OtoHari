package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun HomeTicket(year: Int, open: () -> Unit, dismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(6.dp)
    Surface(Modifier.fillMaxWidth().padding(vertical = 6.dp).border(1.dp, lime, shape),
        shape = shape, color = scheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Open Your Year", onClick = open)
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(year.toString(), fontSize = 28.sp, fontWeight = FontWeight.Black, color = lime)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(color = actionFill, shape = RoundedCornerShape(3.dp)) {
                            Text("NEW", Modifier.padding(horizontal = 4.dp, vertical = 2.dp), fontSize = 10.sp,
                                lineHeight = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                                color = actionInk)
                        }
                        Text("Your year is ready", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Canvas(Modifier.weight(1f).height(12.dp)) {
                            for (i in 0 until 60) {
                                val x = size.width * i / 60
                                drawLine(scheme.onSurface.copy(alpha = .6f), Offset(x, 0f), Offset(x, size.height),
                                    size.width / 60 * (if (i % 7 in 2..4 || i % 3 == 0) .75f else .28f))
                            }
                        }
                        Text("Open", color = lime, style = MaterialTheme.typography.labelMedium)
                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(15.dp), tint = lime)
                    }
                }
            }
            IconButton(onClick = dismiss) {
                Icon(painterResource(R.drawable.oh_x), "Dismiss $year year in review", Modifier.size(20.dp))
            }
        }
    }
}
