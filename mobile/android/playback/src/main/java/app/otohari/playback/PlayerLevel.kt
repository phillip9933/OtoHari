package app.otohari.playback

/** The output scale needs only the three gains, independent of the planner implementation. */
internal interface MixLevels {
    val outgoing: Float
    val incoming: Float
    val ceiling: Float
}

/** Keep the listener's level separate from both the current overlap and track DSP. */
internal class PlayerLevel(percent: Int) {
    var percent = percent.coerceIn(0, 100)
        private set
    var mix: MixLevels = SmartFadePlan.Levels.INCOMING_ONLY
    val gain get() = percent / 100f
    private val output get() = minOf(gain, mix.ceiling)
    val tail get() = mix.outgoing * output
    val head get() = mix.incoming * output

    fun adjust(value: Int) {
        if (value in 0..100) percent = value
    }
}
