package app.otohari.playback

/** Keep the listener's level separate from both the current overlap and track DSP. */
internal class PlayerLevel(percent: Int) {
    var percent = percent.coerceIn(0, 100)
        private set
    var mix = SmartFadePlan.Levels.INCOMING_ONLY
    val gain get() = percent / 100f
    private val output get() = minOf(gain, mix.ceiling)
    val tail get() = mix.outgoing * output
    val head get() = mix.incoming * output

    fun adjust(value: Int) {
        if (value in 0..100) percent = value
    }
}
