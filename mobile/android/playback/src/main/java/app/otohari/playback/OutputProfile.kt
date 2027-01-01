package app.otohari.playback

import app.otohari.core.HeadphoneEQ
import app.otohari.core.SoundSettings

/** Blank targets the shared curve. Presets are listener-owned copies, never hardware routes.
 * Only a name explicitly entered by the listener is saved, never a Bluetooth display name. */
@ConsistentCopyVisibility
data class OutputProfile internal constructor(
    val id: String, val alias: String = "", val curve: SoundSettings? = null,
    val correction: HeadphoneEQ? = null, val saved: Boolean = false
) {
    val shared get() = id.isEmpty()
    val preset get() = id.startsWith("preset-")
    val title get() = when {
        shared -> "Shared default"
        alias.isNotEmpty() -> alias
        preset -> "New profile"
        else -> correction?.model ?: "Output " + id.takeLast(4).uppercase()
    }

    fun edited(name: String, value: SoundSettings?, filter: HeadphoneEQ?) =
        copy(alias = name.trim().take(48), curve = value, correction = filter)
    fun removed() = copy(alias = "", curve = null, correction = null)
    companion object {
        fun create() = OutputProfile("preset-" + java.util.UUID.randomUUID(), curve = SoundSettings(enabled = true))
    }
}
