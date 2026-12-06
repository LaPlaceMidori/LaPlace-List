# LaPlace List · macOS 客户端

基于 **Swift 6.2 + SwiftUI + AppKit** 构建的原生 macOS 客户端，依赖同级仓库 `../../LaPlace-DesignSystem/apple`（`LaPlaceUI`）。

## 环境要求

- **操作系统**：macOS 26.0 或更高版本
- **开发工具**：Xcode 26+ 或 Swift 6.2+ 命令行工具（`xcode-select --install`）
- **同级依赖仓库**：请先将 `LaPlace-DesignSystem` 与 `LaPlace-List` 克隆在同一父目录下：

```bash
mkdir LaPlace && cd LaPlace
git clone https://github.com/LaPlaceMidori/LaPlace-DesignSystem.git
git clone https://github.com/LaPlaceMidori/LaPlace-List.git
```

## 从源码编译

### 方式一：打包为 `.app` 应用（推荐）

```bash
cd LaPlace-List/macos
./build_app.sh
open "../build/LaPlace List.app"
```

### 方式二：SwiftPM 开发构建

```bash
cd LaPlace-List/macos
swift build
swift run LaPlaceList
```

## 首次连接

打开应用后，在连接页填写服务端地址（如 `https://list.example.com` 或 `http://127.0.0.1:3721`）与 `LAPLACE_API_KEY`（保存于 macOS 系统钥匙串中）。
