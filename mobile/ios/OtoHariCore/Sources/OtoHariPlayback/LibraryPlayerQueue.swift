#if canImport(AVFoundation)
import AVFoundation
import CoreGraphics
import Combine
import OtoHariCore

extension LibraryPlayer {
    // Only operate on this signed-in player's local engine. Never steer an AirPlay
    // session, a Jam, a sample, or a different account's player via DN commands.
    func allowsHandoff(_ account: DroppedNeedle.LibrarySession) -> Bool {
        guard session == nil || session?.sessionScope == account.sessionScope else { return false }
        return guest == nil && preview.item == nil && !usesExternalAudio && queueRestore == nil
    }

    func handoffSnapshot() -> QueueSnapshot? {
        guard queue.count <= 2_000, !partialQueue, guest == nil, stationStatus == nil,
              radioStatus != .finding else { return nil }
        return capture()
    }

    func receiveHandoff(_ incoming: HandoffQueue, session: DroppedNeedle.LibrarySession) -> Bool {
        guard allowsHandoff(session), !session.offlineOnly, preferences.online else { return false }
        resetSleep()
        replace(incoming.snapshot, label: nil, session: session, play: incoming.playing)
        return current != nil && !failed
    }

    public func carQueue(limit: Int) -> [CarQueueRow] {
        CarQueueRow.rows(queue, index: index, playing: playing, revision: queueRevision,
                         occurrence: occurrence, limit: limit)
    }

    public func playFromCar(_ row: CarQueueRow) -> Bool {
        advanceIfNeeded()
        guard let target = row.target(in: queue, current: index, revision: queueRevision,
                                      occurrence: occurrence) else { return false }
        preview.close()
        if target == index { resume() }
        else { jump(to: target) }
        return !failed
    }

    public func connectQueue(owner: String, session: DroppedNeedle.LibrarySession, names: SavedQueues?) {
        guard cache == nil, let store = QueueCache(owner: owner) else { return }
        cache = store
        let openingQueue = queueID
        queueRestore = Task { [weak self] in
            defer { self?.queueRestore = nil }
            guard let recovery = await store.load() else { return }
            let saved = recovery.current
            var header: QueueName?
            if let id = saved.savedID { header = try? await names?.info(id) }
            var prior: QueueName?
            if let id = recovery.previous?.savedID { prior = try? await names?.info(id) }
            guard let self, cache === store, queueID == openingQueue, queue.isEmpty else { return }
            self.session = session
            previousQueue = recovery.previous.map { Previous(state: $0, label: prior, playing: false) }
            reporter = makeReporter(session)
            queue = saved.tracks
            upcomingOrder = saved.order ?? UpcomingOrder(count: queue.count)
            index = saved.index
            current = queue[index]
            showPaused(at: Double(saved.offsetMs) / 1000)
            windowStart = saved.windowStart
            continuation = saved.next
            queueName = header
            feed.restore(saved.station)
            repeatMode = saved.repeatMode
            if OtoHariIntentBridge.shared.pendingCommand != nil {
                Task { @MainActor in _ = await OtoHariIntentBridge.shared.drainPendingCommand() }
            }
        }
    }

