# R63 · 全仓走查（四批覆盖 41 主源文件 + App 级配置 + CI + 测试网）

> 2026-09-29，接手线在补完 R62 记账后重启走查。基线 `b910211`+记账 commit。
> 分四批：B 内核层 / C 会话·数据·播放 / D 离线·渲染·预览·音频 / E UI·App 配置·CI·测试网，
> 外加 A 批"单位迁移地雷全仓排查"（独立专项，见 §五）。
> 查证手段：javap 反编译 media3 1.11.0 AAR（本轮共反编译 7 个类）、aapt2 dump 产物、
> testDebugUnitTest 的 `TEST-*.xml`、lint 报告与 baseline 逐条比对、git 历史。

## 一、结论与计数

| 批次 | 结论 | P0 | P1 | P2 |
|---|---|---|---|---|
| A 单位迁移专项 | 干净（R62 的 PreloadPolicy 是全仓唯一一处） | 0 | 0 | 0 |
| B 内核层 | media3 构建干净；**ijk 构建契约违约集中区** | 0 | 6 | 7 |
| C 会话/数据/播放 | **有阻断项**，断点链路 | 3 | 4 | 5 |
| D 离线/渲染/预览/音频 | **有阻断项（R62 修出来的）** | 1 | 3 | 13 |
| E UI/配置/CI/测试网 | **有阻断项**，R62 的 P0 与门禁实证为绿 | 0 | 3 | 13 |
| **合计（已跨批去重）** | 七批跑完 → 4/16 全销，P2 销 37（余 C-9 决策结清；另有 E-10 经查证为误报、E-11 改判后只补 `text/x-ssa`） | **4 ✅** | **16 ✅** | **37/38** |

**四道门禁本机实测（全部实跑，非 UP-TO-DATE 空跑）**：

| 门禁 | 结果 |
|---|---|
| `assembleDebug` | ✅ SUCCESSFUL |
| `testDebugUnitTest --rerun-tasks` | ✅ 走查时 11 文件 / **107 用例 / 0 失败**；R63 修复后 **13 文件 / 133 用例 / 0 失败** |
| `lintDebug --rerun-tasks` | ✅ **0 errors / 7 warnings**（R51 的"HEAD 上是红的"已不复现） |
| `assembleRelease` | ✅ `versionName 1.2.0`，APK **4,439,064 B**，**0 个 `libijk*.so`** |
| `assembleRelease -Pkernel=ijk` | ✅ `versionName 1.2.0-ijk`，APK **18,849,991 B**，**9 个 `libijk*.so`**，`minifyReleaseWithR8` 真跑 |

R62 的 P0 修复**实证生效**：`aapt2 dump resources` 能 dump 出 `(sw600dp)` 变体、
`merged_res` 内有 `layout-sw600dp-v13_activity_main.xml.flat`、`git log --diff-filter=R` 确认 100% rename、
ViewBinding 里 `contentScroll` 是 `@Nullable` 且全仓 0 引用（无 `MissingViewException` 风险）。
门禁五也是**真跑**：`configuration.txt` 里 ijk keep 规则只在 ijk 构建出现，
`usage.txt` 在 media3 构建里删掉 83 条 `tv.danmaku.*` + 24 条 `IjkPlayerKernel.*` 条目。

## 二、本轮最重要的产出：R62 的系统性失效模式是「同族路径漏网」

R62 的 32 条修复里，**单条修复本身大多是对的**（见 §六 复核表，修对的占多数），
但反复出现同一个模式：**识别出一个根因，只在它最先被发现的那条代码路径上修掉，同族路径留着。**

| 根因 | R62 修了哪一侧 | 漏了哪一侧 | 本轮编号 |
|---|---|---|---|
| 换内核前必落盘旧项 | `playPlaylist` 入口 | `playUrl` 入口、`exitCast` 出口 | C-1 / C-3 |
| ijk 事件契约 | `itemCount` 计数侧 | `onMediaItemChanged` 事件侧 | C-7 |
| 触控锁拦截一切触摸 | scaleDetector + 双指 pan | `ACTION_UP` 的 `pendingGestureSeek` | E-05 |
| AudioFx 异常防护 | `safeEngine` 自检 | 对话框里 6 处裸 native 调用 | F-3 |
| EGL 释放/接管顺序 | 想改成"接管后再释放" | `runCatching` 包错位置 + 跨线程无序 | F-2 / F-4 |
| CI 可达性 | 补了 SDK 供给环节 | 镜像用了本仓自己都在回避的 `dl.google.com` | E-04 |
| 重连终态可达性 | 让"放弃重连"可达 | 该终态无状态收尾 | B-3 |

**为什么这个模式能连续通过 R62 的四批自审**：每批只看自己那层，
而同族路径往往跨层（会话层的 `playUrl` 与 Activity 层的 `exitCast`），
或者跨文件但同函数（`PlayerDialogs` 的 6 处 EQ 调用）。

**改进建议（比修这 58 条更值钱）**：走查时对每条修复加两个必答问题——
①"同族入口/出口还有哪些？逐个列出来"；②"这个修复在**主场景**下真的生效了吗？
（R62 的 PlatformScheduler 就是在主场景下静默 no-op 的）"

## 三、P0（合入前必修）

### C-1 · `playUrl()` 入口不落盘旧项 → 切源时断点永久丢失
`session/PlaybackSession.kt:67-84`。`playUrl` 第一行就是 `releaseKernel()`，旧内核连同
`progressBuffer[旧项]` 的归属一起消失，**没有一行落盘**。而落盘只发生在
`onMediaItemChanged` 回调里（`:243`），该回调要等新内核 `setMediaItem` 成功才派发——
**连接失败路径下必然不落盘**。
触发：播 A 到 3:00 → 点历史/收藏/下载列表/示例流/自定义 URL 任一入口起播 B → A 的断点没了。
同族入口还有 `exitCast`（C-3）、`onLocalVideoClick`、三个示例按钮。

### C-2 · `onMediaItemChanged` 越界静默 `return` → 进度写到错的 mediaId 上
`session/PlaybackSession.kt:247` + `castToCurrentStream:124-144`。
`castToCurrentStream` **从不更新 `currentPlaylist`**，但 R62 的 A8 让 CastKernel 开始派发
`onMediaItemChanged(远端timeline下标)`。两者 index 空间不同源。
触发：本地队列播放中投屏 → 电视端切到队列外的一项 → `currentPlaylist.getOrNull(3)` = null
→ 直接 return，`currentMediaId` 仍指向旧项但播的是新项 → 回前台 `saveProgressNow()`
**把新项的进度写到旧项的 key 上**。
> B 批补充：这条"index 空间同构"目前是**巧合**——当前 App 构造不出"多条 http 队列"，
> 但一旦做网络剧集连播就会立刻变成 P0 级数据错乱。

### C-3 · `exitCast()` 不落盘 → 投屏整段进度丢弃
`MainActivity.kt:585-591`。R62 的 B3 补了**进入**侧（`castToCurrentStream:129` 落盘），
**出口**侧对称的洞留着。CastKernel 轮询写的是内存里的 `progressBuffer`，
castMode 下 `onStop` 早退、换内核时不落盘 → 投屏看 1 小时 → 结束投屏 → 本地续播回到**投屏开始前**。
> E 批独立发现同一条（E-01），已合并。

### F-1 · PlatformScheduler 发隐式 Intent，service 无 intent-filter → **进程崩溃**
`AndroidManifest.xml:86-88` + `offline/PlayerDownloadService.kt:101`。
**本轮唯一的"修出来的新 P0"，javap 实证链完整**：

1. `PlatformScheduler$PlatformSchedulerService.onStartJob` 字节码 59-73：
   `new Intent(service_action)` → `invokespecial Intent.<init>(String)` →
   `Intent.setPackage(...)` → `Util.startForegroundService`。
   **全程无 `setClass()` / `setComponent()`** → 这是**隐式 Intent**，只能靠 action 匹配解析。
2. `DownloadService$DownloadManagerHelper.updateScheduler()` 字节码：
   `if (scheduler == null) return !waiting;` / `if (!waiting) { cancelScheduler(); return true; }`
   / … / `scheduler.schedule(...)`。
   **Job 只在 `isWaitingForRequirements() == true` 时才被创建。**
3. `PlatformScheduler.buildJobInfo` 偏移 138：`JobInfo$Builder.setPersisted(true)` → **跨重启存活**。
4. 本项目 `PlayerDownloadService` 的 Manifest 声明是**自闭合标签，无 `<intent-filter>`**。
   （`git show 6ae71b4^` 确认 R62 之前没有 `<intent-filter>`，media3 AAR 的 manifest 也不带声明。）

**触发链**：设备无网 → 点下载 → `isWaitingForRequirements()==true` → 建持久化 Job →
网络恢复或开机 → Job 触发 → `startForegroundService(隐式 RESTART)` → PackageManager
解析不到目标 service → 未捕获异常 → **崩进程**。

**连带问题（F-7）**：既然 Job 只在"等需求"时创建，那么**联网正常下载这个主场景走的是
`cancelScheduler()` 分支，R62 前后行为完全相同**——注释里声称的
"未完成任务在服务被系统停掉后能由 Job 重新驱动"**未达成**。
> 即：这条修复要么不生效，要么生效就崩。**F-1 与 F-7 同源**。
> 修法：补 `<intent-filter>`（`ACTION_RESTART` 等 11 个 action，`exported="false"` 可保留），
> 并改注释说清 PlatformScheduler 只覆盖"等网络/等存储"；若真要"被杀后续传"需改用 WorkManager。

## 四、P1（16 条，按功能影响排序）

### 会话/断点链路
- **C-5** `saveProgressNow()` 缺 `pos > 0` 守卫，与另两处落盘（`:94`/`:244`）不一致。
  `PlaybackPositionStore.save` 对 `pos<=0` 是**删除**语义。内核已连上但尚未 seek 到
  startPos 的窗口内（`durationMs>0 && pos==0`）会**误删已有断点**。
- **C-4** `progressBuffer` 只在无人调用的 `release()` 里 clear，长会话内只增不减；
  若按 C-1 建议改成"活体位置优先"，陈旧条目会把早已看完的媒体"复活"。
