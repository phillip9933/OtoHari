// swift-tools-version: 5.9
import PackageDescription

let package = Package(name: "OtoHariCore",
    platforms: [.iOS(.v16), .tvOS(.v16), .macOS(.v13)],
    products: [.library(name: "OtoHariCore", targets: ["OtoHariCore"]),
               .library(name: "OtoHariHome", targets: ["OtoHariHome"]),
               .library(name: "OtoHariListening", targets: ["OtoHariListening"]),
               .library(name: "OtoHariPlayback", targets: ["OtoHariPlayback"])],
    targets: [
        .target(name: "LayoutCompression", linkerSettings: [.linkedLibrary("z")]),
        .target(name: "OtoHariCore", dependencies: ["LayoutCompression"]),
        .target(name: "OtoHariMigration",
                resources: [.copy("earlier_saved_queues.js"), .copy("earlier_player_layouts.js")]),
        .target(name: "OtoHariHome", dependencies: ["OtoHariCore",
            .target(name: "OtoHariMigration", condition: .when(platforms: [.iOS]))
        ]),
        .target(name: "OtoHariListening", dependencies: ["OtoHariCore", "OtoHariPlayback", "OtoHariHome"],
                resources: [.process("Finishes"), .process("Navigation.xcassets"),
                            .process("NavigationPNG"), .copy("oh_style_sample.webp"), .copy("Lucide-LICENSE.txt")]),
        .target(name: "OtoHariDSP", linkerSettings: [
            .linkedFramework("MediaToolbox", .when(platforms: [.iOS, .tvOS])),
            .linkedFramework("AVFoundation", .when(platforms: [.iOS, .tvOS]))
        ]),
        .target(name: "OtoHariPlayback", dependencies: ["OtoHariCore",
            .target(name: "OtoHariDSP", condition: .when(platforms: [.iOS, .tvOS]))
        ]),
        .testTarget(name: "OtoHariCoreTests", dependencies: ["OtoHariCore", "OtoHariHome", "OtoHariPlayback", "OtoHariListening"])
    ])
