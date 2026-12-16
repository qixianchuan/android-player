# R70 · MainActivity 拆解（六·续）：本地媒体库 + 下载面板收口（架构提升第 2 步，2026-12-16）

> 架构评估的第二优先级结构债：`MainActivity` 1168 行 / 77 函数 / 19 个 Host 回调，R45 曾拆到 932 行，
> R64~R67 又回升 236 行。R69 的模拟器冒烟脚本（`tools/emulator-smoke.ps1`）先织好回归网，
> 本轮按 R38/R45 的 `Host` 回调模式抽出两个内聚块。**纯重构：无行为变化、不改版本号。**
>
> 结果：`MainActivity` **1168 → 844 行**（−324，−27.7%；77 → 65 个函数）；新增
> `ui/LocalLibraryController.kt`（214 行 / 18 函数）与 `ui/DownloadController.kt`（219 行 / 6 函数）。

## 一、抽出什么

| 新文件 | 原属 MainActivity 的内容 | 边界 / 状态收口 |
|---|---|---|
| `ui/LocalLibraryController.kt`（214 行） | 本地视频库（刷新 / 排序循环 / 搜索 300ms 防抖 / `VideoAdapter` 挂载）、读取权限（按版本选权限名 R45 + Android 14 部分授权识别 R63 E-12 + `onRequestPermissionsResult` 主体）、播放历史（`HistoryAdapter` / 清空）、缓存条（展示 / 清空）、`lastGrouped` | `sortMode`、`lastGrouped`、`searchDebounce` Handler 全收进控制器；点播组队仍归 Activity（Host 回调 `onLocalVideoSelected(video, group)`）；历史点选经 `onHistorySelected(mediaId)` 转发 `playUrl` |
| `ui/DownloadController.kt`（219 行） | 当前媒体发起下载（R51 失败态重试）、下载管理对话框（R66 后台查询 + 主线程回填 + `isDestroyed` 守卫）、状态相关操作（暂停 / 恢复 / 播放 / 重试 / 删除；R63 E-09 全局指令提示）、`downloadExecutor` / `mainHandler` | 查询线程池与主线程 Handler 全收进控制器，`release()` 由 Activity.onDestroy 调（`shutdown`，不 `shutdownNow`）；当前媒体 id 与"播放已下载条目"经 Host 回传（下载层不反向依赖会话层） |

**不入控制器、仍留在 Activity 的部分**（有意为之）：生命周期与装配（onCreate/onStart/onStop/onDestroy）、
权限申请入口（`ensureNotificationPermission` 与 `onRequestPermissionsResult` 转发壳）、队列模型构造
（`KernelMediaSource` 列表 + 断点）、字幕样式（@UnstableApi 边界，R45g 已记录原因）、滤镜渲染切换、
小窗 / Cast / PiP / 对话框面板（R38/R45 已分别收口）与 TV 按键。

## 二、MainActivity 的接线变化

- 新增两个字段：`localLibrary by lazy { LocalLibraryController(this, binding, positionStore, Host) }`、
  `downloadController by lazy { DownloadController(this, Host) }`（`Host` 匿名对象，模式同 `castController` / `dialogs`）。
- `onCreate`：`setupLocalVideos()` → `localLibrary.setup()`；`btnDownloads` / `btnFavorites` / `applySubtitleStyle()`
  三处通用接线移到 onCreate（原在 setupLocalVideos 末尾）；`loadHistory()` → `localLibrary.loadHistory()`。
- `sessionHost.onSessionMediaChanged` → `localLibrary.loadHistory()`。
- `onDownloadCurrent()` → 一行转发 `downloadController.downloadCurrent()`（其余下载方法整体迁出）。
- `onLocalVideoClick` 改名为 `onLocalVideoSelected(v, group)`（队列来源由控制器传入 `group`，Activity 只构造
  `KernelMediaSource` 列表并调 `playPlaylist`）。
- `onRequestPermissionsResult` 保留 override 壳 → `localLibrary.onRequestPermissionsResult(requestCode)`。
- `onDestroy`：`searchDebounce.removeCallbacks(...)` → `localLibrary.release()`；`downloadExecutor.shutdown()` → `downloadController.release()`。
- 顺带清掉 R45 拆 Adapter 后遗留的两行孤儿 KDoc（"播放历史 Adapter…/列表行…"）与一处乱码注释（"作用全部任务"→"作用于全部任务"）。

