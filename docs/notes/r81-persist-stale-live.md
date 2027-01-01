# R81 · onStop 落盘停在起播瞬间（R64 挂账 2，P1）

日期：2027-01-01｜范围：`session/SessionPersistence`（判据）+ `session/PlaybackSession.persistCurrent`（调用侧）+ 2 条纯 JVM 用例。
不改门禁脚本判定逻辑，不改历史轮次笔记，不动版本号，不跨仓复制。

**证据等级**：判据与调用侧 = **B（推导 + 变异验证：把判据改回旧规则，新用例转红）**；
端到端"活体读数为何在 onStop 退回起播值" = **C（未验证）**，本容器无 KVM / 无 emulator，模拟器冒烟做不了（见 §四）。

## 结论先行

1. 缺陷在**判据**，不在数据源。旧判据是「活体 `pos > 0 && dur > 0` 就赢」，于是把
   **陈旧但非零**的活体读数当成了权威：R64 实测 onStop 读到的活体值是起播瞬间的
   141 / 170 / 352ms，而**同一内核**的 500ms 轮询缓冲里躺着 9.7s / 19.8s。
   按旧判据落盘 170ms ≈ 每次退后台都把整段进度清成"刚起播"。
2. 判据改为「**可信来源优先**」：活体读数若比最近一次轮询样本**落后超过 2 个轮询周期
   （1000ms）**，说明它没跟着播放前进，改用缓冲样本；否则仍信活体——正常播放中活体只会
   ≥ 缓冲，最多因最近一个样本滞后 500ms 而略小。
3. **调用侧必须配套**，否则判据改了也白改：`persistCurrent` 原先"落盘成功即出队缓冲样本"，
   而 onStop 是 `saveProgressNow()` + `releaseKernel()` **连续两次**落盘（后者内部也调它），
   第一次把样本出队后，第二次只剩那个陈旧活体读数，刚写对的断点被自己覆盖回去。
   现在只有活体读数被采信时才出队。

## 一、复现（纯 JVM，先红后绿）

`SessionPersistenceTest` 新增两条：

- `stale live position must not beat newer buffered progress` —— R64 的数字原样搬进用例
  （活体 170ms、时长 20s；缓冲 19.8s / 20s），断言落盘值是 **19.8s** 而不是 170ms。
- `live position within tolerance of buffer still wins` —— 容差的三点边界：落后 300ms 仍信活体、
  恰好落后 1000ms 仍信活体、落后 1001ms 改信缓冲。它守护的是"别把正常滞后误判成陈旧"。

**变异验证**：把 `isLivePositionStale` 临时改成恒 `false`（等价旧判据「活体 > 0 就赢」），
`SessionPersistenceTest` 转红 `15 tests completed, 2 failed`，两条新用例都失败；恢复后全绿。
即这两条用例是真回归网，不是"跟着实现写"的摆设。

## 二、改动位置

| 文件 | 改动 |
|---|---|
| `app/src/main/java/com/atomcode/androidplayer/session/SessionPersistence.kt` | 新增 `PROGRESS_POLL_INTERVAL_MS`(500) / `LIVE_STALE_TOLERANCE_MS`(1000)；`choosePersistPosition` 两种来源都可用时先判陈旧再决定；抽出并公开 `isLivePositionStale`（调用侧要用同一判据） |
| `app/src/main/java/com/atomcode/androidplayer/session/PlaybackSession.kt` | `persistCurrent`：落盘后**仅在活体被采信时** `progressBuffer.remove(id)`，缓冲被采信时保留样本供紧随其后的第二次落盘复用 |
| `app/src/test/java/com/atomcode/androidplayer/session/SessionPersistenceTest.kt` | +2 用例（13 → 15） |

保持不变的不变量（**别在后续轮次当成新问题**）：

- 读不到有效位置 → 返回 `null`，调用方**不许动**既有记录（`PlaybackPositionStore.save`
  对 `pos <= 0` 是**删除**语义）；
- 活体"半可用"（`pos > 0` 而 `dur == 0`，或 ijk 的 `-1`）仍然整对作废、退化到缓冲——
  这条由既有用例 `falls back to buffer when live duration unknown but position nonzero` 守着。

## 三、已知取舍

用户**向后拖动超过 1s** 后、在下一次进度 tick（≤500ms）刷新缓冲之前就退后台，活体会被
误判陈旧、落盘成拖动前的位置。代价上限是"刚放弃的那段拖动"，远小于旧判据的
"整段进度清零"；缓冲只由 tick 写入，而 UI 的 seek 是直接打给 `host.kernelRef.seekTo`
（不经过会话层），不侵入那条调用链就无法消掉这个窗口——属结构性改动，不在本轮范围。
若将来把 seek 收口到会话层，正确做法是在 seek 时就地刷新/作废缓冲样本。

## 四、验证与未验证

**已验证**（容器内真跑）：

- 环境：Debian 13 + JDK 21.0.13.1+2(Temurin) + Android SDK platform 36 / build-tools 36.0.0 +
  Gradle 8.11.1（wrapper 走仓内配置的腾讯镜像）+ AGP 8.9.1 / Kotlin 2.2.10。
- `./gradlew testDebugUnitTest --rerun-tasks`：**21 文件 / 194 用例，0 失败 0 错误 0 跳过**
  （192 → 194）；`TEST-*.xml` 的 `testsuite.tests` 合计 194。
- 容器出网的两个坑（后人别再踩）：① Gradle 发行包与依赖下载必须显式代理（`GRADLE_OPTS` /
  `JAVA_TOOL_OPTIONS` 带 `-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=<egress>`），
  Java 不读 `https_proxy` 环境变量；② Robolectric 4.16 首次要下 `android-all-instrumented`，
  不给测试 JVM 代理就会 `MavenArtifactFetcher ... ConnectException` 让 4 个 Robolectric
  测试类**整类 FAILED**——那是环境红，不是代码红。

**未验证**（如实说明）：

- 模拟器 / 真机 onStop 端到端：容器无 `/dev/kvm`、CPU 无 `vmx`、未装 emulator 包，
  AVD 冒烟跑不了。R64 的三条读数（141 / 170 / 352ms）本轮**没有复现**，
  所以"活体读数为什么在 onStop 瞬间退回起播值"这一**根因仍未定位**：
  R65 已静态排除 `saveProgressNow → persistCurrent → choosePersistPosition` 链上的逻辑缺陷，
  并留下插桩方案（`persistCurrent` 入口打 livePos / bufferedPos / kernel identityHashCode +
  `dumpsys media_session`），本轮仍未执行。
- 本轮修的是**后果侧**：无论根因落在 `MediaController.currentPosition` 的语义、
  旧实例快照，还是模拟器合成行为上，只要活体读数落后于已经观测到的进度，就不再采信它。
- 复验方案（需真机或带 KVM 的机器）：先 `am force-stop` 再**单次**启动（R65 教训：
  反复 `am start` 叠多实例会伪造"UI 冻结/旧会话"假象）；播放 20s 后 HOME，比对
  prefs 里的断点值、`dumpsys media_session` 的 position 与播放历史列表首项。

## 五、账目

- 修复：**1 项 P1**（R64 挂账 2 结项），无新增 P0/P2；门禁判定逻辑与历史轮次笔记未改。
- 测试：**192 → 194**（`SessionPersistenceTest` 13 → 15）。
- 未跑的门禁：`lintDebug` / `assembleRelease` / `-Pkernel=ijk` 变体与模拟器冒烟——本轮只做
  `testDebugUnitTest`，其余按任务范围与容器能力留待有 SDK/AVD 的环境。
