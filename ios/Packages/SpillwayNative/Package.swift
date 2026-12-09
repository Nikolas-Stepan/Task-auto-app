// swift-tools-version: 6.0
import PackageDescription

// On-device engines: llama.cpp (built from the pinned tag) and the official whisper.cpp iOS build.
// The same GGUF model files and GBNF grammar as the Android app run through them.
let package = Package(
    name: "SpillwayNative",
    platforms: [.iOS(.v17)],
    products: [.library(name: "SpillwayNative", targets: ["SpillwayLlama", "SpillwayWhisper"])],
    targets: [
        // Built by ios/scripts/fetch-llama.sh: the official release zip has no iOS Simulator slice.
        .binaryTarget(name: "llama", path: "Frameworks/llama.xcframework"),
        .binaryTarget(
            name: "whisper",
            url: "https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-b5907-xcframework.zip",
            checksum: "2482ad38f3c8f25a0521d284c9ad3e5838aaa812f57c936f32624b9b7b1bc36c"
        ),
        // Two modules on purpose: see the note on the imports.
        .target(name: "SpillwayLlama", dependencies: ["llama"], swiftSettings: [.swiftLanguageMode(.v5)]),
        .target(name: "SpillwayWhisper", dependencies: ["whisper"], swiftSettings: [.swiftLanguageMode(.v5)]),
    ]
)