    @discardableResult
    public func listenAlong(_ page: JamPage, session: DroppedNeedle.LibrarySession, hosting: Bool = false) -> Bool {
        guard let jam = page.jam, (hosting ? jam.canHostHere : jam.canListenAlong), guest == nil, speed == 1,
              !session.offlineOnly, queueRestore == nil else { return false }
        shareOnPause()
        preview.close()
        cancelGuestDJ()
        pauseForPreview()
        checkpoint()
        let host = hosting ? JamHost(page) : nil
        guest = Guest(personal: capture().map { Previous(state: forStorage($0), label: queueName, playing: false) },
                      undo: previousQueue, repeatSetting: repeatMode, host: host)
        listeningAlong = page
        let updates = JamUpdates(session: session)
        jamUpdates = updates
        followTask = Task { @MainActor [weak self] in
            var sync = JamFollow(id: jam.id)
            defer {
                updates.close()
                if !Task.isCancelled { self?.stopListeningAlong() }
                // Cleanup verifies our unique player ID. Never pause a later owner.
                if let host, !session.offlineOnly { Task { try? await host.release(session) } }
            }
            do {
                for await _ in updates.ticks {
                    try Task.checkCancellation()
                    let started = ProcessInfo.processInfo.systemUptime
                    guard let remote = try await session.jams(following: page), remote.jam?.id == jam.id,
                          remote.jam?.host == hosting, !Task.isCancelled, !session.offlineOnly,
                          self?.speed == 1, self?.guest != nil else { return }
                    var frame: JamFrame?
                    if let host, let owner = self {
                        let command = owner.guest?.command ?? .check
                        owner.guest?.command = .check
                        frame = try await host.update(session, current: remote, song: owner.guest?.song,
                            position: owner.milliseconds(owner.playbackPosition) ?? 0,
                            paused: owner.jamPaused, ended: owner.ended,
                            sounding: owner.transportRunning,
                            command: command)
                    }
                    let fresh = frame?.page ?? remote
                    let now = ProcessInfo.processInfo.systemUptime
                    guard !Task.isCancelled, !session.offlineOnly,
                          self?.follow(fresh, hostMove: frame?.move, session: session, sync: &sync, now: Int64(now * 1000),
                                       roundTrip: Int64((now - started) * 1000)) == true else { return }
                    updates.schedule()
                    try await Task.sleep(nanoseconds: 100_000_000)
                }
            } catch { /* A failed read cannot authorize another song. */ }
        }
        return true
    }

    private func follow(_ fresh: JamPage, hostMove: JamMove?, session: DroppedNeedle.LibrarySession, sync: inout JamFollow,
                        now: Int64, roundTrip: Int64) -> Bool {
        guard let jam = fresh.jam, let id = jam.upcoming.first?.id, guest != nil, speed == 1 else { return false }
        listeningAlong = fresh
        if jamPaused { return hostMove == nil || guest?.song == id }
        guest?.driving = true
        defer { guest?.driving = false }
        let rejoin = guest?.syncAgain == true
        if rejoin {
            sync.rejoin()
            guest?.syncAgain = false
        }
        let move = hostMove ?? sync.next(jam, now: now, roundTrip: roundTrip, position: milliseconds(playbackPosition) ?? 0,
                             running: canSeek && transportRunning,
                             converted: preferences.selected.codec != .original, ended: ended)
        switch move {
        case .stop: return false
        case .wait:
            if hostMove != nil && ended { return false }
            if playing { pauseForPreview() }
        case .start(let track, let target):
            jamUpdates?.settle()
            if guest?.song == id && !failed && !ended && canSeek && active != nil {
                seek(to: Double(target) / 1000)
                resumeEngine()
            } else {
                guest?.song = id
                replace(QueueSnapshot(tracks: [track], index: 0, offsetMs: target, repeatMode: 0, next: nil),
                        label: nil, session: session, play: true, temporary: true)
            }
        case .seek(let target):
            seek(to: Double(target) / 1000)
            if hostMove != nil && rejoin { resumeEngine() }
        case .stay:
            if hostMove != nil && rejoin && jam.playing { resumeEngine() }
        }
        return true
    }

    @discardableResult
    func hostControl(_ command: JamCommand) -> Bool {
        guard guest?.host != nil else { return false }
        if !jamPaused, guest?.driving == false, guest?.song != nil {
            guest?.command = command
            jamUpdates?.refresh()
        }
        return true
    }

    public func playJamSong(_ jam: String, from: Int64, song: Int64) {
        guard listeningAlong?.jam?.id == jam, guest?.song == from else { return }
        hostControl(.select(from: from, song: song))
    }

    public func pauseJam(_ paused: Bool) {
        guard guest != nil else { return }
        jamPaused = paused
        if paused {
            pauseForPreview()
            if guest?.host != nil { jamUpdates?.refresh() }
        } else {
            guest?.syncAgain = true
            jamUpdates?.refresh()
        }
    }

