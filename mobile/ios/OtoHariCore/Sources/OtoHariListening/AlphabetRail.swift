#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore

struct AlphabetRail: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ObservedObject var selection: PhoneSelection
    let sort: LibrarySort
    let picks: [Pick]
    let tracks: [Track]
    let next: String?
    let loading, failed: Bool
    let more: () -> Void
    let scroll: (String) -> Void

    @State private var index = 0
    @GestureState private var dragging = false
    @State private var feedback = UISelectionFeedbackGenerator()
    @State private var jump: AlphabetJump?
    @State private var serial = 0
    @State private var notice: String?

    private var letters: [Character] {
        sort.descending ? Array(AlphabetJump.letters.reversed()) : AlphabetJump.letters
    }

    private var count: Int { picks.isEmpty ? tracks.count : picks.count }

    private func select(_ i: Int, commit: Bool) {
        if index != i { feedback.selectionChanged() }
        index = i
        notice = nil
        jump = commit ? AlphabetJump(letters[i]) : nil
        if commit { serial &+= 1 }
    }

    private func title(_ i: Int) -> String {
        if !picks.isEmpty {
            let pin = picks[i].pin
            return sort.field == .artist ? pin.detail : pin.title
        }
        switch sort.field {
        case .artist: return tracks[i].artistName
        case .album: return tracks[i].albumTitle
        default: return tracks[i].title
        }
    }

    @MainActor
    private func advance() async {
        guard !loading, !selection.isSelecting, var request = jump else { return }
        switch request.advance(count: count, next: next, title: title) {
        case .found(let i):
            let anchor = picks.isEmpty ? "item:tracks:" + tracks[i].id + ":" + String(i) :
                "item:rows:" + picks[i].shelf + ":" + picks[i].pin.id
            await Task.yield()
            guard !Task.isCancelled, jump != nil else { return }
            scroll(anchor)
        case .more:
            if !failed {
                jump = request
                more()
                return
            }
            notice = language[.retry]
        case .stopped: notice = language[.loadMore]
        case .missing: notice = language[.searchNoMatch]
        }
        jump = nil
    }

    private struct Page: Equatable {
        let serial, count: Int
        let loading: Bool
        let cursor: String?
    }

    var body: some View {
        if !selection.isSelecting {
            GeometryReader { area in
                let height = max(1, min(405, area.size.height))
                let stride = height >= 300 ? 1 : height >= 160 ? 2 : 4
                let symbols = letters
                ZStack {
                    ForEach(symbols.indices, id: \.self) { i in
                        if i.isMultiple(of: stride) {
                            Text(String(symbols[i])).font(.system(size: 10, weight: .semibold))
                                .foregroundStyle(i == index ? colors.accent : colors.muted)
                                .position(x: 16, y: (CGFloat(i) + 0.5) * height / CGFloat(symbols.count))
                        }
                    }
                }
                .frame(width: 32, height: height)
                .contentShape(Rectangle())
                .preserveHorizontalScroll()
                .gesture(DragGesture(minimumDistance: 0)
                    .updating($dragging) { _, state, _ in state = true }
                    .onChanged { select(AlphabetJump.index($0.location.y / height), commit: false) }
                    .onEnded { select(AlphabetJump.index($0.location.y / height), commit: true) })
                .modifier(RailKeyboard(index: index, descending: sort.descending) {
                    select($0, commit: true)
                })
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(language[.jumpToLetter]))
                .accessibilityValue(Text(String(symbols[index])))
                .accessibilityAdjustableAction { direction in
                    let step = direction == .increment ? 1 : -1
                    select(max(0, min(symbols.count - 1, index + step)), commit: true)
                }
                .overlay(alignment: .trailing) {
                    if dragging || jump != nil || notice != nil {
                        let tail = notice.map { " · " + $0 } ?? (jump == nil ? "" : "…")
                        Text(String(symbols[index]) + tail)
                            .font(notice == nil ? .title.bold() : .callout)
                            .foregroundStyle(colors.accent).padding(12)
                            .background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .frame(width: 190, alignment: .trailing).offset(x: -36)
                            .allowsHitTesting(false).accessibilityHidden(true)
                    }
                }
                .frame(maxHeight: .infinity)
            }
            .frame(width: 32)
            .task(id: Page(serial: serial, count: count, loading: loading, cursor: next)) { await advance() }
            .task(id: notice) {
                guard let notice else { return }
                UIAccessibility.post(notification: .announcement, argument: notice)
                try? await Task.sleep(nanoseconds: 1_900_000_000)
                if !Task.isCancelled { self.notice = nil }
            }
            .onDisappear { jump = nil }
        }
    }
}

/// Match 1.8's keyboard shortcuts without intercepting typing in search
/// or moving focus away from the list when a new page is appended.
private struct RailKeyboard: ViewModifier {
    let index: Int
    let descending: Bool
    let select: (Int) -> Void

    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 17, *) {
            content.focusable().onKeyPress(phases: [.down, .repeat]) { event in
                guard event.modifiers.intersection([.command, .control, .option]).isEmpty else { return .ignored }
                let last = AlphabetJump.letters.count - 1
                switch event.key {
                case .upArrow, .leftArrow: select(max(0, index - 1))
                case .downArrow, .rightArrow: select(min(last, index + 1))
                case .home: select(0)
                case .end: select(last)
                default:
                    guard let target = AlphabetJump.shortcut(event.characters, descending: descending) else { return .ignored }
                    select(target)
                }
                return .handled
            }
        } else {
            content
        }
    }
}
#endif
