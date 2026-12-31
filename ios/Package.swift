// swift-tools-version: 6.0

import Foundation
import PackageDescription

let packageDir = URL(fileURLWithPath: #filePath).deletingLastPathComponent().path
let vendorDir = packageDir + "/vendor"

let package = Package(
    name: "DueDash",
    platforms: [
        .iOS(.v17),
    ],
    products: [
        .library(
            name: "DueDash",
            targets: ["DueDash"]
        ),
    ],
    targets: [
        .target(
            name: "DarwinCompat",
            path: "Sources/DarwinCompat",
            publicHeadersPath: "include"
        ),
        .target(
            name: "DueDashCoreFFI",
            path: "Sources/DueDashCoreFFI",
            publicHeadersPath: "include"
        ),
        .target(
            name: "DueDashCore",
            dependencies: ["DueDashCoreFFI"],
            path: "Sources/DueDashCore",
            linkerSettings: [
                .unsafeFlags(["-L\(vendorDir)", "-lduedash_core"]),
            ]
        ),
        .target(
            name: "DueDash",
            dependencies: ["DueDashCore", "DarwinCompat"],
            path: "Sources/DueDash",
            resources: [
                .process("Resources"),
            ]
        ),
    ],
    swiftLanguageModes: [.v5]
)
