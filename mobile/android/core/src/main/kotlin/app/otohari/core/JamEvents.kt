package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okio.BufferedSource

/** DN emits a multiplexed stream. Only use event names to invalidate a Jam.
 * No data field, including partial queue changes, can directly authorize playback. */
internal fun readJamEvents(source: BufferedSource, active: () -> Boolean, wake: () -> Unit) =
    readEvents(source, active, false, wake)

internal fun readEvents(source: BufferedSource, active: () -> Boolean, library: Boolean, wake: () -> Unit) {
    var relevant = false
    while (active() && !source.exhausted()) {
        val line = source.readUtf8LineStrict(1_048_576)
        if (line.startsWith("event:")) {
            relevant = when (line.substringAfter(':').trim()) {
                "stream.hello", "jam_changed", "jam_notice" -> !library
                "library_changed" -> library
                else -> false
            }
        } else if (line.isEmpty() && relevant) {
            relevant = false
            wake()
        }
    }
}

fun DroppedNeedle.Session.jamEvents() = changes(false)
fun DroppedNeedle.Session.libraryEvents() = changes(true)

private fun DroppedNeedle.Session.changes(library: Boolean) = callbackFlow<Unit> {
    val call = liveJamCall() ?: run { close(); return@callbackFlow }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { close() }
        override fun onResponse(call: Call, response: Response) {
            try {
                response.use {
                    if (it.code != 200 || it.header("Content-Type")?.substringBefore(';')?.trim() != "text/event-stream") return
                    val source = it.body?.source() ?: return
                    readEvents(source, { !call.isCanceled() && !offlineOnly }, library) { trySend(Unit) }
                }
            } catch (_: IOException) { /* A proxy may close the stream. Fall back to reads. */ }
            finally { close() }
        }
    })
    awaitClose { call.cancel() }
}.conflate()
