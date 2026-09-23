# R59 · 官方播放状态转移落地（PlayerTransferState，Media3 1.11）

## 查证（javap 1.11.0 实测）

- `androidx.media3.common.PlayerTransferState`（common 模块）：
  `fromPlayer(Player)` / `builderFromPlayer` / `setToPlayer(Player)`——快照与恢复
  覆盖 **timeline（全队列）、当前项+位置、playWhenReady、倍速、轨道选择参数**；
- `media3-cast`：`CastPlayer.TransferCallback` / `DefaultCastPlayerTransferCallback` /
  `RemoteCastPlayer`（MediaRouter2 转移回调）——cast 模块已为转移铺路；
- 08 文档记录的"PlayerTransferState 未落地"确认：R32 时（1.4.1）该 API 不存在，
  1.11.0 已可用（负向→正向的版本演进，符合"查证先行"预期）。

## 落地（能力探测 pattern 第六次验证）

- 新增可选扩展接口 `kernel/TransferStateSelectable`（export/import，import 需完成
  状态恢复 + prepare，返回成功与否供调用方回退）；
- Media3ControllerKernel（MediaController 也是 Player，快照/恢复同源）与 CastKernel
  （castPlayer 直接受益）双实现；
- `PlaybackSession.castToCurrentStream`：本地内核导出 → CastKernel 导入，**连播中
  投屏不再退化成单项断点重投**（timeline/速度/轨道全带过去）；
- 边界守卫：导出状态含非 http 项（本地 content:// 混入队列）不转移——接收端播不了
  本地文件，回退断点重投；exitCast 保持断点续播（本地侧重建涉及 MediaController
  异步连接的 pending 扩展，收益/成本不匹配，非对称设计记录在案）。

## 坑

- `setToPlayer` 只恢复状态**不触发加载**——目标 player 必须显式 `prepare()`；
- 真机验证项：连播中投屏，确认电视端从第 N 项的断点继续且倍速/队列一致；
  Cast 会话结束时本地侧从断点恢复（现有路径未动）。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-23 | R59 初稿：PlayerTransferState 查证（1.11 可用）+ TransferStateSelectable 双内核实现 + castToCurrentStream 官方转移（混合队列回退断点重投） |
