#if os(iOS) || os(tvOS)
import SwiftUI

extension View {
    /// Presents a native pull-down sheet on iOS and a full-screen cover on tvOS.
    @ViewBuilder func adaptiveSheet<Content: View>(
        isPresented: Binding<Bool>,
        onDismiss: (() -> Void)? = nil,
        @ViewBuilder content: @escaping () -> Content
    ) -> some View {
        #if os(tvOS)
        fullScreenCover(isPresented: isPresented, onDismiss: onDismiss, content: content)
        #else
        sheet(isPresented: isPresented, onDismiss: onDismiss) {
            content()
                .presentationDragIndicator(.visible)
        }
        #endif
    }

    /// Presents a native pull-down sheet for an optional item on iOS and a full-screen cover on tvOS.
    @ViewBuilder func adaptiveSheet<Item: Identifiable, Content: View>(
        item: Binding<Item?>,
        onDismiss: (() -> Void)? = nil,
        @ViewBuilder content: @escaping (Item) -> Content
    ) -> some View {
        #if os(tvOS)
        fullScreenCover(item: item, onDismiss: onDismiss, content: content)
        #else
        sheet(item: item, onDismiss: onDismiss) { entry in
            content(entry)
                .presentationDragIndicator(.visible)
        }
        #endif
    }
}
#endif