- **C-6** AB 循环的 `a < b` 不变量**只在 `toggleLoop` 那一刻校验一次**。开启循环后
  再改 A 点可造出 `a > b`，`positionMs >= b` 恒真 → **每 500ms `seekTo(a)` 播放被钉死**。
  建议三点收敛为值对象，任一变更时若非法则自动 `loopEnabled = false`。
- **E-03** 小窗/Cast 存活期间**零落盘点**。落盘点只有三个（`onStop` 早退 / `onDestroy` 仅划任务 /
  换项），且**进小窗那一刻也不落盘** → LMK/OEM 杀进程（不调 `onDestroy`）整段进度蒸发，
  且该条目因 `allHistory()` 过滤 `pos<=0` **直接从历史列表消失**。

### 内核层（全部在 `-Pkernel=ijk` 构建，media3 构建不受影响）
- **B-1** `setPlaylist` 不置 `pendingPlayWhenReady` → **ijk 构建上整组连播永不自动起播**
  （`PlaylistSelectable` KDoc 明写"从 startIndex 起播"，Media3 实现无条件 `play()`，ijk 走标志位）。
- **B-2** ijk 单项 `prepare` 不派发 `onMediaItemChanged` → `currentMediaId` 永不自愈 →
  **断点落盘 / R56 后台恢复 / 下载当前项在 ijk 构建上全失效**。A7 只补了计数侧。
- **B-3** ijk 出错后**不复位状态机、不 stopPolling**：A5 让"预算耗尽放弃"首次可达，
  而该终态永久停在 BUFFERING，**`play()` 门卫只收 READY/PAUSED → 播放键点了没反应**。
  对比 Media3 出错后 `STATE_IDLE` 可重新起播。
- **B-4** `pause()` 门卫只收 `PLAYING`，而 ijk 的 `MEDIA_INFO_BUFFERING_*` 是纯信息事件
  （native 仍在播）→ **合法暂停被静默吞掉，且 UI 图标与实际出声反向**。
- **B-5** `attachPlayerView(新 View)` 不摘旧宿主的 `SurfaceHolder.Callback2`；
  且 `MainActivity:458` 传 `null` 导致 `attachPlayerView(null)` **解绑分支全 App 不可达**（死代码）→
  旧 SurfaceView 的 `surfaceDestroyed` 可能把新 Surface 清空（时序性黑屏）。
- **B-6** `CastKernel.importTransferState` **恒返回 true**，从不按契约在"目标未就绪"时返回 false
  → 接收端未就绪时 fallback 断点重投被跳过，而本地内核已释放。修法：`isCastSessionAvailable` 判定。
- **C-7** ijk `setPlaylist` 不派发 `onMediaItemChanged`（与 B-2 同族，另一入口）
  → ijk 下本地文件夹**首项不进播放历史**、同项重播时 AB 循环不重置。

### 渲染 / 音频（R62 修出来或没修全的）
- **F-2** `EffectRenderView.kt:319-324`：`runCatching` 包在 queued runnable **内部**，
  而会抛 `IllegalStateException` 的 `queueEvent(...)` 调用在**外面**。
  `mGLThread` 在 `onDetachedFromWindow` 被置空 → **R62 新引入的主线程崩溃路径**（旧代码无此调用）。
- **F-3** `PlayerDialogs.kt:385/386/391/399/403/408`：**6 处裸主线程 native 调用**，
  C5 的 `runCatching` 只包住前 2 处；其中 `:391` 在打开面板的第一个循环体内。
  `Equalizer` 全仓无 release，会话释放后仍挂在死 audioSession 上。
- **F-4** `EffectRenderView.kt:315-331`：R62 注释"post 入队早于 queueEvent 执行，顺序天然成立"
  **推理错误**——`mainHandler` 队列与 GL 线程队列是两回事，**跨线程没有 happens-before**，
  实际时序反而更容易让旧 Surface 先死（正是 R62 想消灭的黑帧症状）。

### UI / CI
- **E-02** Cast 会话在后台结束 → `onStop` 已 `detachListener()`，GMS 不补发回调 →
  `castMode` 永久 true + `playerView` GONE + 内核对着死会话，
  且 `enterCast()` 的 `if (castMode) return` 堵死自愈 → **只能杀进程**。
- **E-04** R62 补的 CI SDK 供给**全走 `dl.google.com`**，而本仓自己的基础设施刻意回避它
  （wrapper 走 `mirrors.cloud.tencent.com`、jcenter 走 `maven.aliyun.com`）。
  Gitee Go runner 在国内，不可达则 `set -e` 让**第一道命令就红，主门禁每次必红——比修复前更糟**。
  【待验证 V-01】

## 五、P2（38 条，摘要）

**内核层**：B-7 R62 A2 的"空 timeline 返回 null"守卫**加在了当前不可达的 CastKernel 导出侧**，
真正会被调用的 `Media3ControllerKernel.exportTransferState` 没守卫，且 `all{}` 对空列表 vacuous truth
（修复打偏）；B-8 三内核 `release()` 语义三重不一致（IDLE 派发/同步性/幂等门卫）；
B-9 状态派发不一致（Cast 不发 PREPARING、`onIsPlayingChanged` 绕过 `stateOf`、ijk setter 无去重）；
B-10 ijk `durationMs` 未 `coerceAtLeast(0)`；B-11 ijk `setLooping` 无身份守卫且是 no-op；
B-12 轮询生命周期不一致（media3/cast ENDED 后不停）；B-13 `ERROR_CODE_IO_UNSPECIFIED` 分支不可达。

**数据层**：C-8 `>95%` 判定乘法溢出；C-9 `safeKey` 用 32 位 `hashCode`；C-10
`OfflineFirstDataSource.pendingListeners` 只增不清；C-11 `FavoritesStore.all()` 是带写副作用的读
（一次 `add` 触发 2 次备份写）；C-12 `groupBy{folder}` + `toSortedMap(compareBy{lowercase})` 的
key 与 comparator 等价关系不一致 → `Camera/` 与 `camera/` 时**静默丢一整个分组**。

**离线/渲染/预览/音频**：F-5 fitScale 变更后不重跑 `clampOffset`（旋转/换源后画面拖出视口不自愈）；
F-6 `onSurfaceChanged` 不 `requestRender`；F-7 PlatformScheduler 修法与目标不匹配（见 P0）；
F-8 `notificationId` 用 16-bit hash（~300 任务 50% 碰撞，且 `hash&0xFFFF==1` 撞 timeout id 1004）；
F-9 `isFragmentCached` 每次 `getKeys()` 全量拷贝 → HLS 3000 分片 = O(N²) 且与下载线程争 monitor；
F-10 `OfflineRouting` 是纯字节判定，与 KDoc 描述的 `DownloadIndex` 判定漂移（不致数据损坏，
但契约误导）；F-11 `bind()` 不支持时不清 `pendingUri` → **B 视频进度条显示 A 的帧**；
F-12 `fetch()` 的 `executor.execute` 无守卫（与 `scheduleRelease` 不对称）→ release→bind→fetch 崩；
F-13 `future.get()` 无超时 → 一次网络卡死永久卡死单线程 executor，连带 `scheduleRelease` 永不执行；
F-14 代数校验与 `mainHandler.post` 之间的 TOCTOU；F-15 滤镜态下比例按钮改的是 GONE 的 `PlayerView`；
F-16 `SurfaceTexture`/`Surface` 无释放路径（每 Activity 实例泄漏 2 个 native 对象）；
F-17 `downloads()`/`download()` 在主线程同步读 SQLite。

**UI/配置/测试网**：E-05 `PlayerControllerView:470` ACTION_UP 的 `pendingGestureSeek` seekTo
漏 `!touchLocked`（D9 残余旁路）；E-06 TV banner 不满足官方规格（应 `drawable-xhdpi` 320×180 位图）；
E-07 缓存占用显示永远停在 onCreate 快照（"缓存：0MB"常驻）；E-08 截图菜单项无能力探测，
API 24~28 恒失败；E-09 下载"暂停/恢复"是全局指令但 UI 按单任务呈现；E-10 `PlaybackService:58`
预加载用裸 `DefaultMediaSourceFactory`（R32b 承诺"与播放链同源"未兑现）；E-11 字幕选择丢
`EXTRA_MIME_TYPES`；E-12 API 34 选"仅部分照片"回调 DENIED 不刷新列表；E-13 CI 装 `build-tools;36.0.0`
而 AGP 8.9.1 实际用 35.0.0；E-14 CI 缓存缺 `~/.gradle/wrapper`（每次重下 ~130MB）；E-15
`.github/workflows/build.yml` 恒不执行且缺门禁五与 `~/.m2`；E-16 R62 声称"新增 lint 走
`tools:ignore` 不重生成 baseline"，实测 7 条新警告**未抑制**（门禁仍绿，但噪音常驻且与记账不符）；
E-17 adaptive-icon 未做（记账写"原 launcher 不动"却声称全部落码）。

**A 批专项结论（干净）**：全仓扫描 `Us`/`µs`/`MICROS` 后缀标识符与全部 media3 时间 API 调用点，
**除 `PreloadPolicy` 外无第二处单位地雷**——项目自有抽象 `KernelPlayer` 全链统一 `Ms` 后缀，
`SeekFrameFetcher:179` 的 `positionMs * 1000` 是 `MediaMetadataRetriever`（框架 API，确实是 µs）、
`LibraryRepository:77` 的 `cursor.getLong(durCol)` 取 `COLUMN_DURATION`（确实是 ms），均正确。
javap 复核 `DefaultPreloadManager$PreloadStatus` 确认字段为 `startPositionMs` / `durationMs`，
**单参重载 `specifiedRangeCached(long)` 存在**——这正是"签名未变、语义静默变更"的地形条件，
R62 那处判断与修法都正确。
> 附带一条同类的隐患（未列入 P2 计数）：`PlayerControllerView:385` `seekBar.progress = positionMs.toInt()`
> 与 R45 修过的缓冲条溢出同类，>596.5 小时媒体会 Int 溢出。实际不可达，一行 `coerceAtMost(Int.MAX_VALUE)`。

## 六、R62 修复逐项复核结论

