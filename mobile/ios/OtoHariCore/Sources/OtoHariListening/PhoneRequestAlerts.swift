#if os(iOS)
import BackgroundTasks
import SwiftUI
import UserNotifications
import OtoHariCore
import OtoHariPlayback

/// Local notifications for the standalone preview, invisible to release and extension hosts.
/// The launch request carries neither credentials nor a server address. Restore through the
/// normal vault, never lower file protection, and never promise a particular wake-up time.
@MainActor
public final class PhoneRequestAlerts: NSObject, ObservableObject, UNUserNotificationCenterDelegate {
    public static let shared = PhoneRequestAlerts()
    static let available = Bundle.main.bundleIdentifier == "app.otohari.phone"
    private static let taskID = (Bundle.main.bundleIdentifier ?? "app.otohari.phone") + ".request-alerts"
    private static let key = "requestAlerts.registration.v1"
    private static let interval: TimeInterval = 15 * 60
    private var registered = false
    private var generation = UUID()
    private var checking = false
    private var work: Task<Bool, Never>?
    private lazy var center = UNUserNotificationCenter.current()

    // A fresh random subscription ID on every opt-in invalidates old notification taps.
    private struct Registration: Codable {
        let id: UUID
        let scope: String
        var checked: Date
        var personal: String { "request-alerts.\(id).personal" }
        var reviews: String { "request-alerts.\(id).reviews" }
        var file: URL {
            get throws {
                let base = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                       appropriateFor: nil, create: true)
                return base.appendingPathComponent("request-alerts", isDirectory: true)
                    .appendingPathComponent("checkpoint.json")
            }
        }
        func save(_ data: Data) throws {
            let url = try file
            var folder = url.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
                                                    attributes: [.protectionKey: FileProtectionType.complete])
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try folder.setResourceValues(values)
            try data.write(to: url, options: [.atomic, .completeFileProtection])
        }
    }

    @Published private var registration: Registration?
    @Published private(set) var starting = false
    @Published private(set) var notice: InterfaceLabel?
    @Published fileprivate var destination: RequestLane?

    private override init() {
        super.init()
        if Self.available, let data = UserDefaults.standard.data(forKey: Self.key) {
            registration = try? JSONDecoder().decode(Registration.self, from: data)
        }
    }

    public func register() {
        // Every ID declared by the host needs a handler at launch. Outside the
        // preview there is no registration, delegate or scheduled background work.
        guard !registered else { return }
        if Self.available { center.delegate = self }
        registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskID, using: .main) { task in
            let run = Task { @MainActor in
                let success = await PhoneRequestAlerts.shared.background()
                task.expirationHandler = nil
                task.setTaskCompleted(success: success && !Task.isCancelled)
            }
            task.expirationHandler = { run.cancel() }
        }
    }

    private func schedule() -> Bool {
        guard registered else { return false }
        let request = BGProcessingTaskRequest(identifier: Self.taskID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        request.earliestBeginDate = Date().addingTimeInterval(Self.interval)
        do { try BGTaskScheduler.shared.submit(request); return true }
        catch { return false }
    }

    private func clear(_ ids: [String]) {
        center.removePendingNotificationRequests(withIdentifiers: ids)
        center.removeDeliveredNotifications(withIdentifiers: ids)
    }

    func stop(_ reason: InterfaceLabel? = nil) {
        guard Self.available else { return }
        generation = UUID()
        work?.cancel()
        work = nil
        checking = false
        starting = false
        destination = nil
        notice = reason
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskID)
        UserDefaults.standard.removeObject(forKey: Self.key)
        if let registration {
            clear([registration.personal, registration.reviews])
            try? FileManager.default.removeItem(at: registration.file)
        }
        registration = nil
    }

    func enabled(for session: DroppedNeedle.LibrarySession) -> Bool {
        registration?.scope == session.offlineScope
    }

    func setEnabled(_ enabled: Bool, for session: DroppedNeedle.LibrarySession) {
        guard Self.available, let account = ListeningRuntime.shared.account, account.remembered,
              account.session.sessionScope == session.sessionScope else { return }
        stop()
        guard enabled else { return }
        guard !session.offlineOnly, registered else { notice = .alertsUnavailable; return }
        starting = true
        work = Task { await refresh(account, initial: true) }
    }

    func foreground(_ account: ListeningAccount) async {
        guard Self.available else { return }
        while !Task.isCancelled, account === ListeningRuntime.shared.account {
            if registration != nil, !checking, !starting {
                work = Task { await refresh(account, initial: false) }
            }
            // Keep long listening sessions current, too. SwiftUI cancels the timer
            // on backgrounding, going offline or leaving the account.
            do { try await Task.sleep(nanoseconds: UInt64(Self.interval) * 1_000_000_000) }
            catch { return }
        }
    }

    private func background() async -> Bool {
        guard Self.available, registration != nil else { return true }
        // Schedule the next attempt before touching the vault, including when the wake
        // expires, the device is locked or the available network disappears.
        let next = schedule()
        guard UIApplication.shared.isProtectedDataAvailable else { return false }
        let runtime = ListeningRuntime.shared
        runtime.restore()
        guard !runtime.locked, let account = runtime.account else { return false }
        if checking || starting { return next }
        let success = await refresh(account, initial: false, background: true)
        return success && next
    }

    private func live(_ account: ListeningAccount, _ ticket: UUID) throws {
        try Task.checkCancellation()
        guard generation == ticket, account === ListeningRuntime.shared.account, account.remembered,
              UIApplication.shared.isProtectedDataAvailable, !account.session.offlineOnly else { throw CancellationError() }
    }

    private func authorize(_ ticket: UUID, initial: Bool = false) async throws {
        let settings = await center.notificationSettings()
        guard generation == ticket, !Task.isCancelled else { throw CancellationError() }
        switch settings.authorizationStatus {
        case .authorized, .provisional, .ephemeral: return
        case .notDetermined where initial:
            if try await center.requestAuthorization(options: [.alert, .sound]) { return }
        default: break
        }
        if generation == ticket { stop(.alertsPermission) }
        throw CancellationError()
    }

    private func refresh(_ account: ListeningAccount, initial: Bool, background: Bool = false) async -> Bool {
        guard !checking, !Task.isCancelled, account === ListeningRuntime.shared.account,
              initial ? starting : registration != nil else { return false }
        let ticket = generation
        checking = true
        defer {
            if generation == ticket { starting = false; checking = false; work = nil }
        }
        let session = account.session
        var active = registration ?? Registration(id: UUID(), scope: session.offlineScope, checked: .distantPast)
        guard account.remembered, session.offlineScope == active.scope else { stop(); return false }
        do {
            try await authorize(ticket, initial: initial)
            guard generation == ticket else { return false }
            if session.offlineOnly { return !initial }
            try live(account, ticket)
            if !initial && !background && Date().timeIntervalSince(active.checked) < Self.interval { return true }
            let saved: Data?
            if initial { saved = nil }
            else {
                do { saved = try Data(contentsOf: active.file) }
                catch {
                    if UIApplication.shared.isProtectedDataAvailable { stop(.alertsUnavailable) }
                    return false
                }
            }
            let update = try await session.pollRequestAlerts(scope: active.scope, saved: saved)
            try live(account, ticket)
            let news = update.news
            if !update.admin { clear([active.reviews]) }
            let personal = try await post([news.arrived, news.partial, news.declined], id: active.personal,
                                          account: account, ticket: ticket)
            let reviews = try await post([news.approvals], id: active.reviews, account: account, ticket: ticket)
            try await authorize(ticket)
            try live(account, ticket)
            let data = try update.checkpoint(personalSent: personal, approvalsSent: reviews)
            active.checked = Date()
            let encoded = try JSONEncoder().encode(active)
            try active.save(data)
            UserDefaults.standard.set(encoded, forKey: Self.key)
            registration = active
            if !background && !schedule() {
                if initial { stop(.alertsScheduling) }
                else { notice = .alertsScheduling }
                return false
            }
            notice = personal && reviews ? nil : .alertsRetry
            return personal && reviews
        } catch DNError.signedOut {
            if generation == ticket { stop() }
        } catch DNError.denied {
            if generation == ticket { stop(.alertsUnavailable) }
        } catch is CancellationError { return false }
        catch {
            if generation == ticket { notice = initial ? .alertsUnavailable : .alertsRetry }
        }
        return false
    }

    // Only counts and an opaque notification ID leave the protected store. Accumulate
    // unread counts independently until that notification is opened or dismissed.
    private func post(_ counts: [Int], id: String, account: ListeningAccount, ticket: UUID) async throws -> Bool {
        guard counts.contains(where: { $0 > 0 }) else { return true }
        let delivered = await center.deliveredNotifications()
        let prior = delivered.first { $0.request.identifier == id }?.request.content.userInfo["counts"] as? [Int]
        let totals = counts.enumerated().map { index, value in
            guard let prior, prior.count == counts.count else { return value }
            return value + min(999_999, max(0, prior[index]))
        }
        let language = AppLanguage(rawValue: UserDefaults.standard.string(forKey: "interface.language") ?? "")
            ?? AppLanguage.resolve(Locale.preferredLanguages)
        let labels: [InterfaceLabel] = counts.count == 1 ? [.alertsWaiting] : [.alertsArrived, .alertsPartial, .alertsDeclined]
        let content = UNMutableNotificationContent()
        content.title = language[.requests]
        content.body = zip(labels, totals).compactMap { label, count in
            count > 0 ? "\(language[label]) · \(count)" : nil
        }.joined(separator: "\n")
        content.sound = .default
        content.userInfo = ["counts": totals]
        try await authorize(ticket)
        try live(account, ticket)
        do { try await center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil)) }
        catch { try live(account, ticket); return false }
        if generation != ticket || account !== ListeningRuntime.shared.account { clear([id]); throw CancellationError() }
        return true
    }

    public nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                                  willPresent notification: UNNotification,
                                                  withCompletionHandler completionHandler: @escaping @Sendable (UNNotificationPresentationOptions) -> Void) {
        let id = notification.request.identifier
        Task { @MainActor in
            guard let registration = self.registration, id == registration.personal || id == registration.reviews
            else { completionHandler([]); return }
            // Keep listening uninterrupted while the app is open.
            completionHandler([.list, .banner])
        }
    }

    public nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                                  didReceive response: UNNotificationResponse,
                                                  withCompletionHandler completionHandler: @escaping @Sendable () -> Void) {
        let id = response.notification.request.identifier
        let opened = response.actionIdentifier == UNNotificationDefaultActionIdentifier
        Task { @MainActor in
            defer { completionHandler() }
            guard opened, let registration = self.registration else { return }
            if id == registration.personal { self.destination = .history }
            if id == registration.reviews { self.destination = .approvals }
        }
    }
}

@MainActor
struct RequestAlertSwitch: View {
    @ObservedObject private var alerts = PhoneRequestAlerts.shared
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession

    var body: some View {
        if PhoneRequestAlerts.available {
            Toggle(isOn: Binding(get: { alerts.enabled(for: session) || alerts.starting },
                                 set: { alerts.setEnabled($0, for: session) })) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(language[.requestAlerts]).font(.headline).foregroundStyle(colors.text)
                    Text(language[alerts.notice ?? (alerts.starting ? .alertsStarting : .alertsHint)])
                        .font(.footnote).foregroundStyle(colors.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
            .tint(colors.action)
            .padding(14)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
        }
    }
}

@MainActor
struct RequestAlertTarget: View {
    @ObservedObject private var alerts = PhoneRequestAlerts.shared
    let session: DroppedNeedle.LibrarySession
    let ready: Bool
    var consume = false
    let open: (RequestLane) -> Void

    var body: some View {
        Color.clear.frame(width: 0, height: 0)
            .task(id: ready ? alerts.destination : nil) {
                guard ready, let lane = alerts.destination, !session.offlineOnly, alerts.enabled(for: session) else { return }
                if consume { alerts.destination = nil }
                open(lane)
            }
    }
}
#endif
