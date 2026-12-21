import UIKit
import UniformTypeIdentifiers

final class ShareSongViewController: UIViewController {
    private let message = UILabel()
    private let action = UIButton(type: .system)
    private var song: String?
    private var finished = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        message.font = .preferredFont(forTextStyle: .body)
        message.adjustsFontForContentSizeCategory = true
        message.numberOfLines = 0
        message.text = String(localized: "Reading song link…")
        action.setTitle(String(localized: "Save to Search"), for: .normal)
        action.isEnabled = false
        action.addTarget(self, action: #selector(save), for: .touchUpInside)
        let cancel = UIButton(type: .system)
        cancel.setTitle(String(localized: "Close"), for: .normal)
        cancel.addTarget(self, action: #selector(close), for: .touchUpInside)
        let stack = UIStackView(arrangedSubviews: [message, action, cancel])
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
            stack.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor)])
        let items = extensionContext?.inputItems as? [NSExtensionItem] ?? []
        let providers = Array(items.prefix(8).flatMap { ($0.attachments ?? []).prefix(4) })
        read(providers[...])
    }

    private func read(_ providers: ArraySlice<NSItemProvider>, textOnly: Bool = false) {
        guard let provider = providers.first else {
            message.text = String(localized: "Share a song link from Apple Music, Spotify, Deezer, YouTube or song.link.")
            return
        }
        let url = !textOnly && provider.hasItemConformingToTypeIdentifier(UTType.url.identifier)
        let type = url ? UTType.url.identifier : UTType.plainText.identifier
        guard provider.hasItemConformingToTypeIdentifier(type) else { read(providers.dropFirst()); return }
        provider.loadItem(forTypeIdentifier: type, options: nil) { [weak self] item, _ in
            let address = SharedSongInbox.address(for: item)
            DispatchQueue.main.async {
                guard let self, !self.finished else { return }
                guard let address else {
                    // Some providers advertise URL but only include a usable link in their text.
                    if url { self.read(providers, textOnly: true) }
                    else { self.read(providers.dropFirst()) }
                    return
                }
                self.song = address
                self.message.text = String(localized: "Open OtoHari after saving to find this song on DroppedNeedle.")
                self.action.isEnabled = true
            }
        }
    }

    @objc private func save() {
        guard !finished, let song else { return }
        do { try SharedSongInbox.save(song, to: SharedSongInbox.location()); close() }
        catch { message.text = String(localized: "Could not save this link. Try again.") }
    }
    @objc private func close() {
        guard !finished else { return }
        finished = true
        extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
    }
}
