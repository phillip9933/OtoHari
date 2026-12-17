package app.otohari.core

/** A swipe belongs to a particular page or play occurrence, even when two copies share an ID. */
data class SwipePage(val id: String, val label: String, val previous: Boolean, val next: Boolean) {
    fun allows(step: Int) = when (step) {
        -1 -> previous
        1 -> next
        else -> false
    }

    fun accepts(origin: String, step: Int) = id == origin && allows(step)

    companion object {
        // Deltas in density-independent points, velocity in points per second.
        fun swipe(dx: Float, dy: Float, velocity: Float): Int {
            if (!dx.isFinite() || !dy.isFinite() || !velocity.isFinite()) return 0
            val distance = kotlin.math.abs(dx)
            if (distance < 1.2f * kotlin.math.abs(dy) || distance < 32) return 0
            if (distance < 52 && (kotlin.math.abs(velocity) < 450 || velocity * dx <= 0)) return 0
            return if (dx < 0) 1 else -1
        }
    }
}

/** Player navigation is independent of the current library destination and song. */
enum class PlayerPane {
    Mini, Playing, Queue;

    fun swipe(dx: Float, dy: Float): PlayerPane? {
        if (!dx.isFinite() || !dy.isFinite() || kotlin.math.abs(dy) < 56 ||
            kotlin.math.abs(dy) < 1.5f * kotlin.math.abs(dx)) return null
        return if (dy < 0) up else down
    }

    val up get() = when (this) { Mini -> Playing; Playing -> Queue; Queue -> null }
    val down get() = when (this) { Mini -> null; Playing -> Mini; Queue -> Playing }
}