    public func stopListeningAlong() {
        guard let visit = guest else { return }
        jamUpdates?.close()
        jamUpdates = nil
        followTask?.cancel()
        followTask = nil
        jamPaused = false
        listeningAlong = nil
        defer { guest = nil; checkpoint() }
        guard visit.song != nil else { return }
        if let personal = visit.personal, let session {
            replace(personal.state, label: personal.label, session: session, play: false, temporary: true)
        } else {
            clearItem()
            queueID = UUID()
            queue = []
            index = 0
            current = nil
            upcomingOrder = UpcomingOrder(count: 0)
            repeatMode = visit.repeatSetting
            #if os(iOS)
            widgetSink?.clear()
            #endif
            publish()
        }
        previousQueue = visit.undo
    }

    public func restorePrevious() {
        stopListeningAlong()
        guard let previousQueue, let session else { return }
        resetSleep()
        replace(previousQueue.state, label: previousQueue.label, session: session, play: previousQueue.playing)
    }

    func forStorage(_ state: QueueSnapshot) -> QueueSnapshot {
        guard let active, !failed, active.source.index == state.index,
              engine.currentItem === active.item, active.item.status == .readyToPlay else { return state }
        return state.withPlaybackDuration(trackID: active.source.track.id, seconds: active.item.duration.seconds)
    }

    func capture() -> QueueSnapshot? {
        guard queue.indices.contains(index) else { return nil }
        return QueueSnapshot(tracks: queue, index: index, offsetMs: ended ? 0 : milliseconds(position) ?? 0,
                             repeatMode: repeatMode, next: continuation, order: upcomingOrder.snapshot,
                             station: feed.snapshot, savedID: queueName?.id, windowStart: windowStart)
    }

    public func checkpoint() {
        guard guest == nil, let cache, let state = capture() else { return }
        lastSave = ProcessInfo.processInfo.systemUptime
        cache.save(forStorage(state), previous: previousQueue?.state)
    }

    func cancelRefill() {
        requests.cancelNextPage()
        pending?.cancel()
        pending = nil
        queueRefill = nil
        resumeOnRefill = false
    }

    public func loadMoreSongs(origin: UUID) {
        if origin == queueID && queueRefill == nil { refill(manual: true) }
    }

    public func retryRefill() {
        if queueRefill == .retry { refill(manual: true) }
    }

    func refill(manual: Bool = false) {
        let threshold = windowStart > 0 || queue.count >= 2_000 ? 25 : 5
        guard let next = continuation, let session, !session.offlineOnly,
              manual || queue.count - index <= threshold, pending == nil else { return }
        let generation = queueID
        queueRefill = .loading
        pending = Task { [weak self] in
            let page: QueuePage
            do {
                page = try await next.upcomingPage(current: {
                    guard let self, generation == self.queueID else { throw CancellationError() }
                    return self.queue
                }, load: { try await $0.load(session, limit: 100) })
            } catch {
                guard !Task.isCancelled, let self, generation == queueID else { return }
                pending = nil
                resumeOnRefill = false
                requests.cancelNextPage()
                queueRefill = .retry
                return
            }
            guard !Task.isCancelled, let self, generation == queueID, !session.offlineOnly else { return }
            advanceIfNeeded()
            guard generation == queueID, !Task.isCancelled else { return }
            pending = nil
            let resume = ended && resumeOnRefill
            resumeOnRefill = false
            let skip = requests.takeNextPage(occurrence: occurrence,
                stillLast: index == queue.count - 1 && preview.target == .queue)
            continuation = page.next
            let additions = page.additions
            guard !additions.isEmpty else {
                queueRefill = page.next == nil ? nil : .retry
                if skip && page.next == nil && repeatMode == 2 && !ended {
                    manualChange()
                    select(0, play: playing)
                    return
                }
                checkpoint()
                publish()
                if resume && page.next == nil { continueRadio() }
                return
            }
            queueRefill = nil
            let trim = upcomingOrder.trimHistory(current: index, adding: additions.count,
                                                 windowStart: windowStart, repeatAll: repeatMode == 2)
            if trim > 0 {
                // Adjust the prepared items in place, without seeking, reloading or reporting another play.
                active?.reindex(index - trim)
                if let upcoming {
                    let next = upcoming.source.index - trim
                    upcoming.reindex(next)
                    smart.incoming?.reindex(next)
                }
                declined = nil
                windowStart += trim
                index -= trim
                queue.removeFirst(trim)
            }
            let start = queue.count
            let indices = upcomingOrder.page(additions.count)
            queue.append(contentsOf: indices.map { additions[$0] })
            if ended && index == start - 1 {
                select(start, play: resume)
            } else if skip {
                manualChange()
                select(start, play: playing)
            } else {
                refreshSound()
                checkpoint()
                publish()
            }
        }
    }

