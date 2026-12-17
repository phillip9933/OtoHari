#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct PendingLink: Equatable {
    let song: Track
    let link: TrackLink
}

struct LinkLookup: ViewModifier {
    let session: DroppedNeedle.LibrarySession
    @Binding var pending: PendingLink?
    let expired: () -> Void
    let open: (Pin) -> Void
    @State private var failed = false

    private func dismiss() { pending = nil; failed = false }

    func body(content: Content) -> some View {
        content.disabled(pending != nil).accessibilityHidden(pending != nil)
            .overlay {
                if let request = pending {
                    VStack(spacing: 16) {
                        Text(request.link.rawValue).font(.headline)
                        Text(failed ? "Couldn’t find this credit in your library." : "Finding this track in your library…")
                        Button(failed ? "Close" : "Cancel", action: dismiss)
                    }
                    .padding(24)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                    .padding()
                    #if os(tvOS)
                    .onExitCommand(perform: dismiss)
                    #endif
                    .task(id: request) {
                        do {
                            let pin = try await session.resolveLink(request.song, link: request.link)
                            guard !Task.isCancelled, pending == request else { return }
                            if let pin { dismiss(); open(pin) } else { failed = true }
                        } catch DNError.signedOut {
                            if !Task.isCancelled, pending == request { dismiss(); expired() }
                        } catch {
                            if !Task.isCancelled, pending == request { failed = true }
                        }
                    }
                }
            }
    }
}
#endif
