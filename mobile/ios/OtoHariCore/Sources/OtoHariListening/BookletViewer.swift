#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
#if os(iOS)
import PDFKit
import UIKit
#endif

struct TrackCreditsSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    let session: DroppedNeedle.LibrarySession
    let track: Track
    var stored: Track? = nil
    var onSelectContributor: ((CreditEntry) -> Void)? = nil

    @State private var payload: TrackCreditsPayload = .empty
    @State private var loading = true
    @State private var loadError = false
    @State private var retry = 0
    @State private var cachedBookletIDs = Set<String>()
    @State private var selectedBooklet: BookletAsset?
    @State private var selectedContributor: CreditEntry?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 20 : 14) {
            HStack {
                Text("Credits & liner notes")
                    .font(.title3.bold())
                    .foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                #if os(iOS)
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                #else
                Button(language[.close]) { dismiss() }
                #endif
            }

            HStack(spacing: 12) {
                AlbumThumbnail(
                    session: session,
                    id: track.artworkKey,
                    side: television ? 64 : 44,
                    reportTrack: track
                )
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .accessibilityHidden(true)

                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title)
                        .font(.headline)
                        .foregroundStyle(colors.text)
                        .lineLimit(2)
                    let subtitle = [track.artistName, track.albumTitle]
                        .filter { !$0.isEmpty }
                        .joined(separator: " · ")
                    if !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.caption)
                            .foregroundStyle(colors.muted)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }

            ScrollView {
                VStack(alignment: .leading, spacing: television ? 22 : 16) {
                    if loading && payload.isEmpty {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Loading credits…")
                                .font(.subheadline)
                                .foregroundStyle(colors.muted)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 12)
                    } else if payload.isEmpty {
                        fallbackView
                    } else {
                        if !payload.booklets.isEmpty {
                            bookletsSection
                        }
                        if let notes = payload.linerNotes, !notes.isEmpty {
                            linerNotesSection(notes)
                        }
                        if !payload.groupedCredits.isEmpty {
                            creditsSection
                        }
                        if let label = payload.label, !label.isEmpty {
                            labelSection(label)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 4)
            }
        }
        .padding(television ? 44 : 20)
        .listeningSheetSurface()
        #if os(iOS)
        .presentationDragIndicator(.visible)
        .sheet(item: $selectedBooklet) { booklet in
            BookletPDFSheet(session: session, asset: booklet) {
                cachedBookletIDs.insert(booklet.id)
            }
        }
        #endif
        .sheet(item: $selectedContributor) { contributor in
            ContributorDetailSheet(
                contributor: contributor,
                allCredits: payload.credits,
                track: track
            )
            #if os(iOS)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            #endif
        }
        .task(id: "\(track.id):\(session.offlineOnly):\(retry)") {
            await loadCredits()
        }
    }

    @MainActor
    private func loadCredits() async {
        loading = true
        loadError = false
        do {
            let result = try await session.trackCredits(track)
            guard !Task.isCancelled else { return }
            payload = result
            var cached = Set<String>()
            for booklet in result.booklets {
                if await BookletCache.shared.hasCachedPDF(for: booklet, scope: session.bookletCacheScope) {
                    cached.insert(booklet.id)
                }
            }
            guard !Task.isCancelled else { return }
            cachedBookletIDs = cached
            loading = false
        } catch {
            guard !Task.isCancelled else { return }
            loadError = true
            loading = false
        }
    }

    @ViewBuilder
    private var bookletsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Digital booklets")
                .font(.headline)
                .foregroundStyle(colors.accent)
                .accessibilityAddTraits(.isHeader)

            VStack(spacing: 0) {
                ForEach(Array(payload.booklets.enumerated()), id: \.element.id) { index, booklet in
                    if index > 0 {
                        Divider().overlay(colors.line)
                    }
                    #if os(iOS)
                    if booklet.isPDF {
                        Button {
                            selectedBooklet = booklet
                        } label: {
                            bookletRowContent(booklet, interactive: true)
                        }
                        .buttonStyle(.plain)
                    } else {
                        bookletRowContent(booklet, interactive: false)
                    }
                    #else
                    VStack(alignment: .leading, spacing: 4) {
                        bookletRowContent(booklet, interactive: false)
                        if booklet.isPDF {
                            Text("Digital PDF booklets can be opened on iPhone or iPad.")
                                .font(.caption)
                                .foregroundStyle(colors.muted)
                                .padding(.horizontal, 14)
                                .padding(.bottom, 10)
                        }
                    }
                    #endif
                }
            }
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
        }
    }

    private func bookletRowContent(_ booklet: BookletAsset, interactive: Bool) -> some View {
        let isCached = cachedBookletIDs.contains(booklet.id)
        let detailParts = [
            booklet.isPDF ? "PDF" : nil,
            booklet.formattedSize,
            isCached ? "Saved offline" : nil
        ].compactMap { $0 }

        return HStack(spacing: 12) {
            AppGlyph(name: "bookmark")
                .frame(width: television ? 24 : 20, height: television ? 24 : 20)
                .foregroundStyle(colors.accent)
            VStack(alignment: .leading, spacing: 2) {
                Text(booklet.title)
                    .font(.body.weight(.medium))
                    .foregroundStyle(colors.text)
                    .multilineTextAlignment(.leading)
                if !detailParts.isEmpty {
                    Text(detailParts.joined(separator: " · "))
                        .font(.caption)
                        .foregroundStyle(isCached ? colors.accent : colors.muted)
                }
            }
            Spacer(minLength: 4)
            if interactive {
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(colors.muted)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private func linerNotesSection(_ notes: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Liner notes")
                .font(.headline)
                .foregroundStyle(colors.accent)
                .accessibilityAddTraits(.isHeader)

            Text(notes)
                .font(.subheadline)
                .foregroundStyle(colors.text)
                .lineSpacing(4)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                #if os(iOS)
                .textSelection(.enabled)
                #endif
        }
    }

    @ViewBuilder
    private var creditsSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Credits")
                .font(.headline)
                .foregroundStyle(colors.accent)
                .accessibilityAddTraits(.isHeader)

            ForEach(payload.groupedCredits) { group in
                VStack(alignment: .leading, spacing: 6) {
                    Text(group.role.displayName)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(colors.muted)
                        .textCase(.uppercase)

                    VStack(spacing: 0) {
                        ForEach(Array(group.entries.enumerated()), id: \.element.id) { index, entry in
                            if index > 0 {
                                Divider().overlay(colors.line)
                            }
                            Button {
                                if let onSelectContributor {
                                    onSelectContributor(entry)
                                } else {
                                    selectedContributor = entry
                                }
                            } label: {
                                HStack(spacing: 10) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(entry.name)
                                            .font(.body.weight(.medium))
                                            .foregroundStyle(colors.text)
                                            .multilineTextAlignment(.leading)
                                        if let detail = entry.detail {
                                            Text(detail)
                                                .font(.caption)
                                                .foregroundStyle(colors.muted)
                                                .multilineTextAlignment(.leading)
                                        }
                                    }
                                    Spacer(minLength: 4)
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(colors.muted)
                                        .accessibilityHidden(true)
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .frame(minHeight: 44)
                                .contentShape(Rectangle())
                            }
                            #if os(iOS)
                            .buttonStyle(.plain)
                            #endif
                            .accessibilityLabel(Text(entry.detail.map { "\(entry.name), \(group.role.displayName), \($0)" } ?? "\(entry.name), \(group.role.displayName)"))
                        }
                    }
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                }
            }
        }
    }

    @ViewBuilder
    private func labelSection(_ label: String) -> some View {
        HStack(spacing: 10) {
            AppGlyph(name: "disc_3")
                .frame(width: 18, height: 18)
                .foregroundStyle(colors.muted)
            Text(label)
                .font(.caption)
                .foregroundStyle(colors.muted)
        }
        .padding(.horizontal, 4)
    }

    @ViewBuilder
    private var fallbackView: some View {
        let info = TrackReport(track, stored: stored)
        if info.artist != nil || info.album != nil || info.albumArtist != nil || info.year != nil || info.genre != nil {
            VStack(alignment: .leading, spacing: 6) {
                Text("Track attribution")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(colors.muted)
                    .textCase(.uppercase)

                VStack(spacing: 0) {
                    if let artist = info.artist {
                        fallbackFactRow("Artist", artist)
                    }
                    if let albumArtist = info.albumArtist, albumArtist != info.artist {
                        Divider().overlay(colors.line)
                        fallbackFactRow("Album artist", albumArtist)
                    }
                    if let album = info.album {
                        Divider().overlay(colors.line)
                        fallbackFactRow("Album", album)
                    }
                    if let year = info.year {
                        Divider().overlay(colors.line)
                        fallbackFactRow("Year", String(year))
                    }
                    if let genre = info.genre {
                        Divider().overlay(colors.line)
                        fallbackFactRow("Genre", genre)
                    }
                }
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
        }

        VStack(alignment: .leading, spacing: 8) {
            Text(session.offlineOnly
                 ? "Extended credits and digital booklets aren’t cached on this device."
                 : loadError
                 ? "Couldn’t load extended credits from your server."
                 : "No extended credits or liner notes yet.")
                .font(.subheadline.weight(.medium))
                .foregroundStyle(colors.text)

            Text(session.offlineOnly
                 ? "Connect to your DroppedNeedle server to load track credits or open digital PDF booklets for offline viewing."
                 : loadError
                 ? "Check your server connection and try again."
                 : "When your DroppedNeedle server advertises performer credits, liner notes, or album PDF booklets, they’ll appear here.")
                .font(.caption)
                .foregroundStyle(colors.muted)

            if loadError && !session.offlineOnly {
                Button(language[.retry]) { retry += 1 }
                    .listeningSecondary()
                    .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
    }

    private func fallbackFactRow(_ label: String, _ value: String) -> some View {
        HStack(spacing: 8) {
            Text(label)
                .font(.subheadline)
                .foregroundStyle(colors.muted)
            Spacer(minLength: 8)
            Text(value)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(colors.text)
                .multilineTextAlignment(.trailing)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 44)
        .accessibilityElement(children: .combine)
    }
}

private struct ContributorDetailSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    let contributor: CreditEntry
    let allCredits: [CreditEntry]
    let track: Track
    @State private var copied = false

    private var matchingCredits: [CreditEntry] {
        let matches = allCredits.filter {
            $0.name.caseInsensitiveCompare(contributor.name) == .orderedSame
        }
        return matches.isEmpty ? [contributor] : matches
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 20 : 14) {
            HStack {
                AppGlyph(name: "user_round")
                    .frame(width: television ? 26 : 20, height: television ? 26 : 20)
                    .foregroundStyle(colors.accent)
                Text(contributor.name)
                    .font(.title3.bold())
                    .foregroundStyle(colors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                #if os(iOS)
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                #else
                Button(language[.close]) { dismiss() }
                #endif
            }

            Text(track.title)
                .font(.caption)
                .foregroundStyle(colors.muted)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Roles on this track")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(colors.muted)
                        .textCase(.uppercase)

                    VStack(spacing: 0) {
                        ForEach(Array(matchingCredits.enumerated()), id: \.element.id) { index, entry in
                            if index > 0 {
                                Divider().overlay(colors.line)
                            }
                            HStack(spacing: 10) {
                                Text(entry.role.displayName)
                                    .font(.body.weight(.medium))
                                    .foregroundStyle(colors.text)
                                Spacer(minLength: 8)
                                if let detail = entry.detail {
                                    Text(detail)
                                        .font(.subheadline)
                                        .foregroundStyle(colors.muted)
                                        .multilineTextAlignment(.trailing)
                                }
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                            .frame(minHeight: 44)
                            .accessibilityElement(children: .combine)
                        }
                    }
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))

                    #if os(iOS)
                    Button {
                        UIPasteboard.general.string = contributor.name
                        copied = true
                    } label: {
                        HStack(spacing: 8) {
                            AppGlyph(name: copied ? "check" : "info")
                                .frame(width: 16, height: 16)
                            Text(copied ? "Copied name" : "Copy contributor name")
                        }
                        .frame(maxWidth: .infinity)
                        .frame(minHeight: 44)
                    }
                    .listeningSecondary()
                    #endif
                }
                .padding(.vertical, 4)
            }
        }
        .padding(television ? 44 : 20)
        .listeningSheetSurface()
    }
}

