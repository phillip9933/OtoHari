package app.otohari.core

import java.util.UUID

/** Only a random handle leaves the app. Resolve it inside the current listener's store. */
class PlaylistLink private constructor(val token: String, val pin: Pin) {
    fun encode() = Pins.encode(listOf(pin))

    companion object {
        private val uuid = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
        fun validToken(value: String?) = value != null && uuid.matches(value)

        fun create(pin: Pin, token: String = UUID.randomUUID().toString()): PlaylistLink? {
            if (!validToken(token) || pin.kind !in setOf(Kind.Playlist, Kind.Smart, Kind.LocalSmart)) return null
            if (pin.id.length > 320 || pin.id.any(Char::isISOControl) ||
                runCatching { identifier(pin.id) }.isFailure) return null
            val name = pin.title.trim()
            if (name.isEmpty() || name.length > 512 || name.any(Char::isISOControl)) return null
            return PlaylistLink(token, Pin(pin.kind, pin.id, name))
        }

        fun resolve(token: String, lookup: (String) -> String?): Pin? {
            if (!validToken(token)) return null
            return try {
                val value = lookup(token)?.takeIf { it.length <= 8192 } ?: return null
                val item = Pins.decode(value).singleOrNull() ?: return null
                create(item, token)?.pin
            } catch (_: Exception) { null }
        }
    }
}
