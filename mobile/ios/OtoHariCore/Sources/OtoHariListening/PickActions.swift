#if canImport(CoreGraphics)
import CoreGraphics
#endif
import Foundation

// Preserve source order and keep each control mounted when the available width changes.
struct PickActionRows {
    let frames: [CGRect]
    let size: CGSize

    init(width: CGFloat?, spacing: CGFloat, buttons: [CGSize]) {
        let limit = width ?? .infinity
        var result = [CGRect]()
        var rowStart = 0
        var x: CGFloat = 0, y: CGFloat = 0, height: CGFloat = 0, widest: CGFloat = 0
        func alignRow() {
            for index in rowStart..<result.count {
                let offset = (height - result[index].size.height) / 2
                result[index].origin.y += offset
            }
        }
        for button in buttons {
            if rowStart < result.count && x + button.width > limit {
                alignRow()
                rowStart = result.count
                x = 0
                y += height + spacing
                height = 0
            }
            result.append(CGRect(origin: CGPoint(x: x, y: y), size: button))
            height = max(height, button.height)
            widest = max(widest, x + button.width)
            x += button.width + spacing
        }
        alignRow()
        frames = result
        size = CGSize(width: widest, height: y + height)
    }
}

#if os(iOS) || os(tvOS)
import SwiftUI

struct PickActions: Layout {
    let spacing: CGFloat

    private func rows(_ width: CGFloat?, _ subviews: Subviews) -> PickActionRows {
        let available = ProposedViewSize(width: width, height: nil)
        return PickActionRows(width: width, spacing: spacing, buttons: subviews.map { button in
            let ideal = button.sizeThatFits(.unspecified)
            return ideal.width > (width ?? .infinity) ? button.sizeThatFits(available) : ideal
        })
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        rows(proposal.width, subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let plan = rows(bounds.width, subviews)
        for (button, frame) in zip(subviews, plan.frames) {
            button.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY),
                         anchor: .topLeading, proposal: ProposedViewSize(frame.size))
        }
    }
}
#endif
