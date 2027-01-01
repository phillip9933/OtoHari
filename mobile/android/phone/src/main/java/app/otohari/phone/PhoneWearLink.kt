package app.otohari.phone

import android.content.Context
import android.os.SystemClock
import app.otohari.core.*
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable

/** Live messages only. No queued commands, persistent song data or unsolicited fan-out. */
internal class PhoneWearLink(context: Context) : WearTransport, MessageClient.OnMessageReceivedListener {
    private val client = Wearable.getMessageClient(context)
    private var receiver: WearCommandListener? = null
    private var library: WearLibraryListener? = null
    private val viewers = mutableMapOf<String, Long>()

    override fun setCommandListener(listener: WearCommandListener?) {
        if (receiver == null && listener != null) client.addListener(this)
        if (listener == null) {
            client.removeListener(this)
            viewers.clear()
        }
        receiver = listener
    }

    override fun setLibraryListener(listener: WearLibraryListener?) {
        library = listener
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.data.size > WearCodec.MAX_COMMAND_CHARS) return
        val now = SystemClock.elapsedRealtime()
        val node = event.sourceNodeId
        if (event.path.startsWith(WearLibrary.REQUEST)) {
            if (event.data.size > 128 || (viewers[node] ?: 0L) <= now) return
            val id = event.path.removePrefix(WearLibrary.REQUEST)
            if (!WearLibrary.requestID.matches(id)) return
            val handler = library ?: return
            handler.onRequest(node, event.data.decodeToString()) { response ->
                if (library === handler && (viewers[node] ?: 0L) > SystemClock.elapsedRealtime()) {
                    client.sendMessage(node, WearLibrary.RESPONSE + id, response.encodeToByteArray())
                }
            }
            return
        }
        if (event.path != WearCodec.COMMAND_PATH) return
        val command = event.data.decodeToString()
        val decoded = WearCodec.decodeCommand(command) ?: return
        if (decoded == WearCommand.RequestSync) viewers[node] = now + 35_000L
        if ((viewers[node] ?: 0L) > now) receiver?.onCommand(command)
    }

    override fun publishSnapshot(json: String) {
        val now = SystemClock.elapsedRealtime()
        viewers.entries.removeAll { it.value <= now }
        if (viewers.isEmpty()) return
        val data = json.encodeToByteArray()
        for ((node, expires) in viewers.toMap()) {
            client.sendMessage(node, WearCodec.SNAPSHOT_PATH, data).addOnFailureListener {
                if (viewers[node] == expires) viewers.remove(node)
            }
        }
    }
}
