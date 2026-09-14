# R49 代码走查报告（V1.8 R47/R48 增量审查，2026-09-14）

> 范围：`6853f81`（R46 文档轮）之后的 3 个提交 —— R47/R48 代码修复（`0259e91`）与两次文档同步
> （`0e1bca1` / `c8b49dd`）。方式沿用 R45 口径：**不问"代码丑不丑"，只问"宣称的功能是否真的可达、
> 修复是否闭环、有没有引入回归"**，逐行对比 diff 并回读上下文，最后跑编译与测试复验。

## 结论速览

R47/R48 的**方向正确**（两项 R45 遗留建议确实被处理），但 R47 的手工编辑过程**误删了两行关键语句**，
引入 1 个 P0 资源泄漏与 1 个 P1 功能失效——两者都整好落在 R47 自己声称"保留"的行为面上。已全部修复。

| # | 严重度 | 问题 | 影响面 | 处置 |
|---|---|---|---|---|
| D1 | **P0** | `doPrepare` 丢失 `releasePlayer()` | 换源/列表切集/连播/重连 6 个调用点全部泄漏 native 播放器实例 | 已修 |
| D2 | **P1** | `currentSource` 丢失赋值（仍被重连路径读取） | 单项播放（无队列）的直播重连永久失效 | 已修 |
| D3 | P3 | `ReconnectPolicy.nextDelay` 负 attempt 未防御 | 负数移位溢出 → 返回负延迟，退避失效 | 已修 + 补用例 |
| D4 | P3 | `ReconnectPolicyTest` 存在断言完全相同的重复用例 | 覆盖虚高（同一断言测两遍） | 已修 |
| D5 | P2 | CI `gradleVersion: '8.9'` 与项目基线冲突 | AGP 8.9.1 要求 Gradle ≥ 8.11.1，CI 可能直接起不来 | 已修 |

## 详细发现

### D1（P0）· `doPrepare` 丢失 `releasePlayer()` —— 每次换源泄漏一个原生播放器

**证据**（三重独立证据一致）：

1. `git show 6853f81` 的 `doPrepare` 开头（114~117 行）原有：
   ```kotlin
   // 换源前先释放旧实例（ijk 实例不可复用，官方推荐 reset/release 换新）
   releasePlayer()
   currentSource = source // R40：重连快照（单项路径 playlist 为空时回退用）
   ```
2. 当前 HEAD 的 diff 把这两行标为删除（`-`），只新增了 `if (!keepLiveFlag) liveConfirmed = false`；
3. 新增文档 `v1.8-live-gate.md` 只描述"新源重置标志"，**没有任何"取消释放"的意图表述** →
   判定为编辑事故（加参数时把相邻两行一起替换掉），非有意设计。

**影响**：`doPrepare` 共有 6 个调用点（`prepare` 换源、`setPlaylist`/切集/上下集/选中项、连播自动切下一项、
`reconnectRunnable` 重连）。丢失 `releasePlayer()` 后每次都 `IjkMediaPlayer()` 新建实例直接覆盖 `player` 字段，
旧实例的 native 解码器、native 内存与 Surface 引用**永不释放**：

- 本地列表整组连播：**每切一集泄漏一个原生播放器**（长列表播放必然 OOM / native 崩溃）；
- 每次网络重连同样泄漏（每次重连新建）；
- 附带：`stopPolling()`/`removeCallbacks(reconnectRunnable)` 也在 `releasePlayer()` 里，一并丢失
  （轮询因 `startPolling` 有 `if (polling) return` 守卫而未叠加，见"确认不是问题"清单）。

**修复**：恢复两行（保留 R47 的 liveConfirmed 逻辑），并加注释说明事故点。

### D2（P1）· `currentSource` 丢失赋值 —— 单项路径直播重连失效

**证据**：`grep -n "currentSource"` 现只剩三处 —— 声明（L49）、注释（L222）、**读取（L224）**。
自 R40 引入以来唯一的赋值点（即 D1 中删除的第二行）消失 → 该字段恒为 `null`。

**影响**：`reconnectRunnable` 的取源表达式为 `playlist.getOrNull(playlistIndex) ?: currentSource`。
单项播放（直接输入 URL / 播放单个本地视频，`playlist` 为空、`playlistIndex = -1`）时左侧恒 `null`，
右侧也恒 `null` → **R40 为单项直播流做的重连在真实单项场景下永不触发**（R47 声称的"重连路径保留
直播确认"实际上没有源可重连）。这与 R47 想修的"点播误重连"是两个方向的问题，一修一破。

**修复**：随 D1 一并恢复赋值。

### D3（P3）· `ReconnectPolicy.nextDelay` 负 attempt 会算出错延迟

```kotlin
val delay = BASE_DELAY_MS shl attempt.coerceAtMost(3)   // 旧
```
`attempt = -1` 时 `coerceAtMost(3)` 仍是 `-1`，Kotlin 的 `shl` 按 `（n and 63）` 取模 →
等价 `shl 63` → `Long.MIN_VALUE` → `coerceAtMost(8_000)` 保持负数 → 调用方 `postDelayed(负数)` 立即执行，
指数退避失效。实际调用路径 `reconnectAttempt` 由 0 递增、暂时取不到负值，属**纯函数契约健壮性**问题。

