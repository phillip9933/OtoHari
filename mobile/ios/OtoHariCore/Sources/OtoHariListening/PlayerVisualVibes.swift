#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

/// Dedicated MilkDrop & Vibralizer-inspired Canvas renderers and miniature preview cards.
enum PlayerVisualVibes {
    private static let obsidianRGB = (0.024, 0.036, 0.031)
    private static let deepSlateRGB = (0.022, 0.032, 0.058)
    private static let emeraldRGB = (0.06, 0.38, 0.27)
    private static let otoLimeRGB = (0.722, 0.937, 0.392) // #b8ef64
    private static let warmIvoryRGB = (0.973, 0.961, 0.910) // #f8f5e8
    private static let electricCyanRGB = (0.24, 0.90, 1.0)
    private static let solarAmberRGB = (1.0, 0.73, 0.26)
    private static let prismMagentaRGB = (0.94, 0.31, 0.83)
    private static let indigoRGB = (0.36, 0.42, 0.98)
    private static let oceanTealRGB = (0.14, 0.56, 0.76)

    private static let obsidian = Color(red: obsidianRGB.0, green: obsidianRGB.1, blue: obsidianRGB.2)
    private static let deepSlate = Color(red: deepSlateRGB.0, green: deepSlateRGB.1, blue: deepSlateRGB.2)
    private static let emerald = Color(red: emeraldRGB.0, green: emeraldRGB.1, blue: emeraldRGB.2)
    private static let otoLime = Color(red: otoLimeRGB.0, green: otoLimeRGB.1, blue: otoLimeRGB.2)
    private static let warmIvory = Color(red: warmIvoryRGB.0, green: warmIvoryRGB.1, blue: warmIvoryRGB.2)
    private static let electricCyan = Color(red: electricCyanRGB.0, green: electricCyanRGB.1, blue: electricCyanRGB.2)
    private static let solarAmber = Color(red: solarAmberRGB.0, green: solarAmberRGB.1, blue: solarAmberRGB.2)
    private static let prismMagenta = Color(red: prismMagentaRGB.0, green: prismMagentaRGB.1, blue: prismMagentaRGB.2)

    private struct VibesTheme {
        let primaryRGB: (Double, Double, Double)
        let secondaryRGB: (Double, Double, Double)
        let tertiaryRGB: (Double, Double, Double)
        let warmRGB: (Double, Double, Double)
        let deepRGB: (Double, Double, Double)
        let farRGB: (Double, Double, Double)
        let midRGB: (Double, Double, Double)
        let ivoryRGB: (Double, Double, Double)
        let accent: Color
        let isAuto: Bool

        var primary: Color { color(primaryRGB) }
        var secondary: Color { color(secondaryRGB) }
        var tertiary: Color { color(tertiaryRGB) }
        var warm: Color { color(warmRGB) }
        var deep: Color { color(deepRGB) }
        var ivory: Color { color(ivoryRGB) }

        init(palette: VisualPalette, accent: Color) {
            self.isAuto = palette == .auto
            if let p = palette.primaryRGB, let s = palette.secondaryRGB {
                let hl = palette.highlightRGB
                self.primaryRGB = p
                self.secondaryRGB = s
                self.tertiaryRGB = PlayerVisualVibes.mixRGB(p, hl, t: 0.45)
                self.warmRGB = p
                self.deepRGB = PlayerVisualVibes.mixRGB(obsidianRGB, s, t: 0.55)
                self.farRGB = PlayerVisualVibes.mixRGB(obsidianRGB, s, t: 0.42)
                self.midRGB = s
                self.ivoryRGB = hl
                self.accent = Color(red: p.0, green: p.1, blue: p.2)
            } else {
                self.primaryRGB = otoLimeRGB
                self.secondaryRGB = electricCyanRGB
                self.tertiaryRGB = prismMagentaRGB
                self.warmRGB = solarAmberRGB
                self.deepRGB = emeraldRGB
                self.farRGB = indigoRGB
                self.midRGB = oceanTealRGB
                self.ivoryRGB = warmIvoryRGB
                self.accent = accent
            }
        }

        private func color(_ rgb: (Double, Double, Double)) -> Color {
            Color(red: rgb.0, green: rgb.1, blue: rgb.2)
        }
    }

