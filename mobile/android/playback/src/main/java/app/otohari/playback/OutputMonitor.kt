package app.otohari.playback

import app.otohari.core.audioDescription
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest

/** Observe the actual primary AudioTrack, never infer the route from connected devices.
 * The Smart Fade tail must not steal the output profile during a handoff. */
internal class OutputMonitor(private val changed: (AudioOutput) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private var closed = false
    private val listener = AudioRouting.OnRoutingChangedListener {
        if (it === track) refresh()
    }

    fun attach(next: AudioTrack) {
        main.post {
            if (closed || next === track) return@post
            detach()
            track = next
            runCatching { next.addOnRoutingChangedListener(listener, main) }
            refresh()
        }
    }

    private fun detach() {
        track?.let { runCatching { it.removeOnRoutingChangedListener(listener) } }
        track = null
    }

    fun close() {
        closed = true
        detach()
    }

    fun refresh() {
        val active = track ?: return
        // Android can return no route while starting or paused. Retain the last
        // calibration through a renderer rebuild until the new route is known.
        runCatching { active.output() }.getOrNull()?.let(changed)
    }

    private fun AudioTrack.output(): AudioOutput? {
        if (state != AudioTrack.STATE_INITIALIZED) return null
        val device = routedDevice ?: return null
        val original = device.productName?.toString().orEmpty()
        val product = original.trim()
        val address = if (Build.VERSION.SDK_INT >= 28)
            runCatching { device.address }.getOrNull().orEmpty() else ""
        val key = MessageDigest.getInstance("SHA-256")
            .digest((device.type.toString() + ":" + address.ifBlank { product }).toByteArray())
            .joinToString("") { "%02x".format(it) }
        val label = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
            else -> product.ifBlank { "Audio output" }
        }
        val encoding = when (audioFormat) {
            AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float PCM"
            AudioFormat.ENCODING_PCM_16BIT -> "16-bit PCM"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit PCM"
            AudioFormat.ENCODING_PCM_32BIT -> "32-bit PCM"
            else -> null
        }
        return AudioOutput(key, label, audioDescription(encoding, sampleRate, channelCount),
            EarlierEqualizer.routeId(device.type, address, original))
    }
}
