# R65 · 全仓走查（五批）与 16 项修复（2026-10-13）

> 继 R62/R63 的第三次全仓走查。分五批按架构层走（kernel → playback/session/data/offline →
> UI → render/preview/audio → tests/build），结论 **1 P2 + 15 P3，无 P0/P1**；16 项全部修复，
> 唯一 P2 做了模拟器端到端实证。改动未动 `versionCode`（功能轮约定）。
>
> 与 R62/R63 的区别：那两轮是"抓真问题"（4 P0+16 P1），本轮代码已相当干净——
> 主要价值在 **K-3 的"同族路径漏网"第三例** 与 **两条验证方法教训**（见 §四）。

## 一、走查方法与规模

| 批次 | 范围 | 行数 | 结论 |
|---|---|---|---|
| 1 | `kernel/`（三内核 + 事件桥 + 策略对象） | ~1750 | **1 P2** + 3 P3 |
| 2 | `session/` `playback/` `data/` `offline/` | ~1650 | 无 P0/P1，3 P3 |
| 3 | `MainActivity` + `PlayerControllerView` + `ui/` | ~2650 | 无 P0/P1，4 P3 |
| 4 | `render/` `preview/` `audio/` | ~925 | 零缺陷，2 观察项 |
| 5 | 测试网（15 文件 139 用例）+ 构建/CI/清单 + 高危回校 + R64 挂账核查 | ~2800 | 2 P3 |

- 基准：master @ c6e7823（与 origin 同步）；实跑 `testDebugUnitTest` 139/0 作为起点。
- 高危结论用**五问回校**（别处守卫 / 已知暂缓 / 部署兜底 / 注释与实现一致性 / 触发前提），
  K-3 经复核维持定级。

## 二、K-3（P2）：Media3/Cast 内核「ENDED 停轮询」只停不恢复

### 症状与根因

视频播完 → 点重播或拖进度条 → **视频正常播放，但进度条/时间码冻结、AB 循环失效、
断点停更**（重播段落进度丢失），直到切换源才恢复。

R63 B-12 给 Media3/Cast 两内核加上「ENDED 停轮询」，但**只加了停、没加恢复**：
`startPolling()` 的原调用点只有 prepare / setPlaylist / importTransferState，
没有任何状态迁移路径会重启轮询；而 **ijk 内核对同一问题早有显式处理**
（`play()` ENDED 分支 seekTo(0)+start+startPolling、`seekTo()` ENDED 分支
state=READY+startPolling，R62 修）——**同族路径漏网第三例**（前两例见 R62/R63）。

### 修法（结构性收口，不是补一个调用点）

1. 新增 `kernel/PollingPolicy.kt`（纯函数，R33 方法论）：`shouldRestartAfterEnded(previous, next)`
   —— 仅 ENDED → {BUFFERING, READY, PLAYING, PAUSED} 重启；PREPARING 归 prepare 路径，
   IDLE 无活实例。
2. `Media3ControllerKernel.setState()` / `CastKernel.emitState()` 接入判据（后者新增
   `lastEmittedState` 字段记录 previous）。
3. 新增 `PollingPolicyTest` 6 用例（重播/seek 恢复为承重用例）。

### 模拟器端到端实证（ap_tablet_sw600dp，testsrc 20s）

播完 → 点重播，全链路插桩（kernel→session→host）日志：

```
setState ENDED -> BUFFERING pollingStarted=false
restart polling after ENDED -> BUFFERING        ← 修复触发
tick pos=0 → session progress pos=0 → host progress pos=0
setState BUFFERING -> PLAYING pollingStarted=true
tick pos=481 ... （持续推进至 19498，setState PLAYING -> ENDED）
```

截图实证（重播中段）：时间码 **00:19 → 00:02 → 00:06** 持续推进、按钮恢复「暂停」。
插桩代码验证后全部移除（grep 确认无残留）。

## 三、其余 15 项 P3（逐项一行）

**内核层**：K-1 ijk `setDataSource` 失败早退未释放已建实例 → 早退前 `releasePlayer()`；
K-2 ijk `next/previous/selectIndex` 的事件派发线程与 `setPlaylist` 不一致 → 统一
`mainHandler.post`（post 顺序保证"内核事实先建立"）；K-4 `KernelPlayer.prepare` 是否
自动起播的契约未写明（Media3 自动 / ijk 不自动）→ KDoc 明确"不得自动起播"。