| R62 条目 | 判定 | 依据 |
|---|---|---|
| **P0 D-1** `values-sw600dp/` → `layout-sw600dp/` | ✅ 修对了 | aapt2 dump 出该变体 + git 100% rename + ViewBinding 无风险 |
| A1 attachPlayerView 回挂 | ✅ 修对了 | javap `PlayerView.setPlayer` offset 41-49 确为同实例早退；先 null 再回挂确实绕开 |
| A2 转移投屏补 startPolling | ⚠️ 部分 | 补了；**但空 timeline 守卫打在了不可达的一侧**（B-7） |
| A3 SurfaceView `isValid` | ⚠️ 不彻底 | 判据改对了；**换 View 时不摘旧宿主**（B-5） |
| A4 ENDED 后 play/seekTo | ✅ 修对了 | 先 `seekTo(0)` 再 `start()` 避开了 ijk 完成态陷阱；catch 里不打日志（小瑕） |
| A5 reconnectBudget/effectiveAttempt | ⚠️ 引入可达终态无收尾 | 逻辑正确（B 批确认 grace 语义被测试钉住），但放弃分支不复位状态机（B-3） |
| A6 `select` 加 expectedType | ✅ 修对了，无回归 | 类型不符分支返回 current（no-op）；调用方仍幂等重投 |
| A7 ijk 单项 prepare 入队 | ⚠️ 不彻底 | 计数侧对了；**事件侧 `onMediaItemChanged` 仍缺**（B-2 / C-7） |
| A8 CastKernel 派发 transition | ⚠️ 派发对、消费方有洞 | index 空间与 `currentPlaylist` 不同源，越界被静默吞（C-2） |
| B3 转移投屏前落盘 | ✅ 该路径对 | 但对称的 `exitCast` 漏网（C-3） |
| B5 `resumeIfNeeded` 连播回读 | ⚠️ 半覆盖 | 连播分支对；单项/越界分支有洞（C-2） |
| B6 `playPlaylist` 入口落盘+AB 重置 | ⚠️ 半覆盖 | 该路径对；`playUrl` 漏网（C-1） |
| C3 clampOffset 按 fitScale | ✅ 数学正确 | `(fitScale*zoom-1).coerceAtLeast(0)` 对 FIT 语义完全对；缺 fitScale 变更后重算（F-5） |
| C4 EGL 接管后释放 | ❌ **不彻底且引入新问题** | 跨线程无 happens-before（F-4）+ runCatching 包错位置（F-2） |
| C5 AudioFx 异常分型 | ⚠️ 不彻底 | 异常分型顺序正确、不会无限重建；但对话框 6 处裸调用（F-3） |
| C6 CrashRedactor Windows 段 | ✅ 修对了 | 逐例验证（含前导 `\`、行尾、大小写+混分隔符）；收窄方向正确，只可能欠脱敏 |
| C7 per-task 通知 id | ✅ 修对了 | javap 确认 `STATE_REMOVING` 确实下发（取消路径可达）；有碰撞/撞 1004 边界（F-8） |
| C8 PlatformScheduler | ❌ **修法与目标不匹配 + 带必崩路径** | 见 P0 F-1 / F-7 |
| D9 触控锁屏蔽缩放/平移 | ⚠️ 不彻底（1 处） | 逐函数核过，唯一漏网是 ACTION_UP（E-05） |
| D10 onDestroy 补落盘 | ⚠️ 不彻底 | 划任务覆盖了；小窗/Cast 存活期零落盘点（E-03） |
| 图标三拆分 · ic_stat_download | ✅ 修对了 | alpha 通道用法正确（满画布 `#1E1E1E` 不透明才是旧错法） |
| 图标三拆分 · tv_banner | ⚠️ 不彻底 | 比例对了，缺密度梯度位图（E-06） |
| 图标三拆分 · launcher | ⚠️ 记账不符 | adaptive-icon 未做却声称全部落码（E-17） |
| E11 CI SDK 供给 | ⚠️ 语法对、可达性存疑 | shell 片段语法无问题；包名 `platforms;android-36` 对；全依赖 `dl.google.com`（E-04）+ build-tools 版本错（E-13） |
| E12 门禁五 `-Pkernel=ijk` | ✅ 修对了 | 真实生效非空跑（4.44MB vs 18.85MB、versionName 后缀、keep 规则条件注入） |
| proguard-ijk.pro 随开关注入 | ✅ 修对了 | ijkplayer-java 0.8.8 全部 59 个 class 都在 `tv/danmaku/ijk/media/player/**` 一个包下，keep 全覆盖 |
| 备份排除规则 | ✅ 修对了 | javap 实证库名 `exoplayer_internal.db` 落 `databases/`；`fullBackupContent`(23+)+`dataExtractionRules`(31+) 并存配对正确 |
| lint disable GradleDependency | ✅ 修对了 | 报告里 0 条 GradleDependency；6 条基线已删；`abortOnError` 保留 |
| E13 OfflineRoutingTest | ⚠️ 只补一半 | 判据覆盖良好（含惰性守卫与调用次数断言）；`OfflineStore.isFragmentCached` 仍无用例 |
| 备份凭据核实 | ✅ 修对了 | `git ls-files` / `git log --all --` 双重实证从未入库 |

## 七、测试网承重性评估（走查时 11 文件 / 107 用例 → R63 修复后 **13 文件 / 133 用例**）

> 本节评级是**走查当时**（批次 A~E，HEAD = 记账 commit）的评估，数字未因后续修复而变；
> 括号里补了 R63 各批新增的用例，便于对照。

| 文件 | 走查时 | R63 后 | 评级 | 理由 |
|---|---|---|---|---|
| `TrackSelectionMapperTest` | 16 | 16 | **承重** | 全仓最强。断言值全是字面量，`expectedType` 拒绝有用例 |
| `CrashRedactorTest` | 15 | 15 | **承重** | 精确期望串；R62 新增的混合分隔符用例真能抓住 `[^\]+` 回归 |
| `PlaybackPositionStoreTest` | 24 | 24 | **承重**（一处脆点） | >95%/=95%/94% 精确回读全覆盖；`@Config(sdk=[34,36])` 实测 24 个。<br>**脆点**：`Thread.sleep(5)` 造时间差，Windows `currentTimeMillis()` 粒度 15.6ms 可能不前进 → 偶发失败 |
| `PreloadPolicyTest` | 4 | 4 | **承重** | 直接断字段 `durationMs == 5_000L` → µs→ms 回归必红 |
| `ReconnectPolicyTest` | 10 | 10 | **承重** | 全部改字面量；`effectiveAttempt` 的 grace 语义被钉住 |
| `OfflineRoutingTest` | 8 | 8 | **承重（仅判据层）** | 含"惰性守卫"与调用次数断言，比同类强；**但只覆盖抽出的纯函数** |
| `LibraryRepositoryTest` | 7 | 7 | **承重** | 用"大小写敏感/无关两种实现结果不同"的反事实数据，有效 |
| `Media3EventBridgeTest` | 6 | **9** | **承重** | `BehindLiveWindowException` 先于 `IOException` 的判定顺序有专门守卫（R25 真 bug）。<br>R63 B-13 新增 3 条：IO_UNSPECIFIED 带 cause → NETWORK（正向）/ 不带 → UNKNOWN（承重的反向）/ `UNSUPPORTED` 在 media3 侧不可达 |
| `FavoritesStoreTest` | 5 | 5 | **承重** | Robolectric 真 SharedPreferences；`seed()` 用 `commit()` 避免异步写竞态 |
| `StreamTypesTest` | 9 | 9 | **承重** | 含 charset 参数剥离、R57 的 null-MIME 回归 |
| `HistoryMetaCodecTest` | 3 | 3 | 半承重 | 往返+畸形够用；`encode("id","",ts)` 与 `decode("id\|title\|")` 未单测 |
| `session/SessionPersistenceTest` | — | **13** | **承重** | R63 新建。核心是"读不到有效位置**不得**触碰 store"（`save` 对 pos≤0 是删除语义）；**首跑就抓到本轮自己实现的 `isSourceChange` 漏洞** |
| `session/AbLoopTest` | — | **10** | **承重** | R63 新建。零长/反向区间不触发 seek 是两条承重用例（播放被钉死正是这两条造成的） |

**R62 整改的 3 条"不承重"断言复核：全部真整改，无残留自比/同源比/常量自比较。**

**"纯函数被测 ≠ 接线被测"——四处在测判据、接线无人测**（走查时的结论）：

| 判据 | 接线位置 | 风险 | R63 处置 |
|---|---|---|---|
| `ReconnectPolicy.effectiveAttempt` ✅ | `IjkPlayerKernel.kt:183/190` `reconnectBudget` 是否真跨 prepared 累加 | 接线回归仍全绿 | 未修（接线语义已在源码注释里写明） |
| `TrackSelectionMapper.select(expectedType=)` ✅ | `Media3ControllerKernel.kt:283` 是否真传了 `track.type` | 同上 | 未修 |
| 离线路由判据 ✅ | `OfflineStore.isFragmentCached`（R58 核心精确匹配） | R58 核心仍无网 | R63 F-9 改了实现（`getKeys()` → `isCached`），**仍无用例** |
| 预加载/播放链同源 ❌ | `PlaybackService.kt:58` 裸工厂（E-10） | 永远不会被发现 | 未修（E-10 留在 P2） |

> 这张表本身就是 R63 §二 失效模式的一个变体：**判据有网、接线无网**——
> 测试层与实现层之间的那个接缝，谁都不负责。

**lint baseline 87 条 ↔ lint 报"40 errors + 47 warnings filtered" = 87，无失配项**
（用 `-Pandroid.experimental.lint.baselines.continue=true` 与 `-Plint.baselines.continue=true` 各跑一次
`--rerun-tasks`，两次都 SUCCESSFUL、报告无"基线条目不再匹配"诊断）。
`PlayerControllerView.kt:138` 的两条 UseKtx 不是死条目——那行有**两处** `visibility` 读写，lint 报两次。
R63 六批修复期间该数字**始终保持 87 / 7 warnings**（中途 F-15 首版引入过 1 条 UseKtx，已修）。

**无顺序依赖 / 无共享状态**：两个 Robolectric 类各用各的 prefs 文件，Robolectric 按测试方法重建 Application。

## 八、待验证（收尾复核后：4 项已答、9 项仍待外部条件）

> **收尾复核（2026-09-29）逐项推进**。判据：**能在本机做的绝不推给真机**。
> 4 项靠 javap / 本机 SDK 实测答完，其中 **2 项推翻了此前的判断**。

### 8.1 已答（4 项，均有字节码或实测证据）

