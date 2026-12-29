// swift-tools-version: 5.9
// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import PackageDescription

// The parts of the iOS app that don't depend on iOS, so they can be tested on
// any computer; see ios/README.md.
let package = Package(
    name: "AnkiKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "AnkiKit", targets: ["AnkiKit", "AnkiProto"])],
    dependencies: [
        // keep in step with ios/build-core.sh
        .package(url: "https://github.com/apple/swift-protobuf", exact: "1.30.0")
    ],
    targets: [
        .target(name: "CAnkiBridge"),
        .target(
            name: "AnkiProto",
            dependencies: [.product(name: "SwiftProtobuf", package: "swift-protobuf")]
        ),
        .target(
            name: "AnkiKit", dependencies: ["CAnkiBridge", "AnkiProto"],
            swiftSettings: [.enableUpcomingFeature("BareSlashRegexLiterals")]),
        .testTarget(name: "AnkiKitTests", dependencies: ["AnkiKit"]),
    ]
)
