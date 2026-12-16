# AndroidPlayer

通用 Android 视频播放器（本地视频 + 网络 URL 全能播放）。

- **技术栈**：Kotlin + Android View 体系
- **多内核**：Media3 / ExoPlayer（主）+ ijkplayer（第二内核，`-Pkernel=ijk` 切换）+ Cast（投屏第三内核）
- **当前阶段**：**应用版本 1.3.0（最新 tag `v1.3`），迭代至 R71**——R71 是**三内核进度轮询骨架收口**（2026-12-16，架构提升第 3 步：Media3 / ijk / Cast 各一份的 500ms 主线程轮询复制品合并为 `kernel/KernelPollingDriver`，保留「Media3 立即首 tick / ijk·Cast 延迟首 tick」双口径；新增 7 条纯 JUnit 用例 → 18 文件 159 用例；行为不变、不改版本号，见 docs/notes/r71-kernel-polling-driver.md）；R70 是**MainActivity 拆解**（2026-12-16，架构提升第 2 步：本地库/历史/缓存 → `ui/LocalLibraryController`、下载 → `ui/DownloadController`，MainActivity 1168→844 行、行为不变，五道门禁 + R69 冒烟 10/10，见 docs/notes/r70-mainactivity-split.md）；R69 是**模拟器冒烟脚本化**（2026-12-16，架构提升第 1 步：`pwsh tools/emulator-smoke.ps1` 一条命令跑完冷启→布局→本地点播→HOME 后台→媒体键→无崩溃共 10 项断言，app 源码零改动，见 docs/notes/r69-emulator-smoke.md）；R68 是**文档提升轮**（2026-12-16，纯文档：口径复测 + 台账/索引修复，无代码改动、不改版本号，见 docs/notes/r68-docs-round.md）；R67 是接手后的**独立一轮全仓 code review**（不预设 R66 的
  "不需要再走全量"结论，按层逐文件重读，把「注释与实现是否一致」当一等判据），
  8 项（4 P2 + 4 P3，**无 P0/P1**）全部修复：核心是 **Cast 状态派发重复 + 倒退**
  （三家内核只有 Media3 判重 → 抽 `StateDispatchPolicy` 纯函数结构性收口，同族路径漏网第六例），
  其余多为注释与实现矛盾；R64 模拟器回归首次上机，
  抓出并修复"63 轮从未上过机"暴露的 2 P0（启动即崩 / PreloadManager 无 Cache 队列播放全灭）
  + 1 P1（竖屏本地列表 0 高），ijk 起播与 release 混淆冒烟实测通过；R65 第三次全仓走查（五批）
  1 P2 + 15 P3 全销（含 R64 挂账"平板右栏溢出"），P2 为 Media3/Cast 内核
  「ENDED 停轮询只停不恢复」致重播后进度冻结（同族路径漏网第三例，结构性收口 `PollingPolicy`），
  已做**模拟器端到端实证**；R66 增量定点复核（不走全量）3 项全低危，抓到**契约文本与实现矛盾**
  （`prepare()` 契约写「不得自动起播」但 Media3/Cast 均自带 `play()`，同族路径漏网第四例，
  首次漏在契约文本而非代码路径），结论**当前不需要再做一轮全量走查**；R45 全仓走查修掉清晰度切换/
  通知权限等真问题，R46~R50 补架构地图、显式直播门卫、崩溃脱敏与音轨粒度，R51~R57 走查销项序列
  （lint 门禁转绿、5 个 P0 修复、release 包 18.0MB → 4.2MB −76%），R58 独立二审收口，
  R59 官方投屏状态转移（PlayerTransferState 全队列/速度/轨道），R60 应用内崩溃日志查看器；
  R61 候选池快查后**规划转向质量阶段**（真机回归 + 混淆开启回归优先），R62 全仓重审
  （1 P0 + 13 P1 + 18 P2 全部销项，含 CI 门禁五 `-Pkernel=ijk`），R63 七批走查
  （4 P0 + 16 P1 + 38 P2 → **4 P0 + 16 P1 全销 / P2 销 37**），R64 模拟器回归补上"首次上机"
  （见 docs/notes/r64-emulator-regression.md），R65 走查修复见 docs/notes/r65-code-review.md，
  R66 增量复核见 docs/notes/r66-code-review.md，R67 独立复核见 docs/notes/r67-code-review.md；
  当前测试 **17 文件 152 用例**，lint **0 errors / 0 warnings**
  > v1.3 一并修掉 `versionCode` 停滞 60 个提交的问题（2 → 3）：同 versionCode 无法覆盖安装，
  > 而版本号已随文档走到 v1.2.1。现 versionCode / versionName / tag / CHANGELOG 四者对齐。
  > 注意：文档里的 `V1.1~V2.0`（如"V1.8 遗留收口"）是**路线图版本段**，与应用版本号
  > （`versionName` / git tag）不是一回事，别混用——R51 走查时就在这里写错过一次。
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
- `tools/emulator-smoke.ps1`：模拟器冒烟脚本（R69）——`pwsh tools/emulator-smoke.ps1` 一条命令跑完冷启→布局→本地点播→HOME 后台→媒体键→无崩溃 10 项断言，证据入 `build/emulator-smoke/`
- `gradle/libs.versions.toml`：依赖版本目录（Gradle 8.11.1 / AGP 8.9.1 / Kotlin 2.2.10 / SDK 36）
- `.devcontainer/` 与 `.github/workflows/build.yml`、`.workflow/`（Gitee Go）：云端开发与 CI 配置
- 详见 [docs/ROADMAP.md](docs/ROADMAP.md)、[docs/learning/09](docs/learning/09-架构总览与模块地图.md) 与 [CHANGELOG.md](CHANGELOG.md)

