# R67 · 全仓 code review 与 8 项修复（2026-11-08）

> R66 的结论是「当前不需要再做一轮全量走查」。本轮是**接手后的独立一轮**：不预设上轮结论，
> 按层（kernel / session / data·playback / UI / render·preview）逐文件读，并把「注释与实现
> 是否一致」当作一等判据——R66 的第四、五例都出在这里。
>
> 结论 **8 项**：**无 P0/P1**，4 P2 + 4 P3，全部修复。测试 **145 → 152**（新增 7 用例），
> lint 0/0（基线 75 条不变），五道门禁全绿。
> 其中 K-1 做了**结构性收口**并纳入测试网，而非逐点打补丁。

## 一、范围与方法

| 层 | 代表文件 | 结论 |
|---|---|---|
| kernel | KernelPlayer / Media3ControllerKernel / IjkPlayerKernel / CastKernel / ReconnectPolicy / PollingPolicy / TrackSelectionMapper | 2 项（K-1 P2、K-2 P3） |
| session | PlaybackSession / SessionPersistence / AbLoop | 2 项（S-1 P3、S-2 P3） |
| data · playback | PlaybackService / PlaybackCache / OfflineStore / OfflineFirstDataSource / PlaybackPositionStore / FavoritesStore | 1 项（D-1 P2） |
| UI | MainActivity / PlayerDialogs / PlayerControllerView / ui/* | 2 项（U-1 P2、U-2 P3） |
| render · preview | EffectRenderView / SeekFrameFetcher / AudioFx | 1 项（R-1 P3） |

方法：
- **注释与实现一致性**逐条过（本轮一半的发现来自这条），沿用 R66 立的口径；
- 高危结论用 javap 查字节码，不凭印象（MediaController.release 自带幂等门、
  MediaSessionService.onTaskRemoved 默认实现、PlayerTransferState.setToPlayer）；
- 每条修复前答 R63 的「同族两问」；能结构化的不逐点打补丁。

## 二、修掉的八项

### K-1（P2）Cast 状态派发：重复 + 倒退，三家内核语义不对称

三家内核的派发语义此前**只有 Media3 是对的**：

| 内核 | 派发入口 | 同状态去重 |
|---|---|---|
| Media3ControllerKernel | setState | ✅ 首行 `if (newState == currentState) return` |
| CastKernel | emitState | ❌ 每次回调无条件派发 |
| IjkPlayerKernel | state setter | ❌ 同样不判重 |

Cast 侧后果最直接：prepare() 走 setMediaItem → prepare → play，链上 CastPlayer 会连发
多个状态回调，而 R63 B-9 又在末尾补一次显式 PREPARING。两个方向都会出问题：

1. **重复派发** —— R63 B-9 记录的「投屏起播时 UI 收到两次 PLAYING」就是这一类。当时只把
   onIsPlayingChanged 改走 emitState，**没有去重**，同族问题仍然可达。
2. **状态倒退** —— 接收端极快时链上可能直接从 IDLE 跳到 PLAYING/READY，末尾再补 PREPARING
   会让 UI 看到「播起来了又退回准备中」。**纯去重挡不住倒退**（两者状态不同）。

**修法（结构性收口）**：新增纯函数 kernel/StateDispatchPolicy，两条判据
（shouldDispatch / shouldSupplementPreparing）纳入测试网；CastKernel 的派发与
IjkPlayerKernel 的 state setter 同时接入。这不是「再补一个校验」，而是把判据从三处
各自为政收进唯一来源——与 R63 C-6（AB 不变量收进 setter）同款思路。

### K-2（P3）CastKernel.prepare()：prepared 标志的赋值位置与它自己的注释矛盾

R63 B-9 的注释原文写着「若**不先**置 prepared 标志，随后的 STATE_IDLE 回调会被
emitState 当成『还在准备』」，但实现把 `prepared = true` 放在了 setMediaItem / prepare / play
**之后**——守卫在它自称要覆盖的那个窗口内**根本没生效**。

属「注释与实现矛盾」同族：R66 第四例漏在契约文本，本条漏在**同一个方法内**。
修法：置位移到链前，末尾补发改判「链上是否派发过」（见 K-1 的 shouldSupplementPreparing）。

### S-1（P3）castToCurrentStream 有一个恒假的析取项

```kotlin
val transferred = exported != null && importTransferState(exported) == true
if (!transferred || exported == null) { ... }
```

transferred 的定义已蕴含 exported != null，故第二个析取项**恒为 false**（编译器告警
`Condition is always 'false'`）。行为无变化，但这是「看起来在防什么、实际没防」的写法。
改成把空判放前面，语义等价且 else 分支拿到非空智能转换。

### S-2（P3）PlaybackSession.release() 全仓无调用方

它的 KDoc 是「全量释放（onDestroy 兜底，幂等）」= releaseKernel() + progressBuffer.clear()，
而 MainActivity.onDestroy 调的是只做前一半的 releaseKernel()——**progressBuffer 的收尾
从未被执行**。R63 C-4 刚把这份缓冲的语义收紧为「落盘成功后即 remove，否则陈旧条目会把
早已看完的媒体『复活』成有断点」，缓冲只增不减正是那条要防的状态。

修法：onDestroy 改调 session.release()（幂等，内部第一件事就是 releaseKernel()）。

### D-1（P2）PlaybackService.onTaskRemoved 注释与实现不符

类 KDoc 与本方法注释都写「划掉最近任务即停（pauseAllPlayersAndStopSelf）」，
实现却只调了 stopSelf()。**javap 实测** MediaSessionService.onTaskRemoved 的默认实现：

```
if (!isPlaybackOngoing || !isAnySessionPlaying) pauseAllPlayersAndStopSelf()
```

差别不只是措辞：stopSelf() 绕过 MediaSessionService 的「暂停全部播放器」收尾，
播放器状态直接交给随后的 onDestroy release。修法：按文档语义落地
pauseAllPlayersAndStopSelf()，「播放中保活」分支不变。

### U-1（P2）崩溃日志查看器整条链路在主线程读盘

R66 修了下载列表（D-3）与日志写盘（D-1）两条同族路径，但**崩溃日志查看器漏了**——
菜单里的 crashFiles()（目录扫描 + 逐文件 length()）与详情/分享里的 readText()。
其中 readText() 才是真正无上界的那一个：栈文件可达数百 KB，一次性读进 String 再交给
TextView，点一下「崩溃日志」就能掉帧。

修法：PlayerDialogs 新增单线程守护 crashIoExecutor，详情与分享改后台读 + 主线程回填
（isDestroyed 守卫），release() 由 Activity onDestroy 回收。
目录**扫描仍留在主线程**——工具面板要在弹菜单**之前**知道「有没有日志」才能决定是否列出
该项，这是一个同步布尔；取舍写在代码注释里，避免下轮当成遗漏重提。

### U-2（P3）MainActivity 重复定义 HLS/DASH 的 MIME 常量

util/StreamTypes 早已是这两条字面量的唯一来源（guessMime 就按它返回），
MainActivity 的 companion 里又写了一份。同一事实两处维护：改一处另一处静默漂移，
且样例流按钮传的值与自动识别结果可能不再是同一个字符串。
修法：删重复定义，直接用 StreamTypes.MIME_HLS / MIME_DASH。

顺带修掉同批编辑留下的排版破损：SUBTITLE_MIME_TYPES 整块贴在 0 列
（companion 内其余成员缩进 8 格），是 R63 E-11 那次编辑的遗留。

### R-1（P3）EffectRenderView 的 viewW / viewH 缺 @Volatile

R63 F-5 把 computeFitScale 的调用方从「只有 GL 线程」扩到了主线程
（refreshFitScaleAndClamp 经 onSurfaceChanged / setVideoSize 触发），
于是这两个字段变成 **GL 线程写、主线程读**，却没有任何可见性保证——
同类的 videoWidth / videoHeight / rotationDegrees 在外部类里都是 @Volatile，唯独这两个不是。

缺了它，主线程可能读到陈旧宽高 → 用旧视口算出的 fitScale 去钳 offsetX/offsetY，
旋转/分屏后画面被拖出视口且不自愈——正是 F-5 要修的症状，可能以另一种形态复现。

## 三、复核确认没问题的（避免下轮重复劳动）

- **inline executor 家族现已收口**：全仓 5 个执行器逐一核对回收路径——
  PlaybackService 生命周期 / SeekFrameFetcher.release / LoggingAnalyticsListener（daemon，进程级）/
  MainActivity.downloadExecutor（R66）/ PlayerDialogs.crashIoExecutor（本轮）。
  OfflineStore 的下载池归 DownloadManager，随单例常驻。**无其他无界线程**（全仓 0 处裸 Thread{}）。
- **MediaController.release() 自带幂等门**：javap 字节码首行
  `verifyApplicationThread(); if (released) return`——R66 给 Media3ControllerKernel 补的门卫
  是**冗余但正确**的（防的是「对已 release 实例二次调用」的语义未定义）。
- **PlayerTransferState.setToPlayer 不触发加载**：字节码逐条 Commands.contains(...) 守卫后
  才 set，没有任何 prepare/play 调用——R59 的结论成立。
- **PollingPolicy 三内核接入对称**：Media3 setState / Cast emitState / ijk 显式
  play()/seekTo() 三条恢复路径齐全。
- **SeekFrameFetcher 代数防过期完备**：fetch 与 release 都在 executor 提交处 runCatching，
  get 有 3s 超时，代数检查在 lambda 内外各一次。
- **IjkPlayerKernel 的身份守卫齐全**：play/pause/seekTo/setSpeed/setLooping/attachSurface
  六处 native 调用全部有 `player !== p` 早退，本轮改动未破坏该不变量。
- **TrackSelectionMapper 两维定位**：组/轨越界与 expectedType 把关都有用例钉住。

## 四、一处顺带纠偏（不改逻辑）

IjkPlayerKernel.setListener(l: KernelListener?) 的**参数名**与 KernelPlayer 接口不一致，
触发编译期告警 `The corresponding parameter in the supertype is named listener`。
这不是风格问题：调用方若用**具名实参** `setListener(listener = x)` 会直接编译失败。
改为 listener，该告警消失。

## 五、账目

| 项 | 数据 |
|---|---|
| 缺陷数 | 8（4 P2 + 4 P3，**无 P0/P1**） |
| 改动 | 10 文件（含 1 新增源码 + 1 新增测试） |
| 测试 | 145 → **152**（新增 StateDispatchPolicyTest 7 用例） |
| lint | 0 / 0（基线 75 条不变） |
| 源码 | 46 文件（R66 后 45），行数见 09 §一 |
| 门禁 | 五道全绿（assembleDebug / test / lint / assembleRelease / **-Pkernel=ijk 分两次调用**） |
| 模拟器 | 安装 + 启动 + 工具面板 + 崩溃日志（后台读盘）端到端实证通过 |

**为什么只加了一组测试**：8 项里只有 K-1 的判据有「能变红」的断言面（纯函数）。
K-2 的值是**顺序**、S-1 是恒假式、S-2 是调用点、D-1 与 U-1 是平台调用、
U-2 是常量去重、R-1 是内存可见性——按 R66 的 mutation-verify 惯例，
**加一个永远绿的测试比不加更糟**。K-1 抽出纯函数正是为了让它可以被测。

## 六、口径备忘

- 本轮沿用 **R65 起的注释标记法**：条目 ID + 日期（`2026-11-08 R67`）。
- 结论：**当前仍不需要再做一轮全量走查**。剩余项都是需要真机/外部环境的验证（见 09 §八）。
- 下一轮若继续，优先级最高的仍是 09 §八 #1 的**真机 Cast 回归**（本仓唯一从未被执行过的
  主路径），而不是再读一遍代码。
