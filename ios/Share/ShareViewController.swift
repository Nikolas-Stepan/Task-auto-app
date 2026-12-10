import UIKit
import UniformTypeIdentifiers

/// "Share → Spillway" from any app: the text (or link) is kept for Spillway, which sorts it into slips the next
/// time it opens. Nothing is filed without the user checking it there.
final class ShareViewController: UIViewController {
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        Task { @MainActor in
            var parts = [String]()
            for item in (extensionContext?.inputItems as? [NSExtensionItem]) ?? [] {
                if let text = item.attributedContentText?.string, !text.isEmpty { parts.append(text) }
                for provider in item.attachments ?? [] {
                    for type in [UTType.plainText, UTType.url] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
                        let value = try? await provider.loadItem(forTypeIdentifier: type.identifier)
                        if let s = value as? String { parts.append(s) } else if let u = value as? URL { parts.append(u.absoluteString) }
                        break
                    }
                }
            }
            // The same text often arrives twice (as the item's text and as its attachment).
            var seen = Set<String>()
            let text = parts.filter { seen.insert($0).inserted }.joined(separator: "\n")
            Shared.queue(text)
            let alert = UIAlertController(title: text.isEmpty ? "Nothing to add" : "Kept for Spillway",
                                          message: text.isEmpty ? "Spillway can take text and links." : "Open Spillway to sort it into slips.", preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "OK", style: .default) { [weak self] _ in self?.extensionContext?.completeRequest(returningItems: nil) })
            present(alert, animated: true)
        }
    }
}
