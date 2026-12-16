# R71 · 三内核进度轮询骨架收口 `KernelPollingDriver`（架构提升第 3 步，2026-12-16）

> 架构三步路线的收尾：R69 模拟器冒烟脚本（回归网）→ R70 MainActivity 拆解（UI 层）→
> R71 内核横切骨架（`kernel/`）。本轮把 Media3 / ijk / Cast 三家各自复制的一份 500ms 主线程
> 进度轮询骨架合并为 `kernel/KernelPollingDriver.kt`。**纯重构：无行为变化、不改版本号。**
>
> 结果：新增 `KernelPollingDriver.kt`（95 行）+ `KernelPollingDriverTest.kt`（7 条纯 JUnit 用例）；
> 三个内核合计 −35 行；单测 17 文件/152 用例 → **18 文件/159 用例**；源码 48/7879 → **49 文件/7939 行**。

## 一、抽什么、为什么现在抽

三内核此前各有一份几乎逐行相同的轮询骨架（`mainHandler` + 布尔标志 + 自续排 `Runnable` + `startPolling/stopPolling`）：

| 内核 | 抽前实现 | 首 tick 时机（唯一实质差异） |
|---|---|---|
| `Media3ControllerKernel` | `mainHandler.post(progressRunnable)`（`pollingStarted`） | **立即** tick 一次，随后每 500ms |
| `IjkPlayerKernel` | `mainHandler.postDelayed(pollRunnable, 500)`（`polling`） | **等一个间隔**后首 tick |
| `CastKernel` | `mainHandler.postDelayed(pollRunnable, 500)`（`polling`） | **等一个间隔**后首 tick |

复制品造成的真实历史缺陷：R63 B-12 只给部分内核补了「ENDED 停轮询」、R65 K-3 又发现「只停不恢复」
（进度条冻结）→ 抽 `PollingPolicy` 纯函数收口判据；但**调度骨架本身**仍有三份。R69 冒烟网就位、
R70 UI 层拆解完成后，把最后这块横切重复也收掉。

## 二、设计

`internal class KernelPollingDriver(intervalMs = 500L, scheduler = HandlerScheduler(), onTick: () -> Unit)`：

- **组合而非基类**：三内核的状态机 / 渲染 / 队列 / 错误语义差异太大（Media3 异步连接、ijk native 不可复用、
  Cast 远端渲染），不强行共用继承树；只共享"按间隔叫醒"这一段纯调度。
- **`Scheduler` 抽象**：默认 `HandlerScheduler` 用 `Handler(Looper.getMainLooper())`（与抽离前同款主线程口径）；
  测试注入 `FakeScheduler` 做确定性验证，**不需要 Robolectric**（延续 R33 方法论）。
- **`start(immediate = false)`**：幂等；`immediate=true` 立即首 tick（Media3 口径），默认延迟一个间隔
  （ijk / Cast 口径）。**语义差异显式成参数**，不靠隐式约定。
- **`stop()`**：幂等；置停 + 撤销未执行 tick；已出队但已失效的 Runnable 执行时直接早退，不回调、不续排。
- **tick 续排**：回调 `onTick` 后按同一间隔续排；`onTick` 内调 `stop()` 时不再续排（旧三份实现会多挂一次
  500ms 后空跑的 Runnable，到点因标志已停直接早退——无可观测差异，此处顺手消除）。
- **职责边界**：何时启停/恢复仍由各内核 + `PollingPolicy` 决定；Driver 不含业务判据。

## 三、改动清单

| 文件 | 变化 | 说明 |
|---|---|---|
| `kernel/KernelPollingDriver.kt` | **新增 95 行** | Driver + `Scheduler` 抽象 + `HandlerScheduler`（默认 500ms） |
| `kernel/IjkPlayerKernel.kt` | 680 → **669**（−11） | 删 `POLL_INTERVAL_MS` / `polling` / `pollRunnable`；`startPolling()` → `start()`、`stopPolling()` → `stop()`；**保留 `mainHandler`**（仍用于 `doPrepare` / `play` / `pause` / `seekTo` / 重连） |
| `kernel/Media3ControllerKernel.kt` | 477 → **463**（−14） | 删 `mainHandler`（原本只服务轮询）、`pollingStarted`、`progressRunnable`、`companion(POLL_INTERVAL_MS)`；`startPolling()` → `start(immediate = true)`、`stopPolling()` → `stop()`；清掉 Handler/Looper import |
| `kernel/CastKernel.kt` | 298 → **288**（−10） | 删 `mainHandler`（`android.os.Handler` 全限定声明，原本只服务轮询）、`polling`、`pollRunnable`、`POLL_INTERVAL_MS`；`companion` 只留 `TAG` |
| `kernel/KernelPollingDriverTest.kt` | **新增 172 行 / 7 用例** | 见 §五 |
| 源码合计 | 48 文件/7879 → **49 文件/7939 行**（+60，含 95 行带 KDoc 的 Driver） | 单测 18 文件/2044 行 |

