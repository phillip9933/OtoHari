package app.otohari.core

import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

data class QueueName(val id: UUID, val name: String, val count: Int)

/** A small summary and one validated snapshot per file, replaced together on rename. */
class SavedQueues(private val root: File, owner: String) {
    private val directory: File
    init {
        val key = owner.substringAfterLast('.')
        require(key.matches(Regex("[a-f0-9]{64}")))
        directory = File(root, "saved-queues-$key")
    }

    private fun path(id: UUID) = File(directory, "$id.ohq")
    private fun clean(name: String) = name.trim().also { value ->
        require(value.length in 1..100 && value.none { it.isISOControl() })
    }

    fun hasEarlierQueue() = EarlierQueue.exists(root)

    suspend fun earlierQueues(session: DroppedNeedle.Session) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        session.earlierQueues(root, directory.name.removePrefix("saved-queues-"))
    }

    suspend fun recheckEarlier(session: DroppedNeedle.Session, reviewed: EarlierQueue): QueueSnapshot =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val fresh = earlierQueues(session).singleOrNull { it == reviewed } ?: throw AccountQueueChanged()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            session.requireStreaming()
            fresh.snapshot
        }

    suspend fun importEarlier(session: DroppedNeedle.Session, reviewed: EarlierQueue): QueueName =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            save(reviewed.name, recheckEarlier(session, reviewed))
        }

    private suspend fun earlierText(session: DroppedNeedle.Session, reader: EarlierNamedReader, selected: String): String {
        val owner = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            session.checkedQueueOwner(directory.name.removePrefix("saved-queues-"))
        }
        val text = reader.read(owner, selected)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        session.requireStreaming()
        return text
    }

    suspend fun earlierNames(session: DroppedNeedle.Session, reader: EarlierNamedReader): List<QueueName> {
        val text = earlierText(session, reader, "")
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EarlierNamedQueue.names(text).filterNot { path(it.id).exists() }
        }
    }

    suspend fun reviewNamed(session: DroppedNeedle.Session, reader: EarlierNamedReader, item: QueueName): EarlierNamedQueue {
        val text = earlierText(session, reader, item.id.toString())
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EarlierNamedQueue.decode(text, item)
        }
    }

    suspend fun importNamed(session: DroppedNeedle.Session, reader: EarlierNamedReader, review: EarlierNamedQueue): QueueName {
        val fresh = reviewNamed(session, reader, review.item)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            require(fresh == review)
            val context = kotlinx.coroutines.currentCoroutineContext()
            synchronized(importLock) {
                context.ensureActive()
                session.requireStreaming()
                require(!path(fresh.item.id).exists())
                write(fresh.item.id, fresh.item.name, fresh.snapshot)
            }
        }
    }

    private companion object { val importLock = Any() }

    fun list(currentID: UUID? = null): List<QueueName> {
        if (!directory.exists()) return emptyList()
        return (directory.listFiles() ?: throw IOException()).mapNotNull { file ->
            if (file.extension != "ohq") return@mapNotNull null
            runCatching {
                val id = UUID.fromString(file.nameWithoutExtension)
                info(id)
            }.getOrNull()
        }.sortedWith(compareBy({ it.id != currentID }, { it.name.lowercase() }, { it.id }))
    }

    fun info(id: UUID): QueueName = read(id) { header, _ -> header }

    fun save(name: String, queue: QueueSnapshot) = write(UUID.randomUUID(), name, queue)
    fun rename(id: UUID, name: String) = write(id, name, load(id))
    fun remove(id: UUID) { if (!path(id).delete()) throw IOException() }

    fun load(id: UUID): QueueSnapshot = read(id) { header, stream ->
        val queue = QueueSnapshot.decode(stream.readBytes(), named = true) ?: throw IOException()
        require(queue.tracks.size == header.count)
        queue
    }

    private fun <T> read(id: UUID, block: (QueueName, DataInputStream) -> T): T {
        val file = path(id)
        require(file.length() in 1..(QueueSnapshot.MAX_BYTES + 1024L))
        return DataInputStream(file.inputStream().buffered()).use {
            require(it.readInt() == 1)
            val name = clean(it.readUTF())
            val count = it.readInt()
            require(count in 1..QueueSnapshot.RESTORE_LIMIT)
            block(QueueName(id, name, count), it)
        }
    }

    private fun write(id: UUID, name: String, queue: QueueSnapshot): QueueName {
        val header = QueueName(id, clean(name), queue.tracks.size)
        val bytes = queue.encode(named = true)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
        val temp = File.createTempFile("writing", ".tmp", directory)
        try {
            DataOutputStream(temp.outputStream().buffered()).use {
                it.writeInt(1)
                it.writeUTF(header.name)
                it.writeInt(header.count)
                it.write(bytes)
            }
            if (!temp.renameTo(path(id))) throw IOException()
            return header
        } finally { temp.delete() }
    }
}
