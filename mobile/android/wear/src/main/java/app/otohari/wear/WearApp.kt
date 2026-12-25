package app.otohari.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.WearCodec
import app.otohari.core.WearCommand
import app.otohari.core.WearPlaybackSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class WearConnectionState {
    Disconnected,
    Syncing,
    Connected,
}

data class WearWatchUiState(
    val snapshot: WearPlaybackSnapshot = WearPlaybackSnapshot.Empty,
    val connection: WearConnectionState = WearConnectionState.Disconnected,
    val lastSyncAtMs: Long = 0L,
)

/**
 * Watch-side companion client decoupling the Wear Compose UI from Play Services DataLayer.
 */
interface WearWatchClient {
    val state: StateFlow<WearWatchUiState>
    fun send(command: WearCommand)
    fun onSnapshotJson(json: String)
    fun setConnected(connected: Boolean)
}

class LocalWearWatchClient(
    private val clock: () -> Long = System::currentTimeMillis,
) : WearWatchClient {
    private val mutableState = MutableStateFlow(WearWatchUiState())
    override val state: StateFlow<WearWatchUiState> = mutableState.asStateFlow()

    @Volatile
    private var commandSender: ((String) -> Unit)? = null

    fun setOutgoingCommandSender(sender: ((String) -> Unit)?) {
        commandSender = sender
    }

    override fun send(command: WearCommand) {
        val payload = WearCodec.encodeCommand(command)
        if (command == WearCommand.RequestSync && mutableState.value.connection == WearConnectionState.Disconnected) {
            mutableState.value = mutableState.value.copy(connection = WearConnectionState.Syncing)
        }
        commandSender?.invoke(payload)
    }

    override fun onSnapshotJson(json: String) {
        val decoded = WearCodec.decodeSnapshot(json) ?: return
        mutableState.value = WearWatchUiState(
            snapshot = decoded,
            connection = WearConnectionState.Connected,
            lastSyncAtMs = clock(),
        )
    }

    override fun setConnected(connected: Boolean) {
        val current = mutableState.value
        mutableState.value = current.copy(
            connection = if (connected) WearConnectionState.Connected else WearConnectionState.Disconnected,
        )
    }
}

object WearClientRegistry {
    val defaultClient: LocalWearWatchClient = LocalWearWatchClient()

    @Volatile
    var client: WearWatchClient = defaultClient
}

@Composable
fun WearApp(client: WearWatchClient = WearClientRegistry.client) {
    val uiState by client.state.collectAsState()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val scope = rememberCoroutineScope()

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(uiState.snapshot.isPlaying, uiState.snapshot.trackId, uiState.snapshot.updatedAtMs) {
        nowMs = System.currentTimeMillis()
        while (uiState.snapshot.isPlaying) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WearColors.Canvas),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                0 -> WearNowPlayingScreen(
                    snapshot = uiState.snapshot,
                    nowMs = nowMs,
                    connection = uiState.connection,
                    onCommand = client::send,
                    onOpenQuickMix = { scope.launch { pagerState.animateScrollToPage(2) } },
                )
                1 -> WearQueueScreen(
                    snapshot = uiState.snapshot,
                    onCommand = client::send,
                )
                else -> WearLibraryScreen(
                    uiState = uiState,
                    onCommand = client::send,
                )
            }
        }

        // Subtle bezel-safe page indicator dots at bottom center.
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { index ->
                val selected = pagerState.currentPage == index
                Box(
                    modifier = Modifier
                        .size(if (selected) 6.dp else 4.dp)
                        .background(
                            color = if (selected) WearColors.Accent else WearColors.Line,
                            shape = CircleShape,
                        ),
                )
            }
        }
    }
}