    // Only an explicit local save may take a partial queue. Account saves require the complete selection.
    public func snapshot() -> QueueSnapshot? {
        partialQueue ? nil : loadedSnapshot()
    }

    public func loadedSnapshot() -> QueueSnapshot? {
        guard current != nil, let copy = capture()?.loadedCopy() else { return nil }
        return forStorage(copy)
    }

    private func offlineIDs() -> Set<String>? {
        guard session?.offlineOnly == true, stationStatus == nil, radioStatus != .finding,
              let downloads, downloads.ready else { return nil }
        return Set(downloads.songs.map { $0.track.id })
    }

    public func reviewOfflineQueue() -> OfflineQueueReview? {
        guard let ids = offlineIDs(), let state = capture() else { return nil }
        return OfflineQueueReview(state, queueID: queueID, token: occurrence, ids: ids)
    }

    public func keepDownloads(_ review: OfflineQueueReview) -> Bool {
        advanceIfNeeded()
        guard let session, let ids = offlineIDs(), let current = capture(),
              let state = review.confirm(current, queueID: queueID, token: occurrence, ids: ids) else { return false }
        resetSleep()
        replace(state, label: nil, session: session, play: false)
        return true
    }

    public var unavailableJamQueueHint: InterfaceLabel {
        jamQueueHint(songs: queue.count, radio: stationStatus != nil || radioStatus == .finding, partial: partialQueue)
    }

    public func accountSnapshot() -> QueueSnapshot? {
        guard guest == nil, stationStatus == nil, radioStatus != .finding, let queue = snapshot(), queue.canShareOnDN else { return nil }
        return queue
    }

    public func shareOnPause(_ remote: AccountQueue? = nil) {
        pauseSave?.cancel()
        pauseSave = nil
        sharedQueue = remote
        sharingStopped = false
    }

    func sharePausedPosition() {
        guard let baseline = sharedQueue, let session, !session.offlineOnly, !failed, !ended,
              let snapshot = accountSnapshot() else { return }
        guard pauseSave == nil else {
            shareOnPause()
            sharingStopped = true
            return
        }
        pauseSave = Task { @MainActor [weak self] in
            do {
                let saved = try await session.saveAccountQueue(baseline, source: snapshot)
                try Task.checkCancellation()
                self?.sharedQueue = saved
            } catch {
                guard !Task.isCancelled else { return }
                self?.sharedQueue = nil
                self?.sharingStopped = true
            }
            self?.pauseSave = nil
        }
    }

    public func resumeAccountQueue(_ before: AccountQueue, session: DroppedNeedle.LibrarySession) async throws {
        try await loadCheckedQueue(session) { try await session.recheckQueue(before).snapshot }
    }

    // Rechecking the source can take a network round trip. Do not replace a newer selection.
    private func loadCheckedQueue(_ session: DroppedNeedle.LibrarySession,
                                  read: @MainActor () async throws -> QueueSnapshot?) async throws {
        let revision = queueRevision, occurrence = index
        let latest = try await read()
        try Task.checkCancellation()
        advanceIfNeeded()
        guard !session.offlineOnly, queueRevision == revision, index == occurrence, let state = latest
        else { throw AccountQueueError.changed }
        resetSleep()
        replace(state, label: nil, session: session, play: false)
    }

