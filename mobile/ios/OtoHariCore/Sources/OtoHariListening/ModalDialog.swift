#if os(iOS) || os(tvOS)
import SwiftUI

extension View {
    /// Presents confirmations as centered modal alerts on iOS so iOS 26 does not float a
    /// popover detached from scrolled buttons over the mini-player/tab bar. Keeps confirmationDialog on tvOS.
    @ViewBuilder func modalDialog<A: View>(
        _ title: String,
        isPresented: Binding<Bool>,
        @ViewBuilder actions: () -> A
    ) -> some View {
        #if os(iOS)
        alert(title, isPresented: isPresented, actions: actions)
        #else
        confirmationDialog(title, isPresented: isPresented, titleVisibility: .visible, actions: actions)
        #endif
    }

    @ViewBuilder func modalDialog<A: View, M: View>(
        _ title: String,
        isPresented: Binding<Bool>,
        @ViewBuilder actions: () -> A,
        @ViewBuilder message: () -> M
    ) -> some View {
        #if os(iOS)
        alert(title, isPresented: isPresented, actions: actions, message: message)
        #else
        confirmationDialog(title, isPresented: isPresented, titleVisibility: .visible, actions: actions, message: message)
        #endif
    }

    @ViewBuilder func modalDialog<A: View, T>(
        _ title: String,
        isPresented: Binding<Bool>,
        presenting data: T?,
        @ViewBuilder actions: (T) -> A
    ) -> some View {
        #if os(iOS)
        alert(title, isPresented: isPresented, presenting: data, actions: actions)
        #else
        confirmationDialog(title, isPresented: isPresented, titleVisibility: .visible, presenting: data, actions: actions)
        #endif
    }

    @ViewBuilder func modalDialog<A: View, M: View, T>(
        _ title: String,
        isPresented: Binding<Bool>,
        presenting data: T?,
        @ViewBuilder actions: (T) -> A,
        @ViewBuilder message: (T) -> M
    ) -> some View {
        #if os(iOS)
        alert(title, isPresented: isPresented, presenting: data, actions: actions, message: message)
        #else
        confirmationDialog(title, isPresented: isPresented, titleVisibility: .visible, presenting: data, actions: actions, message: message)
        #endif
    }
}
#endif
