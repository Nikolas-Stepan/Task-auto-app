// swift-tools-version: 6.0
import PackageDescription

// Pure logic shared by the app, widget and share extension. No Apple-only frameworks here:
// the Linux CI job building this package is the lint for that.
let package = Package(
    name: "SpillwayCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "SpillwayCore", targets: ["SpillwayCore"])],
    targets: [
        .target(name: "SpillwayCore", resources: [.copy("Resources/decision-model-v1.json")], swiftSettings: [.swiftLanguageMode(.v5)]),
        .testTarget(name: "SpillwayCoreTests", dependencies: ["SpillwayCore"], swiftSettings: [.swiftLanguageMode(.v5)]),
    ]
)