| # | 结论 | 证据 |
|---|---|---|
| **V-11** | ⚠️ **C-10 原修法被证伪并推翻**，且它引入的是**静默** bug | `javap -p -c BaseDataSource`：`addTransferListener` 带 `listeners.contains()` **去重**；字段 `listeners` 的引用点只有 6 处（构造 / add / `transferInitializing` / `transferStarted` / `bytesTransferred` / `transferEnded`），**`close()` 里一次都没有** → listener 是**实例级**订阅。原修法"挂载后 clear"会让 **seek / retry 重开后 `onBytesTransferred` 静默失效**（不崩、不报错、不掉日志，最难查的一类）。已改为实例级注册表 + 每次 open 全量重挂，抽 `TransferListenerRegistry` + 4 用例（做过变异测试验证：注入原 bug → 对应用例转红） |
| **V-12** | ✅ **F-1 修法三层证据齐全**，不再是待验证项 | ①`javap DownloadService` 常量池取出 9 个 `androidx.media3.exoplayer.downloadService.action.*`，与 manifest 的 9 个 `<action>` **逐字一致**；②`javap PlatformScheduler$PlatformSchedulerService.onStartJob`：`new Intent(String)` → `setPackage()` → `Util.startForegroundService`，确认是**带 package 的隐式 Intent**（`setPackage` 限定本应用包范围，故 `exported=false` 成立）；③manifest 已给 `PlayerDownloadService` 声明同名 service + 这 9 个 action 的 `<intent-filter>` |
| **V-02** | ✅ 本机 `build-tools;35.0.0` **已存在**，AGP 自动下载分支在本机不可达；顺带**抓到 E-13 的第四处漏网** | 本机 SDK 实测装有 `34.0.0 / 35.0.0 / 36.0.0`；grep 发现 **`.devcontainer/setup-android-sdk.sh` 仍写 `build-tools;36.0.0`**，而 R63 修 E-13 时只改了 3 份 CI 配置 —— **「同族路径漏网」第四次复发**，已修并补就位校验 |
| **V-10** | 📌 部分可答：分组逻辑已单测；MediaStore 索引行为仍需设备 | C-12 已加测试（大小写不同的目录归一组、显示用首个原始拼写）；"主流设备 MediaStore 是否真分别索引 `Camera/` 与 `camera/`"无法离线构造，保留在待验证 |

**V-11 顺带答了原先的问法**：全 Media3 里**唯一**跨对象调用 `DataSource.getUri()` 的地方是
`CacheDataSource.openNextSource`，字节码先判 `isReadingFromUpstream()`、在 `upstreamDataSource.open()`
**之后**才取 → 本类 open 前 `getUri()` 返回 null 是安全的，**不构成缺陷**。

### 8.2 仍待外部条件（9 项，需真机 / Gitee 页面 / Linux CI）

| # | 事项 | 卡在哪 / 已做了什么降低风险 |
|---|---|---|
| V-01 | Gitee Go runner 能否访问 `dl.google.com` | 只有 runner 上能测。E-04 已把 CI 改成「尽力装 → 显式就位校验 → 失败写明三条排查路径」，即使不通也能诊断而非红得莫名其妙 |
| V-02' | CI 上 AGP 是否自动下载 `build-tools;35.0.0` | CI 日志看有无 `Installing build-tools 35.0.0` |
| V-03 | ijk 产物真机能否正常起播 | 无真机；已验到字节码 / so 层面 |
| V-04 | `sw600dp` 两栏布局真机观感 | 无平板 / 折叠屏。关注 `contentScroll` 内 RecyclerView 固定高度与 ScrollView 嵌套滚动 |
| V-05 | TV banner 在 Leanback launcher 的实际渲染（E-06 改 VectorDrawable 后是否发虚） | 无 Android TV 设备 |
| V-06 | Cast 会话后台结束是否真不补发回调 | 需 GMS 真机：投屏中按 Home → 电视端结束会话 → 回 App |
| V-07 | `SurfaceView.surfaceDestroyed` 同步还是延帧派发（决定 ijk 黑屏是否真存在） | 需真机 ijk 构建：开小窗→返回主界面循环 20 次，加临时日志看 `attachSurface` 顺序 |
| V-08 | BUFFERING 窗口在真机上多大（决定偶发还是高频） | 需弱网下 ijk 构建跑，抓 `KernelState` 序列 |
| V-09 | Cast index 越界路径是否真实可达 | 需 GMS + 真 Chromecast。代码侧断言已加，成本极低 |
| V-13 | Robolectric 在 CI（Linux + `~/.m2`）上 `android-all` 下载可达性 | CI 冷缓存跑一次 |

### 8.3 收尾复核的两个方法论收获

**① 「凭印象写框架语义」已连续犯 3 次，且每次都伤到修复本身。**

| 编号 | 凭印象写的断言 | 实际（javap / 编译期一条命令） |
|---|---|---|
| E-11 | `OpenDocument.launch` 入参是单个 type 字符串，多类型会拼成逗号串 | `ActivityResultContract<String[], Uri>`，入参**就是**数组；`setType("*/*")` 无条件 |
| C-10 | listener 是「本次 open 期间」的订阅（open 级） | **实例级**；`close()` 不清 listener |
| C-10 测试 | `TransferListener` 4 个方法的签名 | 全带 `(DataSpec, boolean)` 两个额外参数，编译直接失败 |

三次成本都极低（一两条 javap 或一次编译）。
**结论升级为工程约定：不查字节码，就不要对框架契约下判断，更不要写进报告让别人照着改。**

**② 「同族路径漏网」复发到第 4 次，而且这次是我自己修 E-13 时犯的。**
§二 把这个失效模式立为核心产出，结果 V-02 复核时，**同一批配置的第 4 份拷贝
（`.devcontainer/`）就是漏的**。教训：**修了 N 处就要 grep 全仓同族项，而不是只改自己看到的那几处。**

## 九、建议修复批次

> 每批合入前跑五道门禁（含门禁五 `-Pkernel=ijk`）。

- **第一批 · 止崩溃（4 条，改动量 <20 行）**
  F-1 补 `<intent-filter>`（P0）· F-2 `queueEvent` 包 runCatching（P1）· F-3 EQ 6 处统一包装（P1）·
  B-4 `pause()` 门卫改黑名单（P1）。
- **第二批 · 止数据丢失（4 条，共享同一根因）**
  C-1 `playUrl` 入口落盘 · C-3 `exitCast` 落盘 · C-5 `saveProgressNow` 加 `pos>0` 守卫 · E-03 进小窗前落盘/节流落盘。
  **建议抽 `SessionPersistence` 纯对象 + `PlaybackSession.onKernelSwap()` 钩子**，
  让"换内核前必落盘"成为会话层不可绕过的契约，而不是散落在四个调用点的纪律——
  这正是 R62 漏网的机制。
- **第三批 · ijk 构建契约对齐（6 条）**
  B-1 补 `pendingPlayWhenReady` · B-2/C-7 派发 `onMediaItemChanged` · B-3 终态复位 IDLE ·
  B-5 `detachSurfaceHost()` + `exitFloat` 传真 kernel · B-6 `isCastSessionAvailable` · B-7 守卫移位。
- **第四批 · 渲染顺序与离线（C 批/D 批 P1 尾巴）**
  F-4 合并进同一有序上下文 · E-02 Cast 状态对账 · E-04 CI 换国内镜像 · F-13 `get` 加超时 · F-11/F-12 守卫补齐。
- **P2 长尾**：按 §五分组随批带走。
- **可测性重构（R33 方法论，与修复同批做）**：
  `PlayerCommandGate.acceptsPause(state)`（7 态穷举，钉死 B-4）· `AbLoop.shouldTrigger`（6 用例，钉死 C-6）·
  `SurfaceHostBookkeeping.detachFor(old,new)`（3×3，钉死 B-5）· `TransferEligibility.isTransferable`（钉死 B-6/B-7）·
  `computeFitScale`+限幅公式（表驱动，钉死 C3/F-5）· `SessionPersistence`（8 用例，钉死第二批全部）。
  全部落在既有"纯 JUnit 无 Android 依赖"轨道上，不引新基建，预计 +25~30 用例。

## 十、修复进度

> 门禁口径：`assembleDebug` + `testDebugUnitTest` + `lintDebug` + `assembleRelease` + `assembleRelease -Pkernel=ijk`（五道，全绿方可提交）。

### 第一批 · 止崩溃（已落码，2026-09-29）

| 编号 | 改动 | 文件 |
|---|---|---|
| **F-1**（P0） | 补 `<intent-filter>`（9 个 action，**取值由 `javap -c DownloadService` 常量池逐条抄出**，未凭记忆——实际是 9 个，R63 初稿凭印象估的 11 个含 `PAUSE_ALL_DOWNLOADS` 等不存在的 action，已纠正）。`exported="false"` 保留：JobService 与本服务同 UID，隐式 Intent 仍可解析 | `AndroidManifest.xml` |
| **F-7**（P2） | 纠正 `getScheduler()` 的注释：原文把收益写成"服务被杀后能由 Job 重新驱动"，与 §三 的 `updateScheduler` 字节码实证矛盾。改为写清 PlatformScheduler **只覆盖"等网络/等存储"**，主场景 no-op；若要"被杀后续传"需改用 WorkManager | `offline/PlayerDownloadService.kt` |
| **F-2**（P1） | `queueEvent(...)` 调用本身纳入 `runCatching`（R62 只包了内部 lambda），并加 `detached` 标志 + `onDetachedFromWindow` 覆写；detach 后释放任务改在主线程直接执行（此时已无活着的 GL 消费者，语义一致） | `render/EffectRenderView.kt` |
| **F-4**（P1） | **重排顺序**：接管与释放收进**同一个 `mainHandler.post`**，先用程序顺序在主线程同步完成接管，再把释放投递到 GL 线程——修掉 R62"post 入队早于 queueEvent 执行，顺序天然成立"的错误推理（跨线程无 happens-before） | `render/EffectRenderView.kt` |
| **F-3**（P1） | 新增 `AudioFx.safeCall<T>()` 作为**所有** Equalizer native 调用的唯一入口（失败丢死引擎 + 用新引擎重试一次，getter/setter 幂等故重试安全）；`PlayerDialogs` 6 处裸调用全部收口，频段快照先批量取、取不到即整体放弃 | `audio/AudioFx.kt`、`ui/PlayerDialogs.kt` |
| **B-4**（P1） | `pause()` 门卫从"只收 PLAYING"改为"native 可能正在跑的 {PLAYING, BUFFERING}"。用白名单而非黑名单，把"native 运行态集合"这条不变量显式写出来，新增状态时会被迫表态 | `kernel/IjkPlayerKernel.kt` |

