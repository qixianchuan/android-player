# R50 · 遗留清单收口（三项已解决，一项仍需真机）

> 2026-09-14 · 处理 [09-架构总览 §八](../learning/09-架构总览与模块地图.md) 遗留清单中"当前能解决"的条目；
> 需要真机的项（R36 真机全功能冒烟）保持开放，不动。

## R50a · 崩溃日志脱敏（销 §5）

**原问题**：崩溃栈原样落盘（含 `/data/user/0/...`、宿主 `C:\Users\<name>\...` 路径），
将来接上报通道会带出设备级标识。

**做法**（`util/CrashRedactor`，纯函数可测）：**只掩设备级标识，保留定位线索**——
- `/data/user/<n>/` → `/data/user/<id>/`，`/storage/emulated/<n>/` → `/storage/emulated/<id>/`
- `C:\Users\<name>\` → `C:\Users\<user>\`
- **有意不处理**包名与文件名：公开信息，且是排障关键线索

`PlayerApp` 落盘前调用（`CrashRedactor.redact(Log.getStackTraceString(throwable))`）。
测试 6 用例（多用户号/二级用户/外部存储/宿主用户名/`/data/data` 原样/无标识文本原样）。

## R50b · 轨道粒度细化（销 §6）

**原问题**：同语言多编码档音轨（AAC 立体声 / AAC 5.1）展示名完全相同 → 被折叠成一条，
用户选不到 5.1 或高码率档（r45 走查 §7）。

**做法**（`TrackSelectionMapper.labelOf`）：音轨展示名附**声道布局 + 码率**
（`en · 立体声 · 128kbps`、`en · 5.1 · 384kbps`）；声道映射 1/2/6/8 → 单声道/立体声/5.1/7.1，
其余 `n声道`。展示名因此有区分度 → 逐条展开可选；**展示名仍完全一致时保留折叠兜底**
（避免无法区分时 UI 刷屏）。

**javap 离线查证（1.11 实测）**：`Format.Builder` **无 `setBitrate`**，只有 `setAverageBitrate` /
`setPeakBitrate`；读取侧 `Format.bitrate` 字段仍在（写入 average 即等价）。第一次编译即因此报
`Unresolved reference 'setBitrate'`，按 javap 结果修正。
测试 +2 用例（可区分则展开且 trackIndex 精确；label 带声道/码率；缺失时退回纯语言）。

## R50c · 直播判定的时序边界（销 R49 未修复项 1）

**原问题**：`liveConfirmed` 是 `onPrepared` 时刻的快照；moov 后置的 MP4 在该时刻时长尚未就绪
（读到 0）→ 点播被误判为直播，网络错误时会静默重连而不是上抛 UI。

**做法**：判定抽成纯函数 `ReconnectPolicy.isLiveStream(preparedOnce, durationMs)`，
语义为"**prepared 之前恒非直播**（R47 核心不回退）+ prepared 之后按实时时长判定"；
内核持有 `preparedOnce`（新源重置、重连保留），并在 **onError 时用实时时长重算**——
若此刻已能读到有效时长即自动纠正为非直播，错误照常上抛。
恢复 `currentDurationMsOrUnknown()`（未就绪/已释放/异常 → -1）。
测试 +3 用例（prepared 前不判直播 / 无时长判直播 / 有则纠正为点播）。

## 仍需真机（保持开放）

- **R36 真机全功能冒烟**：无真机/模拟器手段，仍是唯一硬缺口（release.md 清单未勾）。
  本轮三项均为纯逻辑改动，编译 + 68 用例可覆盖；真机行为回归（尤其 ijk 直播重连路径）并入 R36 统一跑。

## 验证记录

| 命令 | 结果 |
|---|---|
| `gradle assembleDebug testDebugUnitTest --daemon`（隔离缓存） | **BUILD SUCCESSFUL** in 23s；**9 文件 68 用例 / 0 失败 / 0 错误** |

用例变化：57 → 68（ReconnectPolicy +3、TrackSelectionMapper +2、CrashRedactorTest 新增 6）。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-14 | 初稿（R50）：销 §5 崩溃脱敏 / §6 轨道粒度 / R49 遗留 1 时序边界；沉淀 `setAverageBitrate` javap 结论 |
