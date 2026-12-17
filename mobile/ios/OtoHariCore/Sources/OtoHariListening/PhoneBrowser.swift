#if os(iOS)
import AuthenticationServices
import UIKit
import OtoHariCore

/// Keep the callback inside this browser session. No application-wide URL handler.
@MainActor
final class PhoneBrowser: NSObject, ASWebAuthenticationPresentationContextProviding {
    private let window: UIWindow
    private var session: ASWebAuthenticationSession?
    private var reply: CheckedContinuation<URL, Error>?

    private init(window: UIWindow) {
        self.window = window
        super.init()
    }

    static func approve(_ url: URL) async throws -> URL {
        guard let window = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive && $0.session.role == .windowApplication })?.keyWindow
        else { throw DNError.invalidResponse }
        let browser = PhoneBrowser(window: window)
        return try await browser.open(url)
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor { window }

    private func open(_ url: URL) async throws -> URL {
        try await withTaskCancellationHandler {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { continuation in
                reply = continuation
                let browser = ASWebAuthenticationSession(url: url, callbackURLScheme: "app.droppedneedle.mobile") {
                    [weak self] callback, error in
                    let cancelled = (error as? ASWebAuthenticationSessionError)?.code == .canceledLogin
                    Task { @MainActor in
                        if let callback { self?.finish(.success(callback)) }
                        else { self?.finish(.failure(cancelled ? DNError.denied : DNError.invalidResponse)) }
                    }
                }
                browser.presentationContextProvider = self
                session = browser
                if !browser.start() { finish(.failure(DNError.invalidResponse)) }
            }
        } onCancel: {
            Task { @MainActor in
                self.session?.cancel()
                self.finish(.failure(CancellationError()))
            }
        }
    }

    private func finish(_ result: Result<URL, Error>) {
        let pending = reply
        reply = nil
        session = nil
        pending?.resume(with: result)
    }
}
#endif