**门禁记录（本机，五道全绿）**：`assembleDebug` · `testDebugUnitTest`（11 文件 107 用例 0 失败）
· `lintDebug`（**0 errors / 7 warnings，40 errors + 47 warnings filtered = 87 条 baseline 仍精确匹配、无失配**）
· `assembleRelease` · `assembleRelease -Pkernel=ijk`。
合并后 manifest 实证含 9 个 `downloadService.action.*`（含 `RESTART`）。

**本批未做**（留后续批次，避免一个 commit 混两件事）：
- `Equalizer.release()` 的调用时机（F-3 的延伸；当前 `AudioFx` 仍无 release 调用点，引擎在会话释放后继续挂在死 audioSession 上）
- F-5/F-6/F-16（`EffectRenderView` 相邻的 fitScale 重算、不 requestRender、native 对象未释放）
- 门禁五的 ijk 产物仍只在字节码层面验证过（V-03 真机项未销）

### 第二批 · 止数据丢失（已落码，2026-09-29）

**核心是结构性改动，不是逐点打补丁**：把"换内核前必落盘"从散落在各调用点的**纪律**
收进 [PlaybackSession.releaseKernel] 本身。`playUrl` / `playPlaylist` /
`castToCurrentStream` / `release` 四条路径全部经过它 —— 于是"某个方向忘了落盘"
不再是可能的。**这正是 §二 那个失效模式的机制性对策**。

新增 `session/SessionPersistence`（纯逻辑、零 Android 依赖，可直接单测，照 R33 方法论）：
`choosePersistPosition`（活体位置 > 内存缓冲 > **都不行则不写**）·
`shouldPeriodicPersist`（周期落盘节流）· `isSourceChange`（AB 重置决策）。

| 编号 | 改动 | 文件 |
|---|---|---|
| **C-1**（P0） | `playUrl` 入口旧项落盘。**由 `releaseKernel` 统一兜住，本函数零改动** —— 这正是结构化收口相对逐点修补的收益 | `session/PlaybackSession.kt` |
| **C-3**（P0） | `exitCast` 落盘。**同样零改动**：`MainActivity.exitCast` 调的就是 `session.releaseKernel()` | 同上 |
| **C-5**（P1） | `saveProgressNow()` 改走 `persistCurrent()`，补上"pos ≤ 0 不写"这道闸（`PlaybackPositionStore.save` 对 pos≤0 是**删除**语义，旧实现在内核已连上但尚未 seek 到 startPos 的窗口内会误删用户断点） | 同上 |
| **C-4**（P1） | `progressBuffer` 语义收紧为「待落盘队列」——落盘成功后 `remove`，避免陈旧条目把看完的媒体"复活"；`release()` 不再是死代码（`MainActivity.onDestroy` 现经 `releaseKernel` 落盘） | 同上 |
| **C-2**（P0） | 两侧都修：**防御侧** `onMediaItemChanged` 越界不再静默 `return`，改为清掉映射（没有 uri 就无法为新项落盘——宁可不给断点，也不能错写到别的 id 上）；**根因侧** `castToCurrentStream` 转移成功后用 `exported.mediaItems` 重建 `currentPlaylist`，让两侧 index 空间同源 | 同上 |
| **E-03**（P1） | 周期落盘：`onProgressChanged` 里按 `shouldPeriodicPersist`（10s 间隔 + 位置未变不写）顺手落盘。修掉"小窗/Cast 存活期间零落盘点，LMK/OEM 杀进程不调 onDestroy → 整段蒸发且从历史列表消失" | 同上 |
| — | 新增 `SessionPersistenceTest` **13 用例** | `app/src/test/.../session/` |

**测试当场抓到本轮自己实现的一个漏洞**：`isSourceChange("a", null)` 首版返回 `true`
（"没有新源"被当成换源，会误重置 AB 点）。用例断言"两侧都非空且不同才算换源"，
红了一次才把实现改对 —— 修正后的语义也更合理：没有新源时 A/B 点仍绑定当前那一项的时间轴。

**门禁记录（本机，五道全绿）**：`assembleDebug` · `testDebugUnitTest`
（**12 文件 120 用例 0 失败**，新增 13）· `lintDebug`（**0 errors / 7 warnings，
40+47=87 条 baseline 仍精确匹配**）· `assembleRelease` · `assembleRelease -Pkernel=ijk`。

**本批未做**（留后续批次）：
- C-6 AB 循环 `a >= b` 钉死播放（需要把三点收敛为值对象，与 `onMediaItemChanged` 的跨项重置同源处理）
- E-02 Cast 会话在后台结束导致 `castMode` 永久 true（需 `onStart` 里做状态对账）
- §四 里剩余的 ijk 契约条目（B-1/B-2/B-3/B-5/B-6/C-7/B-7）

### 第三批 · ijk 构建契约对齐（已落码，2026-09-29）

> 本批全部在 `-Pkernel=ijk` 构建下生效（media3 构建不受影响），但 B-6/B-7 两侧都有。

| 编号 | 改动 | 文件 |
|---|---|---|
| **B-1**（P1） | `setPlaylist` 补 `pendingPlayWhenReady = true`（置位必须早于 `doPrepare`，`onPrepared` 读的就是它）。ijk 构建上原本点选本地视频**永远停在首帧**、播放键显示"播放"，必须手动点一次才起播 | `kernel/IjkPlayerKernel.kt` |
| **B-2**（P1） | `doPrepare` 在**塌成单项队列的分支**里派发 `onMediaItemChanged`。R62 A7 只补了计数侧（`itemCount=1`），事件侧仍缺 → `currentMediaId` 恒为 null → 断点落盘 / R56 后台恢复 / 下载当前项 / 进度缓冲在 ijk 下全失效 | 同上 |
| **C-7**（P1） | `setPlaylist` 入口也派发（`next`/`previous`/`selectIndex`/连播 四处都有，唯独入口没有 → 首项不进播放历史、同项重播 AB 不重置） | 同上 |
| **B-3**（P1） | 出错放弃重连时 `stopPolling()` + `state = IDLE`；`scheduleReconnect` 也 `stopPolling()`。R62 A5 让"放弃重连"首次可达，而该终态原先永久停在 BUFFERING 且**播放键点了没反应** | 同上 |
| **B-5**（P1） | 两侧都修：①`attachPlayerView` 抽出 `detachSurfaceHost()`，换 View 前先摘旧宿主的 callback/listener（原先直接覆盖字段，`removeCallback` 只作用在新对象上）；②`MainActivity.exitFloat` 传真 kernel —— 原先传 `null` 导致"null = 解绑"这条契约**全项目从未被执行过**（解绑分支是死代码） | `kernel/IjkPlayerKernel.kt` + `MainActivity.kt` |
| **B-6**（P1） | `CastKernel.importTransferState` 改用 `castPlayer.isCastSessionAvailable` + `mediaItems.isEmpty()` 返回**真实成败**。原实现恒返回 true → 接收端未就绪时 fallback 断点重投被跳过，而本地内核已释放 → 手机端不播、接收端不播、无错误提示 | `kernel/CastKernel.kt` |
| **B-7**（P2） | 空 timeline 守卫**移位**到 `Media3ControllerKernel.exportTransferState`（真正被调用的那一侧）。R62 把守卫加在了 `CastKernel` 导出侧，而 `session.kernel is CastKernel` 蕴含 `castMode==true`、`enterCast` 又以 `if (castMode) return` 开头 → **那处守卫是死代码** | `kernel/Media3ControllerKernel.kt` |

**B-2 的派发点选在"塌成单项"分支是有意的**：这样"是否切项"只有一个判据，且天然不重复派发 ——
`setPlaylist`/`next`/`previous`/`selectIndex`/连播 都已让 `playlist.getOrNull(playlistIndex) == source`
成立 → 不进该分支，各自派发；`scheduleReconnect` 走 `keepLiveFlag=true` 的重连，同项 → 也不进。

**门禁记录（本机，五道全绿）**：`assembleDebug` · `testDebugUnitTest`（12 文件 120 用例 0 失败）
· `lintDebug`（0 errors / 7 warnings，87 条 baseline 精确匹配）· `assembleRelease`
（**4,439,336 B**）· `assembleRelease -Pkernel=ijk`（**18,850,259 B**）。

> **门禁操作教训**：`-Pkernel=ijk` 是**全局 Gradle 属性**，
> `gradlew assembleRelease assembleRelease -Pkernel=ijk` 会把两个变体**都跑成 ijk**，
> 日志照样 BUILD SUCCESSFUL —— 看起来跑了两道其实只有一道。
> 两个变体必须**分开两次调用**才算验证（本批已分开复跑）。
> 建议把这条写进 09 §四 的命令模板。

**本批未做**：C-6（AB 循环 `a >= b` 钉死播放）、E-02（Cast 会话后台结束 → `castMode` 永久 true）、
E-04（CI 走 `dl.google.com` 很可能自身就是红的）、以及 §五 的 38 条 P2。

### 第四批 · Cast 自愈 + AB 不变量 + CI 供给（已落码，2026-09-29）