    public func nameIfCurrent(_ value: QueueName, revision: UUID) {
        if queueRevision == revision { queueName = value; checkpoint() }
    }

    public func updateName(_ old: QueueName, updated: QueueName?) {
        if previousQueue?.label?.id == old.id { previousQueue?.label = updated }
        if queueName?.id == old.id { queueName = updated; checkpoint() }
    }

    public func load(_ value: QueueName, state: QueueSnapshot, session: DroppedNeedle.LibrarySession) {
        replace(state, label: value, session: session, play: false)
    }

    public func play(_ tracks: [Track], at index: Int, session: DroppedNeedle.LibrarySession, next: QueueContinuation? = nil, start: Double = 0) {
        replace(QueueSnapshot(tracks: tracks, index: index, offsetMs: milliseconds(start) ?? 0,
                              repeatMode: guest?.repeatSetting ?? repeatMode, next: next), label: nil, session: session, play: true)
    }

    func replace(_ state: QueueSnapshot, label: QueueName?, session: DroppedNeedle.LibrarySession,
                         play: Bool, temporary: Bool = false) {
        if !temporary { stopListeningAlong() }
        guard state.tracks.indices.contains(state.index) else { return }
        advanceIfNeeded()
        requests.cancel()
        if !temporary {
            previousQueue = capture().map { Previous(state: forStorage($0), label: queueName,
                                                      playing: !session.offlineOnly && playing && !ended && !failed) }
        }
        detachStation()
        cancelRefill()
        cancelGuestDJ(resetInjected: !temporary)
        shareOnPause()
        queueID = UUID()
        clearItem()
        if self.session == nil { reporter = makeReporter(session) }
        self.session = session
        manualChange()
        windowStart = state.windowStart
        continuation = state.next
        queueName = label
        queue = state.tracks
        upcomingOrder = state.order ?? UpcomingOrder(count: queue.count)
        index = state.index
        current = queue[index]
        position = Double(state.offsetMs) / 1000
        if !play { showPaused(at: position) }
        feed.restore(state.station)
        repeatMode = state.repeatMode
        if play { startItem() } else { publish() }
        scheduleGuestDJForCurrentTrack()
    }

    func showPaused(at offset: Double) {
        let timeline = PausedTimeline(track: current, offset: offset)
        position = timeline.position
        duration = timeline.duration
        progress = timeline.progress
        canSeek = duration > 0
        elapsed = clock(position) + " / " + clock(canSeek ? duration : .nan)
    }

    func select(_ selected: Int, start: Double = 0, play: Bool = true) {
        guard session != nil, queue.indices.contains(selected) else { return }
        clearItem()
        index = selected
        upcomingOrder.consume(through: index)
        current = queue[index]
        position = start
        if !play { showPaused(at: start) }
        checkpoint()
        if play { startItem() } else { publish() }
        scheduleGuestDJForCurrentTrack()
    }

    /// Capture on presentation. enqueueQuick rechecks the live session before inserting.
    public var manualQueueID: UUID? {
        guard current != nil, session != nil, guest == nil, stationStatus == nil, radioStatus != .finding else { return nil }
        return queueID
    }

    /// Manual picks may repeat a song. Suggestions cannot.
    public func enqueueQuick(origin: UUID, song: Track, placement: QueuePlacement) -> Bool {
        enqueueQuick(origin: origin, tracks: [song], placement: placement)
    }

    public func enqueueQuick(origin: UUID, tracks: [Track], placement: QueuePlacement) -> Bool {
        advanceIfNeeded()
        return insertPick(origin: origin, tracks: tracks, placement: placement)
    }

    private func insertPick(origin: UUID, tracks: [Track], placement: QueuePlacement) -> Bool {
        guard guest == nil, !tracks.isEmpty, session != nil, let position = upcomingOrder.pickPosition(origin: origin, queueID: queueID,
            size: queue.count, current: index, streamingRadio: stationStatus != nil || radioStatus == .finding,
            placement: placement) else { return false }
        insertTracks(tracks, position: position, placement: placement)
        return true
    }

