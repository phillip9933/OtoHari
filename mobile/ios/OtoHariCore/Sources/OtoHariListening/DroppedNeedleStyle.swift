#if os(iOS)
import SwiftUI
import OtoHariCore

private enum NeedleStyleKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var needleStyle: Bool {
        get { self[NeedleStyleKey.self] }
        set { self[NeedleStyleKey.self] = newValue }
    }
}

/// Independent of the color theme, its shared representation and Now Playing layouts.
struct NeedleStyleSetting: View {
    static let preference = "interface.droppedNeedleStyle"
    @AppStorage(Self.preference) private var enabled = false
    @Environment(\.listeningColors) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle("DroppedNeedle style", isOn: $enabled)
                .font(.headline).frame(minHeight: 44)
                .accessibilityIdentifier("dropped-needle-style")
            Text("Printed headings, halftone, paper track lists and vinyl sleeves. Keeps your theme’s colors.")
                .font(.subheadline).foregroundStyle(colors.muted)
            if enabled {
                HStack(spacing: 14) {
                    NeedleSleeve { side in
                        if let art = GridBackdropLayer.sampleCover {
                            Image(uiImage: art).resizable().scaledToFill().frame(width: side, height: side).clipped()
                        }
                    }.frame(width: 100)
                    VStack(alignment: .leading, spacing: 6) {
                        Text("DroppedNeedle").needleHeading("DroppedNeedle").font(.headline)
                        Text("01   3:42").font(.system(.caption, design: .monospaced)).foregroundStyle(colors.muted)
                    }.padding(10).background(colors.printedPaper, in: RoundedRectangle(cornerRadius: 5))
                    Spacer(minLength: 0)
                }
                .padding(12)
                .background { NeedleHalftone() }
                .background(colors.canvas)
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .accessibilityHidden(true)
            }
        }
    }
}

private struct PrintedHeading: ViewModifier {
    @Environment(\.needleStyle) private var enabled
    let title: String
    func body(content: Content) -> some View {
        if enabled {
            content.fontWidth(.condensed).fontWeight(.heavy).textCase(.uppercase)
                .accessibilityLabel(Text(title))
        } else {
            content
        }
    }
}

extension View {
    func needleHeading(_ title: String) -> some View {
        modifier(PrintedHeading(title: title))
    }
}

struct NeedleHalftone: View {
    @Environment(\.needleStyle) private var enabled
    @Environment(\.listeningColors) private var colors
    @Environment(\.colorSchemeContrast) private var contrast

    // Reuse the dot pattern as a single shape during interactive navigation.
    private static let dots: Path = {
        var path = Path()
        for row in 0..<48 {
            for column in 0..<34 {
                let dx = CGFloat(column * 5) + (row.isMultiple(of: 2) ? 2.5 : 5)
                let dy = CGFloat(row * 5) + 2.5
                let fade = 1 - (dx / 170) * (dx / 170) - (dy / 240) * (dy / 240)
                guard fade > 0.08 else { continue }
                let radius = 1.8 * fade
                path.addEllipse(in: CGRect(x: 170 - dx - radius, y: dy - radius,
                                           width: 2 * radius, height: 2 * radius))
            }
        }
        return path
    }()

    var body: some View {
        if enabled && contrast != .increased {
            Self.dots.fill(colors.accent.opacity(colors.dark ? 0.16 : 0.12))
                .frame(width: 170, height: 240)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                .clipped().allowsHitTesting(false).accessibilityHidden(true)
        }
    }
}

struct NeedleTrackPaper: ViewModifier {
    @Environment(\.needleStyle) private var enabled
    @Environment(\.listeningColors) private var colors
    let hasRows: Bool

    func body(content: Content) -> some View {
        if enabled && hasRows {
            content.padding(.horizontal, 10).padding(.vertical, 6)
                .background(colors.printedPaper, in: RoundedRectangle(cornerRadius: 6))
                .overlay {
                    RoundedRectangle(cornerRadius: 6).strokeBorder(colors.line.opacity(0.48))
                        .allowsHitTesting(false)
                }
        } else { content }
    }
}

/// One geometry for the local sample, album page and swipe preview. No artwork
/// request is made here, so the caller retains its existing cache and lifetime.
struct NeedleSleeve<Artwork: View>: View {
    @Environment(\.listeningColors) private var colors
    @ViewBuilder let artwork: (CGFloat) -> Artwork

    var body: some View {
        Color.clear.aspectRatio(1.36, contentMode: .fit).frame(maxWidth: 480)
            .overlay {
                GeometryReader { box in
                    let side = min(box.size.height * 0.94, box.size.width * 0.7)
                    let edge = side * 0.015
                    let vinyl = side * 0.97
                    ZStack {
                        Circle().fill(AngularGradient(
                            colors: [.black, .white.opacity(0.22), .black, .black,
                                     .white.opacity(0.12), .black, .black], center: .center))
                            .background(.black, in: Circle())
                        Canvas { context, size in
                            var grooves = Path()
                            let bounds = CGRect(origin: .zero, size: size)
                            for n in 1...48 where !n.isMultiple(of: 12) {
                                let inset = size.width * (0.013 + CGFloat(n) * 0.006)
                                grooves.addEllipse(in: bounds.insetBy(dx: inset, dy: inset))
                            }
                            context.stroke(grooves, with: .color(.white.opacity(0.16)), lineWidth: 0.5)
                        }
                        Circle().fill(colors.action).frame(width: vinyl * 0.34, height: vinyl * 0.34)
                        Circle().stroke(Color.white.opacity(0.28), lineWidth: 1)
                    }
                    .frame(width: vinyl, height: vinyl)
                    .position(x: box.size.width - vinyl / 2 - edge, y: box.size.height / 2)
                    artwork(side - 2 * edge)
                        .frame(width: side, height: side)
                        .background(colors.printedPaper)
                        .overlay(Rectangle().strokeBorder(colors.line.opacity(0.5)))
                        .rotationEffect(.degrees(-1.5))
                        .shadow(color: .black.opacity(0.32), radius: side * 0.018, x: edge, y: edge)
                        .position(x: side / 2 + edge, y: box.size.height / 2)
                }
            }
            .allowsHitTesting(false).accessibilityHidden(true)
    }
}
#endif