| 编号 | 改动 | 文件 |
|---|---|---|
| **C-6**（P1） | AB 循环不变量收进状态**唯一写入口**：抽 `session/AbLoop` 纯函数，`loopPointA`/`loopPointB` 的 setter 走 `shouldRemainEnabled` 重新合法化，`onProgressChanged` 的判定走 `shouldTriggerSeek`（内含 `a < b` 兜底）。此前 `a < b` **只在 `toggleLoop()` 那一刻校验一次**，"开启后改 A/B 点"造出的非法区间无人管 → `positionMs >= b` 恒真 → 每 500ms `seekTo(a)` **播放被永久钉死** | `session/AbLoop.kt` + `session/PlaybackSession.kt` |
| **E-02**（P1） | Cast 会话状态**主动对账**：`CastSessionController.hasActiveSession()`（查 `currentCastSession`），`onStart` 在 `attachListener()` 之后立刻对账 —— `castMode` 为 true 但无会话则 `exitCast()`；同时 `enterCast()` 的裸 `if (castMode) return` 改为卡死态先自愈。官方 `SessionManager` **不为已结束的会话补发回调**，而 `onStop` 已 detachListener，所以"投屏中按 Home → 电视端结束会话 → 回 App"此前是**黑屏且只能杀进程** | `ui/CastSessionController.kt` + `MainActivity.kt` |
| **E-04**（P1） | CI SDK 供给改为**尽力而为 + 显式就位校验**：原写法 `set -e` + 一条直连 `dl.google.com` 的 `curl`，Gitee Go runner 在国内不可达时**第一道命令就红**、主门禁每次必红、且失败信息毫无指向性。现改为：尽力装（失败只 WARN）→ 显式检查 `platforms/android-36` 与 `build-tools/35.0.0` 是否就位 → 不就位才失败，且**失败信息直接写明三条排查路径**。SDK 源可用 `ANDROID_SDK_REPO_BASE` 覆盖 | `.workflow/MasterPipeline.yml`、`BranchPipeline.yml` |
| **E-13**（P2） | 组件版本纠正：CI 装 `build-tools;36.0.0` 而 **AGP 8.9.1 实际用 35.0.0**（本机 lint model 的 `bootClassPath` 实测含 `build-tools\35.0.0\core-lambda-stubs.jar`），36.0.0 用不上、35.0.0 靠 AGP 自动下载 | 同上 |
| **E-14**（P2） | 缓存 paths 补 `~/.gradle/wrapper`（8.11.1 发行包约 130MB，缺则每次 CI 全量重下） | 同上 |
| — | 新增 `AbLoopTest` **10 用例**（含两条承重的"零长/反向区间不触发 seek"——播放被钉死正是这两条造成的，且此前零覆盖） | `app/src/test/.../session/` |

**E-04 的处理方式说明**：报告里我建议"改用国内 Android SDK 镜像"，但**没有采纳**——
我无法从本机验证任何镜像的目录布局（`mirrors.cloud.tencent.com/AndroidSDK/` 返回 400，不可列目录），
凭印象往 CI 里写地址正是本轮一直在守的纪律所禁止的。改为**把源做成可配置 + 让失败可诊断**：
门禁的严格性从"网络通不通"移到"能不能构建"，而 V-01（runner 实际可达性）仍是待验证项，
第一次跑流水线就会给出明确答案。

**门禁记录（本机，五道全绿，两变体分开验证）**：`assembleDebug` · `testDebugUnitTest`
（**13 文件 130 用例 0 失败**，新增 10）· `lintDebug`（0 errors / 7 warnings，87 条 baseline 精确匹配）
· `assembleRelease`（**4,439,336 B**）· `assembleRelease -Pkernel=ijk`（**18,850,259 B**）。
两个 `.workflow/*.yml` 用 PyYAML 实测解析通过，块标量缩进完好、字段值逐项核对
（`ANDROID_SDK_REPO_BASE` / `build-tools;35.0.0` 存在、`build-tools;36.0.0` 已消失、
cache paths 已含 `~/.gradle/wrapper`）。

**剩余未修**：报告 §五 的 38 条 P2（其中 E-06/E-08/E-09/E-10/E-11/E-12/E-15/E-16/E-17、
B-8~B-13、C-8~C-12、F-5/F-6/F-9~F-17 等），以及 §八 的 13 项待验证（多数需真机 / Gitee 页面）。

### 第五批 · 内核层契约一致性（已落码，2026-09-29）

> 全部是 B 批的 P2，本质是**同一个根因**：三内核对 `KernelPlayer` 契约的履约各不相同。

| 编号 | 改动 | 文件 |
|---|---|---|
| **B-8**（P2） | `release()` 语义三重不一致，统一为「幂等 + 同步 + 不再派 IDLE」：ijk 补 `released` 门卫并**去掉 `mainHandler.post`**（所有调用方都在主线程，同步释放顺带关掉"旧实例在 post 窗口内回调 `onError` → 切源后弹无关 Toast"的窗口）、去掉 IDLE 派发；cast 补 `released` 门卫。去掉 IDLE 的理由：`PlayerControllerView.updatePlayPauseIcon` 对 IDLE 的处理是 `state == IDLE && host.kernelRef.isPlaying`——**旧内核迟到的 IDLE 会拿新内核的 isPlaying 决定图标方向** | `kernel/IjkPlayerKernel.kt`、`CastKernel.kt` |
| **B-9**（P2） | 状态派发三处不一致：cast 的 `onIsPlayingChanged` 改走 `emitState`（原先绕过 `Media3EventBridge.stateOf` 直发 PLAYING，而同文件注释恰恰宣称"映射必须同源"——这条自造路径还与 `onPlaybackStateChanged(READY)` 重复派发）；cast 的 `prepare` / `importTransferState` 补 `PREPARING`（原先 cast 侧从不发这个态，另两家都发） | `kernel/CastKernel.kt` |
| **B-10**（P2） | ijk `durationMs` 补 `coerceAtLeast(0L)`：ijk `getDuration()` 未就绪返回 **-1**，而另两内核早已归零——ijk 单方面破坏"未知即 0"的隐含契约 | `kernel/IjkPlayerKernel.kt` |
| **B-11**（P2） | ijk `setLooping` 是纯 no-op：补身份守卫 + try/catch（它是全文件**唯一**既无 `player !== p` 守卫又无 try/catch 的 native 调用），并照 `lastSpeed`（R54）的模式**记忆 + onPrepared 重投**——ijk 的 loop 是 prepare 期 option，运行期设无效且原实现不记忆 | `kernel/IjkPlayerKernel.kt` |
| **B-12**（P2） | 轮询生命周期：media3 与 cast 补 `ENDED → stopPolling()`（ijk 早这么做）。播完后 500ms Handler 循环继续对已完成的播放器取进度。**断点不受影响**（ENDED 时 position == duration，`>95%` 规则本就兜住），这是内核层的正确性问题而非数据安全问题 | `Media3ControllerKernel.kt`、`CastKernel.kt` |
| **B-13**（P2） | `Media3EventBridge` 链尾的 `ERROR_CODE_IO_UNSPECIFIED -> NETWORK` 是**死分支**（`isNetworkCause` 在更早处已命中）。**不重排顺序**（那会改变"真实网络异常被归为 DECODE"等既有行为），而是删掉死分支、把意图写成注释，并**新增 3 条用例把意图钉住**：带 IOException cause → NETWORK；不带 → UNKNOWN；`UNSUPPORTED` 分类在 media3 侧不可达（只有 ijk 产出）这一事实显式记录 | `kernel/Media3EventBridge.kt` + 测试 |

**门禁记录（本机，五道全绿，两变体分开验证）**：`assembleDebug` · `testDebugUnitTest`
（**13 文件 133 用例 0 失败**，`Media3EventBridgeTest` 6→9）· `lintDebug`
（0 errors / 7 warnings，87 条 baseline 精确匹配）· `assembleRelease`（**4,439,336 B**）·
`assembleRelease -Pkernel=ijk`（**18,850,259 B**）。

### 第六批 · 离线与渲染长尾（已落码，2026-09-29）

| 编号 | 改动 | 文件 |
|---|---|---|
| **F-5**（P2） | fitScale 变更后不重跑 `clampOffset` → 旋转/切源后画面被拖出视口**且永不自愈**。抽 `EffectRenderer.refreshFitScaleAndClamp()` 并把 **fitScale 的写者收敛到主线程**（原先唯一写者在 GL 线程的 `onDrawFrame`，主线程 `clampOffset` 读它是跨线程结构）。`onSurfaceChanged` 一律 post 回主线程执行，保证 `offsetX/offsetY` 只有一个写者 | `render/EffectRenderView.kt` |
| **F-6**（P2） | `onSurfaceChanged` 补 `requestRender()`：`RENDERMODE_WHEN_DIRTY` 下视口尺寸变了没人补渲，播放中新帧自愈、**暂停态停在旧比例** | 同上 |
| **F-15**（P2） | 滤镜态下比例按钮**静默失效但仍弹 toast**：改的是 GONE 的 `PlayerView`。改用既有的 `effectEnabled` 单一真相源拦截 + 明确文案 | `MainActivity.kt` + `strings.xml` |
| **F-16**（P2） | `SurfaceTexture`/`Surface` **无释放路径**（含 EGL 上下文丢失重建，每次都新建），`onDetachedFromWindow` / `onDestroy` 也没覆写 → 每 Activity 实例泄漏 2 个 native 对象。加 `EffectRenderer.releaseGlObjects()`，优先 GL 线程释放、已 detach 则当前线程释放 | `render/EffectRenderView.kt` |
| **F-11**（P2） | `bind()` 不支持时不清 `pendingUri` → 切到不支持预览的源后，**新视频进度条显示旧视频的帧**（"看起来完全正常"的错帧，`isReady` 也仍返回 true）。改 `pendingUri = if (supported) uri else null` | `preview/SeekFrameFetcher.kt` |
| **F-12**（P2） | `fetch()` 的 `executor.execute` 无守卫 → `release() → shutdown() → bind(支持的源) → fetch()` 抛 `RejectedExecutionException` **崩主线程**。R62 给 `scheduleRelease` 加了守卫并在注释里写明这个场景，却没给 `fetch` 加 | 同上 |
| **F-13**（P2） | `future.get()` 无超时 → 网络半开/代理黑洞让单线程 executor **永久卡死**，连带排队的释放任务永不执行（`MediaMetadataRetriever` 与 `FrameExtractor` 永久泄漏）。加 3s 超时 | 同上 |
| **F-14**（P2） | 代数校验与 `mainHandler.post` 之间的 **TOCTOU**：executor 线程判完、lambda 稍后才跑，中间 `release()` 换代仍会触碰已销毁视图。检查移进 lambda 并二次校验 | 同上 |
| **F-8**（P2） | `notificationId` 16 位桶：~300 任务 50% 碰撞；且 `hash and 0xFFFF == 1` 恰为 1004 == timeout id 会被误清。改折叠到 `[1006, 0x1FFFFF]`，与 1002/1004/1005 完全不重叠 | `offline/PlayerDownloadService.kt` |
| **F-9**（P2） | `isFragmentCached` 用 `getKeys().contains(...)`，而 javap 实证 `getKeys()` 是 `new HashSet<>(contentIndex.getKeys())` —— **全量拷贝**。HLS 3000 分片 = 3000 次 `open()` = 3000 次全量拷贝（O(N²)），且 `synchronized` 与下载线程争 monitor。改 `isCached(uri, 0, -1)` 点查（javap 确认无单参重载，长度传 -1 时等价于纯 key 存在性判断） | `offline/OfflineStore.kt` |
| **F-10**（P2） | **KDoc 与实现漂移**：`OfflineFirstDataSource` 仍写"按 DownloadIndex 的 `STATE_COMPLETED` 判完整离线"，而 R58 之后路由**完全不查 DownloadIndex**（`STATE_COMPLETED` 全仓零使用），实际是"尽力而为的本地优先 + 缺分片回源"。已把真实语义写进 KDoc 并说明为何不产生数据损坏 | `playback/OfflineFirstDataSource.kt` |
| **F-17**（P2） | `downloads()` / `download()` 主线程同步读 SQLite：本次**只把契约写清楚**（KDoc 注明"同步磁盘 I/O，勿在主线程调"），彻底修需引入后台协程 + 状态回传，属 UI 层改造，不混在数据层对齐里 | `offline/OfflineStore.kt` |

