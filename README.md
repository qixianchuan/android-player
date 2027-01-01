<!-- HERO -->
<p align="center">
  <img src="assets/banner.svg" alt="AndroidPlayer" width="100%" />
</p>

<div align="center">

### 📱 AndroidPlayer — 通用 Android 视频播放器

> 本地视频 + 网络 URL 全能播放；**Media3 / ExoPlayer 主内核 + ijkplayer 第二内核 + Cast 投屏第三内核**，可切换、可冒烟、可验证。

![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Media3](https://img.shields.io/badge/Media3-1.11.0-3DDC84?style=flat-square&logo=android&logoColor=white)
![ijkplayer](https://img.shields.io/badge/ijkplayer-0.8.8-FF9800?style=flat-square)
![Gradle](https://img.shields.io/badge/Gradle-8.11.1-02303A?style=flat-square&logo=gradle&logoColor=white)
![Tests](https://img.shields.io/badge/Tests-21%20files%20%2F%20194%20cases-10B981?style=flat-square&logo=junit5&logoColor=white)
![Version](https://img.shields.io/badge/Release-v1.4.0-34D399?style=flat-square)

[⚡ 快速开始](#-快速开始) · [🎬 能力一览](#-能力一览) · [📊 质量速览](#-质量速览) · [📖 完整文档](#-完整文档原样保留)

</div>

## ⚡ 快速开始

```bash
# 构建 debug APK（五道门禁之一）
./gradlew assembleDebug --stacktrace

# 单元 + lint 门禁
./gradlew testDebugUnitTest lintDebug --stacktrace

# 切换 ijk 第二内核（门禁五，需单独一次调用）
./gradlew assembleRelease -Pkernel=ijk --stacktrace

# 模拟器真机冒烟（手机 15 项 / TV 9 项 / ijk 9 项）
pwsh tools/emulator-smoke.ps1 -Avd ap_phone_api35
```

## 🎬 能力一览

| 模块 | 做了什么 |
|---|---|
| 🎞️ **播放与内核** | 本地文件 / MP4·HLS·DASH 网络流；Media3 主内核 + ijk 第二内核 + Cast 投屏第三内核 |
| 🎛️ **控制与手势** | 播放/进度/手势（快进/亮度/音量）、全屏、比例、倍速 0.5x~3x、触控锁屏 |
| ✨ **进阶体验** | 断点续播、后台播放（MediaSessionService）、画中画、外挂字幕、音轨/清晰度切换 |
| 🎨 **滤镜与小窗** | 镜像 + 亮度/对比度/饱和度/色温（GL 实时切换，双内核通吃）；悬浮窗播放 |
| 📥 **媒体库与离线** | 文件夹分组、播放历史、SimpleCache 边播边缓存（LRU 256MB）、下载与离线优先、连播队列 |
| 📺 **TV 与直播** | Leanback 桌面入口、遥控器媒体键、直播流语义识别 + 落后窗口自愈 |

## 📊 质量速览

| `v1.4.0` | `R81` | **21 文件 194 用例** | `0 / 0` | `15 + 9 + 9` |
|---|---|---|---|---|
| 已发布（tag `v1.4` = R77）| R64 挂账 2 已销项 | 单元测试基线 | lint errors / warnings（baseline 61）| 手机/平板 + TV + ijk 真机冒烟项 |

> 文档入口：[ROADMAP](docs/ROADMAP.md) · [架构总览与模块地图](docs/learning/09-架构总览与模块地图.md) · [notes 索引](docs/notes/README.md) · [CHANGELOG](CHANGELOG.md) · [R81 落盘判据笔记](docs/notes/r81-onstop-persist-staleness.md)

---

<details>
<summary>📖 完整文档（原样保留：功能现状、工程结构、目录结构、参考项目与完整状态口径）</summary>

# AndroidPlayer

通用 Android 视频播放器（本地视频 + 网络 URL 全能播放）。

- **技术栈**：Kotlin + Android View 体系
- **多内核**：Media3 / ExoPlayer（主）+ ijkplayer（第二内核，`-Pkernel=ijk` 切换）+ Cast（投屏第三内核）
- **阶段**：质量阶段（R61 起）。静态走查已收敛——R62 / R63 / R65 三轮全仓 + R66 增量复核 + R67 独立复核，无未修代码缺陷；R64 首次上机兑现真机冒烟缺口（2 P0 + 1 P1）。应用版本 **v1.4.0**（tag `v1.4` = R77），R64~R76 的修复已随 v1.4 发布（上一节点 `v1.3` 的源码带启动即崩缺陷）
- **当前批次**：工程收口批次（R68~R74 工程收口；R75 现状页对齐；R76 文案资源化 + 可访问性/焦点；R77 v1.4.0 发版；R78 冒烟 B1 ijk+TV；R79 冒烟 B2 明文 HTTP/HLS 轨道/小窗循环；R80 冒烟脚本审查；**R81 R64 挂账 2（onStop 落盘读数）销项完成**）——冒烟 Media3 手机/平板 **15 项**、TV 9 项、ijk 9 项全绿；文档自检 19 项、MainActivity 1168→850 行、三内核轮询骨架合一、历史标题修复 + `PlayerDialogs` 拆解、main 中文硬编码清零（`strings.xml` 149 条 + 1 array）。基线：测试 **21 文件 194 用例**、lint **0 errors / 0 warnings**（baseline 61）、五道门禁全绿
- **下一步**：在专用模拟器复验 [R80 保留数据模式](docs/notes/r80-smoke-review.md)；其他安排见 [docs/ROADMAP.md](docs/ROADMAP.md)「下一步（R82 起）」——剩余为待所有者拍板项（pwsh 7 桌面 PATH / 崩溃上报目标）与外部条件项（Cast 真机、弱网）
- **历史与规划**：R1~R81 各轮（走查/复核、质量收口、发版、冒烟扩面、缺陷销项等）见 [docs/ROADMAP.md](docs/ROADMAP.md) 与 [CHANGELOG.md](CHANGELOG.md)；每篇工程笔记索引见 [docs/notes/README.md](docs/notes/README.md)
- **版本号约定**：`v1.4` 对齐 `versionCode`(4) / `versionName`(1.4.0) / git tag / CHANGELOG（`v1.3` 首次修复了 versionCode 停滞 60 个提交导致无法覆盖安装的问题；约定：功能轮不改版本号，带 tag 的版本必须同时抬 versionCode）；文档里的 `V1.1~V2.0` 是路线图版本段，与应用版本号不是一回事
## 功能现状

- **播放**：本地视频 + 网络 URL（MP4/HLS/DASH，自定义地址输入 + MIME 自动识别）
- **控制器**：播放/暂停、进度、手势（快进/亮度/音量）、全屏、比例切换、倍速（0.5x~3x）、触控锁屏（防误触，双击解锁）
- **进阶**：断点续播、后台播放（MediaSessionService + 通知栏）、画中画、外挂字幕（SRT/WebVTT）、音轨/清晰度切换
- **媒体库**：本地视频文件夹分组浏览、名称/大小/时长排序、播放历史（点选续播）
- **缓存**：SimpleCache 边播边缓存（LRU 256MB）+ 缓存大小展示/清空
- **滤镜**：镜像 + 亮度/对比度/饱和度/色温（GL 渲染管线，双指缩放平移，播放中实时切换，双内核通吃）
- **小窗**：悬浮窗播放（渲染转移、拖动移窗、单击返回应用）
- **连播**：播放队列（本地文件夹整组连播、队列对话框、上下集、播完自动续播）
- **离线**：视频下载（删除管理）+ 离线优先播放（已下载内容断网可播；下载中断后可在任务列表重试）
- **投屏**：Chromecast（CastKernel 第三内核，断点续投/切回本地自动续播）
- **直播**：直播流语义识别（无时长禁 seek + 直播徽标）+ 落后窗口自愈
- **TV**：Leanback 桌面入口、遥控器媒体键/OK 键控制、列表焦点高亮

## 工程结构

- `app/`：Kotlin + Media3 1.11.0 + ijkplayer 0.8.8；分层——内核抽象层（`kernel/`，三内核可切换 + 6 个可选扩展接口）、
  会话层（`session/`）、数据层（`data/`、`playback/`、`offline/`）、UI 层（`MainActivity` + `ui/` + `PlayerControllerView`）、
  渲染与工具（`render/`、`preview/`、`audio/`、`util/`）——包职责与能力边界详见 [docs/learning/09](docs/learning/09-架构总览与模块地图.md)
- `tools/emulator-smoke.ps1`：模拟器冒烟脚本（R69 建立，R73/R78/R79 扩展）——自动识别 APK 内核与 TV 设备，一套命令覆盖三组：Media3 手机/平板 **15 项**（含平板两栏 / HOME 后台 / 媒体键 / 历史断点落盘 / 断点续播 / 明文 HTTP / HLS 轨道切换 / 小窗循环），TV 镜像 **9 项**（Leanback 入口 + 遥控器 OK 键 + 两栏布局），ijk **9 项**（native 日志断言起播/暂停恢复/播完）
  - 用法：`-Avd ap_phone_api35` 手机 / `-Avd ap_tablet_sw600dp` 平板 / `-Avd ap_tv_api34` TV / `-Apk …release.apk` release 包；证据入 `build/emulator-smoke/`；B2 的 S11 明文 HTTP 需本机 Python（`py -3`/`python3`/`python`），S12 HLS 轨道需模拟器可访问外网 `test-streams.mux.dev`
- `tools/docs-check.ps1`：文档自检脚本（R72）——`pwsh tools/docs-check.ps1` 复核本地链接、notes 索引覆盖、09 数据口径（源码行数/MainActivity/单测/lint baseline）、README 行宽与测试口径、轮次台账一致性、CI 门禁对齐
- `gradle/libs.versions.toml`：依赖版本目录（Gradle 8.11.1 / AGP 8.9.1 / Kotlin 2.2.10 / SDK 36）
- `.devcontainer/` 与 `.github/workflows/build.yml`、`.workflow/`（Gitee Go）：云端开发与 CI 配置
- 详见 [docs/ROADMAP.md](docs/ROADMAP.md)、[docs/learning/09](docs/learning/09-架构总览与模块地图.md) 与 [CHANGELOG.md](CHANGELOG.md)

## 目录结构

```
docs/
├── ROADMAP.md          # 开发路线图（V0.1 ~ V1.8 / R1~R81 迭代记录与规划）
├── notes/              # 工程决策与坑（附索引 README.md：按用途查篇）
│   ├── README.md                 # notes 索引（你要做什么 → 先看这篇）
│   ├── media3-1.11-upgrade.md    # R31/R32 Media3 升级与三项官方红利变现
│   ├── v1.3-architecture-notes.md # R33~R35 测试网扩建 + 拆解一二 + DI 决策
│   ├── r38-activity-split-3.md   # R38 ui/ 三控制器 + PlayerViewAttachable
│   ├── r43-compose-decision.md   # Compose 迁移决策=暂缓 + 复评条件
│   ├── r45-code-review.md        # R45 全仓走查（4 类修复 + 未修复项）
│   ├── r62-full-review.md       # R62 全仓重审 5 批（1 P0 + 13 P1 + 18 P2 逐项销账）
│   ├── r63-code-review.md      # R63 七批销项（4 P0+16 P1 全销 / P2 销 37）+ 同族路径漏网失效模式
│   ├── r75-status-granularity.md # 现状页颗粒度约定：阶段/当前批次/下一步（改 README 状态行前先看）
│   ├── r76-i18n-a11y.md          # R76：文案资源化（中文硬编码清零）+ 可访问性/焦点补齐
│   ├── r77-v1.4-release.md       # R77：v1.4.0 发版（versionCode 3→4 / tag v1.4 / 三组冒烟 / lint 基线刷新 68→61）
│   ├── r78-smoke-b1-ijk-tv.md    # R78：冒烟扩面 B1（ijk 起播 + TV 镜像 + layout-land 两栏修复）
│   ├── r79-smoke-b2-http-hls-float.md # R79：冒烟扩面 B2（明文 HTTP / HLS 轨道 / 小窗循环）
│   ├── v0.5-pitfalls.md / v0.8-search-notes.md / release.md
└── learning/           # 学习与规划主线
    ├── README.md               # 学习总览：方法论 + 循环工作模式 + 索引
    ├── 01-音视频基础概念.md      # 流水线/封装编码/硬软解/流媒体协议/渲染/缓存
    ├── 02-Media3核心API精讲.md   # Player/MediaItem/PlayerView、状态机、生命周期
    ├── 03-开源播放器源码阅读指南.md # 三层架构 + dkplayer/GSY/iPlayer/ijkplayer 读法
    ├── 04-10轮学习迭代计划.md    # 全轮次（R1~R81）目标/产出/验收 + 进度追踪表
    ├── 05-在线测试与实验方案.md   # 免本地环境的实验：测试流/Appetize/云编译
    ├── 06-内核抽象层设计草案.md   # KernelPlayer 核心接口 + 可选扩展接口设计
    ├── 07-功能专题笔记.md        # 专题一~十六：各功能原理 + API + 坑清单
    ├── 08-接手盘点与多轮迭代规划.md # V1.1~V2.0 逐轮目标与验收
    ├── 09-架构总览与模块地图.md   # 当前分层/模块职责/内核能力矩阵/测试地图
    └── 99-问题清单.md           # 疑问闭环记录
tools/
├── emulator-smoke.ps1  # R69 模拟器冒烟脚本（+ smoke-sample.mp4 20s 测试片）
└── docs-check.ps1      # R72 文档自检（链接/索引/口径/行宽/台账/CI 门禁）
```

## 参考项目

- [androidx/media](https://github.com/androidx/media)（Media3 官方）
- [GSYVideoPlayer](https://github.com/CarGuo/GSYVideoPlayer)（gitee 同名）
- [DKVideoPlayer（dkplayer）](https://github.com/Doikki/DKVideoPlayer)
- [ijkplayer](https://github.com/bilibili/ijkplayer)
</details>

<p align="center">📱 MEDIA3 · IJK · CAST · 编译通过之外，还要真机冒烟全绿</p>
