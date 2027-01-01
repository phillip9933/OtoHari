package app.otohari.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.os.Handler
import android.os.Looper
import app.otohari.core.WearLibrary
import app.otohari.core.WearCodec
import app.otohari.core.WearCommand
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable

class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OtoHariWearTheme {
                WearApp()
            }
        }
    }

    private val messages by lazy { Wearable.getMessageClient(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val client = WearClientRegistry.defaultClient
    private var peer: String? = null
    private var generation = 0
    private var active = false
    private val timeout = Runnable {
        peer = null
        client.setConnected(false)
    }
    private val listener = MessageClient.OnMessageReceivedListener { event ->
        if (active && event.sourceNodeId == peer && event.path.startsWith(WearLibrary.RESPONSE) &&
            event.data.size <= WearLibrary.MAX_BYTES) {
            client.onLibraryResponse(event.path.removePrefix(WearLibrary.RESPONSE), event.data.decodeToString())
        }
        if (active && event.path == WearCodec.SNAPSHOT_PATH && event.data.size <= 100_000 &&
            (peer == null || peer == event.sourceNodeId)) {
            val json = event.data.decodeToString()
            if (WearCodec.decodeSnapshot(json) != null) {
                peer = event.sourceNodeId
                handler.removeCallbacks(timeout)
                client.onSnapshotJson(json)
            }
        }
    }

    private fun sync() {
        if (!active) return
        val current = generation
        handler.postDelayed(timeout, 6_000L)
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            if (!active || generation != current) return@addOnSuccessListener
            val request = WearCodec.encodeCommand(WearCommand.RequestSync).encodeToByteArray()
            for (node in nodes) messages.sendMessage(node.id, WearCodec.COMMAND_PATH, request)
        }
        handler.postDelayed(::sync, 15_000L)
    }

    override fun onStart() {
        super.onStart()
        active = true
        val current = ++generation
        client.setOutgoingCommandSender { command ->
            peer?.let { node -> messages.sendMessage(node, WearCodec.COMMAND_PATH, command.encodeToByteArray()) }
        }
        client.sendLibrary = { id, command ->
            val failed = Runnable { client.onLibraryResponse(id, WearLibrary.UNAVAILABLE) }
            handler.postDelayed(failed, 12_000L)
            peer?.let { node ->
                messages.sendMessage(node, WearLibrary.REQUEST + id, command.encodeToByteArray())
                    .addOnFailureListener { failed.run() }
            } ?: failed.run()
        }
        messages.addListener(listener).addOnSuccessListener {
            if (active && generation == current) sync()
        }
    }

    override fun onStop() {
        active = false
        generation++
        handler.removeCallbacksAndMessages(null)
        messages.removeListener(listener)
        client.setOutgoingCommandSender(null)
        client.sendLibrary = null
        timeout.run()
        super.onStop()
    }
}