**门禁记录（本机，五道全绿，两变体分开验证）**：`assembleDebug` · `testDebugUnitTest`
（**13 文件 133 用例 0 失败**）· `lintDebug`（**0 errors / 7 warnings**，87 条 baseline 精确匹配）·
`assembleRelease`（**4,439,780 B**）· `assembleRelease -Pkernel=ijk`（**18,850,699 B**）。

> **本批一个自查**：F-15 首版我写的是从 `binding.effectView.visibility` 反推滤镜态，
> 既重复状态（`MainActivity` 已有 `effectEnabled` 这个单一真相源，本类 6 处其他判断都用它），
> 又招来一条 `UseKtx` lint 警告（7 → 8 warnings）。改用 `effectEnabled` 后警告消失。
> 这正是 §二 那个失效模式的另一个侧面：**新代码也会"自己造一个状态"而不复用既有的**。

## 十六、本轮的学习产出（沉淀去向）

> 这一节回答"这轮走查除了修 bug，还往学习文档里沉淀了什么"。
> 判定标准：**能不能被一个没参与本项目的人在别的 Android 媒体项目里用上。**
> 能 → 进 `docs/learning/`；只能用于本项目 → 留在本报告与源码注释。

| 知识 | 去处 | 形式 |
|---|---|---|
| **javap 离线查证**（查 AAR 内部语义的唯一手段，含可复制命令与 4 条踩过的坑） | 《05》**§5.5**（R63 新增） | 方法论 + 实验手段表 |
| **框架层踩坑集** 7 小节：`PlayerView.setPlayer` 同实例早退 · `GLSurfaceView` 线程模型（跨线程无 happens-before / `queueEvent` 崩溃 / `WHEN_DIRTY` 不重绘）· `SimpleCache.getKeys` 全量拷贝 · `DownloadService` 子类必须声明 action filter + `updateScheduler` 只在等需求时建 Job · `CacheDataSource` 回源字节写回 · ijk BUFFERING 是纯信息事件 · **沉默的单位迁移** | 《07》**专题十七**（R63 新增） | 原理 + 根因 + 正确写法 + 泛化教训 |
| **「同族路径漏网」失效模式** + 两个必答问题 + 「不变量收进唯一写入口」 + 「声称做过的事要能一键复现」 | 《learning/README》**§三 工作模式**（R63 新增）；同步进 ROADMAP §三 工程约定 | 方法论 |
| 走查方法的两个新维度（同族路径清点 / 主场景有效性） | 同上 | 检查清单 |
| 4 个 P0 + 16 个 P1 的**具体根因与修法** | 本报告 §三/§四 + 各源码的 `R63` 注释 | 项目专属，留 notes |
| R62 的 30 条修复逐项复核判定 | 本报告 §六 | 项目专属 |
| 门禁操作教训（`-Pkernel=ijk` 是全局属性） | 《09》**§四** 命令模板 | 工程配置 |

### 一个判定上的自我修正

初稿里我打算把「R62 修复复核结论」也当成学习产出写进 07。写的时候发现不对：
它讲的是**本项目某几个具体 commit 的对错**，换个项目一条都用不上。
按上面的标准它只该留在 notes。

这也暴露了 R62 定下的那条老规矩（"R31 起功能性沉淀改由 docs/notes 承载"）
**划得太宽**——它把"功能实现细节"正确地推给了 notes，但没区分
「**功能实现细节**」与「**框架/平台层通用知识**」。专题十七就是这条缺口的补丁：
它不属于任何功能，因此也不该被"功能性沉淀"这条规矩扫进 notes。

### 第七批 · UI 与数据层长尾（已落码，2026-09-29）

| 编号 | 改动 | 文件 |
|---|---|---|
| **C-8**（P2） | `>95%` 判定改「先除后乘」无溢出式：`pos*100 >= dur*95` ⟺ `pos >= ceil(dur*95/100)`。原式两边都乘常数，`durationMs > 9.67e16` 时溢出为负 → **恒判"看完"并删断点** | `playback/PlaybackPositionStore.kt` |
| **C-10**（P2） | `OfflineFirstDataSource.pendingListeners` 只增不清 → 同一实例重复 `open()`（Media3 对 seek/retry 允许）会把累积的 listener 挂到新 delegate **多次**，`onBytesTransferred` 回调翻倍。`open()` 末尾与 `close()` 各清一次 | `playback/OfflineFirstDataSource.kt` |
| **C-11**（P2） | `FavoritesStore.all()` 是**带写副作用的读**：备份写在 `parse()` 里，而 `parse` 是 `all()` 的实现、`all()` 又被 `contains()`→`add()` 调用 → **一次 add 触发两次备份写盘**。备份移到写路径 `ensureBackupOnce()`（只在"即将覆盖 KEY 前"才有意义），读变纯 | `playback/FavoritesStore.kt` |
| **C-12**（P2） | `groupAndSort` 的分组键（`groupBy{folder}` 原始大小写）与排序键（`toSortedMap(compareBy{lowercase})`）**不是同一个等价关系** → SD 卡上同时有 `Camera/` 与 `camera/` 时 TreeMap 判定为同一 key，**后写覆盖先写，整个文件夹的视频从列表消失**。改先按 lowercase 归一化分组、**显示名仍取原始大小写** | `data/LibraryRepository.kt` |
| **E-05**（P2） | 触控锁最后一处旁路：`ACTION_UP` 的 `pendingGestureSeek` seekTo 漏 `!touchLocked`（R62 D9 守了 scale/pan 却漏了它）；`lock()` 补清 `pendingGestureSeek` / `longPressBoost` | `PlayerControllerView.kt` |
| **E-07**（P2） | 缓存占用显示永远停在 onCreate 快照（"缓存：0MB"常驻）。`loadHistory()` 顺带刷新——`currentSizeBytes()` 是 O(1) 增量记账 | `MainActivity.kt` |
| **E-08**（P2） | 截图菜单项**无能力探测**（`saveScreenshot` 内部要求 API ≥ Q），API 24~28（minSdk 就是 24）点它必失败。按同文件 EQ 的 `kernel is Media3ControllerKernel` 同款套路加探测 | `ui/PlayerDialogs.kt` |
| **E-09**（P2） | 下载"暂停/恢复"是 media3 的**全局**指令（`sendPauseDownloads` 作用全部任务），对话框却按单个任务弹。改文案为"全部暂停/全部恢复" + 菜单里显式说明影响范围 | `MainActivity.kt` + `strings.xml` |
| **E-11**（P2） | 字幕选择 `arrayOf(mime...)` 使 type 退化。~~`OpenDocument.launch` 入参是**单个** type 字符串，多类型会走系统对未知 type 的兜底放宽成 `text/*`，导致 `.ass/.ssa` 被带回来而 `resolveSubtitleMime` 对它们**有意返回 null**~~ → **javap 证伪，已改判**（见文末「两条误判」表）。真正的缺口方向相反：列表**漏了 `text/x-ssa`**（.ass/.ssa 的通行 MIME），已补进 `SUBTITLE_MIME_TYPES` 并写全 KDoc | `MainActivity.kt` |
| **E-12**（P2） | Android 14 选"仅部分照片"时回调 `grantResults` 是 **DENIED** 但已授予 `READ_MEDIA_VISUAL_USER_SELECTED` → 列表不刷新。回调判定改走 `hasReadPermission()` | `MainActivity.kt` |
| **E-06**（P2） | TV banner 尺寸单位错：官方规格是 **320×180 像素**（xhdpi），原声明 `320dp` 在 xhdpi 下实际是 640×360，launcher 缩放后发虚。改 `160dp × 90dp`（xhdpi 下正好 320×180），顺带消掉 lint 的 VectorRaster | `drawable/tv_banner.xml` |
| **E-15**（P2） | `.github/workflows/build.yml` 是**死配置**（远端在 Gitee）但 R62 只改了版本号、留下三处漂移。对齐到主门禁（build-tools 35.0.0 / 缓存补 wrapper+`~/.m2` / **补门禁五**），并在文件头显式标注"死配置 + 与谁同源" | `.github/workflows/build.yml` |
| **E-16**（P2） | R62 声称新增 lint 走 `tools:ignore` 不重生成 baseline，**实测未抑制**（7 条常驻）。补 6 处 `tools:ignore`（4×ButtonStyle + 2×Autofill，只加在 lint 实报的那 6 个元素上，不多铺） | `layout-sw600dp/activity_main.xml` |
| **E-17**（P2） | adaptive-icon 从未做（R62 勾账却写"全部落码"）。补 `drawable/ic_launcher_background` / `_foreground` / `_monochrome` + `mipmap-anydpi-v26/ic_launcher.xml` + `mipmap/ic_launcher.xml`（API 24~25 回退），manifest 改指 `@mipmap/ic_launcher`，删除随之变死的 `drawable/ic_launcher.xml` | `res/` + `AndroidManifest.xml` |

**E-10 是误报，已排除**（记此避免下轮重查）：报告称
「`PlaybackService.kt:58` 用裸 `DefaultMediaSourceFactory`」，
实际第 57~59 行**已接** `.setDataSourceFactory(OfflineFirstDataSourceFactory(this))`，
且上方注释明写"官方推荐：MediaSourceFactory 一致，离线优先路由/缓存链在预加载与播放两条路径上行为相同"。
R32b 当时就修好了。**这正是 §六「确认不是问题」那一节存在的意义**——
子 agent 也会漏读上下文。