**UI/数据层**：U-2 直播态逐帧步进 `durationMs==0` 使 target 被压成 0 → `seekTo(0)`
把直播画面跳回窗口起点（`handleScroll` 有直播门卫，此处漏防）→ 补门卫 + 新字符串；
U-3 TV 媒体键 ±10s 无 duration 钳制（ijk 超尾 seek 会走 onCompletion 误切下一集，
与双击快进不一致）→ 补 `coerceAtMost`；U-4 搜索无防抖（每击键一次全量 MediaStore
查询 + cursor 遍历 + 排序全在主线程）→ 300ms Handler 防抖 + onDestroy 清理；
U-5 悬浮窗拖动无边界钳制（可被完全拖出屏幕且无法触达）→ 按屏幕尺寸 clamp；
D-1 播放日志主线程同步写文件（低频可接受，但属 R63 F-17 同族）→ 单线程守护 executor；
D-2 `DOWNLOAD_RESULT_NOTIFICATION_ID(1003)` 死常量（R63 F-8 改哈希分段后遗留）→ 删除；
D-3 `OfflineStore.downloads()` 主线程磁盘 I/O（**R63 F-17 挂账销项**）→ 后台线程查询 +
主线程回建对话框 + `isDestroyed` 守卫。

**渲染/测试/文档**：R-1 `releaseGlObjects` 的 `queueEvent` 分支不可达（唯一调用点已先置
`detached`）→ 简化为直接释放 + 注释；R-2 抽帧预览尺寸常量与字面量两处口径 → 提常量；
T-1 `SessionPersistenceTest` 首 tick 注释与生产行为不符（`elapsedRealtime` 基数大，
首 tick 实际会提前落盘一次）→ 纠正注释；T-2 README 测试文件数 14 → 15。

**R64 挂账1（P2，平板右栏溢出）**：`layout-sw600dp` 右栏 262dp 内横放缓存信息 +
三按钮必然溢出（uiautomator 实证按钮文字竖排截断、清空缓存裁出屏幕）→
playerContainer 0.55→0.45 + cacheBar 两行化（cacheInfo 独立一行 + 按钮一行，
给系统字体放大留余量）。**uiautomator 实测 0 越界**，见 §四。

## 四、本轮真正的产出：两条验证方法教训

R63 立的约定是"修复前必答两问"。本轮三次被**观测口径**误导，都发生在"验证"这一步：

1. **测试环境自身的假象会被当成产品缺陷**。K-3 修复后模拟器复验时一度以为修复无效——
   UI 时间码始终不动。根因是**反复 `am start` 叠了多个 MainActivity 实例**：
   播放由实例 N 的会话驱动，而 uiautomator 读到的是更上层的实例 N+1 的界面；
   同一时期 `dumpsys media_session` 首个 `PlaybackState` 也是**旧会话**（按
   `-m1` 取到的是历史条目），叠加出"视频在播但 UI 冻结"的假象。
   → **约定**：交互验证前先回干净状态（`am force-stop` 后单次启动）；
   查会话状态按 `ownerPid`/当前前台实例过滤，不取"第一条"。
2. **构建产物的时间戳可能早于源码**。两道 release 门禁期间有插桩进出，
   Gradle 报 `UP-TO-DATE` 但 APK 仍是旧产物（早于最后一次源码改动 40 分钟）。
   → **约定**：关键门禁（尤其 release / ijk 变体）用 `--rerun-tasks` 或分两次独立调用
   复验，并核对产物体积与时间戳（本轮 4.46MB / 18.85MB 与 R64 记录一致）。
3. **插桩日志要打到链路每一层**（kernel → session → host → View），
   否则"哪一跳断了"只能靠猜——本次正是靠三层日志把范围从"整条链"缩到"最后一跳之外"。

## 五、R64 挂账核查

- **挂账1（平板右栏溢出 P2）**：布局结构确认有效并已修（见 §三）+ 模拟器实测 0 越界。
- **挂账2（onStop 落盘读数异常，候选 P1）**：静态复核 `saveProgressNow → persistCurrent →
  choosePersistPosition` 路径无可见缺陷，无法解释 R64 现象（"onStop 停在起播瞬间"
  且伴生"force-stop 后进程存活 42s"），**维持挂账**。R65 复现方案：`persistCurrent` 入口
  插桩（log livePos/bufferedPos/kernel 实例 identityHashCode + `dumpsys media_session`），
  若实例相同而读数旧 → `MediaController.currentPosition` 语义问题；实例不同 → 旧内核泄漏。
- 附带：本轮 D-3 销掉 R63 F-17（下载列表主线程 I/O）挂账。

## 六、账目

- 修复：**16 项**（1 P2 + 15 P3），另清理 `lint-baseline.xml` 13 条死条目
  （`showDownloadsDialog` 重构后 UnsafeOptInUsageError 失配；已用 git stash 对照实验
  确认由本次改动引入，非存量问题）。
- 测试：139 → **145**（新增 `PollingPolicyTest` 6 用例）；lint **0 errors / 0 warnings**
  （基线 87 → 74 条，全部命中、无死条目）。
- 五道门禁全绿：`assembleDebug` / `testDebugUnitTest`(145/0) / `lintDebug`(0/0) /
  `assembleRelease`(4.46MB) / `assembleRelease -Pkernel=ijk`(18.85MB)。
- 未提交：改动留在工作区（16 改 + 2 新增），由用户 review 后提交。
