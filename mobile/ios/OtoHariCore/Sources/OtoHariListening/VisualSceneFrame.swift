import Foundation
import OtoHariCore

/// Shared by the presentation layer and portable tests. The renderer samples
/// the same eight normalized bands as the fallback, never the audio thread.
struct VisualSceneFrame {
    private(set) var uniforms = Array(repeating: SIMD4<Float>.zero, count: 10)
    private var bands = Array(repeating: Float.zero, count: 8)
    private var peaks = Array(repeating: Float.zero, count: 8)
    private var holds = Array(repeating: Float.zero, count: 8)
    private var elapsed: Float = 0
    private var pulse: Float = 0
    private var previousBass: Float = 0

    mutating func step(
        width: Int, height: Int, dt: Float, samples: [Double], palette: VisualPalette,
        accent: SIMD3<Float>, speed: VisualSpeed, reduced: Bool, hasPrevious: Bool
    ) {
        let delta = dt.isFinite ? max(0, min(dt, 0.08)) : 0
        // Match the Android envelope even when the phone and the TV render at different rates.
        let frames = min(4, max(0.25, delta * 60))
        let attack = 1 - pow(Float(0.52), frames)
        let release = 1 - pow(Float(0.82), frames)
        var weighted: Float = 0
        var sum: Float = 0
        for i in bands.indices {
            let sample = samples.count == 8 && samples[i].isFinite ? Float(min(1, max(0, samples[i]))) : 0
            let response = sample > bands[i] ? attack : release
            bands[i] = reduced ? sample : bands[i] + (sample - bands[i]) * response
            // Peak Parade caps hold for 180 ms in real time, regardless of the animation speed.
            if reduced || bands[i] >= peaks[i] {
                peaks[i] = bands[i]
                holds[i] = reduced ? 0 : 0.18
            } else {
                let fallTime = max(0, delta - holds[i])
                holds[i] = max(0, holds[i] - delta)
                peaks[i] = max(bands[i], peaks[i] - 0.62 * fallTime)
            }
            sum += bands[i]
            weighted += bands[i] * Float(i)
        }
        let bass = (bands[0] + bands[1]) / 2
        let mid = (bands[2] + bands[3] + bands[4]) / 3
        let treble = (bands[5] + bands[6] + bands[7]) / 3
        let energy = 0.45 * bass + 0.35 * mid + 0.20 * treble
        let centroid = sum > 0.001 ? weighted / (7 * sum) : 0.5
        if reduced {
            pulse = bass * 0.7
        } else {
            pulse = max(pulse * (1 - 4.5 * delta), min(1, max(0, (bass - previousBass) * 3.4)))
            elapsed += delta * Float(speed.multiplier) * (0.66 + 0.78 * energy + 0.34 * pulse)
        }
        previousBass = bass

        func color(_ rgb: (Double, Double, Double)) -> SIMD3<Float> {
            SIMD3(Float(rgb.0), Float(rgb.1), Float(rgb.2))
        }
        let start = palette.primaryRGB.map(color) ?? accent
        let secondary = palette.secondaryRGB.map(color) ?? SIMD3<Float>(0.16, 0.78, 0.96)
        // Keep this layout in lockstep with the fragment shader's ten float4s.
        uniforms[0] = SIMD4(Float(width), Float(height), elapsed, delta)
        uniforms[1] = SIMD4(bass, mid, treble, energy)
        uniforms[2] = SIMD4(pulse, centroid, palette == .auto ? 0 : 1, hasPrevious && !reduced ? 1 : 0)
        uniforms[3] = SIMD4(bands[0], bands[1], bands[2], bands[3])
        uniforms[4] = SIMD4(bands[4], bands[5], bands[6], bands[7])
        uniforms[5] = SIMD4(start, reduced ? 1 : 0)
        uniforms[6] = SIMD4(secondary, 0)
        uniforms[7] = SIMD4(color(palette.highlightRGB), 0)
        uniforms[8] = SIMD4(peaks[0], peaks[1], peaks[2], peaks[3])
        uniforms[9] = SIMD4(peaks[4], peaks[5], peaks[6], peaks[7])
    }

    static func size(width: Int, height: Int, limit: Int) -> (width: Int, height: Int) {
        let scale = min(1, Double(limit) / Double(max(1, width, height)))
        return (max(1, Int((Double(width) * scale).rounded())), max(1, Int((Double(height) * scale).rounded())))
    }
}