    static func draw(
        _ mode: Visualizer,
        context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        accent: Color,
        palette: VisualPalette = .auto,
        speed: VisualSpeed = .normal,
        reduced: Bool
    ) {
        guard size.width > 1, size.height > 1 else { return }
        let theme = VibesTheme(palette: palette, accent: accent)
        let _ = speed
        switch mode {
        case .stargate3D:
            drawStargate3D(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .nebulaWarp:
            drawNebulaWarp(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .frequencyPeaks:
            drawFrequencyPeaks(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .silkPhase:
            drawSilkPhase(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .coronaHalo:
            drawCoronaHalo(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .kaleidoscope:
            drawKaleidoscope(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .galaxyDrift:
            drawGalaxyDrift(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .spectrogram:
            drawSpectrogram(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .laserGrid:
            drawLaserGrid(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .floatingDiscs3D:
            drawFloatingDiscs3D(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .emberFlow:
            drawEmberFlow(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        case .prismBloom:
            drawPrismBloom(context, size: size, buffer: buffer, theme: theme, reduced: reduced)
        default:
            break
        }
    }

    static func drawPreview(
        _ mode: Visualizer,
        context: GraphicsContext,
        size: CGSize,
        accent: Color,
        palette: VisualPalette = .auto
    ) {
        guard size.width > 1, size.height > 1 else { return }
        let theme = VibesTheme(palette: palette, accent: accent)
        let w = size.width
        let h = size.height
        let rect = CGRect(origin: .zero, size: size)
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)

        switch mode {
        case .stargate3D:
            context.fill(Path(rect), with: .color(Color(red: 0.02, green: 0.03, blue: 0.07)))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for i in 0..<5 {
                    let frac = Double(i) / 4.0
                    let r = side * (0.10 + frac * 0.34)
                    let tint = lerpRGB(theme.secondaryRGB, theme.primaryRGB, t: frac)
                    let ring = polygonRing(center: center, radius: r, sides: 24, ripple: 0.08 * (1 - frac * 0.4), phase: frac * 1.1)
                    glow.stroke(ring, with: .color(tint.opacity(0.30 + frac * 0.65)), lineWidth: 1.0 + frac * 1.4)
                }
            }

        case .nebulaWarp:
            context.fill(Path(rect), with: .linearGradient(
                Gradient(colors: [Color(red: 0.05, green: 0.02, blue: 0.11), Color(red: 0.02, green: 0.06, blue: 0.08)]),
                startPoint: .zero, endPoint: CGPoint(x: w, y: h)
            ))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                let tints = [theme.tertiary, theme.secondary, theme.primary, theme.accent]
                for (idx, tint) in tints.enumerated() {
                    var spiral = Path()
                    let base = Double(idx) * .pi * 0.5
                    for step in 0...32 {
                        let t = Double(step) / 32
                        let a = base + t * 3.1 + sin(t * 5.0) * 0.35
                        let r = side * 0.44 * t
                        let pt = CGPoint(x: center.x + cos(a) * r, y: center.y + sin(a) * r * 0.78)
                        if step == 0 { spiral.move(to: pt) } else { spiral.addLine(to: pt) }
                    }
                    glow.stroke(spiral, with: .color(tint.opacity(0.85)), lineWidth: 2.0)
                }
            }

        case .frequencyPeaks:
            context.fill(Path(rect), with: .color(obsidian))
            for row in 0..<5 {
                let depth = Double(row) / 4.0
                let baseY = h * (0.34 + depth * 0.52)
                let span = w * (0.48 + depth * 0.44)
                let leftX = (w - span) * 0.5
                var ridge = Path()
                var fillPath = Path()
                fillPath.move(to: CGPoint(x: leftX, y: h))
                for step in 0...24 {
                    let t = Double(step) / 24
                    let peak = exp(-pow((t - 0.35) * 4.0, 2)) * 0.75 + exp(-pow((t - 0.72) * 5.0, 2)) * 0.9
                    let y = baseY - peak * h * (0.14 + depth * 0.14)
                    let pt = CGPoint(x: leftX + t * span, y: y)
                    if step == 0 { ridge.move(to: pt) } else { ridge.addLine(to: pt) }
                    fillPath.addLine(to: pt)
                }
                fillPath.addLine(to: CGPoint(x: leftX + span, y: h))
                fillPath.closeSubpath()
                context.fill(fillPath, with: .color(obsidian.opacity(0.92)))
                let tint = lerpRGB(theme.deepRGB, theme.primaryRGB, t: depth)
                context.stroke(ridge, with: .color(tint.opacity(0.45 + depth * 0.55)), lineWidth: 1.4)
            }

        case .silkPhase:
            context.fill(Path(rect), with: .color(deepSlate))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for (layer, tint) in [(0, theme.deep), (1, theme.secondary), (2, theme.ivory)] {
                    var curve = Path()
                    let shift = Double(layer) * 0.24
                    for step in 0...64 {
                        let t = Double(step) / 64 * .pi * 2
                        let x = center.x + sin(t * 2 + shift) * w * 0.36
                        let y = center.y + cos(t * 3 - shift * 0.7) * h * 0.36
                        let pt = CGPoint(x: x, y: y)
                        if step == 0 { curve.move(to: pt) } else { curve.addLine(to: pt) }
                    }
                    curve.closeSubpath()
                    glow.stroke(curve, with: .color(tint.opacity(layer == 2 ? 0.95 : 0.45)), lineWidth: layer == 2 ? 1.5 : 2.6)
                }
            }

        case .coronaHalo:
            context.fill(Path(rect), with: .color(obsidian))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for i in 0..<28 {
                    let t = Double(i) / 28
                    let a = t * .pi * 2
                    let r1 = side * 0.19
                    let r2 = side * (0.28 + 0.18 * abs(sin(t * .pi * 5)))
                    var ray = Path()
                    ray.move(to: CGPoint(x: center.x + cos(a) * r1, y: center.y + sin(a) * r1))
                    ray.addLine(to: CGPoint(x: center.x + cos(a) * r2, y: center.y + sin(a) * r2))
                    glow.stroke(ray, with: .color(lerpRGB(theme.warmRGB, theme.primaryRGB, t: abs(sin(t * .pi * 3))).opacity(0.85)), lineWidth: 1.6)
                }
                let core = Path(ellipseIn: CGRect(x: center.x - side * 0.17, y: center.y - side * 0.17, width: side * 0.34, height: side * 0.34))
                glow.stroke(core, with: .color(theme.ivory), lineWidth: 1.8)
            }

        case .kaleidoscope:
            context.fill(Path(rect), with: .color(Color(red: 0.025, green: 0.028, blue: 0.06)))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for fold in 0..<8 {
                    let base = Double(fold) * .pi / 4.0
                    let r1 = side * 0.12
                    let r2 = side * 0.43
                    var petal = Path()
                    petal.move(to: CGPoint(x: center.x + cos(base) * r1, y: center.y + sin(base) * r1))
                    petal.addLine(to: CGPoint(x: center.x + cos(base + 0.18) * (r2 * 0.68), y: center.y + sin(base + 0.18) * (r2 * 0.68)))
                    petal.addLine(to: CGPoint(x: center.x + cos(base) * r2, y: center.y + sin(base) * r2))
                    petal.addLine(to: CGPoint(x: center.x + cos(base - 0.18) * (r2 * 0.68), y: center.y + sin(base - 0.18) * (r2 * 0.68)))
                    petal.closeSubpath()
                    let tint = fold % 2 == 0 ? theme.secondary : theme.primary
                    glow.fill(petal, with: .color(tint.opacity(0.24)))
                    glow.stroke(petal, with: .color(tint.opacity(0.88)), lineWidth: 1.2)
                }
            }

        case .galaxyDrift:
            context.fill(Path(rect), with: .color(Color(red: 0.018, green: 0.022, blue: 0.048)))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                let coreR = side * 0.22
                glow.fill(
                    Path(ellipseIn: CGRect(x: center.x - coreR, y: center.y - coreR, width: coreR * 2, height: coreR * 2)),
                    with: .radialGradient(Gradient(colors: [theme.ivory.opacity(0.9), theme.primary.opacity(0.35), .clear]), center: center, startRadius: 0, endRadius: coreR)
                )
                for arm in 0..<3 {
                    let offset = Double(arm) * .pi * 2 / 3.0
                    var path = Path()
                    for step in 0...28 {
                        let t = Double(step) / 28
                        let r = side * 0.48 * pow(t, 0.9)
                        let a = offset + t * 3.4
                        let pt = CGPoint(x: center.x + cos(a) * r, y: center.y + sin(a) * r * 0.66)
                        if step == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
                    }
                    glow.stroke(path, with: .color((arm == 0 ? theme.secondary : theme.primary).opacity(0.82)), lineWidth: 2.0)
                }
            }

        case .spectrogram:
            context.fill(Path(rect), with: .color(obsidian))
            let cols = 16
            let rows = 8
            let cw = w / CGFloat(cols)
            let rh = h / CGFloat(rows)
            for c in 0..<cols {
                let tc = Double(c) / Double(cols - 1)
                for r in 0..<rows {
                    let tr = 1.0 - Double(r) / Double(rows - 1)
                    let val = max(0, min(1, 0.85 * exp(-pow((tr - 0.35 - 0.2 * sin(tc * 5.0)) * 2.4, 2)) + 0.25 * tc * (1 - tr)))
                    let cell = CGRect(x: CGFloat(c) * cw, y: CGFloat(r) * rh, width: cw + 0.5, height: rh + 0.5)
                    context.fill(Path(cell), with: .color(heatmapColor(val, theme: theme)))
                }
            }

        case .laserGrid:
            let horizonY = h * 0.48
            context.fill(Path(rect), with: .linearGradient(
                Gradient(colors: [Color(red: 0.04, green: 0.02, blue: 0.12), Color(red: 0.18, green: 0.05, blue: 0.24), obsidian]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: h)
            ))
            let sunR = side * 0.24
            let sunCenter = CGPoint(x: center.x, y: horizonY - sunR * 0.22)
            context.fill(
                Path(ellipseIn: CGRect(x: sunCenter.x - sunR, y: sunCenter.y - sunR, width: sunR * 2, height: sunR * 2)),
                with: .linearGradient(Gradient(colors: [theme.warm, theme.tertiary]), startPoint: CGPoint(x: center.x, y: sunCenter.y - sunR), endPoint: CGPoint(x: center.x, y: horizonY))
            )
            context.fill(Path(CGRect(x: 0, y: horizonY, width: w, height: h - horizonY)), with: .color(obsidian.opacity(0.92)))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for row in 0...4 {
                    let t = pow(Double(row) / 4.0, 1.6)
                    let y = horizonY + t * (h - horizonY)
                    var line = Path()
                    line.move(to: CGPoint(x: 0, y: y))
                    line.addLine(to: CGPoint(x: w, y: y))
                    glow.stroke(line, with: .color(theme.secondary.opacity(0.75)), lineWidth: 1.1)
                }
                for col in -3...3 {
                    var ray = Path()
                    ray.move(to: CGPoint(x: center.x + CGFloat(col) * w * 0.045, y: horizonY))
                    ray.addLine(to: CGPoint(x: center.x + CGFloat(col) * w * 0.22, y: h))
                    glow.stroke(ray, with: .color(theme.primary.opacity(0.75)), lineWidth: 1.1)
                }
            }

        case .floatingDiscs3D:
            let dw = Double(w)
            let dh = Double(h)
            let dSide = min(dw, dh)
            context.fill(Path(rect), with: .color(Color(red: 0.018, green: 0.024, blue: 0.048)))
            let discs: [(Double, Double, Double, Double, Color)] = [
                (0.32, 0.42, 0.22, 0.56, Color(red: theme.farRGB.0, green: theme.farRGB.1, blue: theme.farRGB.2)),
                (0.66, 0.38, 0.25, 0.62, theme.secondary),
                (0.42, 0.60, 0.30, 0.52, theme.primary),
                (0.60, 0.58, 0.26, 0.60, theme.tertiary)
            ]
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for (nx, ny, rFrac, tilt, tint) in discs {
                    let rx = dSide * rFrac
                    let ry = rx * tilt
                    let cx = dw * nx
                    let cy = dh * ny
                    let discRect = CGRect(x: cx - rx, y: cy - ry, width: rx * 2, height: ry * 2)
                    let ellipse = Path(ellipseIn: discRect)
                    glow.fill(ellipse, with: .radialGradient(
                        Gradient(colors: [tint.opacity(0.42), tint.opacity(0.14), .clear]),
                        center: CGPoint(x: cx - rx * 0.22, y: cy - ry * 0.22),
                        startRadius: 0, endRadius: rx * 1.1
                    ))
                    glow.stroke(ellipse, with: .color(tint.opacity(0.85)), lineWidth: 1.3)
                    var spec = Path()
                    for step in 0...14 {
                        let a = Double.pi * 1.05 + (Double(step) / 14.0) * (Double.pi * 0.72)
                        let pt = CGPoint(x: cx + cos(a) * rx, y: cy + sin(a) * ry)
                        if step == 0 { spec.move(to: pt) } else { spec.addLine(to: pt) }
                    }
                    glow.stroke(spec, with: .color(theme.ivory.opacity(0.9)), lineWidth: 1.5)
                }
            }

        case .emberFlow:
            let dw = Double(w)
            let dh = Double(h)
            let baseEmber = theme.isAuto ? Color(red: 0.96, green: 0.26, blue: 0.12) : theme.secondary
            context.fill(Path(rect), with: .linearGradient(
                Gradient(colors: [Color(red: 0.024, green: 0.012, blue: 0.016), Color(red: 0.12, green: 0.03, blue: 0.02)]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: dh)
            ))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                for i in 0..<5 {
                    let frac = Double(i) / 4.0
                    let x0 = dw * (0.16 + frac * 0.68)
                    var flame = Path()
                    for s in 0...20 {
                        let t = Double(s) / 20.0
                        let y = dh * (0.94 - t * (0.58 + 0.18 * sin(frac * Double.pi)))
                        let x = x0 + sin(t * 4.5 + frac * 2.0) * dw * 0.06 * t
                        let pt = CGPoint(x: x, y: y)
                        if s == 0 { flame.move(to: pt) } else { flame.addLine(to: pt) }
                    }
                    let tint = i % 2 == 0 ? baseEmber : theme.warm
                    glow.stroke(flame, with: .color(tint.opacity(0.32)), lineWidth: 5.5)
                    glow.stroke(flame, with: .color(theme.ivory.opacity(0.88)), lineWidth: 1.6)
                }
                for s in 0..<7 {
                    let sx = dw * (0.14 + Double(s) * 0.12)
                    let sy = dh * (0.18 + Double((s * 3) % 5) * 0.08)
                    let r = 1.6 + Double(s % 2) * 0.8
                    glow.fill(Path(ellipseIn: CGRect(x: sx - r, y: sy - r, width: r * 2, height: r * 2)),
                              with: .color(theme.ivory.opacity(0.9)))
                }
            }

        case .prismBloom:
            let dw = Double(w)
            let dh = Double(h)
            let dSide = min(dw, dh)
            let dCenter = CGPoint(x: dw * 0.5, y: dh * 0.5)
            context.fill(Path(rect), with: .color(Color(red: 0.018, green: 0.020, blue: 0.048)))
            context.drawLayer { glow in
                glow.blendMode = .plusLighter
                let beamTints = theme.isAuto
                    ? [theme.warm, theme.primary, theme.secondary, theme.tertiary, theme.ivory]
                    : [theme.secondary, theme.primary, theme.ivory, theme.tertiary, theme.primary]
                for i in 0..<10 {
                    let a = (Double(i) / 10.0) * Double.pi * 2.0 + 0.2
                    var beam = Path()
                    beam.move(to: dCenter)
                    beam.addLine(to: CGPoint(x: dw * 0.5 + cos(a - 0.06) * dw * 0.55, y: dh * 0.5 + sin(a - 0.06) * dh * 0.55))
                    beam.addLine(to: CGPoint(x: dw * 0.5 + cos(a + 0.06) * dw * 0.55, y: dh * 0.5 + sin(a + 0.06) * dh * 0.55))
                    beam.closeSubpath()
                    glow.fill(beam, with: .color(beamTints[i % beamTints.count].opacity(0.24)))
                }
                let haloR = dSide * 0.36
                glow.stroke(Path(ellipseIn: CGRect(x: dw * 0.5 - haloR, y: dh * 0.5 - haloR, width: haloR * 2, height: haloR * 2)),
                            with: .color(theme.secondary.opacity(0.45)), lineWidth: 1.4)
                let pR = dSide * 0.22
                var prism = Path()
                for v in 0..<3 {
                    let a = Double(v) * (Double.pi * 2.0 / 3.0) - Double.pi / 2.0
                    let pt = CGPoint(x: dw * 0.5 + cos(a) * pR, y: dh * 0.5 + sin(a) * pR)
                    if v == 0 { prism.move(to: pt) } else { prism.addLine(to: pt) }
                }
                prism.closeSubpath()
                glow.fill(prism, with: .color(theme.secondary.opacity(0.25)))
                glow.stroke(prism, with: .color(theme.ivory.opacity(0.95)), lineWidth: 1.6)
            }

        default:
            break
        }
    }

    // MARK: - 1. Stargate 3D

    private static func drawStargate3D(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let phase = reduced ? 0.4 : buffer.phase

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.018, green: 0.025, blue: 0.052)))

        let vanish = CGPoint(
            x: w * 0.5 + (reduced ? 0 : cos(phase * 0.42) * side * 0.045),
            y: h * 0.5 + (reduced ? 0 : sin(phase * 0.57) * side * 0.040)
        )
        let portalGlowR = side * (0.36 + energy.bass * 0.14)
        context.fill(
            Path(ellipseIn: CGRect(x: vanish.x - portalGlowR, y: vanish.y - portalGlowR, width: portalGlowR * 2, height: portalGlowR * 2)),
            with: .radialGradient(
                Gradient(colors: [theme.secondary.opacity(0.28 + energy.overall * 0.22), theme.deep.opacity(0.14), .clear]),
                center: vanish, startRadius: 0, endRadius: portalGlowR
            )
        )

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // Star-warp radial rays shooting out from vanishing point
            let rayCount = 24
            for rIdx in 0..<rayCount {
                let t = Double(rIdx) / Double(rayCount)
                let a = t * .pi * 2 + phase * 0.15
                let bVal = sampledBand(bands, at: abs(t * 2 - 1))
                let inner = side * 0.04
                let outer = side * (0.28 + bVal * 0.26 + energy.treble * 0.10)
                var ray = Path()
                ray.move(to: CGPoint(x: vanish.x + cos(a) * inner, y: vanish.y + sin(a) * inner))
                ray.addLine(to: CGPoint(x: vanish.x + cos(a) * outer, y: vanish.y + sin(a) * outer))
                glow.stroke(ray, with: .color(theme.secondary.opacity(0.10 + bVal * 0.22)), lineWidth: 1.2)
            }

            // 18 receding concentric 3D portal rings
            let ringCount = 18
            let travel = reduced ? 0.0 : (phase * 0.55).truncatingRemainder(dividingBy: 1.0)
            let rings: [(z: Double, path: Path, color: Color, alpha: Double, width: Double)] = (0..<ringCount).compactMap { idx in
                let rawZ = (Double(idx) + (1.0 - travel)) / Double(ringCount) // 0 = near, 1 = far
                let z = max(0.04, rawZ)
                let perspective = 0.22 / (z + 0.14) // True 3D foreshortening
                let baseRadius = side * 0.34 * perspective * (1.0 + energy.bass * 0.18)
                guard baseRadius > 3, baseRadius < side * 1.45 else { return nil }

                let rot = phase * (0.25 + 0.15 * (1.0 - z)) + z * 1.4
                let steps = 56
                var ring = Path()
                for s in 0...steps {
                    let frac = Double(s) / Double(steps)
                    let angle = frac * .pi * 2 + rot
                    let bandAmp = sampledBand(bands, at: abs(frac * 2 - 1))
                    let facet = cos(frac * .pi * 16) * 0.035 // Subtle octagonal stargate bevel
                    let ripple = (bandAmp * 0.22 + facet) * (1.0 - z * 0.5)
                    let r = baseRadius * (1.0 + ripple)
                    let pt = CGPoint(x: vanish.x + cos(angle) * r, y: vanish.y + sin(angle) * r)
                    if s == 0 { ring.move(to: pt) } else { ring.addLine(to: pt) }
                }
                ring.closeSubpath()

                let nearFactor = 1.0 - z
                let tint = nearFactor > 0.65
                    ? lerpRGB(theme.primaryRGB, theme.ivoryRGB, t: (nearFactor - 0.65) / 0.35)
                    : lerpRGB(theme.farRGB, theme.secondaryRGB, t: nearFactor / 0.65)
                let alpha = min(1.0, (0.12 + nearFactor * 0.85) * (1.0 - max(0, (perspective - 1.25) * 0.55)))
                let width = max(1.0, 1.1 + nearFactor * 3.2)
                return (z, ring, tint, alpha, width)
            }.sorted { $0.z > $1.z }

            for item in rings {
                glow.stroke(item.path, with: .color(item.color.opacity(item.alpha * 0.28)), lineWidth: item.width * 3.4)
                glow.stroke(item.path, with: .color(item.color.opacity(item.alpha)), lineWidth: item.width)
            }
        }
    }

    // MARK: - 2. Nebula Warp

    private static func drawNebulaWarp(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let p = reduced ? 0.8 : buffer.phase

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.02, green: 0.018, blue: 0.048)))

        // Soft fluid nebula washes
        let clouds: [(Color, Double, Double, Double)] = [
            (theme.tertiary, 0.38 + cos(p * 0.41) * 0.14, 0.42 + sin(p * 0.37) * 0.14, 0.42 + energy.bass * 0.16),
            (theme.secondary, 0.62 + sin(p * 0.33) * 0.15, 0.56 + cos(p * 0.45) * 0.14, 0.40 + energy.mid * 0.16),
            (theme.primary, 0.50 + sin(p * 0.53 + 1.2) * 0.12, 0.46 + cos(p * 0.39 + 0.7) * 0.12, 0.34 + energy.treble * 0.15)
        ]
        for (tint, nx, ny, nr) in clouds {
            let c = CGPoint(x: w * nx, y: h * ny)
            let r = side * nr
            context.fill(
                Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)),
                with: .radialGradient(Gradient(colors: [tint.opacity(0.28), tint.opacity(0.06), .clear]), center: c, startRadius: 0, endRadius: r)
            )
        }

        context.drawLayer { glow in
            glow.blendMode = .plusLighter
            let palette: [Color] = [theme.tertiary, theme.secondary, theme.primary, theme.accent, theme.ivory, Color(red: theme.midRGB.0, green: theme.midRGB.1, blue: theme.midRGB.2)]
            let streamCount = 6
            let steps = 84
            for idx in 0..<streamCount {
                let fIdx = Double(idx)
                let baseAngle = fIdx * (.pi * 2 / Double(streamCount)) + p * 0.32
                var ribbon = Path()
                for s in 0...steps {
                    let t = Double(s) / Double(steps)
                    let bandVal = sampledBand(bands, at: t)
                    // 2-frequency curl displacement creating fluid vortex twists
                    let curl1 = sin(t * 7.0 - p * 1.15 + fIdx * 0.9) * (0.38 + energy.mid * 0.55)
                    let curl2 = cos(t * 13.0 + p * 1.65 - fIdx * 0.6) * (0.14 + energy.treble * 0.36)
                    let angle = baseAngle + t * (3.6 + energy.bass * 1.2) + curl1 + curl2
                    let radius = side * (0.04 + pow(t, 0.92) * (0.43 + bandVal * 0.11))
                    let pt = CGPoint(x: center.x + cos(angle) * radius, y: center.y + sin(angle) * radius)
                    if s == 0 { ribbon.move(to: pt) } else { ribbon.addLine(to: pt) }
                }
                let tint = palette[idx % palette.count]
                glow.stroke(ribbon, with: .color(tint.opacity(0.20)), lineWidth: 10)
                glow.stroke(ribbon, with: .color(tint.opacity(0.82)), lineWidth: 2.2)
            }

            // Chromatic vortex core particles
            for dot in 0..<18 {
                let t = Double(dot) / 18.0
                let a = t * .pi * 2 + p * 0.85
                let r = side * (0.09 + 0.32 * ((t + p * 0.12).truncatingRemainder(dividingBy: 1.0)))
                let pt = CGPoint(x: center.x + cos(a) * r, y: center.y + sin(a) * r)
                let dotR = 1.6 + energy.treble * 2.4
                let tint = dot % 2 == 0 ? theme.ivory : theme.secondary
                glow.fill(Path(ellipseIn: CGRect(x: pt.x - dotR, y: pt.y - dotR, width: dotR * 2, height: dotR * 2)),
                          with: .color(tint.opacity(0.75)))
            }
        }
    }

    // MARK: - 3. 3D Frequency Peaks

    private static func drawFrequencyPeaks(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let frames = reduced ? [buffer.smoothedBands] : (buffer.waterfallHistory.isEmpty ? [buffer.smoothedBands] : buffer.waterfallHistory)
        let energy = AudioEnergy(bands: buffer.smoothedBands)

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
            Gradient(colors: [Color(red: 0.015, green: 0.022, blue: 0.042), obsidian]),
            startPoint: .zero, endPoint: CGPoint(x: 0, y: h)
        ))

        let horizonY = h * 0.24
        let glowCenter = CGPoint(x: w * 0.5, y: horizonY)
        context.fill(
            Path(ellipseIn: CGRect(x: glowCenter.x - w * 0.45, y: glowCenter.y - h * 0.14, width: w * 0.90, height: h * 0.28)),
            with: .radialGradient(Gradient(colors: [theme.deep.opacity(0.28 + energy.overall * 0.22), .clear]), center: glowCenter, startRadius: 0, endRadius: w * 0.45)
        )

        let maxSlices = min(24, frames.count)
        let sliceStart = frames.count - maxSlices
        let cols = 40

        // Draw back-to-front (oldest = farthest toward horizon, newest = closest foreground)
        for idx in 0..<maxSlices {
            let frame = frames[sliceStart + idx]
            let depth = maxSlices > 1 ? Double(idx) / Double(maxSlices - 1) : 1.0 // 0 = far, 1 = near
            let z = 1.0 - depth * 0.72 // 1.0 far -> 0.28 near
            let perspective = 0.28 / z
            let baseY = horizonY + (h * 0.66) * pow(depth, 1.35)
            let spanW = w * (0.42 + 0.54 * perspective * 0.92)
            let leftX = (w - spanW) * 0.5
            let maxLift = h * (0.12 + 0.20 * depth)

            var ridge = Path()
            var occluder = Path()
            occluder.move(to: CGPoint(x: leftX, y: h))

            for c in 0...cols {
                let t = Double(c) / Double(cols)
                let val = pow(sampledBand(frame, at: t), 1.12)
                let y = max(h * 0.06, baseY - val * maxLift)
                let pt = CGPoint(x: leftX + t * spanW, y: y)
                if c == 0 { ridge.move(to: pt) } else { ridge.addLine(to: pt) }
                occluder.addLine(to: pt)
            }
            occluder.addLine(to: CGPoint(x: leftX + spanW, y: h))
            occluder.closeSubpath()

            // Solid dark terrain mask occludes ridges behind this one cleanly
            context.fill(occluder, with: .color(obsidian.opacity(0.95)))

            let ridgeTint = depth > 0.72
                ? lerpRGB(theme.primaryRGB, theme.ivoryRGB, t: (depth - 0.72) / 0.28)
                : lerpRGB(theme.midRGB, theme.deepRGB, t: depth / 0.72)

            context.stroke(ridge, with: .color(ridgeTint.opacity(0.18 + depth * 0.18)), lineWidth: 5.5)
            context.stroke(ridge, with: .color(ridgeTint.opacity(0.45 + depth * 0.55)), lineWidth: 1.2 + depth * 1.3)
        }
    }

    // MARK: - 4. Silk Phase Scope

    private static func drawSilkPhase(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(deepSlate))

        // Phase graticule
        let gridColor = theme.secondary.opacity(0.09)
        for ratio in [0.18, 0.34] {
            let r = side * ratio
            context.stroke(Path(ellipseIn: CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2)),
                           with: .color(gridColor), lineWidth: 0.9)
        }
        var cross = Path()
        cross.move(to: CGPoint(x: center.x - side * 0.42, y: center.y))
        cross.addLine(to: CGPoint(x: center.x + side * 0.42, y: center.y))
        cross.move(to: CGPoint(x: center.x, y: center.y - side * 0.42))
        cross.addLine(to: CGPoint(x: center.x, y: center.y + side * 0.42))
        context.stroke(cross, with: .color(gridColor), lineWidth: 0.8)

        let frames = reduced ? [buffer.smoothedBands] : (buffer.history.isEmpty ? [buffer.smoothedBands] : buffer.history)
        let total = frames.count
        let phase = reduced ? 0.5 : buffer.phase

        context.drawLayer { glow in
            glow.blendMode = .plusLighter
            for (idx, frame) in frames.enumerated() {
                let isLive = idx == total - 1
                let ageRatio = total > 1 ? Double(idx + 1) / Double(total) : 1.0
                let e = AudioEnergy(bands: frame)
                let pShift = phase - Double(total - 1 - idx) * 0.16

                var path = Path()
                let samples = 140
                let rx = w * (0.24 + e.bass * 0.17)
                let ry = h * (0.24 + e.mid * 0.17)

                for s in 0...samples {
                    let frac = Double(s) / Double(samples)
                    let t = frac * .pi * 2
                    let env = 0.62 + 0.38 * sampledBand(frame, at: abs(frac * 2 - 1))
                    let x = center.x + (sin(t * 2.0 + pShift) * 0.72 + sin(t * 5.0 - pShift * 1.4) * (0.14 + e.treble * 0.20)) * rx * env
                    let y = center.y + (cos(t * 3.0 - pShift * 0.7) * 0.72 + cos(t * 4.0 + pShift * 1.2) * (0.14 + e.mid * 0.20)) * ry * env
                    let pt = CGPoint(x: x, y: y)
                    if s == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
                }
                path.closeSubpath()

                if isLive {
                    glow.stroke(path, with: .color(theme.secondary.opacity(0.24)), lineWidth: 9.0)
                    glow.stroke(path, with: .color(theme.primary.opacity(0.65)), lineWidth: 3.4)
                    glow.stroke(path, with: .color(theme.ivory.opacity(0.95)), lineWidth: 1.5)
                } else {
                    let tint = lerpRGB(theme.deepRGB, theme.secondaryRGB, t: ageRatio)
                    glow.stroke(path, with: .color(tint.opacity(0.06 + ageRatio * 0.26)), lineWidth: 1.8)
                }
            }
        }
    }

    // MARK: - 5. Solar Corona

    private static func drawCoronaHalo(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let phase = reduced ? 0.0 : buffer.phase * 0.35

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(obsidian))

        let auraR = side * (0.45 + energy.overall * 0.08)
        context.fill(
            Path(ellipseIn: CGRect(x: center.x - auraR, y: center.y - auraR, width: auraR * 2, height: auraR * 2)),
            with: .radialGradient(
                Gradient(colors: [theme.warm.opacity(0.26 + energy.bass * 0.16), theme.tertiary.opacity(0.08), .clear]),
                center: center, startRadius: side * 0.12, endRadius: auraR
            )
        )

        let eclipseR = side * (0.145 + energy.bass * 0.032)

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // 72 solar-corona spectrum rays
            let rays = 72
            for i in 0..<rays {
                let frac = Double(i) / Double(rays)
                let angle = frac * .pi * 2 - .pi * 0.5 + phase * 0.25
                let mirrorFrac = abs(frac * 2 - 1)
                let val = pow(sampledBand(bands, at: mirrorFrac), 1.05)
                let flare = side * (0.04 + val * 0.25 + energy.treble * 0.045)
                let r1 = eclipseR * 0.98
                let r2 = min(side * 0.48, eclipseR + flare)

                var ray = Path()
                ray.move(to: CGPoint(x: center.x + cos(angle) * r1, y: center.y + sin(angle) * r1))
                ray.addLine(to: CGPoint(x: center.x + cos(angle) * r2, y: center.y + sin(angle) * r2))

                let tint = i % 3 == 0 ? lerpRGB(theme.warmRGB, theme.primaryRGB, t: val) : lerpRGB(theme.warmRGB, theme.ivoryRGB, t: val)
                glow.stroke(ray, with: .color(tint.opacity(0.24)), lineWidth: 5.5)
                glow.stroke(ray, with: .color(tint.opacity(0.88)), lineWidth: 1.9)
            }

            // Inner plasma crown ring
            var plasma = Path()
            let steps = 96
            for s in 0...steps {
                let frac = Double(s) / Double(steps)
                let angle = frac * .pi * 2 - phase * 0.4
                let bandVal = sampledBand(bands, at: abs(frac * 2 - 1))
                let turbulence = sin(frac * .pi * 12 + phase * 4.0) * side * (0.008 + energy.treble * 0.016)
                let r = eclipseR + side * (0.015 + bandVal * 0.045) + turbulence
                let pt = CGPoint(x: center.x + cos(angle) * r, y: center.y + sin(angle) * r)
                if s == 0 { plasma.move(to: pt) } else { plasma.addLine(to: pt) }
            }
            plasma.closeSubpath()
            glow.stroke(plasma, with: .color(theme.warm.opacity(0.42)), lineWidth: 6.5)
            glow.stroke(plasma, with: .color(theme.ivory.opacity(0.95)), lineWidth: 2.0)
        }

        // Crisp dark eclipse disc
        let eclipseCircle = Path(ellipseIn: CGRect(x: center.x - eclipseR, y: center.y - eclipseR, width: eclipseR * 2, height: eclipseR * 2))
        context.fill(eclipseCircle, with: .color(obsidian))
        context.stroke(eclipseCircle, with: .color(theme.ivory.opacity(0.85)), lineWidth: 1.6)
    }

    // MARK: - 6. Crystal Kaleidoscope

    private static func drawKaleidoscope(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let p = reduced ? 0.25 : buffer.phase * 0.35

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.020, green: 0.024, blue: 0.052)))

        context.drawLayer { glow in
            glow.blendMode = .plusLighter
            let folds = 8
            let wedge = (.pi * 2) / Double(folds)
            let tierColors = [theme.ivory, theme.primary, theme.secondary, theme.tertiary]

            for tier in 0..<3 {
                let tierFactor = Double(tier)
                let bandVal = bands[min(7, tier * 3 + 1)]
                let innerR = side * (0.04 + tierFactor * 0.095)
                let outerR = side * (0.14 + tierFactor * 0.115 + bandVal * 0.10)
                let midR = (innerR + outerR) * 0.55
                let spread = wedge * (0.34 + 0.12 * (tier == 0 ? energy.bass : tier == 1 ? energy.mid : energy.treble))
                let rot = p * (tier % 2 == 0 ? 1.0 : -0.75)

                for fold in 0..<folds {
                    let sign = fold % 2 == 0 ? 1.0 : -1.0
                    let aCenter = Double(fold) * wedge + rot
                    let p0 = CGPoint(x: center.x + cos(aCenter) * innerR, y: center.y + sin(aCenter) * innerR)
                    let p1 = CGPoint(x: center.x + cos(aCenter + sign * spread) * midR, y: center.y + sin(aCenter + sign * spread) * midR)
                    let p2 = CGPoint(x: center.x + cos(aCenter) * outerR, y: center.y + sin(aCenter) * outerR)
                    let p3 = CGPoint(x: center.x + cos(aCenter - sign * spread) * midR, y: center.y + sin(aCenter - sign * spread) * midR)

                    var facet = Path()
                    facet.move(to: p0)
                    facet.addQuadCurve(to: p2, control: p1)
                    facet.addQuadCurve(to: p0, control: p3)
                    facet.closeSubpath()

                    let tint = tierColors[(tier + fold % 2) % tierColors.count]
                    glow.fill(facet, with: .color(tint.opacity(0.11 + bandVal * 0.14)))
                    glow.stroke(facet, with: .color(tint.opacity(0.75)), lineWidth: 1.5)
                }
            }

            let gemR = side * (0.042 + energy.bass * 0.022)
            glow.fill(Path(ellipseIn: CGRect(x: center.x - gemR, y: center.y - gemR, width: gemR * 2, height: gemR * 2)),
                      with: .radialGradient(Gradient(colors: [theme.ivory, theme.primary.opacity(0.5), .clear]), center: center, startRadius: 0, endRadius: gemR))
        }
    }

    // MARK: - 7. Spiral Galaxy

    private static func drawGalaxyDrift(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let center = CGPoint(x: w * 0.5, y: h * 0.5)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let p = reduced ? 0.4 : buffer.phase * 0.30

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.014, green: 0.018, blue: 0.038)))

        let coreGlowR = side * (0.28 + energy.bass * 0.10)
        context.fill(
            Path(ellipseIn: CGRect(x: center.x - coreGlowR, y: center.y - coreGlowR * 0.72, width: coreGlowR * 2, height: coreGlowR * 1.44)),
            with: .radialGradient(
                Gradient(colors: [theme.ivory.opacity(0.55), theme.warm.opacity(0.24), theme.secondary.opacity(0.10), .clear]),
                center: center, startRadius: 0, endRadius: coreGlowR
            )
        )

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // 3 logarithmic spiral arms with tilted foreshortening
            let arms = 3
            let tiltY = 0.70
            let armColors = [theme.secondary, theme.primary, theme.tertiary]
            for arm in 0..<arms {
                let offset = Double(arm) * (.pi * 2 / Double(arms)) + p
                for filament in 0..<2 {
                    let spread = Double(filament) * 0.18
                    var spiral = Path()
                    let steps = 72
                    for s in 0...steps {
                        let t = Double(s) / Double(steps)
                        let bVal = sampledBand(bands, at: t)
                        let r = side * (0.025 + pow(t, 1.05) * (0.43 + bVal * 0.08))
                        let theta = offset + t * 4.3 + spread + sin(t * 9.0 - p * 2.0) * 0.08
                        let pt = CGPoint(x: center.x + cos(theta) * r, y: center.y + sin(theta) * r * tiltY)
                        if s == 0 { spiral.move(to: pt) } else { spiral.addLine(to: pt) }
                    }
                    let tint = armColors[arm]
                    glow.stroke(spiral, with: .color(tint.opacity(filament == 0 ? 0.20 : 0.75)), lineWidth: filament == 0 ? 9.0 : 2.2)
                }

                // Starfield nodes & diffraction flares along each arm
                for star in 1...10 {
                    let t = Double(star) / 10.5
                    let bVal = sampledBand(bands, at: t)
                    let r = side * (0.04 + pow(t, 1.05) * (0.43 + bVal * 0.07))
                    let theta = offset + t * 4.3 + Double(star % 3 - 1) * 0.14
                    let pt = CGPoint(x: center.x + cos(theta) * r, y: center.y + sin(theta) * r * tiltY)
                    let starR = 1.4 + bVal * 2.8 + energy.treble * 1.4
                    glow.fill(Path(ellipseIn: CGRect(x: pt.x - starR, y: pt.y - starR, width: starR * 2, height: starR * 2)),
                              with: .color(theme.ivory.opacity(0.45 + bVal * 0.55)))

                    if star % 3 == 0 && (bVal > 0.35 || energy.treble > 0.25) {
                        let flareLen = starR * (2.6 + energy.treble * 2.2)
                        var cross = Path()
                        cross.move(to: CGPoint(x: pt.x - flareLen, y: pt.y))
                        cross.addLine(to: CGPoint(x: pt.x + flareLen, y: pt.y))
                        cross.move(to: CGPoint(x: pt.x, y: pt.y - flareLen))
                        cross.addLine(to: CGPoint(x: pt.x, y: pt.y + flareLen))
                        glow.stroke(cross, with: .color(theme.ivory.opacity(0.65)), lineWidth: 1.0)
                    }
                }
            }
        }
    }

    // MARK: - 8. Hi-Res Spectrogram

    private static func drawSpectrogram(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(obsidian))

        let padX = w * 0.05
        let padY = h * 0.10
        let totalW = max(1, w - padX * 2)
        let plotH = max(1, h - padY * 2)
        let waterfallW = totalW * 0.80
        let traceX = padX + waterfallW + totalW * 0.04
        let traceW = max(1, totalW * 0.16)

        let history = reduced ? [buffer.smoothedBands] : (buffer.waterfallHistory.isEmpty ? [buffer.smoothedBands] : buffer.waterfallHistory)
        let maxCols = 44
        let sliceCount = min(maxCols, history.count)
        let colW = waterfallW / CGFloat(maxCols)
        let freqBins = 28
        let binH = plotH / CGFloat(freqBins)

        for colIdx in 0..<sliceCount {
            let frame = history[history.count - sliceCount + colIdx]
            let xPos = padX + CGFloat(maxCols - sliceCount + colIdx) * colW
            for bin in 0..<freqBins {
                // Logarithmic frequency mapping (0 = bass bottom, 1 = treble top)
                let linearT = Double(bin) / Double(freqBins - 1)
                let logT = pow(linearT, 0.72)
                let val = pow(sampledBand(frame, at: logT), 0.92)
                let yPos = padY + plotH - CGFloat(bin + 1) * binH
                let rect = CGRect(x: xPos, y: yPos, width: colW + 0.6, height: binH + 0.6)
                context.fill(Path(rect), with: .color(heatmapColor(val, theme: theme)))
            }
        }

        // Subtle logarithmic frequency guide lines
        for guide in 1..<5 {
            let y = padY + plotH * CGFloat(guide) / 5.0
            var line = Path()
            line.move(to: CGPoint(x: padX, y: y))
            line.addLine(to: CGPoint(x: padX + waterfallW, y: y))
            context.stroke(line, with: .color(theme.ivory.opacity(0.08)), lineWidth: 0.7)
        }

        // Live spectrum profile trace on the right
        let current = buffer.smoothedBands
        var trace = Path()
        var traceFill = Path()
        traceFill.move(to: CGPoint(x: traceX, y: padY + plotH))
        for bin in 0...freqBins {
            let linearT = Double(bin) / Double(freqBins)
            let logT = pow(linearT, 0.72)
            let val = sampledBand(current, at: logT)
            let x = traceX + CGFloat(val) * traceW
            let y = padY + plotH - CGFloat(linearT) * plotH
            let pt = CGPoint(x: x, y: y)
            if bin == 0 { trace.move(to: pt) } else { trace.addLine(to: pt) }
            traceFill.addLine(to: pt)
        }
        traceFill.addLine(to: CGPoint(x: traceX, y: padY))
        traceFill.closeSubpath()

        context.fill(traceFill, with: .linearGradient(
            Gradient(colors: [theme.primary.opacity(0.32), theme.deep.opacity(0.14)]),
            startPoint: CGPoint(x: traceX + traceW, y: padY),
            endPoint: CGPoint(x: traceX, y: padY)
        ))
        context.drawLayer { glow in
            glow.blendMode = .plusLighter
            glow.stroke(trace, with: .color(theme.primary.opacity(0.35)), lineWidth: 5.0)
            glow.stroke(trace, with: .color(theme.ivory), lineWidth: 1.8)
        }
    }

    // MARK: - 9. Synthwave Laser Grid

    private static func drawLaserGrid(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = size.width
        let h = size.height
        let side = min(w, h)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let horizonY = h * 0.47
        let phase = reduced ? 0.0 : buffer.phase

        // Dusk sky gradient
        context.fill(
            Path(CGRect(x: 0, y: 0, width: w, height: horizonY)),
            with: .linearGradient(
                Gradient(colors: [Color(red: 0.025, green: 0.015, blue: 0.075), Color(red: 0.14, green: 0.04, blue: 0.22), Color(red: 0.28, green: 0.07, blue: 0.28)]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: horizonY)
            )
        )

        // Pulsing segmented synthwave bass sun
        let sunR = side * (0.20 + energy.bass * 0.045)
        let sunCenter = CGPoint(x: w * 0.5, y: horizonY - sunR * 0.28)
        context.drawLayer { sunLayer in
            let sunCircle = Path(ellipseIn: CGRect(x: sunCenter.x - sunR, y: sunCenter.y - sunR, width: sunR * 2, height: sunR * 2))
            sunLayer.clip(to: sunCircle)
            sunLayer.fill(
                sunCircle,
                with: .linearGradient(
                    Gradient(colors: [theme.ivory, theme.warm, theme.tertiary]),
                    startPoint: CGPoint(x: sunCenter.x, y: sunCenter.y - sunR),
                    endPoint: CGPoint(x: sunCenter.x, y: horizonY)
                )
            )
            // Classic horizontal scanline cutouts on lower half of sun
            for slice in 0..<5 {
                let frac = Double(slice) / 4.0
                let sy = sunCenter.y + CGFloat(frac) * sunR * 0.95
                let gapH = max(1.5, sunR * (0.025 + frac * 0.045))
                sunLayer.fill(Path(CGRect(x: sunCenter.x - sunR, y: sy, width: sunR * 2, height: gapH)),
                              with: .color(Color(red: 0.18, green: 0.04, blue: 0.22)))
            }
        }

        // Ground obsidian backdrop
        context.fill(Path(CGRect(x: 0, y: horizonY, width: w, height: h - horizonY)), with: .color(obsidian))

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // Sky harmonic mountain/arc silhouette
            var skyArc = Path()
            let skySteps = 64
            for s in 0...skySteps {
                let t = Double(s) / Double(skySteps)
                let val = sampledBand(bands, at: abs(t * 2 - 1))
                let y = horizonY - h * (0.015 + val * 0.20)
                let pt = CGPoint(x: t * w, y: y)
                if s == 0 { skyArc.move(to: pt) } else { skyArc.addLine(to: pt) }
            }
            glow.stroke(skyArc, with: .color(theme.primary.opacity(0.28)), lineWidth: 5.5)
            glow.stroke(skyArc, with: .color(theme.primary.opacity(0.92)), lineWidth: 1.8)

            // Horizon laser beam
            var horizonLine = Path()
            horizonLine.move(to: CGPoint(x: 0, y: horizonY))
            horizonLine.addLine(to: CGPoint(x: w, y: horizonY))
            glow.stroke(horizonLine, with: .color(theme.tertiary.opacity(0.35)), lineWidth: 6.0)
            glow.stroke(horizonLine, with: .color(theme.ivory.opacity(0.95)), lineWidth: 1.8)

            // Scrolling perspective horizontal grid lines
            let rows = 10
            let scroll = (phase * 0.9).truncatingRemainder(dividingBy: 1.0)
            let groundH = h - horizonY
            for row in 0..<rows {
                let t = (Double(row) + scroll) / Double(rows)
                let depth = pow(t, 2.05) // True perspective acceleration near bottom
                let y = horizonY + depth * groundH
                var line = Path()
                line.move(to: CGPoint(x: 0, y: y))
                line.addLine(to: CGPoint(x: w, y: y))
                let tint = lerpRGB(theme.tertiaryRGB, theme.secondaryRGB, t: depth)
                glow.stroke(line, with: .color(tint.opacity(0.20 + depth * 0.65)), lineWidth: 0.9 + depth * 1.4)
            }

            // Perspective radial depth lines
            let cols = 7
            for col in -cols...cols {
                let c = Double(col)
                let xTop = w * 0.5 + CGFloat(c) * w * 0.035
                let xBottom = w * 0.5 + CGFloat(c) * w * 0.165
                var ray = Path()
                ray.move(to: CGPoint(x: xTop, y: horizonY))
                ray.addLine(to: CGPoint(x: xBottom, y: h))
                let tint = col == 0 ? theme.primary : theme.secondary
                glow.stroke(ray, with: .color(tint.opacity(0.55)), lineWidth: col == 0 ? 1.6 : 1.1)
            }
        }
    }

    // MARK: - 10. Floating Discs 3D

    private static func drawFloatingDiscs3D(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = Double(size.width)
        let h = Double(size.height)
        let side = min(w, h)
        let cx0 = w * 0.5
        let cy0 = h * 0.5
        let center = CGPoint(x: cx0, y: cy0)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let phase = reduced ? 0.6 : buffer.phase

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.016, green: 0.022, blue: 0.044)))

        let auraR = side * (0.44 + energy.overall * 0.10)
        context.fill(
            Path(ellipseIn: CGRect(x: cx0 - auraR, y: cy0 - auraR, width: auraR * 2, height: auraR * 2)),
            with: .radialGradient(
                Gradient(colors: [theme.secondary.opacity(0.20 + energy.bass * 0.14), theme.deep.opacity(0.10), .clear]),
                center: center, startRadius: 0, endRadius: auraR
            )
        )

        struct DiscSpec {
            let z: Double
            let cx: Double
            let cy: Double
            let rx: Double
            let ry: Double
            let spin: Double
            let bandVal: Double
            let rgb: (Double, Double, Double)
        }

        let discCount = 10
        let paletteRGBs: [(Double, Double, Double)] = [
            theme.secondaryRGB, theme.primaryRGB, theme.tertiaryRGB, theme.warmRGB, theme.midRGB
        ]
        let discs: [DiscSpec] = (0..<discCount).map { idx in
            let frac = Double(idx) / Double(discCount)
            let bVal = sampledBand(bands, at: frac)
            let orbit = frac * Double.pi * 2.0 + phase * (0.28 + Double(idx % 3) * 0.07)
            let zOsc = 0.5 + 0.5 * sin(phase * 0.34 + frac * Double.pi * 2.0) // 0 = near, 1 = far
            let z = 0.18 + zOsc * 0.82
            let persp = 0.44 / (z + 0.30)
            let spread = side * (0.14 + 0.14 * cos(phase * 0.22 + Double(idx)) + energy.bass * 0.05) * persp
            let cx = cx0 + cos(orbit) * spread
            let cy = cy0 + sin(orbit * 1.25 + Double(idx) * 0.4) * spread * 0.78
            let rx = side * (0.075 + bVal * 0.065 + energy.overall * 0.02) * persp
            let tilt = 0.36 + 0.42 * abs(sin(phase * 0.40 + Double(idx) * 0.85))
            let ry = rx * tilt
            let rgb = paletteRGBs[idx % paletteRGBs.count]
            return DiscSpec(z: z, cx: cx, cy: cy, rx: rx, ry: ry, spin: orbit, bandVal: bVal, rgb: rgb)
        }.sorted { $0.z > $1.z }

        context.drawLayer { glow in
            glow.blendMode = .plusLighter
            for disc in discs {
                let near = 1.0 - min(1.0, max(0.0, (disc.z - 0.18) / 0.82))
                let tint = Color(red: disc.rgb.0, green: disc.rgb.1, blue: disc.rgb.2)
                let rect = CGRect(x: disc.cx - disc.rx, y: disc.cy - disc.ry, width: disc.rx * 2, height: disc.ry * 2)
                let ellipse = Path(ellipseIn: rect)

                // Translucent harmonic disc body
                glow.fill(ellipse, with: .radialGradient(
                    Gradient(colors: [
                        theme.ivory.opacity(0.14 + near * 0.16),
                        tint.opacity(0.24 + disc.bandVal * 0.24 + near * 0.16),
                        tint.opacity(0.04)
                    ]),
                    center: CGPoint(x: disc.cx - disc.rx * 0.25, y: disc.cy - disc.ry * 0.25),
                    startRadius: 0,
                    endRadius: disc.rx * 1.15
                ))

                // Soft outer rim glow + crisp rim
                glow.stroke(ellipse, with: .color(tint.opacity(0.18 + near * 0.22)), lineWidth: 3.5 + near * 3.0)
                glow.stroke(ellipse, with: .color(tint.opacity(0.42 + near * 0.50)), lineWidth: 1.0 + near * 0.9)

                // Inner harmonic groove ring
                let innerR = CGRect(x: disc.cx - disc.rx * 0.52, y: disc.cy - disc.ry * 0.52,
                                    width: disc.rx * 1.04, height: disc.ry * 1.04)
                glow.stroke(Path(ellipseIn: innerR), with: .color(tint.opacity(0.25 + disc.bandVal * 0.35)), lineWidth: 0.9)

                // Specular crescent highlight along lit rim
                var spec = Path()
                let arcStart = disc.spin + Double.pi * 0.85
                for step in 0...18 {
                    let a = arcStart + (Double(step) / 18.0) * (Double.pi * 0.65)
                    let pt = CGPoint(x: disc.cx + cos(a) * disc.rx, y: disc.cy + sin(a) * disc.ry)
                    if step == 0 { spec.move(to: pt) } else { spec.addLine(to: pt) }
                }
                glow.stroke(spec, with: .color(theme.ivory.opacity(0.45 + near * 0.48)), lineWidth: 1.4 + near * 1.1)
            }
        }
    }

    // MARK: - 11. Ember Flow

    private static func drawEmberFlow(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = Double(size.width)
        let h = Double(size.height)
        let side = min(w, h)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let phase = reduced ? 0.5 : buffer.phase

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
            Gradient(colors: [Color(red: 0.020, green: 0.010, blue: 0.016), Color(red: 0.055, green: 0.018, blue: 0.016)]),
            startPoint: .zero, endPoint: CGPoint(x: 0, y: h)
        ))

        let coreEmberRGB = theme.isAuto ? (0.98, 0.28, 0.12) : theme.secondaryRGB
        let coreEmber = Color(red: coreEmberRGB.0, green: coreEmberRGB.1, blue: coreEmberRGB.2)

        // Basal hearth glow pulsing with bass
        let hearthCenter = CGPoint(x: w * 0.5, y: h * 0.98)
        let hearthR = side * (0.48 + energy.bass * 0.20)
        context.fill(
            Path(ellipseIn: CGRect(x: w * 0.5 - hearthR * 1.3, y: h * 0.98 - hearthR * 0.65,
                                   width: hearthR * 2.6, height: hearthR * 1.3)),
            with: .radialGradient(
                Gradient(colors: [theme.warm.opacity(0.36 + energy.bass * 0.24), coreEmber.opacity(0.18), .clear]),
                center: hearthCenter, startRadius: 0, endRadius: hearthR
            )
        )

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // 7 silky upward laminar flame ribbons
            let ribbons = 7
            let steps = 40
            for idx in 0..<ribbons {
                let frac = Double(idx) / Double(ribbons - 1)
                let bandVal = sampledBand(bands, at: abs(frac * 2 - 1))
                let baseX = w * (0.12 + frac * 0.76)
                let flameH = h * (0.42 + bandVal * 0.36 + energy.bass * 0.14)
                let baseHalfW = w * (0.040 + bandVal * 0.028)

                var spine = Path()
                var leftPts = [CGPoint]()
                var rightPts = [CGPoint]()
                for s in 0...steps {
                    let t = Double(s) / Double(steps) // 0 bottom -> 1 tip
                    let y = h * 0.96 - t * flameH
                    let curl = sin(t * 5.4 - phase * 2.1 + frac * 3.1) * w * (0.028 + energy.mid * 0.042) * pow(t, 0.85)
                    let drift = cos(t * 3.2 - phase * 1.4 + Double(idx)) * w * 0.015 * t
                    let x = baseX + curl + drift
                    let halfW = baseHalfW * pow(1.0 - t, 0.75) * (0.75 + 0.25 * sin(t * Double.pi))
                    let pt = CGPoint(x: x, y: y)
                    if s == 0 { spine.move(to: pt) } else { spine.addLine(to: pt) }
                    leftPts.append(CGPoint(x: x - halfW, y: y))
                    rightPts.append(CGPoint(x: x + halfW, y: y))
                }

                var body = Path()
                if let first = leftPts.first {
                    body.move(to: first)
                    for pt in leftPts.dropFirst() { body.addLine(to: pt) }
                    for pt in rightPts.reversed() { body.addLine(to: pt) }
                    body.closeSubpath()
                }

                let ribbonTint = lerpRGB(coreEmberRGB, theme.warmRGB, t: 0.35 + bandVal * 0.55)
                glow.fill(body, with: .linearGradient(
                    Gradient(colors: [coreEmber.opacity(0.22), theme.warm.opacity(0.26 + bandVal * 0.20), theme.ivory.opacity(0.05)]),
                    startPoint: CGPoint(x: baseX, y: h * 0.96),
                    endPoint: CGPoint(x: baseX, y: h * 0.96 - flameH)
                ))
                glow.stroke(spine, with: .color(ribbonTint.opacity(0.32)), lineWidth: 7.0)
                glow.stroke(spine, with: .color(theme.ivory.opacity(0.65 + bandVal * 0.30)), lineWidth: 1.7)
            }

            // 24 glowing drifting sparks rising on laminar currents
            let sparks = 24
            for s in 0..<sparks {
                let seed = Double(s) / Double(sparks)
                let life = (seed + phase * (0.22 + Double(s % 3) * 0.06)).truncatingRemainder(dividingBy: 1.0)
                let bandVal = sampledBand(bands, at: seed)
                let xBase = w * (0.08 + 0.84 * ((seed * 3.7 + Double(s % 5) * 0.13).truncatingRemainder(dividingBy: 1.0)))
                let sway = sin(life * 7.0 + phase * 1.5 + Double(s)) * w * (0.03 + energy.treble * 0.03)
                let sx = xBase + sway
                let sy = h * (0.94 - life * (0.86 + energy.treble * 0.08))
                let fade = sin(life * Double.pi)
                let r = (1.3 + bandVal * 1.8 + energy.treble * 1.2) * (1.0 - life * 0.35)
                let sparkRect = CGRect(x: sx - r, y: sy - r, width: r * 2, height: r * 2)
                let haloRect = sparkRect.insetBy(dx: -r * 1.8, dy: -r * 1.8)
                glow.fill(Path(ellipseIn: haloRect), with: .color(theme.warm.opacity(0.28 * fade)))
                glow.fill(Path(ellipseIn: sparkRect), with: .color(theme.ivory.opacity(0.88 * fade)))
            }
        }
    }

    // MARK: - 12. Prism Bloom

    private static func drawPrismBloom(
        _ context: GraphicsContext,
        size: CGSize,
        buffer: VisualLiveBuffer,
        theme: VibesTheme,
        reduced: Bool
    ) {
        let w = Double(size.width)
        let h = Double(size.height)
        let side = min(w, h)
        let cx0 = w * 0.5
        let cy0 = h * 0.5
        let center = CGPoint(x: cx0, y: cy0)
        let bands = buffer.smoothedBands
        let energy = AudioEnergy(bands: bands)
        let phase = reduced ? 0.35 : buffer.phase * 0.45

        context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.014, green: 0.016, blue: 0.042)))

        let spectralRGBs: [(Double, Double, Double)] = theme.isAuto
            ? [(1.0, 0.34, 0.46), theme.warmRGB, theme.primaryRGB, theme.secondaryRGB, theme.farRGB, theme.tertiaryRGB]
            : [theme.secondaryRGB, theme.primaryRGB, theme.ivoryRGB, theme.tertiaryRGB, theme.midRGB, theme.warmRGB]

        context.drawLayer { glow in
            glow.blendMode = .plusLighter

            // Rotating chromatic light beams splitting out from prism faces
            let beamCount = 12
            let maxBeamLen = max(w, h) * 0.72
            for i in 0..<beamCount {
                let frac = Double(i) / Double(beamCount)
                let bandVal = sampledBand(bands, at: abs(frac * 2 - 1))
                let baseAngle = frac * Double.pi * 2.0 + phase * (i % 2 == 0 ? 0.55 : -0.42)
                let spread = 0.045 + bandVal * 0.075 + energy.treble * 0.04
                let len = side * 0.24 + maxBeamLen * (0.38 + bandVal * 0.55)
                let rgb = spectralRGBs[i % spectralRGBs.count]
                let tint = Color(red: rgb.0, green: rgb.1, blue: rgb.2)

                var beam = Path()
                beam.move(to: center)
                beam.addLine(to: CGPoint(x: cx0 + cos(baseAngle - spread) * len, y: cy0 + sin(baseAngle - spread) * len))
                beam.addLine(to: CGPoint(x: cx0 + cos(baseAngle + spread) * len, y: cy0 + sin(baseAngle + spread) * len))
                beam.closeSubpath()

                glow.fill(beam, with: .radialGradient(
                    Gradient(colors: [tint.opacity(0.32 + bandVal * 0.24), tint.opacity(0.08), .clear]),
                    center: center, startRadius: side * 0.06, endRadius: len
                ))

                var coreRay = Path()
                coreRay.move(to: center)
                coreRay.addLine(to: CGPoint(x: cx0 + cos(baseAngle) * len * 0.85, y: cy0 + sin(baseAngle) * len * 0.85))
                glow.stroke(coreRay, with: .color(tint.opacity(0.28 + bandVal * 0.35)), lineWidth: 1.4)
            }

            // Caustic refraction halos
            for ring in 0..<3 {
                let rFrac = Double(ring) / 2.0
                let baseR = side * (0.19 + rFrac * 0.115 + energy.mid * 0.045)
                var halo = Path()
                let steps = 72
                for s in 0...steps {
                    let t = Double(s) / Double(steps)
                    let a = t * Double.pi * 2.0 - phase * (0.3 + rFrac * 0.2)
                    let caustic = sampledBand(bands, at: abs(t * 2 - 1)) * side * 0.055 + sin(t * Double.pi * 6.0 + phase * 2.0) * side * 0.015
                    let r = baseR + caustic
                    let pt = CGPoint(x: cx0 + cos(a) * r, y: cy0 + sin(a) * r)
                    if s == 0 { halo.move(to: pt) } else { halo.addLine(to: pt) }
                }
                halo.closeSubpath()
                let tint = lerpRGB(theme.secondaryRGB, theme.tertiaryRGB, t: rFrac)
                glow.stroke(halo, with: .color(tint.opacity(0.22)), lineWidth: 5.0)
                glow.stroke(halo, with: .color(tint.opacity(0.65 - rFrac * 0.22)), lineWidth: 1.5)
            }

            // Central faceted crystal prism (outer triangle + inner inverted crystal facets)
            let prismR = side * (0.155 + energy.bass * 0.045)
            let rot = phase * 0.65
            let outerVerts: [CGPoint] = (0..<3).map { v in
                let a = rot + Double(v) * (Double.pi * 2.0 / 3.0) - Double.pi / 2.0
                return CGPoint(x: cx0 + cos(a) * prismR, y: cy0 + sin(a) * prismR)
            }
            let innerVerts: [CGPoint] = (0..<3).map { v in
                let a = rot + Double(v) * (Double.pi * 2.0 / 3.0) + Double.pi / 6.0
                let r = prismR * 0.48
                return CGPoint(x: cx0 + cos(a) * r, y: cy0 + sin(a) * r)
            }

            for v in 0..<3 {
                let nextV = (v + 1) % 3
                var facet = Path()
                facet.move(to: outerVerts[v])
                facet.addLine(to: outerVerts[nextV])
                facet.addLine(to: innerVerts[v])
                facet.closeSubpath()
                let rgb = spectralRGBs[(v * 2) % spectralRGBs.count]
                let facetTint = Color(red: rgb.0, green: rgb.1, blue: rgb.2)
                glow.fill(facet, with: .color(facetTint.opacity(0.24 + energy.overall * 0.16)))
                glow.stroke(facet, with: .color(theme.ivory.opacity(0.75)), lineWidth: 1.2)
            }

            var outerPrism = Path()
            outerPrism.addLines(outerVerts)
            outerPrism.closeSubpath()
            glow.stroke(outerPrism, with: .color(theme.secondary.opacity(0.45)), lineWidth: 6.0)
            glow.stroke(outerPrism, with: .color(theme.ivory.opacity(0.95)), lineWidth: 2.0)

            var innerPrism = Path()
            innerPrism.addLines(innerVerts)
            innerPrism.closeSubpath()
            glow.fill(innerPrism, with: .radialGradient(
                Gradient(colors: [theme.ivory.opacity(0.65), theme.primary.opacity(0.25), .clear]),
                center: center, startRadius: 0, endRadius: prismR * 0.52
            ))
            glow.stroke(innerPrism, with: .color(theme.ivory.opacity(0.85)), lineWidth: 1.2)
        }
    }

    // MARK: - Math & Color Helpers

    private static func sampledBand(_ bands: [Double], at t: Double) -> Double {
        guard !bands.isEmpty else { return 0 }
        let clampedT = min(1, max(0, t.isFinite ? t : 0))
        let pos = clampedT * Double(max(1, bands.count - 1))
        let left = Int(pos)
        let u = pos - Double(left)
        let a = bands[min(left, bands.count - 1)]
        let b = bands[min(left + 1, bands.count - 1)]
        let raw = a + (b - a) * u * u * (3 - 2 * u)
        return raw.isFinite ? min(1, max(0, raw)) : 0
    }

    private static func polygonRing(center: CGPoint, radius: Double, sides: Int, ripple: Double, phase: Double) -> Path {
        var path = Path()
        for i in 0...sides {
            let t = Double(i) / Double(sides)
            let a = t * .pi * 2 + phase
            let r = radius * (1.0 + sin(t * .pi * 8) * ripple)
            let pt = CGPoint(x: center.x + cos(a) * r, y: center.y + sin(a) * r)
            if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
        }
        path.closeSubpath()
        return path
    }

    private static func mixRGB(_ a: (Double, Double, Double), _ b: (Double, Double, Double), t: Double) -> (Double, Double, Double) {
        let u = min(1, max(0, t))
        return (a.0 + (b.0 - a.0) * u, a.1 + (b.1 - a.1) * u, a.2 + (b.2 - a.2) * u)
    }

    private static func lerpRGB(_ a: (Double, Double, Double), _ b: (Double, Double, Double), t: Double) -> Color {
        let blended = mixRGB(a, b, t: t)
        return Color(red: blended.0, green: blended.1, blue: blended.2)
    }

    /// OtoHari spectrogram ramp: obsidian -> emerald -> OtoHari lime (#b8ef64) -> warm ivory.
    private static func heatmapColor(_ level: Double, theme: VibesTheme) -> Color {
        let v = min(1, max(0, level.isFinite ? level : 0))
        if v < 0.35 {
            return lerpRGB(obsidianRGB, theme.deepRGB, t: v / 0.35)
        } else if v < 0.72 {
            return lerpRGB(theme.deepRGB, theme.primaryRGB, t: (v - 0.35) / 0.37)
        } else {
            return lerpRGB(theme.primaryRGB, theme.ivoryRGB, t: (v - 0.72) / 0.28)
        }
    }
}
#endif
