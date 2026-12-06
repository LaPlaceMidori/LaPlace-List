// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "LaPlaceList",
    defaultLocalization: "zh-Hans",
    platforms: [
        .macOS(.v26)
    ],
    products: [
        .executable(name: "LaPlaceList", targets: ["LaPlaceList"])
    ],
    dependencies: [
        .package(path: "../../LaPlace-DesignSystem/apple")
    ],
    targets: [
        .executableTarget(
            name: "LaPlaceList",
            dependencies: [
                .product(name: "LaPlaceUI", package: "apple")
            ],
            path: "Sources/LaPlaceList"
        )
    ],
    swiftLanguageModes: [.v5]
)
