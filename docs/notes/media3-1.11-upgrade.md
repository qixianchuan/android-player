# R31 · Media3 1.4.1 → 1.11.0 升级笔记

> 2026-09-12 · 依据 docs/learning/08 §四的 A 级生态查证 + 本机实测（编码 A）。
> 结论先行：**跨 7 个 minor 升级，本项目实际代码改动 = 0 行 Kotlin，只动了 1 个版本号**。

## 一、实际改动清单

| 文件 | 改动 | 原因 |
|---|---|---|
| `gradle/libs.versions.toml` | `media3 = "1.4.1"` → `"1.11.0"` | 升级本体 |
| `gradle/libs.versions.toml` | `kotlin = "2.0.20"` → `"2.2.10"` | 唯一的连带坑（见 §二） |

验证：`assembleDebug` 绿 + `testDebugUnitTest` 绿（4/4 通过，含 EventBridge 回归）。

## 二、踩到的坑（只有 1 个，但值得记）

### K2 编译器与传递依赖的 stdlib 元数据不兼容（A 级实测）

**现象**：升 media3 1.11.0 后 `compileDebugKotlin` 内部错误：

```
e: kotlin-stdlib-2.2.10.jar Module was compiled with an incompatible
version of Kotlin. The binary version of its metadata is 2.2.0,
expected version is 2.0.0.
e: FileAnalysisException ... java.lang.IllegalArgumentException: source must not be null
```

**根因**：media3 1.11.0 的传递依赖把 `kotlin-stdlib` 提到 2.2.10（Gradle 取最高版本），
而项目 Kotlin 插件还是 2.0.20——**K2 编译器读不懂比自己新的 stdlib 元数据**。
第二个 `source must not be null` 报错是同一问题的衍生假象，别被它带去查业务代码。

**修法**：Kotlin 插件版本 ≥ stdlib 元数据版本（这里 2.2.10 对齐）。
**通用规则**：升 androidx 大库后若见 "incompatible version of Kotlin / metadata"，先查
`./gradlew dependencies` 里被顶上去的 stdlib 版本，把 Kotlin 插件对齐，而不是改业务代码。

## 三、查证结论：为什么本项目零代码适配（B 级走读对照官方 release notes）

逐项对照 08 文档 §四清单， breaking changes 均未命中本项目使用的 API 面：

| 官方变更 | 影响面 | 本项目为何无感 |
|---|---|---|
| 1.9.0 minSdk 23 | 下限 | 本项目 minSdk 24，无影响 |
| 1.10.0 FrameExtractor 拆出主模块 → `:media3-inspector-frame` | inspector | 本项目 R14 用的自研 `SeekFrameFetcher`（MMR 抽帧），未 import FrameExtractor |
| `DefaultTrackSelector.selectAllTracks` 签名变化 | track selector 内部 API | 本项目只走 `TrackSelectionParameters` 公开面 |
| `LottieOverlay` 移模块/改名 | effect 扩展 | 未使用 |
| `ActionFactory` int 实参（#2933） | session 扩展点 | 本项目未自定义 ActionFactory |
| UnstableApi 注解面变化 | 编译期 OptIn | 本项目全链路已显式 `@UnstableApi`（CastKernel/datasource 等），1.11 仍接受 |

**收益确认（08 文档预告的官方解全部到手）**：`media3-inspector-frame` 官方抽帧、
`DefaultPreloadManager`、`PlayerTransferState`、`Player.mute()/unmute()`、
media3-ui-compose-material3 —— 这些是 R32"红利变现"的原料，本轮只入栈不启用。

## 四、遗留观察项（C 级，真机验证时留意）

1. **动态调度默认开启**（1.11.0 行为变化）：后台播放/通知栏时序可能与 1.4.1 有细微差异，
   真机冒烟时重点过"回桌面声音继续 + 通知栏控制"。
2. 单测出现一条新 warning：`@UnstableApi is not annotated with '@RequiresOptIn'`（1.11 里该注解
   不再是 OptIn 类型），现无实际影响；若未来某轮 cleanup，可顺手清掉测试里的无效 `@OptIn`。
3. `MediaMetadata.artworkData` 大数组崩溃修复（#2943 附近）——本项目未设置 artworkData，无感。

## 五、R32 红利变现记录（2026-09-12，三项全落地）

### R32a · 官方抽帧闭环网络流缩略图（preview/SeekFrameFetcher）

- 模块：`media3-inspector-frame`（1.10 从主包拆出，需单独依赖）
- API（源码实测，jsDelivr 读 `FrameExtractor.java`）：`Builder(Context, MediaItem)`
  → `setSeekParameters(SeekParameters.CLOSEST_SYNC)` + `setEffects(listOf(Presentation.createForHeight(180)))`
  → `getFrame(positionMs): ListenableFuture<Frame>` → `.bitmap`；**用完必须 `close()`**（持有解码管线）
- 路由策略：本地（content/file）仍走 MMR（快、零管线开销），网络流（http/https）走 FrameExtractor；
  `bind()` 现对四类 scheme 都返回 true——R14 的"网络流禁用预览"边界正式闭环
- 复用原代数防过期：拖动连发只认最新 gen，过期 future 调 `cancel(true)` 防排队堆积

### R32b · DefaultPreloadManager 替换 PreloadConfiguration（playback/PlaybackService）

- 网络查证全被墙（raw/jsDelivr @release 404、api.github DNS 失败）→ 改走**本地 Gradle 缓存 AAR 解包 + javap**
  读 1.11.0 真实签名，零猜测写码。这条"离线查证"路径值得复用。
- 关键集成顺序（javap 实测，编译器抓过一次错）：`Builder.buildExoPlayer()` 先造出与 manager
  **共享渲染器/LoadControl** 的 player → 配置 player（audioAttributes/audioSessionId/listener）→
  `Builder.build()` 造 manager。**不是** `manager.build()` 先行，manager 也没有 `buildExoPlayer`。
- 优先级模型：`TargetPreloadStatusControl<Int, PreloadStatus>`，rankingData=队列下标；
  ±1 项 `specifiedRangeCached(5s)`（秒开）、±2 项 `SOURCE_PREPARED`、更远 `NOT_PRELOADED`
- 队列同步：监听 `onTimelineChanged` 增量 add/remove（uri 键 diff）+ `setCurrentPlayingIndex` + `invalidate()`
- R23 的 `ExoPlayer.PreloadConfiguration` 退役（只 prep 不选轨，能力是它的子集）

### R32c · Player.mute()/unmute() 设备静音（kernel/MuteSelectable）

- media3 1.9+ 新 API；ijk 无设备静音（只有流音量）→ 按能力扩展接口 `MuteSelectable`，
  `Media3ControllerKernel` 实现之，工具面板能力探测后展示（与 EQ 同款模式）
- 本项目此前零静音入口（grep 证据），此为纯增量能力，无迁移

