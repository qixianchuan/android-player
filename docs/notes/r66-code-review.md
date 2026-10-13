# R66 · R64/R65 增量定点复核与 3 项修复（2026-10-13）

> 不走全量：R65 结论是 1 P2 + 15 P3，边际收益已明显递减。本轮**只复核 R64/R65 的增量代码**
> （唯一从未经过二次审视的部分）+ 猎杀「同族路径漏网」失效模式。结论 **3 项、全部低危**
> （1 处契约矛盾 P3、2 处健壮性/一致性 P4），全部修复，**无 P0/P1**。
>
> 结论：**当前不需要再做一轮全量走查**。全仓已三轮全量（R62/R63/R65）+ 一轮上机（R64），
> 剩下的都是需要真机或外部环境的验证项（见 09 §八）。

## 一、复核范围与方法

| 批次 | 范围 | 结论 |
|---|---|---|
| 1 | R65 全部 16 项改动的实际 diff（逐行核对照提交 c1b8b5d） | 1 P3 + 2 P4 |
| 2 | R64 三项修复的**同族路径**（其他构造期 prefs 读点 / Cache 配置 / 其他屏幕配置） | 零缺陷 |
| 3 | 内核三件套一致性（release 幂等 / prepare 起播语义 / ENDED 恢复） | 2 P4 |
| 4 | 全仓残留主线程 I/O 与无界线程 / 监听器配对 | 1 P4（与批次 1 重叠） |

方法沿用 R65 的**五问回校**（别处守卫 / 已知暂缓 / 部署兜底 / 注释与实现一致性 / 触发前提）。
R65 的 15 项 P3 逐项复核后**维持原判，无一需要回退或补强**。

## 二、修掉的三项

### 1. KernelPlayer.prepare() 契约文本与实现矛盾（P3）

契约写「**不得自动起播**——起播一律由随后的 play 驱动」，并把 Media3 的自动起播记为
"历史行为"。但这是**契约文本与实现直接矛盾**：

| 内核 | prepare() 行为 |
|---|---|
| Media3 | `doPrepare(..., playWhenReady = true)` 内部自带 `c.play()` —— **prepare 即起播** |
| Cast | `prepare()` 末尾直接 `castPlayer.play()` —— **同上** |
| ijk | `doPrepare` 只 `prepareAsync()`，等 play() 才起播 |

R65 K-4 记录这个矛盾时没有修，只把契约写成实现不遵守的样子。当前**不可观测**：全仓 3 个
`prepare()` 调用点里 2 个是 prepare+play 成对（`playUrl`、`playPlaylist` 退化分支），
第 3 个（`castToCurrentStream` 的 fallback，只 prepare 不 play）拿到的**恒为 CastKernel**，
恰好也自带 `play()`。

**修**：契约文本改为如实记录三内核的真实语义，并明确警告「不要把本文档读成 prepare 后必须
补 play」。属**「同族路径漏网」第四例**——前三个漏在代码路径上，这个漏在契约文本上。
不在本轮改 Media3/Cast 的起播时序（会动默认内核的起播行为，风险与收益不匹配）。

### 2. Media3ControllerKernel.release() 缺幂等门卫（P4）

R63 B-8 声明把三家 `release()` 统一为「幂等 + 同步释放 + 不再派 IDLE」，实际只给
`IjkPlayerKernel` / `CastKernel` 补了 `if (released) return`，**漏了 Media3ControllerKernel**。

追根因时注意到 CastKernel 的 B-8 注释写「与另两内核对齐」——那句话自 R63 起就是失真的。

当前调用方 release 后即置 null 故**不可达**，且无门卫时二次调用也确无副作用
（所有字段已置 null、`setState(IDLE)` 因 state 未变早退），所以这是**不变量修复而非修 bug**。
补上门卫的理由是 `MediaController.release()` 对已释放实例的二次调用语义未定义，不该依赖。

### 3. showDownloadsDialog 用裸 `Thread {}.start()`（P4）

R65 D-3 把下载列表查询移出主线程，但用的是裸 `Thread {}.start()` —— 每点一次按钮建一个
**无界**线程。这既是 D-3 自身的不彻底，也是**同族路径漏网的第五例**：本轮把主线程 I/O 移出
时，仓内已有两处正确参照（D-1 的单线程 executor、SeekFrameFetcher R62 的
`executor.shutdown()` + `runCatching` 提交），D-3 却选了第三种写法。

**修**：新增 `downloadExecutor`（单线程 daemon executor），`onDestroy` 里 `shutdown()`。
不 `shutdownNow()` —— 中断在跑的 SQLite 查询比留下队列内残余任务更糟；残余任务回主线程后
由既有 `isDestroyed` 守卫丢弃。提交处 `runCatching` 兜 `RejectedExecutionException`。

## 三、复核确认没问题的（避免下轮重复劳动）

- **PollingPolicy 判据完备**：`RUNNING_STATES` 覆盖 ENDED 可迁出的全部运行态；
  PREPARING/IDLE 分别由 doPrepare 路径与「无活实例」排除，两内核接入点（`setState` /
  `emitState`）对称。
- **U-5 小窗 clamp 方向正确**：END 锚点下 x 从右缘起算，钳 `[0, 屏宽-窗宽]` 经推导成立。
- **K-1/K-2 无回归**：K-1 失败释放后 `play()` 因 `player == null` 早退，与修复前 state=IDLE
  分支不调 native 等价；K-2 改异步派发不引入重入（`selectItem` 与 `post` 同主线程）。
- **R-1 死分支声明属实**：`releaseGlObjects()` 唯一调用点 `onDetachedFromWindow` 已在调用前
  `setDetached` + `super`（GLSurfaceView 已 join GL 线程），`queueEvent` 必抛 ISE。
- **D-3 的 Activity 泄漏声明属实**：`OfflineStore.getDbProvider` / `downloadManager`
  均自行转 `applicationContext`。
- **R64 无同类遗留**：全仓无第二处构造期 prefs 读点（`PlaybackPositionStore` / `FavoritesStore`
  均为构造注入且懒加载）；U-3 的对称路径（REWIND）在两处调用点已有 `coerceAtLeast(0)`。
- **无其他无界线程**：全仓 4 个 executor 均已核对回收路径
  （D-1 PlaybackService 生命周期 / D-3 本轮修 / R62 SeekFrameFetcher / OfflineStore 下载池）。

## 四、一处提交信息口径不准（不改代码）

c1b8b5d 的提交信息写「每处带 R65 根因注释」，但源码里 **0 处 "R65" 标记**——
实际用的是条目 ID + 日期（`2026-10-13 走查 K-3` 等），与 R63/R64 的既有惯例一致。
不重写历史，此处记录口径：**R65 起注释标记用条目 ID，R66 起沿用同一写法**。

## 五、账目

| 项 | 数据 |
|---|---|
| 缺陷数 | 3（1 P3 + 2 P4，**无 P0/P1**） |
| 改动 | 3 文件，+51/−16 行 |
| 测试 | 145 / 0（未新增——三项均无有效单测面，见下） |
| lint | 0 / 0（基线 74 条不变） |
| 源码 | 45 文件 / 7574 行（R65 后 7539） |

**为什么没加测试**：三项都没有「能变红」的断言面——契约文本不是代码；release 幂等性在
Media3 上无门卫时也无副作用，测试会两头都绿；executor 提交/回收是平台调用。按本仓
mutation-verify 惯例，**加一个永远绿的测试比不加更糟**。
