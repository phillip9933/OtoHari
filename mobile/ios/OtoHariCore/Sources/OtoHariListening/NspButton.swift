#if os(iOS)
import SwiftUI
import UniformTypeIdentifiers
import OtoHariCore

struct NspButton: View {
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let edit: (NspImport) -> Void
    @State private var open = false

    var body: some View {
        Button { open = true } label: {
            HStack(spacing: 8) {
                AppGlyph(name: "upload").frame(width: 18, height: 18)
                Text("Import Navidrome playlist")
            }.frame(minHeight: 44)
        }
        .listeningSecondary()
        .sheet(isPresented: $open) {
            NspReview(session: session, expired: expired, edit: edit)
        }
    }
}

private struct NspReview: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.dismiss) private var dismiss
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let edit: (NspImport) -> Void
    @State private var choosing = false
    @State private var report: NspImport?
    @State private var message: String?
    @State private var work: Task<Void, Never>?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Import Navidrome playlist").font(.headline)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    Text("Choosing a .nsp file sends it to your DN server for review. Maximum 64 KiB. Nothing is saved until you save the playlist.")
                    if work != nil { ProgressView() }
                    if let message { Text(message) }
                    if let report {
                        if !report.title.isEmpty { Text(report.title).font(.headline) }
                        Text(report.summary)
                        ForEach(report.notes.indices, id: \.self) { index in Text(report.notes[index]) }
                    }
                }
            }
            HStack {
                Button("Cancel") { dismiss() }.listeningSecondary()
                Spacer()
                if let report, report.rules != nil {
                    Button("Review draft") { dismiss(); edit(report) }.listeningPrimary()
                } else {
                    Button("Choose file") { choosing = true }.listeningPrimary().disabled(work != nil)
                }
            }
        }
        .padding(20)
        .foregroundStyle(colors.text)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.data]) { result in
            work = Task {
                defer { work = nil }
                do {
                    let url = try result.get()
                    report = nil
                    message = nil
                    let preview = try await session.previewNsp(url)
                    try Task.checkCancellation()
                    report = preview
                    if preview == nil { message = "This DN server doesn’t support Navidrome import." }
                } catch DNError.signedOut {
                    if !Task.isCancelled { expired() }
                } catch {
                    if !Task.isCancelled && (error as? CocoaError)?.code != .userCancelled {
                        message = "Couldn’t preview this file. Check your connection and choose a valid .nsp file."
                    }
                }
            }
        }
        .onDisappear { work?.cancel() }
    }
}
#endif