#### 本批三次返工，都记下来

1. **C-12 我引入了真回归**：把分组键改成 lowercase 后**显示名也变小写了**，
   被 `LibraryRepositoryTest` 三条用例抓出（`expected:<[Camera, Movies]> but was:<[camera, movies]>`）。
   修法：**分组键归一化（修碰撞）、显示名保真（不改用户看到的字）**，两件事分开。
   > 教训：改"等价关系"时容易连带改掉"呈现"。测试锚定呈现，救回来了。
2. **块注释里写 `text/*` 字面量**导致 `companion object` 整块解析失败
   （报 4 条 "Unresolved reference" + 1 条 "Missing '}'"，实际括号是平衡的）。
   改成行注释后编译通过。**含 MIME 通配符字面量的说明一律用 `//`**。
3. **C-11 的测试断言点需要从"读之后"移到"写之后"**——原断言量的其实是
   "读有写副作用"这个实现细节，而非本用例要保的保证。已移动并**补一条反向守卫**
   （`reading corrupt json does not write backup`），保证强度不降。

**门禁记录（本机，五道全绿，两变体分开验证）**：`assembleDebug` · `testDebugUnitTest`
（**13 文件 134 用例 0 失败**，C-11 新增 1 条反向守卫）· `lintDebug`
（**0 errors / 0 warnings** —— R62 遗留的 7 条噪音本批清零，87 条 baseline 仍精确匹配）·
`assembleRelease`（**4,458,251 B**）· `assembleRelease -Pkernel=ijk`（**18,853,278 B**，9 个 `libijk*.so`）。

**E-17 的产物实证**（`aapt2 dump`，非"编译通过即认为生效"）：
```
mipmap/ic_launcher
  () (file) res/RN.xml type=XML           ← API 24~25 回退
  (anydpi-v26) (file) res/BW.xml type=XML  ← adaptive-icon
manifest: android:icon = @0x7f0f0000（mipmap/ic_launcher）
```

### 销项覆盖率（七批跑完，2026-09-29 终核）

| 分级 | 总数 | 已销 | 未销 |
|---|---|---|---|
| **P0** | 4 | **4（100%）** | 0 |
| **P1** | 16 | **16（100%）** | 0 |
| **P2** | 38 | **37** | 1（**C-9**，见下） |
| 合计 | 58 | **57** | 1 |

**C-9（`safeKey` 32 位 hashCode 碰撞）—— 决定不改，改记决策。**
理由与代价已写进 `PlaybackPositionStore.safeKey` 的 KDoc（防下轮再当新问题提）：

- **碰撞概率**：生日悖论下 2^32 桶的 50% 碰撞点约在 7.7 万条；本项目媒体条目量远低于此，
  且没有批量导入 URL 的路径。
- **改 SHA-1/MD5 的代价大于收益**：key 一变，**存量断点与历史全部读不到**
  （不迁移 = 数据丢失；迁移 = 要写一次性双读 + 清理代码）。为一个到不了的概率付这个代价不划算。
- **真发生时可自愈**：从播放历史重新选中即可（`meta` 里存了完整 mediaId）。
- **触发改判的条件**：出现单次 > 1 万条 URL 的批量导入场景。届时正确做法是**换存储**
  （Room / SQLite），而不是换哈希函数——那时 key 空间、前缀兼容、查询索引三个问题会一起出现。

**两条误判的共同根因：凭印象写，没查证。**

| 编号 | 原判断 | 证伪方式 | 真相 |
|---|---|---|---|
| **E-10** | 预加载与播放不同源 → 重复下载 | 读 `PlaybackService.kt:57-59` | R32b 早已接 `OfflineFirstDataSourceFactory`，本来同源 |
| **E-11** | `arrayOf(mime...)` 让 type 退化 | `javap -p -c` AndroidX 1.8.0 | `ActivityResultContract<String[], Uri>`，入参**就是**数组；`setType("*/*")` 无条件，过滤全靠 `EXTRA_MIME_TYPES`。真缺口是漏 `text/x-ssa` |

56 条发现里 2 条（≈3.6%）是"没查就写"的代价。完整误判过程与教材见 `05-在线测试与实验方案.md` §5.5.5。
**这条本身就是"同族路径漏网"之外的第二个失效模式：凭印象写进文档的判断，会被下一个人当既成事实照着改。**

**剩余工作只剩 §八 的 9 项待验证**（需真机 / Gitee 流水线页面 / Linux CI），
不再有未修的代码缺陷。

## 十九、R63 收尾复核（V-11 / V-12 / V-02 / V-09）

> 判据：**能在本机做的绝不推给真机**。4 项答完，**2 项推翻了此前的判断**。

| 项 | 结果 |
|---|---|
| **V-11** | ⚠️ **C-10 原修法被证伪并推翻**（详见 §八 8.1）。`javap BaseDataSource` 证明 `TransferListener` 是**实例级**订阅，原修法"挂载后 `clear()`"会让 seek/retry 重开后 `onBytesTransferred` **静默失效**——不崩、不报错、不掉日志。已改为实例级注册表 + 每次 open 全量重挂，抽 `TransferListenerRegistry` + 4 用例（做过变异测试验证）。**净效果：P2 的 37 仍然是 37，但其中一条的修法被换掉了** |
| **V-12** | ✅ F-1 三层证据齐全（9 个 action 常量逐字比对 / `onStartJob` 字节码确认 `setPackage` + `startForegroundService` / manifest 已声明 intent-filter），不再是待验证项 |
| **V-02** | ✅ 本机已装 `build-tools;35.0.0`，AGP 自动下载分支在本机不可达。**顺手抓到 E-13 的第四处漏网**：`.devcontainer/setup-android-sdk.sh` 仍写 36.0.0，已修 + 补就位校验 |
| **V-09** | 代码侧断言已加：`onMediaItemTransition` 把 `currentMediaItemIndex` 夹到合法区间，越界时派发 -1 并打 warn 留痕（越界下标会被当成 mediaId 写进断点存储，等下标重新对应到别的视频就读出错的断点）。真机侧仍待验 |

**「凭印象写框架语义」已连续犯 3 次，且每次都伤到修复本身**（E-11 / C-10 / C-10 测试签名）。
三次都靠 `javap` 或编译期一条命令抓住。**工程约定再收紧一条：不查字节码，就不要对框架契约下判断，
更不要写进报告让别人照着改。** 完整误判台账见 §八 8.3。

**「同族路径漏网」复发到第 4 次，而且是我自己修 E-13 时犯的** ——
§二 把它立为核心产出，结果 V-02 复核时同一批配置的第 4 份拷贝（`.devcontainer/`）就是漏的。
教训：**修了 N 处就要 grep 全仓同族项，而不是只改自己看到的那几处。**

门禁：14 文件 138 用例 0 失败；lint 0 errors / 0 warnings；
media3 release 4,458,731 B；ijk release 18,853,278 B。

## 十八、迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-29 | R63 初稿：四批走查 + A 批单位迁移专项，4 P0 + 16 P1 + 38 P2（已跨批去重）；核心产出是 §二 的"同族路径漏网"失效模式与两个必答检查问题；R62 修复逐项复核 30 条 = **修对 14 / 不彻底 14 / 引入问题 2** |
| 2026-09-29 | 第一批修复落码（F-1 / F-7 / F-2 / F-4 / F-3 / B-4），五道门禁全绿，lint baseline 无失配 |
| 2026-09-29 | 第二批修复落码（C-1 / C-2 / C-3 / C-4 / C-5 / E-03）+ 抽 `SessionPersistence` 纯函数 + 13 用例，测试 107→120，五道门禁全绿。**C-1 与 C-3 零改动被结构化收口兜住**；测试抓到本轮自己实现的 `isSourceChange` 漏洞 |
| 2026-09-29 | 第三批修复落码（B-1 / B-2 / C-7 / B-3 / B-5 / B-6 / B-7），五道门禁全绿。**记下门禁操作教训**：`-Pkernel=ijk` 是全局属性，两变体必须分两次调用验证，否则 BUILD SUCCESSFUL 也不代表两道都跑了 |
| 2026-09-29 | 第四批修复落码（C-6 / E-02 / E-04 / E-13 / E-14）+ 抽 `AbLoop` 纯函数 + 10 用例，测试 120→130，五道门禁全绿。**E-04 拒绝凭印象写镜像地址**（本机无法验证镜像布局，腾讯镜像返回 400），改为源可配置 + 失败可诊断 |
| 2026-09-29 | R63 记账（CHANGELOG/ROADMAP/04/09/learning README/主 README/99）**+ 工程约定新增三条**：修复前自检两问（①同族入口/出口还有哪些 ②主场景下真生效了吗）· 不变量收进唯一写入口 · 声称做过的事必须能一键复现 |
| 2026-09-29 | 第五批修复落码（B-8 ~ B-13，内核层契约一致性 6 条），测试 130→133，五道门禁全绿 |
| 2026-09-29 | 第六批修复落码（离线与渲染长尾 12 条：F-5/F-6/F-8~F-17），五道门禁全绿。**自查**：F-15 首版从 view 可见性反推滤镜态而非复用 `effectEnabled`，重复状态且引入一条 lint 警告，已改 |
| 2026-09-29 | 第七批修复落码（UI 与数据层长尾 14 条：C-8~C-12 / E-05~E-09 / E-11 / E-12 / E-06 / E-15~E-17），测试 133→134，**lint 归零（7 warnings → 0）**。**E-10 复核为误报**（R32b 早已接 `OfflineFirstDataSourceFactory`）。**收尾复核又抓出 E-11 判错并改判**——javap 实证 `OpenDocument extends ActivityResultContract<String[], Uri>` 且 `createIntent` 无条件 `setType("*/*")`、数组原样进 `EXTRA_MIME_TYPES`，原报告"多类型退化成逗号串/系统兜底放宽"两条均不成立；真缺口是漏了 `text/x-ssa`，已补进 `SUBTITLE_MIME_TYPES`（含完整 KDoc 记录误判全过程，教材进 05 §5.5.5）。C-11 改自动递归目录 / E-12 加"本批次已加载但权限授予不全"兜底 |
