#if os(tvOS) || os(iOS)
import SwiftUI

struct WebDetail: View {
    let url: URL?
    let label: String
    var close: () -> Void = {}
    @State private var presented = false
    #if os(iOS)
    @Environment(\.openURL) private var openURL
    #endif

    var body: some View {
        if let url {
            #if os(tvOS)
            Button("Open on phone") { presented = true }
                .fullScreenCover(isPresented: $presented) {
                    VStack(spacing: 28) {
                        Text(label).font(.title)
                        if let code = linkQR(url.absoluteString) {
                            Image(uiImage: code).interpolation(.none).resizable()
                                .frame(width: 410, height: 410).accessibilityLabel("Scan to open on phone")
                        }
                        Text(url.absoluteString).font(.caption)
                        Button("Close") { presented = false }
                    }.padding(60)
                }
            #else
            Button {
                openURL(url) { accepted in
                    if accepted { close() } else { presented = true }
                }
            } label: {
                Label {
                    Text(label)
                } icon: {
                    AppGlyph(name: "external_link").frame(width: 18, height: 18)
                }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .alert("Couldn’t open the web app", isPresented: $presented) { Button("OK") {} }
            #endif
        }
    }
}
#endif
