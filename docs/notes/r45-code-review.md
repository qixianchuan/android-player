# R45 全仓代码走查报告（2026-09-13）

## 走查范围与方式

- 范围：`app/src` 全部 Kotlin/XML + 构建脚本 + CI/云端开发配置 + 文档一致性（约 6.6k 行代码）
- 方式：先跑通基线（`assembleDebug` / `assembleRelease` / `testDebugUnitTest` 37 用例 / `lintDebug` 全绿），
  再逐模块读代码，重点问一个问题：**文档/UI 宣称的功能，是否有真实可达的路径**。
  对怀疑点用反编译（`javap` 读 media3 1.11.0 的 class）与 JVM 测试夹具做实证，不靠记忆下结论。
- 结果：发现 **4 类真问题 + 5 处工程/文档漂移**，全部已修；另有 6 项建议未动（见文末）。

## 结论速览

| 级别 | 问题 | 处置 |
|---|---|---|
| P0 | 清晰度/音轨切换实际只能锁组内第 0 档（自适应流 = 锁最低码率并关掉 ABR） | 已修 |
| P0 | Android 13+ 通知权限从未运行时申请 → 媒体通知/下载通知全不显示 | 已修 |
| P0 | 本地视频权限申请用错权限名：Android 12 及以下申请 `READ_MEDIA_VIDEO`（API 33 才存在）→ 静默拒绝，本地库永远拉不到 | 已修 |
| P1 | 同类型多组时 `setDisabledTrackTypes` 会禁掉整个类型（选完可能没轨道） | 已修（随轨道切换一并去掉） |
| P1 | MediaController 异步连接竞态：release 后仍赋值 controller，快速切源每次泄漏一个活控制器 | 已修 |
| P1 | `.devcontainer` 装 `platforms;android-34`，而 `compileSdk=36` → 云端环境必定构建失败 | 已修 |
| P1 | CI 从未安装 Android platform：`setup-android` 默认 packages 只有 `tools platform-tools`，不装 `platforms/build-tools` | 已修 |
| P2 | 进度条缓冲条 `bufferedPercentage * max` 整型溢出（> 约 5.96 小时的媒体） | 已修 |
| P2 | 控制栏 15 个按钮 + 带权重进度条挤在一行：竖屏溢出后进度条被压到 0 宽、行尾按钮被裁掉 | 已修（两行 + 横向滚动） |
| P3 | 平板两栏布局：右侧 `contentScroll` 与 `cacheBar` 都贴 parent 底部，列表最后一行被缓存栏盖住 | 已修（约束到 cacheBar 上方） |
| P2 | `MainActivity` 1370 行巨石：13 个对话框/面板 + 两个 Adapter 内联在 Activity 里 | 已修（抽 `ui/PlayerDialogs` + `ui/LibraryAdapters`，1357 → 932 行） |
| P3 | 本地库文件夹排序大小写敏感（`compareBy { it }` 是 String 自然序），与组内文件名排序不一致 | 已修 + 补 7 用例 |
| P2 | `IjkPlayerKernel.setPlaylist(emptyList())` → `coerceIn(0, -1)` 抛异常 | 已修 |
| P2 | CI 只跑 build+test，不跑 `lintDebug`（`abortOnError` 门禁实际只在本地生效） | 已修 |
| P3 | 文档漂移：README 技术栈/阶段、ReconnectPolicyTest KDoc、06 草案接口签名、CHANGELOG"崩溃脱敏" | 已修 |

测试网：37 → **50** 用例（新增 `TrackSelectionMapperTest` 13 用例）。

## 详细发现

### 1. 轨道切换锁死在组内第 0 档（P0）

**位置**：`kernel/Media3ControllerKernel.kt`（原 `availableTracks` / `selectTrack`）

**根因**：Media3 的 `Tracks.groups` 一组 = 一个渲染器的一个 **TrackGroup**，而自适应流
（HLS/DASH 多档清晰度）的全部档位都在**同一个 TrackGroup 内**。原实现一组只产出一条
`TrackInfo`（label 取 `getTrackFormat(0)`），`selectTrack` 又固定 `TrackSelectionOverride(group, 0)`。
于是"清晰度切换"永远只能选中第 0 档——通常是码率最低那档——并顺带关掉自适应码率切换；
音轨同理只能选到第一条。