**修复**：`attempt.coerceIn(0, 3)`，并补负 attempt 用例。

### D4（P3）· 测试用例断言重复

R47 把 policy 签名从 `durationMs: Long` 改成 `liveConfirmed: Boolean` 后，`unset state never reconnects`
与 `vod never reconnects` 两条用例的断言**逐字相同**（都是 `nextDelay(0/2, false)`）——因为三分态
（未知/点播/直播）在 boolean 入参下被压缩成两态，"确认点播"在本层不可表达。

**修复**：删除重复用例，保留一条并在注释里点明"点播与未知态在本层同表现，区分在内核层"；
新增负 attempt 用例补足数量与覆盖（净 5 用例，全部有区分度）。

### D5（P2）· CI gradle 版本与项目基线冲突

两条流水线均为 `gradleVersion: '8.9'`，而项目 wrapper 为 8.11.1、AGP 8.9.1 **要求 Gradle ≥ 8.11.1**。
R48 刚给 CI 加上的 release 门禁，若在该 Gradle 版本下执行会因 AGP 启动检查直接失败——
**门禁"加了但跑不起来"**，正属 R45 走查关注的类别。

**修复**：两条流水线改 `8.11.1`，加注释说明"实际版本以 wrapper 为准"，避免下次再漂。

## 已核查、确认不是问题的项（避免误报）

- **轮询叠加**：`doPrepare` 丢失 `stopPolling()` 后不会造成进度事件翻倍——`startPolling` 有
  `if (polling) return` 幂等守卫，`pollRunnable` 始终读 `player` 字段（新实例）。
- **release 路径仍有释放**：`release()` 内仍调 `releasePlayer()`，故"退出播放"路径未泄漏，
  泄漏只发生在"换源/连播/重连"路径（D1 的精确边界）。
- **`liveConfirmed` 生命周期**：`release()` 不重置该标志无实际影响——下次 `prepare` 必经
  `doPrepare(keepLiveFlag=false)` 重置。
- **R47 的核心修复本身正确**：`onPrepared` 内 `runCatching { p.duration <= 0L }.getOrDefault(false)`
  异常时保守视为非直播；`onError` 仅在 `NETWORK` 类且 `liveConfirmed=true` 时退避——"点播起播失败
  不再被静默重试"这一目标达成（待 D1/D2 修复后才与其他行为共存）。
- **CI 的 `assembleRelease` 不会因缺签名失败**：`build.gradle.kts` 对 `local.properties` 有
  `exists()` 保护且签名注入是条件式的，CI 上产出未签名 APK 属预期（R48 注释已说明）。
- **releases 的 R8 归档**：mapping.txt 归档只是 `release.md` 里的约定，无构建脚本副作用，
  CI 上不会因目录缺失失败。

## 未修复项（建议，留后续轮次）

1. **`liveConfirmed` 判定的时序边界**：`p.duration` 在 `onPrepared` 时刻读取，个别容器
   （moov 后置的 MP4）可能尚未给出时长 → 点播被误判为"确认直播"，网络错误时会重连而非上抛。
   概率低、危害小（比修复前更好），建议真机冒烟时留意；若要根治可在首次 `onInfo`
   拿到时长后二次确认。
2. **`onCompletion` 连播路径**（L168）也走 `doPrepare`，修复 D1 后行为已正确；
   但该路径与 `setPlaylist` 的 index 管理重复，可考虑后续合并（结构问题，非缺陷）。
3. R45 遗留清单其余项（真机冒烟 / 崩溃上报 / 轨道粒度）仍开放，与本轮无关。

## 验证记录

| 命令（隔离缓存 + daemon 模式） | 结果 |
|---|---|
| `gradle assembleDebug` | **BUILD SUCCESSFUL** in 1m34s（39 任务：3 executed / 36 up-to-date），APK 35.8MB |
| `gradle testDebugUnitTest` | **BUILD SUCCESSFUL** in 1m26s，**8 文件 57 用例 / 0 失败 / 0 错误**（ReconnectPolicyTest 5 用例含新增的负 attempt 用例全过） |

### 环境发现（本轮副产物，重要）

本机构建又踩到新的环境坑：**`--no-daemon` 模式下 Gradle 的 single-use daemon 会在约 2 分钟时被沙箱杀掉**
（表现为：日志无任何错误、退出无信息、**固定 2m1s** 中断；日志显示死点随重跑逐次推进——
`dataBindingMergeDependencyArtifacts` → `dexBuilderDebug`）。排查过的排除项：

- 系统内存充足（空闲 45GB / 总 63.6GB）、无残留 java 进程 → 非 OOM；
- 换全新 GRADLE_USER_HOME（仅重建 transforms）同样在 2m1s 被杀 → 非缓存损坏；
- `gradle help`（仅配置阶段）9 秒通过 → 配置阶段正常，问题在执行阶段；
- **改用 `--daemon` 后完全正常**（1m34s 完成全量构建）。

**结论：本机构建模板中的 `--no-daemon` 改为 `--daemon`**（已同步 09 §四）。这条经验对后续所有轮次有效。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-14 | 初稿（R49）：审查 V1.8 R47/R48 增量，发现并修复 2 个高严重度回归（P0 泄漏 / P1 重连失效）+ 3 个中低严重度问题；沉淀 `--daemon` 构建环境结论 |
