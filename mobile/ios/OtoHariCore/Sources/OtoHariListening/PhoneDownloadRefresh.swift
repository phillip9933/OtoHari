#if os(iOS)
import BackgroundTasks
import UIKit
import OtoHariCore
import OtoHariPlayback

/// The system stores a wake-up request only. The account and its policy are checked on each launch.
@MainActor
public enum PhoneDownloadRefresh {
    private static let identifier = (Bundle.main.bundleIdentifier ?? "app.otohari.phone") + ".downloads"
    private static var registered = false

    public static func register() {
        guard !registered else { return }
        registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { task in
            let work = Task { @MainActor in
                let success = await run()
                task.expirationHandler = nil
                task.setTaskCompleted(success: success && !Task.isCancelled)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule(_ enabled: Bool) -> Bool {
        guard enabled else {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
            return true
        }
        guard registered else { return false }
        let request = BGProcessingTaskRequest(identifier: identifier)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        request.earliestBeginDate = Date().addingTimeInterval(DownloadIndex.refreshInterval)
        do {
            try BGTaskScheduler.shared.submit(request)
            return true
        } catch { return false }
    }

    private static func run() async -> Bool {
        // Never loosen Keychain protection to run while locked or turn a locked read into a sign-out.
        guard UIApplication.shared.isProtectedDataAvailable else {
            _ = schedule(true)
            return false
        }
        let runtime = ListeningRuntime.shared
        runtime.restore()
        if runtime.locked { _ = schedule(true); return false }
        guard let account = runtime.account, account.remembered, let store = account.player.downloads else {
            _ = schedule(false)
            return true
        }
        await store.awaitInitialScan()
        guard account === runtime.account else { return false }
        store.schedule()
        guard !Task.isCancelled else { return false }
        // NWPathMonitor can still be starting during a cold launch.
        for _ in 0..<10 where !store.online && !store.offlineOnly {
            do { try await Task.sleep(nanoseconds: 200_000_000) } catch { return false }
        }
        guard store.canRefreshInBackground() else { return true }
        do {
            let profile = try await account.connect()
            guard profile?.offline != true, account.model.storageKey != nil else { return false }
            await account.player.awaitQueueRestore()
            try Task.checkCancellation()
            guard account === runtime.account else { return false }
            await store.refreshInBackground(account.model.layout.smart, filters: account.model.filters)
            return !store.expired && !Task.isCancelled
        } catch { return false }
    }
}
#endif