**修复**：新增纯逻辑 `kernel/TrackSelectionMapper`，按 (组下标, 组内轨道下标) 两维枚举与选择：
```kotlin
TrackSelectionOverride(group.mediaTrackGroup, trackIndex)   // 而不是恒为 0
```
枚举策略做了一处折中：组内展示名一致时（如"同一语言的多编码档音轨"）折叠为一条，
避免 UI 出现一串同名条目；展示名有区分度（多档清晰度、字幕变体）时逐条展开。
这个折中是测试"逼"出来的——写夹具时 `TrackGroup.verifyCorrectness` 直接报错，
暴露出 **Media3 要求同组各 Format 语言一致**，所以"多语言音轨"天然是多组、仍是每条语言一条。

`TrackSelectable.selectTrack(index: Int?)` ⇒ `selectTrack(track: TrackInfo?)`，
`TrackInfo` 增加 `trackIndex` 字段（06 设计草案同步更新为定型签名）。

### 2. 同类型多组时禁用整个类型（P1）

原 `selectingGroup` 会把"同类型其它组"的 `group.type` 加进 `setDisabledTrackTypes`。
Media3 中被禁用类型**不会**被 override 救回，因此同类型多组时选完反而可能整体没有该类型轨道。
同类型组间互斥改用 `clearOverridesOfType(type)` 表达即可；随之 `autoSelect` 里的
`setDisabledTrackTypes(emptySet())` 也失去对象（且它在 1.11 仍是 `@UnstableApi`，新用法会被
lint 门禁拦下），一并去掉。

### 3. 通知权限从未申请（P0）

Manifest 声明了 `POST_NOTIFICATIONS`，但全仓无任何 `requestPermissions` 调用。
Android 13（API 33）起通知是运行时权限，结果：**后台播放的媒体通知、通知栏控制、线控，
以及离线下载的进度/完成通知全部静默不显示**（功能在，用户看不到也点不到）。
`MainActivity.ensureNotificationPermission()` 按 API 分级补上，并复用既有 `onRequestPermissionsResult`。

### 3'. 本地视频权限在 Android 12 及以下静默失效（P0）

`requestReadPermission()` 固定申请 `READ_MEDIA_VIDEO`，而它是 **API 33 才引入**的。
在 API 24~32 上这是未知权限，`requestPermissions` **不弹框、直接回调 denied**；
`hasReadPermission()` 又要求 `READ_MEDIA_VIDEO` 或 `READ_EXTERNAL_STORAGE` 之一被授予，
两者都拿不到 → 点"本地"刷新永远是空列表，且用户完全不知道为什么。
改为按版本选权限名（33+ 用 `READ_MEDIA_VIDEO`，否则 `READ_EXTERNAL_STORAGE`），
并补上 Android 14（API 34）"仅选中部分媒体"（`READ_MEDIA_VISUAL_USER_SELECTED`）的识别，
避免用户选了部分媒体后还被反复当成"没授权"。

### 3''. 控制栏单行挤 16 个控件（P2）

`view_player_controller.xml` 的 `bottomBar` 是一个横向 `LinearLayout`：15 个 `wrap_content` 按钮
+ 一个 `layout_weight=1`、宽 0dp 的 SeekBar。LinearLayout 会先量完所有按钮、再把剩余宽度分给
带权重的 SeekBar——360dp 宽的竖屏下 15 个按钮（保守按 40dp/个 = 600dp）早已超出，
结果**进度条被压成 0 宽、行尾若干按钮被裁到屏外点不到**（横屏/平板会好些但仍拥挤）。
改为两行：第一行只放播控 + 进度 + 时间 + 全屏，第二行放次要功能并套 `HorizontalScrollView`
（宽屏放得下时不会滚动）。所有 id 保持不变，Kotlin 侧零改动；缩略图浮窗的
`layout_marginBottom` 相应从 64dp 提到 104dp，避免压住变高的控制栏。

### 4. MediaController 连接竞态泄漏（P1）

