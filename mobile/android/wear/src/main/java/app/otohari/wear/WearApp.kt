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
import app.otohari.core.WearLibrary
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

sealed interface WatchLibrary {
    data object Closed : WatchLibrary
    data object Loading : WatchLibrary
    data object Starting : WatchLibrary
    data object Started : WatchLibrary
    data class Loaded(val page: WearLibrary.Selection) : WatchLibrary
    data class Error(val message: String) : WatchLibrary
}

data class WearWatchUiState(
    val snapshot: WearPlaybackSnapshot = WearPlaybackSnapshot.Empty,
    val connection: WearConnectionState = WearConnectionState.Disconnected,
    val lastSyncAtMs: Long = 0L,
    val library: WatchLibrary = WatchLibrary.Closed,
)

/**
 * Watch-side companion client decoupling the Wear Compose UI from Play Services DataLayer.
 */
interface WearWatchClient {
    val state: StateFlow<WearWatchUiState>
    fun send(command: WearCommand)
    fun browse()
    fun select(index: Int)
    fun closeLibrary()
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

    var sendLibrary: ((String, String) -> Unit)? = null
    private var pending: String? = null

    override fun browse() = request(WearLibrary.OPEN, WatchLibrary.Loading)

    override fun select(index: Int) {
        val page = (state.value.library as? WatchLibrary.Loaded)?.page ?: return
        request(page.command(index) ?: return, WatchLibrary.Starting)
    }

    private fun request(payload: String, next: WatchLibrary) {
        if (state.value.connection != WearConnectionState.Connected || pending != null) return
        val sender = sendLibrary ?: return
        val id = java.util.UUID.randomUUID().toString()
        pending = id
        mutableState.value = state.value.copy(library = next)
        sender(id, payload)
    }

    fun onLibraryResponse(id: String, body: String) {
        if (pending != id) return
        pending = null
        val library = when {
            body == WearLibrary.OFFLINE -> WatchLibrary.Error("Phone is offline")
            body == WearLibrary.STALE -> WatchLibrary.Error("Refresh to play")
            body == WearLibrary.PLAYING && state.value.library == WatchLibrary.Starting -> WatchLibrary.Started
            state.value.library == WatchLibrary.Loading -> WearLibrary.decode(body)?.let { WatchLibrary.Loaded(it) }
            else -> null
        }
        mutableState.value = state.value.copy(library = library ?: WatchLibrary.Error("Check OtoHari on your phone"))
    }

    override fun closeLibrary() {
        pending = null
        mutableState.value = state.value.copy(library = WatchLibrary.Closed)
    }

    override fun onSnapshotJson(json: String) {
        val decoded = WearCodec.decodeSnapshot(json) ?: return
        if (decoded == WearPlaybackSnapshot.Empty) closeLibrary()
        mutableState.value = state.value.copy(
            snapshot = decoded,
            connection = WearConnectionState.Connected,
            lastSyncAtMs = clock(),
        )
    }

    override fun setConnected(connected: Boolean) {
        if (!connected) pending = null
        mutableState.value = if (connected) mutableState.value.copy(connection = WearConnectionState.Connected)
            else WearWatchUiState()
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

    LaunchedEffect(pagerState.settledPage) {
        if (pagerState.settledPage != 2) client.closeLibrary()
    }
    LaunchedEffect(uiState.library) {
        when (uiState.library) {
            WatchLibrary.Started -> {
                pagerState.animateScrollToPage(0)
                client.closeLibrary()
            }
            is WatchLibrary.Loaded -> {
                delay(WearLibrary.LIFETIME_MS)
                client.closeLibrary()
            }
            else -> Unit
        }
    }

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
                    browse = client::browse,
                    close = client::closeLibrary,
                    select = client::select,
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
