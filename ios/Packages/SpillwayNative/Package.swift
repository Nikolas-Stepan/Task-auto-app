// swift-tools-version: 6.0
import PackageDescription

// On-device engines: the official llama.cpp and whisper.cpp iOS builds, pinned by build tag and checksum.
// The same GGUF model files and GBNF grammar as the Android app run through them.
let package = Package(
    name: "SpillwayNative",
    platforms: [.iOS(.v17)],
    products: [.library(name: "SpillwayNative", targets: ["SpillwayNative"])],
    targets: [
        .binaryTarget(
            name: "llama",
            url: "https://github.com/ggml-org/llama.cpp/releases/download/b13132/llama-b13132-xcframework.zip",
            checksum: "32e43a02492aa53ea36294424bd9fe504e7d6ff900dda95da4fa4a954c66d46b"
        ),
        .binaryTarget(
            name: "whisper",
            url: "https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-b5907-xcframework.zip",
            checksum: "2482ad38f3c8f25a0521d284c9ad3e5838aaa812f57c936f32624b9b7b1bc36c"
        ),
        .target(name: "SpillwayNative", dependencies: ["llama", "whisper"], swiftSettings: [.swiftLanguageMode(.v5)]),
    ]
)
