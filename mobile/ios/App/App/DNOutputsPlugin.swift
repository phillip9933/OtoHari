import AVFoundation
import AVKit
import Capacitor
import UIKit

private final class OutputPicker: UIViewController, AVRoutePickerViewDelegate {
    var currentLabel = "Current output"
    var chooserLabel = "Choose AirPlay output"
    var chooserHint = "Tap the AirPlay button below to see available speakers."

    private let label = UILabel()

    @objc private func updateRoute() {
        let names = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portName).joined(separator: ", ")
        label.text = [currentLabel, names].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    @objc private func routeChanged(_ notification: Notification) {
        DispatchQueue.main.async { [weak self] in self?.updateRoute() }
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = chooserLabel
        view.backgroundColor = .systemBackground
        navigationItem.rightBarButtonItem = UIBarButtonItem(barButtonSystemItem: .done, target: self, action: #selector(close))
        label.font = .preferredFont(forTextStyle: .body)
        label.adjustsFontForContentSizeCategory = true
        label.numberOfLines = 0
        label.textAlignment = .center
        NotificationCenter.default.addObserver(self, selector: #selector(routeChanged(_:)),
                                               name: AVAudioSession.routeChangeNotification, object: nil)
        updateRoute()
        label.textColor = .secondaryLabel
        let hint = UILabel()
        hint.font = .preferredFont(forTextStyle: .headline)
        hint.adjustsFontForContentSizeCategory = true
        hint.textAlignment = .center
        hint.numberOfLines = 0
        hint.text = chooserHint
        let picker = AVRoutePickerView()
        picker.delegate = self
        picker.backgroundColor = .secondarySystemBackground
        picker.layer.cornerRadius = 14
        picker.prioritizesVideoDevices = false
        picker.activeTintColor = .systemBlue
        let stack = UIStackView(arrangedSubviews: [label, hint, picker])
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 12
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
            picker.widthAnchor.constraint(equalToConstant: 60),
            picker.heightAnchor.constraint(equalToConstant: 60)
        ])
    }
    func routePickerViewDidEndPresentingRoutes(_ routePickerView: AVRoutePickerView) { close() }
    @objc private func close() { dismiss(animated: true) }
}

@objc(DNOutputsPlugin)
public final class DNOutputsPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "DNOutputsPlugin"
    public let jsName = "DNOutputs"
    public let pluginMethods: [CAPPluginMethod] = [CAPPluginMethod(name: "choose", returnType: CAPPluginReturnPromise)]

    @objc func choose(_ call: CAPPluginCall) {
        DispatchQueue.main.async { [weak self] in
            guard let vc = self?.bridge?.viewController, vc.presentedViewController == nil else {
                call.reject("Close the current sheet to choose an audio output.")
                return
            }
            let picker = OutputPicker()
            picker.currentLabel = call.getString("current") ?? picker.currentLabel
            picker.chooserLabel = call.getString("choose") ?? picker.chooserLabel
            picker.chooserHint = call.getString("hint") ?? picker.chooserHint
            let nav = UINavigationController(rootViewController: picker)
            nav.modalPresentationStyle = .pageSheet
            if let sheet = nav.sheetPresentationController {
                sheet.detents = [.medium(), .large()]
                sheet.prefersGrabberVisible = true
            }
            vc.present(nav, animated: true) { call.resolve() }
        }
    }
}