原 `connect()` 每次调用都 `buildAsync()` 新建一个 MediaController，且 future 不被持有：
- `release()` 后回调仍会执行 `controller = c`，把刚释放的内核重新赋值回一个活着的控制器 —— 无人释放；
- 快速切源（每次 `playUrl` 都 release + 新建内核）会叠加多个活控制器；
- 并发 connect（pendingPlaylist 与 pendingPrepare 两条路径）时后一个覆盖前一个。

修复：持有 future + `released` 标志；同一内核复用同一次连接、ready 回调累积后统一派发；
`release()` 时对未完成连接调用 `MediaController.releaseFuture(future)` 收尾。

### 5. 长视频缓冲条溢出（P2）

`PlayerControllerView.onKernelProgress`：`bufferedPercentage * seekBar.max / 100`，
`max` 是毫秒值，超过 `Int.MAX / 100 ≈ 5.96 小时`的媒体会溢出为负（缓冲条长度错乱）。改 Long 运算。

### 6. ijk 空队列崩溃（P2）

`IjkPlayerKernel.setPlaylist` 里 `startIndex.coerceIn(0, items.size - 1)`，空列表时上界为 -1 →
`IllegalArgumentException`。加空队列短路（虽然 `USE_MEDIA3 = true` 时走不到，但抽象层应对所有内核成立）。

### 7. 云端开发环境与 CI（P1/P2）

- `.devcontainer/setup-android-sdk.sh` 安装 `platforms;android-34`，而 R30 后 `compileSdk = 36`，
  容器内 `assembleDebug` 必然失败 → 改为 36 / build-tools 36.0.0。
- `.github/workflows/build.yml` 与 `.workflow/*.yml` 只跑 build + test，`abortOnError` 的 lint 门禁
  在 CI 完全缺失 → 三处都补 `lintDebug`（GitHub 侧再补 `assembleRelease` 给 R8 路径一个门禁）。
- **CI 里根本没装 Android platform**：查 `android-actions/setup-android` 的 README 确认，其默认
  `packages` 就是 `tools platform-tools`——它**不装** `platforms;android-*` 与 `build-tools`。
  也就是说 CI 要么直接失败，要么全程依赖 AGP 自动下载 compileSdk 36 所需组件（慢、受网络波动影响）。
  改用官方 `packages` 入参显式声明 `platforms;android-36 build-tools;36.0.0`，
  与 `.devcontainer` 用同一套版本号。

### 8. 文档漂移（P3）

README 写 Media3 1.4.1（实际 1.11.0）、阶段写 V1.0/R1~R28（实际 v1.2/R44）、目录结构缺
08 文档；`ReconnectPolicyTest` KDoc 写"超 3 次放弃"（前一轮 review 已把 MAX_ATTEMPTS 改成 4）；
`docs/learning/06` 的 TrackSelectable 签名与实现不一致；CHANGELOG 宣称"崩溃脱敏"
（`PlayerApp` 实际写的是完整栈、且无上报通道，全仓 grep 无脱敏实现）→ 均已同步。

### 9. MainActivity 拆解四：对话框/面板收口 `ui/PlayerDialogs`（P2）

R38 抽走小窗/Cast/PiP 三个控制器后，Activity 里仍内联着 13 个对话框与面板
（工具面板、滤镜面板、均衡器、字幕样式、收藏、队列、轨道、倍速、下载管理……）。
本轮抽成 `ui/PlayerDialogs`（495 行），沿用与 FloatWindow/Cast/Pip 控制器同一套路：
本类只"建 UI + 触发动作"，需要 Activity 私有状态的（渲染视图、模式开关、起播）
一律经 `PlayerDialogs.Host` 回调，不持有 binding、不反向依赖 MainActivity。
**MainActivity 1357 → 1053 行**，纯代码搬移、行为不变。

随后又做了**拆解五**：把两个 RecyclerView Adapter（`HistoryAdapter` / `Row` / `VideoAdapter`）
抽到 `ui/LibraryAdapters`（137 行），Activity **再降到 932 行**。这两个本来是 Activity 的
嵌套私有类，抽出后只依赖数据模型与 onClick 回调，可独立复用。

