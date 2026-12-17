package app.otohari.core

import app.otohari.core.EarlierDownloads.Companion.earlierTrack
import java.io.File
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Read-only conversion of the phone's SavedQueue archive. Only the loaded window
 * is portable. Never follow an old URL, persist a credential or resume automatically. */
@ConsistentCopyVisibility
data class EarlierQueue private constructor(
    val previous: Boolean, private val revision: UUID, val snapshot: QueueSnapshot, val window: Boolean
) {
    val name get() = if (previous) "Previous play queue" else "Earlier play queue"
    val current get() = snapshot.tracks[snapshot.index]

    companion object {
        private const val FILE = "playback-queue.v1"
        private const val CURSOR = "playback-cursor.v1"

        // AtomicFile uses the backup when both files exist. Do not rename or remove either.
        private fun source(root: File, name: String): File {
            val backup = File(root, "$name.bak")
            return if (backup.exists()) backup else File(root, name)
        }

        internal fun exists(root: File) = source(root, FILE).isFile

        private fun decrypt(root: File, name: String, key: SecretKeySpec, limit: Int): JSONObject {
            val file = source(root.canonicalFile, name)
            require(file.canonicalFile == file && file.isFile)
            val size = file.length()
            require(size in 29L..(limit + 28L))
            val bytes = ByteArray(size.toInt())
            java.io.DataInputStream(file.inputStream()).use {
                it.readFully(bytes)
                require(it.read() == -1)
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(name.toByteArray())
            return JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString(throwOnInvalidSequence = true))
        }

        internal fun read(root: File, base: HttpUrl, owner: String, token: String): List<EarlierQueue> {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
            val key = SecretKeySpec(mac.doFinal(("DroppedNeedle Android playback v1\u0000" + base).toByteArray()), "AES")
            val record = runCatching { decrypt(root, FILE, key, QueueSnapshot.MAX_BYTES * 2) }.getOrNull()
                ?: return emptyList()
            if (record.opt("userId") != owner) return emptyList()
            val cursor = runCatching { decrypt(root, CURSOR, key, 1024 * 1024) }.getOrNull()
                ?.takeIf { it.opt("revision") == record.opt("revision") && it.opt("userId") == owner }
            return listOfNotNull(
                runCatching { convert(record, cursor, base, false) }.getOrNull(),
                record.optJSONObject("previousQueue")?.takeIf { it.opt("userId") == owner }?.let {
                    runCatching { convert(it, null, base, true) }.getOrNull()
                }
            )
        }

        private fun integer(value: Any): Long = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException()
        }

        private fun JSONObject.indices(key: String, size: Int): List<Int>? {
            if (!has(key)) return null
            val array = getJSONArray(key)
            require(array.length() <= size)
            return List(array.length()) { integer(array.get(it)).also { n -> require(n in 0L until size.toLong()) }.toInt() }
                .also { require(it.distinct().size == it.size) }
        }

        private fun convert(record: JSONObject, latest: JSONObject?, base: HttpUrl, previous: Boolean): EarlierQueue {
            val revision = UUID.fromString(record.get("revision") as String)
            val rows = record.getJSONArray("tracks")
            val size = rows.length()
            require(size in 1..QueueSnapshot.RESTORE_LIMIT)
            val tracks = List(size) { i ->
                val row = rows.getJSONObject(i)
                val id = identifier(row.get("id") as String)
                require(id.none(Char::isISOControl))
                val endpoint = base.newBuilder().addPathSegments("api/v3/stream/local").addPathSegment(id).build()
                val saved = (row.get("streamUrl") as String).toHttpUrl()
                require(saved.newBuilder().query(null).fragment(null).build() == endpoint)
                row.earlierTrack(id)
            }
            val ranks = record.indices("shuffleOrder", size)
            require(ranks == null || ranks.size == size)
            fun position(cursor: JSONObject): QueueSnapshot {
                val index = integer(cursor.get("index")).also { require(it in 0L until size.toLong()) }.toInt()
                val ms = integer(cursor.get("position")).also { require(it in 0L..604800000L) }
                val repeat = integer(cursor.get("repeat")).also { require(it in 0L..2L) }.toInt()
                val picks = cursor.indices("upNext", size).orEmpty().toSet()
                val order = UpcomingOrder(ranks != null, List(size) { i ->
                    if (i in picks && i > index) -1 else (ranks?.get(i) ?: i) + 1
                })
                return QueueSnapshot(tracks, index, ms, repeat, null, order.snapshot())
            }
            val state = latest?.let { runCatching { position(it) }.getOrNull() } ?: position(record)
            state.encode(named = true)
            return EarlierQueue(previous, revision, state, !record.isNull("continuation"))
        }
    }
}
