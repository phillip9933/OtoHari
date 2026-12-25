package app.otohari.core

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