## 三、一个必须交代的副作用：lint 基线与 @SuppressLint

- 被搬走的 3 处 media3 `@UnstableApi` 调用（`OfflineStore.downloads`、`PlaybackCache.clearAll`、
  `PlaybackCache.currentSizeBytes`，各 2 条 = 6 条）原先靠 **MainActivity 路径在 lint-baseline 里**过滤；
  代码落到新文件后路径不再匹配 → lint 立刻报 6 个 `UnsafeOptInUsageError`。
  **修法按 R51 约定**：就地 `@SuppressLint("UnsafeOptInUsageError")` 豁免并写明理由（不扩 baseline）——
  `DownloadController.showDownloadsDialog()`、`LocalLibraryController.clearCache()` / `updateCacheInfo()`。
- 那 6 条基线条目随之失效 → 从 `app/lint-baseline.xml` 删除，**基线 74 → 68 条**（lint 报告
  "21 errors + 47 warnings filtered" = 68 全部命中、`LintBaselineFixed` 0 条）。
- 口径校正：清点前基线**实际是 74 条**（`<issue>` 块计数），此前文档沿用的"75 条"多计 1 条；本轮一并改正为 68。

## 四、验证（五道门禁 + 模拟器冒烟，全部本机实跑）

| 门禁 | 命令 | 结果 |
|---|---|---|
| 编译 | `gradlew :app:assembleDebug` | ✅ BUILD SUCCESSFUL（APK 21,557,024 B / 2026-12-16 17:28） |
| 单测 | `gradlew :app:testDebugUnitTest` | ✅ 17 文件 **152 用例 0 失败**（`TEST-*.xml` 实测） |
| lint | `gradlew :app:lintDebug` | ✅ **0 errors / 0 warnings**（baseline 68 全命中，0 unmatched） |
| release | `gradlew :app:assembleRelease` | ✅ 4,460,019 B（media3，与 R67 记录 4.46MB 一致） |
| release·ijk | `gradlew :app:assembleRelease -Pkernel=ijk`（单独调用） | ✅ 18,854,566 B（约 18.85MB，与 R64/R65 记录一致） |
| 模拟器冒烟 | `pwsh tools/emulator-smoke.ps1`（冷启 57s，自起自关 AVD） | ✅ **PASS=10 FAIL=0**，证据 `build/emulator-smoke/20261216-172843/`：S4 `localList 1080x311px`、S6 `pos 57→3245ms`、S7 后台 `3245→6244ms`、S8 `PAUSED→PLAYING`、S9 无 FATAL |

> 冒烟在抽离后跑了两轮（17:23 一次 59s、17:28 最终 APK 一次 57s），均 10/10；前者验证重构本身，
> 后者覆盖补 `@SuppressLint` 后的最终产物。

## 五、账目

| 项 | 数据 |
|---|---|
| 改动 | 2 个新文件（`ui/LocalLibraryController.kt` 214 行、`ui/DownloadController.kt` 219 行）；`MainActivity.kt` 1168 → 844 行；`app/lint-baseline.xml` 74 → 68 条（删 6 条死条目） |
| 源码规模 | 46 文件 / 7770 行 → **48 文件 / 7879 行**（净 +109 行：控制器保留原注释与 Host 样板） |
| 行为 | 无变化（接口/流程/提示文案/线程模型/资源回收点均与原实现逐项对应） |
| 版本 | 不改版本号（仍 v1.3 / versionCode 3） |
| 文档 | 09 数据口径与 §二/§四/§六/§七/§八/迭代记录、04 进度表、learning README、notes README、README、ROADMAP、CHANGELOG 同步 |

## 六、后续（架构提升路线图剩余）

- 第 3 步（可选、顺路做）：三家内核的横切骨架重复（`startPolling/stopPolling` 各一份；`IjkPlayerKernel` 680 行兼 JNI/Surface/队列/重连/轮询）→ 抽 `KernelPollingDriver` 或轻基类；风险高，留待下次改内核时。
- `PlayerDialogs` 648 行（10+ 对话框 + 直接操作 session/effectView）是下一个候选，但收益/风险比低于本轮两块，未排期。
- 真机 Cast 回归 / TV / HLS 明文等 09 §八 手工验证项仍开放。