## 四、行为一致性核对（逐条对照抽离前）

- **ijk / Cast**：默认 `start()` → `postDelayed(tick, 500)`，首 tick 等 500ms；tick 读同一组属性
  （ijk：`currentPositionMs, bufferedPercent`；Cast：`currentPositionMs, bufferedPercentage`）后按 500ms 续排；
  `stop()` 撤销回调；`release()` / `ENDED` / 重连退避等全部原调用点未动（仍调 `startPolling()/stopPolling()` 包装）。
- **Media3**：`start(immediate = true)` → 立即 `post` 首 tick；tick 内 `controller?.let { ... }` 读取逻辑原样；
  随后 500ms 续排；`stop()` 撤销。`PollingPolicy.shouldRestartAfterEnded` 的 ENDED 恢复路径照旧走 `startPolling()`。
- **线程**：三家调用点原本全在主线程；`HandlerScheduler` 同样落主 Looper，未新增同步原语（与原实现一致）。
- **初始化顺序**：`pollingDriver` 作为属性初始化时只捕获 lambda（惰性读 `listener`/位置属性），不在构造期读取会变状态。
- 唯一有意微调：`onTick` 内 `stop()` 不再续排空跑（见 §二，无可观测差异，且由用例钉住）。

## 五、验证（五道门禁 + 模拟器冒烟，全部实跑）

| 项目 | 命令 / 范围 | 结果 |
|---|---|---|
| 新增单测 | `KernelPollingDriverTest`（7 例：默认延迟首 tick / immediate 立即首 tick / start 幂等 / stop 撤销+失效 Runnable 空跑 / stop 后可重启并切换模式 / onTick 内 stop 不续排 / 自定义间隔作用于首 tick 与续排） | ✅ **7 passed, 0 failed**（0.012s） |
| 单测全量 | `gradlew :app:testDebugUnitTest` | ✅ 18 文件 **159 用例 0 失败 0 错误** |
| lint | `gradlew :app:lintDebug` | ✅ **0 errors / 0 warnings**（baseline 68：21+47 全部命中，0 unmatched） |
| debug 构建 | `gradlew :app:assembleDebug` | ✅ 21,557,024 B（19:08） |
| release | `gradlew :app:assembleRelease` | ✅ 4,460,019 B（media3）；`mapping.txt` 实测含 `KernelPollingDriver` 符号，确认产物确为本轮代码 |
| release·ijk | `gradlew :app:assembleRelease -Pkernel=ijk`（单独调用） | ✅ 18,854,566 B（约 18.85MB） |
| 模拟器冒烟 | `pwsh tools/emulator-smoke.ps1`（冷启 62s，自起自关 AVD） | ✅ **PASS=10 FAIL=0**，证据 `build/emulator-smoke/20261216-191013/`：S6 `pos 44→3130ms`、S7 后台 `3130→6131ms`、S8 `PAUSED→PLAYING`（pos 7207ms）、S9 无 FATAL——**Media3 立即首 tick 路径端到端实证轮询正常** |

> 边界：冒烟脚本只覆盖 Media3 debug 包；ijk / Cast 的运行时不在脚本内（R69 已记录），
> 本轮 ijk 改动为纯骨架替换、由驱动单测 + 编译 + release·ijk 构建兜底；ijk 真机/模拟器手工回归仍列 09 §八 开放项。
> 本轮 APK 体积与 R70 记录一致（4,460,019 / 18,854,566 B），已通过 mapping 符号表确认 release APK 含新 Driver。

## 六、账目与后续

- 源码：新增 1 文件（95 行）；3 内核 −35 行；合计 **49 文件 / 7939 行**。
- 测试：新增 1 文件 7 用例；合计 **18 文件 / 159 用例**（纯 JUnit，无新增 Robolectric）。
- lint baseline：68 处不变（未新增豁免）。
- 行为 / 版本：无行为变化；不改版本号（仍 v1.3 / versionCode 3）。
- 文档同步：09（数据口径 7939/49、18/159；§一 代码/测试/文档 32 篇/最大文件 Ijk 669；§二 内核图补 Driver + 三内核行数；§五 测试地图 + 增量轨迹；§七 r71 行；迭代记录 R71）、04 进度表 + 变更记录、learning README v1.43 + 索引行、notes README r71 行、README / ROADMAP / CHANGELOG。
- **架构提升三步路线（R69 冒烟网 → R70 MainActivity 拆解 → R71 内核轮询骨架）至此完成。** 后续候选（暂缓）：
  `IjkPlayerKernel` 余下的状态机/重连/JNI 结构、`PlayerDialogs`（648 行）；真机 Cast / TV / HLS 明文等手工验证项仍开放（09 §八）。