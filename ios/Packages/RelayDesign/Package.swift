// swift-tools-version: 6.0
import PackageDescription

// The Relay design system (port of the Android :design module): tokens and SwiftUI components.
let package = Package(
    name: "RelayDesign",
    platforms: [.iOS(.v17)],
    products: [.library(name: "RelayDesign", targets: ["RelayDesign"])],
    targets: [
        .target(name: "RelayDesign", resources: [.copy("Fonts")], swiftSettings: [.swiftLanguageMode(.v5)]),
    ]
)