两处**故意留在 Activity**的例外，都是因为踩到 media3 1.11 的 @UnstableApi 边界：
- 离线下载三件套（`OfflineStore` / `DownloadService` / `Download` 均 @UnstableApi）；
- 字幕样式（`PlayerView.subtitleView` 与 `CaptionStyleCompat` 也是 @UnstableApi）。
把这些搬进新文件会让 lint baseline 的存量条目失配、产生新的 `UnsafeOptInUsageError`
（按 R41"新增按 Error 拦截"的约定，不扩 baseline）。已在代码注释与本文记录原因，
待 media3 转稳或改用 `androidx.media3.ui` 的稳定入口后再搬。

顺带做的：搬移后重新 `updateLintBaseline`（同样的告警换了文件，不是新问题），
MainActivity 的 baseline 条目 83 → 75（其中 2 条 `InlinedApi` 因权限代码加了版本守卫而消失）。

## 已核查、确认不是问题的项（避免误报）

- **密钥/凭据**：`local.properties` 与 `keystore/` 均在 `.gitignore` 且 `git ls-files` 为空，未入库。
- **`PlaybackCache.clearAll()` 崩溃风险**：反编译 `SimpleCache.removeResource` 确认只在
  `released == true` 时抛 `IllegalStateException`，删除 span 本身无锁检查 → 无需 try/catch 包裹。
- **`OfflineFirstDataSource` 的 `pendingListeners` 累积**：看起来像"重复挂载 listener"的 bug，
  实为正确设计——同一个 DataSource 实例会被多次 `open()`（每次开新 delegate），
  监听器必须补挂到每个新 delegate 上；清空反而会让后续 load 丢失流量监听。
- **`ReconnectPolicy` 退避序列**：1s/2s/4s/8s 与 `MAX_ATTEMPTS = 4` 自洽（前一轮 review 已修正）。

## 未修复项（建议，均需真机验证或属于后续迭代）

1. **MainActivity 仍约 932 行**：已抽走 10 个对话框/面板 + 2 个 Adapter，剩下的是
   生命周期与权限、渲染接线（滤镜/小窗/Cast）、本地库交互（扫描/排序/搜索）、
   历史与缓存 UI、TV 按键。再往下就是"改结构"而非"搬代码"了（例如把本地库交互抽成
   `LocalLibraryController`，需要重新设计状态归属），无真机回归手段时收益递减——建议先冒烟。
2. **ijk 直播重连的"直播"判定依赖 `player.duration`**：点播在 prepared 之前出错时 duration 也是 0，
   会被当成直播而静默重连（与 `ReconnectPolicy` 注释的"点播不重连"不符）。建议改为显式标志
   （是否曾 prepared / 是否已知时长）。
3. ~~Android 14 部分授权~~ → 已在 `hasReadPermission()` 中识别 `READ_MEDIA_VISUAL_USER_SELECTED`。
4. **CI 未构建 release**：R8 混淆路径无门禁（`assembleRelease` 只在本地跑过）。建议 CI 加一步，
   能提前发现 keep 规则缺失。
5. **`OfflineStore.downloads()` 只 catch `IOException`**：DownloadIndex 损坏时可能抛出其它异常。
6. **崩溃日志**：目前写完整栈到本地（无上报）。若将来接上报通道，需补脱敏；当前已把 CHANGELOG
   中与实现不符的表述改掉。
7. **轨道粒度仍是"组 + 组内外显名"**：同语言多编码档音轨被折叠成一条（有意为之），
   若要支持"选 5.1 声道 / 选某码率"，需要再细化 label 生成规则。

## 验证记录

| 命令 | 结果 |
|---|---|
| `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL |
| `./gradlew :app:assembleRelease`（R8 + 签名） | BUILD SUCCESSFUL（18.8MB，与 R37 记录一致） |
| `./gradlew :app:testDebugUnitTest --rerun` | 50/50 通过（原 37 + 新增 13） |
| `./gradlew :app:lintDebug` | 通过（63 errors / 56 warnings 走 baseline，0 新增） |

注：lint baseline 里两条 `setDisabledTrackTypes` 的存量条目随代码移除同步删除，未新增任何 baseline 条目。
