package app.otohari.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.WearCommand
import app.otohari.core.WearPlaybackSnapshot
import app.otohari.core.WearQueueItem

@Composable
fun WearQueueScreen(
    snapshot: WearPlaybackSnapshot,
    onCommand: (WearCommand) -> Unit,
) {
    val isRound = LocalConfiguration.current.isScreenRound
    val horizontalInset = if (isRound) 16.dp else 10.dp
    val verticalInset = if (isRound) 24.dp else 12.dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WearColors.Canvas),
    ) {
        if (snapshot.queue.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(wearRoundSafeInsets()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "Up Next",
                    color = WearColors.Accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Queue is empty",
                    color = WearColors.Muted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = horizontalInset,
                    end = horizontalInset,
                    top = verticalInset,
                    bottom = verticalInset + 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Up Next · ${snapshot.queue.size}",
                            color = WearColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                items(
                    items = snapshot.queue,
                    key = { "${it.index}:${it.id}" },
                ) { item ->
                    WearQueueRow(
                        item = item,
                        onClick = { onCommand(WearCommand.JumpToQueueIndex(item.index)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WearQueueRow(
    item: WearQueueItem,
    onClick: () -> Unit,
) {
    val bg = if (item.isCurrent) WearColors.Raised else WearColors.Surface
    val border = if (item.isCurrent) WearColors.Accent else WearColors.Line.copy(alpha = 0.45f)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bg,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, border, RoundedCornerShape(18.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .background(
                        color = if (item.isCurrent) WearColors.Accent else WearColors.Raised,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (item.isCurrent) "▶" else "${item.index + 1}",
                    color = if (item.isCurrent) WearColors.OnAccent else WearColors.Muted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title.ifBlank { "Untitled" },
                    color = if (item.isCurrent) WearColors.Accent else WearColors.Text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.artist.isNotBlank()) {
                    Text(
                        text = item.artist,
                        color = WearColors.Muted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
