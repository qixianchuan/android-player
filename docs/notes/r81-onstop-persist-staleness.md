# R81 · R64 挂账 2 销项：onStop 落盘读数停在起播瞬间（2027-01-01）

> 结论先行：根因是**判据与调用侧两处叠加**——① 落盘决策"活体永远优先"，活体这一路读到
> 起播瞬间的快照（R64 实测 170 / 352 / 141ms）就会盖掉内存缓冲里正在推进的 19.8s；
> ② `persistCurrent` 落盘成功后**无条件**出队缓冲样本，而 onStop 是连续两次落盘
> （`saveProgressNow()` + `releaseKernel()`），第一次把样本删掉后第二次只能退回陈旧活体，
> 于是即使只修判据，落盘值仍被打回起播瞬间。
> 修法：判据改为「**新鲜的活体 > 缓冲 > 陈旧的活体**」，陈旧判定抽成公开函数
> `SessionPersistence.isLivePositionStale`（容差 = 2 个内核轮询周期 = 1000ms，从
> `KernelPollingDriver.DEFAULT_INTERVAL_MS` 派生）；调用侧改为**只有活体被采信时才出队**缓冲。
> 证据等级：**B（推导）**——判据链路为静态复核 + 单测实证，R64 的读数为运行时实测；
> 本轮未上模拟器/真机复现 A 级结论（见 §四）。

## 一、根因

R64 §三 挂账 2 的现象：播放 N 秒后按 HOME，`onStop` 落盘值停在起播瞬间（连续三次实测
170 / 352 / 141ms），而**同一内核的周期落盘读数精准**（9.7s / 19.8s 两次实测）。
R65 静态复核过 `saveProgressNow → persistCurrent → choosePersistPosition` 路径，结论是
"无可见缺陷"——因为当时判据本身写在函数体里、没有名字，**"活体优先"看上去就是设计意图**。

两处叠加：

1. **判据（`SessionPersistence.choosePersistPosition`）**：原实现是
   `if (livePos > 0 && liveDur > 0) return live`，即"活体只要可用就优先"。
   活体这一路一旦返回起播瞬间的快照（170ms，`pos > 0` 且 `dur > 0` 完全"可用"），
   判据就把缓冲里 19.8s 的样本判为次优——**"可用"与"新鲜"此前是同一个词**。
2. **调用侧（`PlaybackSession.persistCurrent`）**：落盘后无条件 `progressBuffer.remove(id)`。
   `MainActivity.onStop` 的落盘是两次：`session.saveProgressNow()` 一次，紧接着
   `session.releaseKernel()`（R63 起无条件落盘）再一次。第一次若判到缓冲就会删样本，
   第二次只剩活体那 170ms —— R63 C-4 的"落盘即出队"语义在**连续两次落盘**的调用形态下
   会自我拆台。

## 二、修法

| 位置 | 改动 |
|---|---|
| `session/SessionPersistence` | 新增 `PersistSource`（LIVE / BUFFERED）与 `PersistChoice`；新增公开判据 `isLivePositionStale`；决策改为 `resolvePersistPosition`（带来源），`choosePersistPosition` 变薄封装（既有调用/用例零改动） |
| 容差常量 | `LIVE_STALENESS_TOLERANCE_MS = KernelPollingDriver.DEFAULT_INTERVAL_MS * 2`＝1000ms：缓冲样本由 500ms 轮询刷新，正常相差 ≤1 个周期，落后 >2 个周期即判陈旧 |
| `session/PlaybackSession.persistCurrent` | 改走 `resolvePersistPosition`，**仅 `PersistSource.LIVE` 时**出队缓冲样本；改信缓冲时样本保留，供紧接着的第二次落盘复用 |

判据形状（详见源码）：

```kotlin
fun isLivePositionStale(livePosMs: Long, bufferedPosMs: Long, toleranceMs: Long = LIVE_STALENESS_TOLERANCE_MS): Boolean =
    livePosMs > 0 && bufferedPosMs > 0 && bufferedPosMs - livePosMs > toleranceMs
```

"读不到有效位置仍返回 `null`、不动既有记录"这条 R63 不变量原样保留：`resolvePersistPosition`
只在活体/缓冲**各自可用**时才进入陈旧比较，两者都不可用仍返回 `null`，
`PlaybackPositionStore.save` 的"`pos <= 0` 是删除语义"这道闸不受影响。

## 三、用例与变异验证

| 用例 | 断言 |
|---|---|
| `stale live reading falls back to buffer - R64 measured numbers` | 按 R64 原始数字（活体 170ms / 缓冲 19.8s，时长 21s）：`resolvePersistPosition` 返回 19.8s 且来源 `BUFFERED`；等价入口 `choosePersistPosition` 同样返回 19.8s |
| `stale tolerance is exactly two polling periods - three boundary points` | 容差常量 = 1000ms；落后 999ms / 1000ms 不陈旧（信活体）、1001ms 陈旧（信缓冲）；且落到决策上的来源分别是 LIVE / BUFFERED |

**变异验证**：把 `resolvePersistPosition` 的陈旧判据短路成 `false`（＝回到"活体永远优先"的旧规则），
`SessionPersistenceTest` 15 例中**恰这两条转红**（其余 13 例保持绿）；还原后全绿。
这证明两条用例咬的是本轮修掉的判据，而不是顺带记录现状。

**全量**：`./gradlew testDebugUnitTest` → **21 文件 194 用例 0 失败**（192 → 194）。

## 四、边界与未覆盖（如实登记）

- **未做 A 级复现**：本轮只做 JVM 单测 + 静态链路，没有跑模拟器（R64 的现象在模拟器上出现）。
  `onStop` 两次落盘的时序由代码阅读确认，未插桩抓 `livePos/bufferedPos` 实测。
  建议下次上机按 R65 的插桩方案（`persistCurrent` 入口打 live/buffered/kernel identity）复核一次。
- **活体比缓冲"新"但两者都过期**的情形无法识别：判据只回答"活体是否落后于缓冲"，
  回答不了"两路是否都停在起播瞬间"——真要判需要额外的时间戳，本轮不做。
- **半可用读数**不参与陈旧比较：缓冲 pos/dur 任一为 0（如直播 `duration <= 0`）时不判陈旧，
  仍按原规则信活体，避免把"缓冲缺 duration"误判成活体过期。
- **模拟器 force-stop 后进程存活 42s 的僵尸会话嫌疑**（R64 同批观察）与本条无因果关系证据，仍未结案。

## 五、账目

- 修复：R64 挂账 2（候选 P1）销项；改 2 文件（`SessionPersistence`、`PlaybackSession`）+ 用例 2 条。
- 单测 192 → **194**（21 文件），lint baseline / 版本号不变。
- 代码口径：**8383 行 / 59 文件**（+76 行，均为注释与判据扩展；MainActivity 850 不变）。