    public func enqueueSuggestion(origin: UUID, song: Track) -> Bool {
        advanceIfNeeded()
        guard !QueueSuggestions([song]).available(in: queue).isEmpty else { return false }
        return insertPick(origin: origin, tracks: [song], placement: .upNext)
    }

    public func enqueue(_ tracks: [Track], placement: QueuePlacement, session: DroppedNeedle.LibrarySession) {
        advanceIfNeeded()
        guard !tracks.isEmpty else { return }
        stopListeningAlong()
        guard let position = upcomingOrder.insertion(current: index, placement: placement) else {
            play(tracks, at: 0, session: session)
            return
        }
        insertTracks(tracks, position: position, placement: placement)
    }

    func insertTracks(_ tracks: [Track], position: Int, placement: QueuePlacement) {
        stopRadio()
        detachStation()
        upcomingOrder.insert(at: position, count: tracks.count, playNext: placement != .end)
        queue.insert(contentsOf: tracks, at: position)
        refreshSound()
        checkpoint()
        publish()
    }

    public func playShuffled(_ tracks: [Track], session: DroppedNeedle.LibrarySession,
                             next: QueueContinuation? = nil, server: Bool = false) {
        let plan = preferences.shuffle.draw(tracks, server: server)
        play(plan.map { tracks[$0] }, at: 0, session: session, next: next)
    }

    public func toggleShuffle() {
        advanceIfNeeded()
        let songs = queue
        let history = preferences.shuffle
        guard let plan = upcomingOrder.toggle(index, draw: {
            history.draw(songs, positions: $0, upcoming: true)
        }) else { return }
        if !smart.mixing { smart.cancel() }
        detachStation()
        queue = plan.map { queue[$0] }
        refreshSound()
        checkpoint()
        publish()
    }

    public func moveUpcoming(from: Int, to: Int, prioritize: Bool = false) {
        guard let target = UpcomingEdit(from, current: index, occurrence: occurrence, queue: queue,
                                        order: upcomingOrder, windowStart: windowStart) else { return }
        editQueue(target, to: to, prioritize: prioritize)
    }

    @discardableResult
    public func editQueue(_ target: UpcomingEdit, to: Int?, prioritize: Bool = false) -> Bool {
        // An AVQueuePlayer boundary may already have passed before the UI receives the event.
        advanceIfNeeded()
        guard guest == nil, target.matches(now: index, token: occurrence, songs: queue,
                                          latest: upcomingOrder, windowStart: windowStart),
              let change = target.change(to: to, prioritize: prioritize),
              change.index != nil || continuation == nil else { return false }
        detachStation()
        stopRadio()
        guard let selected = change.index else {
            requests.cancel()
            cancelRefill()
            resetSleep()
            clearItem()
            queueID = UUID()
            previousQueue = nil
            queueName = nil
            windowStart = 0
            current = nil
            index = 0
            queue = []
            upcomingOrder = UpcomingOrder(count: 0)
            cache?.save(nil)
            #if os(iOS)
            widgetSink?.clear()
            #endif
            publish()
            return true
        }
        let play = playing && !ended && !failed
        if change.replaceCurrent {
            requests.cancel()
            manualChange()
        } else {
            // Preserve an in-flight mix. A changed index alone does not invalidate the prepared
            // occurrence. Rebase both the gapless item and its Smart Fade standby together.
            active?.reindex(selected)
            if let next = upcoming {
                if let slot = target.relocated(next.source.index, to: to) {
                    next.reindex(slot)
                    smart.incoming?.reindex(slot)
                } else { discardNext() }
            }
            declined = nil
        }
        queue = change.queue
        upcomingOrder = change.order
        if change.replaceCurrent {
            select(selected, play: play)
        } else {
            index = selected
            refreshSound()
            checkpoint()
            publish()
        }
        refill()
        return true
    }

    public func jump(to index: Int) {
        requests.cancel()
        guard queue.indices.contains(index) else { return }
        if index != self.index { manualChange() }
        select(index)
    }
}
#endif