## 目录结构

```
docs/
├── ROADMAP.md          # 开发路线图（V0.1 ~ V1.8 / R1~R71 迭代记录与规划）
├── notes/              # 工程决策与坑（附索引 README.md：按用途查篇）
│   ├── README.md                 # notes 索引（你要做什么 → 先看这篇）
│   ├── media3-1.11-upgrade.md    # R31/R32 Media3 升级与三项官方红利变现
│   ├── v1.3-architecture-notes.md # R33~R35 测试网扩建 + 拆解一二 + DI 决策
│   ├── r38-activity-split-3.md   # R38 ui/ 三控制器 + PlayerViewAttachable
│   ├── r43-compose-decision.md   # Compose 迁移决策=暂缓 + 复评条件
│   ├── r45-code-review.md        # R45 全仓走查（4 类修复 + 未修复项）
│   ├── r62-full-review.md       # R62 全仓重审 5 批（1 P0 + 13 P1 + 18 P2 逐项销账）
│   ├── r63-code-review.md      # R63 七批销项（4 P0+16 P1 全销 / P2 销 37）+ 同族路径漏网失效模式
│   ├── v0.5-pitfalls.md / v0.8-search-notes.md / release.md
└── learning/           # 学习与规划主线
    ├── README.md               # 学习总览：方法论 + 循环工作模式 + 索引
    ├── 01-音视频基础概念.md      # 流水线/封装编码/硬软解/流媒体协议/渲染/缓存
    ├── 02-Media3核心API精讲.md   # Player/MediaItem/PlayerView、状态机、生命周期
    ├── 03-开源播放器源码阅读指南.md # 三层架构 + dkplayer/GSY/iPlayer/ijkplayer 读法
    ├── 04-10轮学习迭代计划.md    # 全轮次（R1~R71）目标/产出/验收 + 进度追踪表
    ├── 05-在线测试与实验方案.md   # 免本地环境的实验：测试流/Appetize/云编译
    ├── 06-内核抽象层设计草案.md   # KernelPlayer 核心接口 + 可选扩展接口设计
    ├── 07-功能专题笔记.md        # 专题一~十六：各功能原理 + API + 坑清单
    ├── 08-接手盘点与多轮迭代规划.md # V1.1~V2.0 逐轮目标与验收
    ├── 09-架构总览与模块地图.md   # 当前分层/模块职责/内核能力矩阵/测试地图
    └── 99-问题清单.md           # 疑问闭环记录
tools/
└── emulator-smoke.ps1  # R69 模拟器冒烟脚本（+ smoke-sample.mp4 20s 测试片）
```

## 参考项目

- [androidx/media](https://github.com/androidx/media)（Media3 官方）
- [GSYVideoPlayer](https://github.com/CarGuo/GSYVideoPlayer)（gitee 同名）
- [DKVideoPlayer（dkplayer）](https://github.com/Doikki/DKVideoPlayer)
- [ijkplayer](https://github.com/bilibili/ijkplayer)
