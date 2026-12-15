// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "CJASOSCore",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "CJASOSCore", targets: ["CJASOSCore"])],
    targets: [
        .target(name: "CJASOSCore", path: "Sources/CJASOSCore"),
        .testTarget(name: "CJASOSCoreTests", dependencies: ["CJASOSCore"], path: "Tests/CJASOSCoreTests")
    ]
)
