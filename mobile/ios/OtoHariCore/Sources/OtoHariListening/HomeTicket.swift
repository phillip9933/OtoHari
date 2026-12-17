#if os(iOS)
import SwiftUI

struct HomeTicket: View {
    let year: Int
    let open: () -> Void
    let dismiss: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            Button(action: open) {
                HStack(spacing: 10) {
                    Text(String(year)).font(.title.weight(.black)).foregroundStyle(.tint)
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 6) {
                            Text("NEW").font(.system(size: 10, weight: .bold, design: .monospaced))
                                .padding(.horizontal, 4).padding(.vertical, 2)
                                .background(Color.accentColor, in: RoundedRectangle(cornerRadius: 3))
                                .foregroundStyle(Color(uiColor: .systemBackground))
                            Text("Your year is ready").font(.subheadline.bold()).fixedSize(horizontal: false, vertical: true)
                        }
                        HStack(spacing: 6) {
                            Canvas { context, size in
                                let unit = size.width / 60
                                for i in 0..<60 {
                                    let thick = (2...4).contains(i % 7) || i % 3 == 0
                                    let bar = CGRect(x: CGFloat(i) * unit, y: 0, width: unit * (thick ? 0.75 : 0.28), height: size.height)
                                    context.fill(Path(bar), with: .foreground)
                                }
                            }.frame(height: 12).opacity(0.6).accessibilityHidden(true)
                            Text("Open").font(.caption.bold()).foregroundStyle(.tint)
                            Image(systemName: "arrow.right").font(.caption).foregroundStyle(.tint)
                        }
                    }
                }.padding(.leading, 12).padding(.vertical, 10).contentShape(Rectangle())
            }.accessibilityLabel("Open your \(String(year)) year in review")
            Button(action: dismiss) {
                Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(Rectangle())
            }.accessibilityLabel("Dismiss \(String(year)) year in review")
        }
        .buttonStyle(.plain)
        .background(.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 6))
        .overlay(RoundedRectangle(cornerRadius: 6).stroke(.tint, lineWidth: 1).allowsHitTesting(false))
    }
}
#endif
