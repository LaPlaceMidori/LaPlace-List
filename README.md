# LaPlace List

**LaPlace List** 是一套完全自托管、原生跨平台的日历、任务与个人效率套件，由 **纯 Rust 无头服务端**、**原生 macOS（SwiftUI）客户端** 与 **原生 Android（Kotlin + Jetpack Compose）客户端** 组成，客户端共享同级仓库 [LaPlace-DesignSystem](https://github.com/LaPlaceMidori/LaPlace-DesignSystem)。

> 本仓库**仅包含纯净源代码与必要资源文件**，不包含任何编译产物、数据库文件或个人密钥。

---

## 核心特性

### 日历优先体验
- **日历默认首页**：Android 底部栏顺序为 `日历 / 任务 / 视图 / AI / 设置`，macOS 侧边栏将 `日历` 置于首位，冷启动直达日程视图。
- **三类日历属性（`calendar_type`）**：
  - `normal`（普通日历）：日常作息、会议、工作安排；普通日历下的日程（含全天日程）仅展示在普通日程列表。
  - `holiday`（节假日）：国家/地区节假日、传统节日与二十四节气（支持内置预设与自定义 `.ics` 订阅自动更新）；固定置顶于顶部特殊日期横幅。
  - `special`（特殊日期）：用户自定义生日、纪念日等；固定置顶于顶部特殊日期横幅。
- **高效日程视图**：
  - 支持 `日 / 周 / 月 / 年 / 日程` 五种视图。
  - 日/周时间轴内置防重叠排版引擎（短日程紧凑单行展示、跨午夜日程拆分、并发冲突并排分列）。
  - 已结束定时日程与已完成任务自动置灰并上移至顶部上方，打开或切日时自动定位到第一条有效日程，支持手动上滑回看。
  - 移动端支持基于 `NestedScrollConnection` 的双向手势收起与强制过顶再展开，正常浏览日程不误触发。

### 完整效率模块
- **待办与智能视图**：今天（统一时间流 / 分组视图）、最近 7 天、全部任务、自定义清单、标签、过滤器与垃圾桶。
- **多维工作区**：四象限（Q1–Q4）、看板、倒数日、便签（macOS 支持 `NSPanel` 置顶悬浮便签）与统计总览。
- **本地接入 AI 助手 + 服务端 MCP**：
  - 客户端直连任意 OpenAI 兼容接口（API Key 仅保存在本机设备），静默挂载服务端 MCP 工具集操作任务、日历、提醒、订阅与备份。
  - 支持 **AI 自动补全属性** 与 **由用户决定** 双模式：关闭自动模式时，创建任务或日历/日程缺少分类或 `calendar_type` 时由交互卡片向用户确认后再写入。

### 同步、提醒与互通
- **实时多端同步**：纯标准库 RFC 6455 WebSocket + 单调 `syncSeq` 增量校准。
- **标准日历协议**：内置 CalDAV 双向同步与 ICS 订阅导出。
- **全量备份与迁移**：支持工作区 JSON 导出与跨服务端合并/覆盖导入。

---

## 仓库目录结构

```text
LaPlace/                              # 建议工作区父目录
├── LaPlace-DesignSystem/             # 同级共享设计系统仓库（客户端编译必需；仅部署服务端时不需要）
└── LaPlace-List/                     # 本仓库
    ├── README.md
    ├── .gitignore
    ├── docker-compose.yml            # 服务端一键 Alpine Docker 部署编排
    ├── server/                       # 【服务端】纯 Rust 无头数据与同步服务（完全独立，无外部仓库依赖）
    │   ├── README.md                 # Debian 13 (x86_64) 源码编译、systemd/HTTPS/Docker 完整指南
    │   ├── Cargo.toml / Cargo.lock
    │   ├── Dockerfile
    │   ├── .env.example
    │   └── src/
    ├── macos/                        # 【macOS 端】原生 Swift 6 + SwiftUI 客户端
    │   ├── README.md
    │   ├── Package.swift             # 引用 ../../LaPlace-DesignSystem/apple
    │   ├── build_app.sh
    │   └── Sources/LaPlaceList/
    └── android/                      # 【Android 端】原生 Kotlin + Jetpack Compose 客户端
        ├── README.md
        ├── settings.gradle.kts       # 引用 ../../LaPlace-DesignSystem/android/laplace-ui
        ├── build_apk.sh
        └── app/
```

---

## 各端源码编译与部署指南

| 模块 | 技术栈 | 文档 |
| :--- | :--- | :--- |
| **服务端** | Rust 2021 + SQLite WAL + WebSocket + CalDAV + MCP | [server/README.md](server/README.md)（含 **Debian 13 x86_64** 原生编译、systemd、Caddy/Nginx HTTPS 与 Docker 部署） |
| **macOS 客户端** | Swift 6.2 + SwiftUI + AppKit（macOS 26+） | [macos/README.md](macos/README.md) |
| **Android 客户端** | Kotlin + Jetpack Compose + Material 3（minSdk 26 / targetSdk 35） | [android/README.md](android/README.md) |

---

## 本地克隆与全量验证

> 仅在 Linux 服务器部署服务端时只需克隆 `LaPlace-List`；编译 macOS 或 Android 客户端需将 `LaPlace-DesignSystem` 克隆在同一父目录下。

```bash
mkdir LaPlace && cd LaPlace
git clone https://github.com/LaPlaceMidori/LaPlace-DesignSystem.git
git clone https://github.com/LaPlaceMidori/LaPlace-List.git

# 1. 服务端单测与编译
cd LaPlace-List/server
cargo test && cargo build --release

# 2. macOS 客户端编译
cd ../macos
./build_app.sh

# 3. Android 客户端单测与编译
cd ../android
./build_apk.sh
```