#if os(iOS)
struct BookletPDFSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    let session: DroppedNeedle.LibrarySession
    let asset: BookletAsset
    var onCached: (() -> Void)? = nil

    @State private var localURL: URL?
    @State private var loading = true
    @State private var failed = false
    @State private var currentPage = 1
    @State private var totalPages = 0
    @State private var refreshToken = 0

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                PhoneAlbumButton(label: language[.close], icon: "x") { dismiss() }
                VStack(alignment: .leading, spacing: 2) {
                    Text(asset.title)
                        .font(.headline)
                        .foregroundStyle(colors.text)
                        .lineLimit(1)
                    HStack(spacing: 6) {
                        if totalPages > 0 {
                            Text("Page \(currentPage) of \(totalPages)")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(colors.muted)
                        }
                        if localURL != nil {
                            if totalPages > 0 {
                                Text("·").font(.caption).foregroundStyle(colors.muted)
                            }
                            Text("Saved offline")
                                .font(.caption)
                                .foregroundStyle(colors.accent)
                        }
                    }
                }
                Spacer(minLength: 4)
                if !session.offlineOnly && !loading {
                    PhoneAlbumButton(label: "Refresh booklet", icon: "refresh_cw") {
                        refreshToken += 1
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(colors.surface)

            Divider().overlay(colors.line)

            ZStack(alignment: .bottom) {
                if let localURL {
                    BookletPDFView(
                        url: localURL,
                        backgroundColor: UIColor(colors.canvas),
                        currentPage: $currentPage,
                        totalPages: $totalPages
                    )
                    .ignoresSafeArea(.container, edges: .bottom)

                    if totalPages > 1 {
                        Text("\(currentPage) / \(totalPages)")
                            .font(.caption.weight(.semibold).monospacedDigit())
                            .foregroundStyle(colors.text)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .phoneSurface(colors.phoneRaised, in: Capsule(), role: .control)
                            .padding(.bottom, 16)
                            .accessibilityLabel(Text("Page \(currentPage) of \(totalPages)"))
                    }
                } else if loading {
                    VStack(spacing: 12) {
                        Spacer()
                        ProgressView()
                        Text("Loading booklet…")
                            .font(.subheadline)
                            .foregroundStyle(colors.muted)
                        Spacer()
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    VStack(spacing: 12) {
                        Spacer()
                        Text(session.offlineOnly
                             ? "This booklet isn’t saved for offline viewing yet."
                             : "Couldn’t open this PDF booklet.")
                            .font(.headline)
                            .foregroundStyle(colors.text)
                            .multilineTextAlignment(.center)
                        Text(session.offlineOnly
                             ? "Connect to your DroppedNeedle server to download and cache it locally."
                             : "Check your server connection and try again.")
                            .font(.subheadline)
                            .foregroundStyle(colors.muted)
                            .multilineTextAlignment(.center)
                        if !session.offlineOnly {
                            Button(language[.retry]) { refreshToken += 1 }
                                .listeningSecondary()
                                .padding(.top, 4)
                        }
                        Spacer()
                    }
                    .padding(24)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .listeningSheetSurface()
        .task(id: "\(asset.id):\(refreshToken)") {
            await loadPDF()
        }
    }

    @MainActor
    private func loadPDF() async {
        loading = true
        failed = false
        do {
            let url = try await session.bookletPDF(asset, forceRefresh: refreshToken > 0)
            guard !Task.isCancelled else { return }
            localURL = url
            loading = false
            onCached?()
        } catch {
            guard !Task.isCancelled else { return }
            failed = true
            loading = false
        }
    }
}

private struct BookletPDFView: UIViewRepresentable {
    let url: URL
    let backgroundColor: UIColor
    @Binding var currentPage: Int
    @Binding var totalPages: Int

    func makeCoordinator() -> Coordinator {
        Coordinator(currentPage: $currentPage, totalPages: $totalPages)
    }

    func makeUIView(context: Context) -> PDFView {
        let pdfView = PDFView()
        pdfView.autoScales = true
        pdfView.displayMode = .singlePageContinuous
        pdfView.displayDirection = .vertical
        pdfView.displaysPageBreaks = true
        pdfView.usePageViewController(false)
        pdfView.backgroundColor = backgroundColor
        context.coordinator.observe(pdfView)
        load(url, into: pdfView, coordinator: context.coordinator)
        return pdfView
    }

    func updateUIView(_ pdfView: PDFView, context: Context) {
        pdfView.backgroundColor = backgroundColor
        if context.coordinator.loadedURL != url {
            load(url, into: pdfView, coordinator: context.coordinator)
        }
    }

    private func load(_ url: URL, into pdfView: PDFView, coordinator: Coordinator) {
        coordinator.loadedURL = url
        guard let document = PDFDocument(url: url) else {
            pdfView.document = nil
            DispatchQueue.main.async {
                coordinator.totalPages.wrappedValue = 0
                coordinator.currentPage.wrappedValue = 1
            }
            return
        }
        pdfView.document = document
        pdfView.autoScales = true
        DispatchQueue.main.async {
            let fit = pdfView.scaleFactorForSizeToFit
            if fit > 0 {
                pdfView.minScaleFactor = fit * 0.85
                pdfView.maxScaleFactor = max(fit * 5.0, 5.0)
            }
            coordinator.syncPage(from: pdfView)
        }
    }

    final class Coordinator: NSObject {
        var currentPage: Binding<Int>
        var totalPages: Binding<Int>
        var loadedURL: URL?
        private var observer: NSObjectProtocol?

        init(currentPage: Binding<Int>, totalPages: Binding<Int>) {
            self.currentPage = currentPage
            self.totalPages = totalPages
        }

        deinit {
            if let observer {
                NotificationCenter.default.removeObserver(observer)
            }
        }

        func observe(_ pdfView: PDFView) {
            observer = NotificationCenter.default.addObserver(
                forName: .PDFViewPageChanged,
                object: pdfView,
                queue: .main
            ) { [weak self, weak pdfView] _ in
                guard let self, let pdfView else { return }
                self.syncPage(from: pdfView)
            }
        }

        func syncPage(from pdfView: PDFView) {
            guard let document = pdfView.document else {
                totalPages.wrappedValue = 0
                currentPage.wrappedValue = 1
                return
            }
            let count = document.pageCount
            totalPages.wrappedValue = count
            if let page = pdfView.currentPage {
                let index = document.index(for: page)
                currentPage.wrappedValue = index == NSNotFound ? 1 : index + 1
            } else {
                currentPage.wrappedValue = 1
            }
        }
    }
}
#endif
#endif
