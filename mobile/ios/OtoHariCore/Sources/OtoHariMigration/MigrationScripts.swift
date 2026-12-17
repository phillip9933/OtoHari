import Foundation

// Keep 1.8 import resources out of the shared Home bundle on TV.
package enum MigrationScripts {
    package static func read(_ name: String) -> String? {
        guard let url = Bundle.module.url(forResource: name, withExtension: "js") else { return nil }
        return try? String(contentsOf: url, encoding: .utf8)
    }
}
