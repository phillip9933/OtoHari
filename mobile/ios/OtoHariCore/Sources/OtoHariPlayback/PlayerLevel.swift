/// Keep the listener's level separate from both the current overlap and track DSP.
struct PlayerLevel {
    private(set) var percent = 100
    var mix = SmartFade.Levels.incoming
    var gain: Float { Float(percent) / 100 }
    private var output: Float { min(gain, mix.ceiling) }
    var tail: Float { mix.tail * output }
    var head: Float { mix.head * output }

    mutating func adjust(_ value: Int) {
        if (0...100).contains(value) { percent = value }
    }
}
