# R54 · 双内核一致性修复（2026-09-17）

> 销 R52 走查报告 §五"双内核一致性（B）"三组问题。纯代码修复 + 单测验证（81/81 全绿），零真机依赖。

## 修复清单

### ① CastKernel：状态映射缺 PAUSED + 无进度轮询

- **状态映射**：手写映射把 `STATE_READY + !playWhenReady` 映成 `READY`（缺 PAUSED）——
  投屏暂停时 UI 拿不到暂停态（播/停按钮、断点落盘全错）。修复：复用 `Media3EventBridge.stateOf`，
  CastPlayer 本就是 Player 实现，映射与 media3 内核**同源**（单一事实源）。
- **进度轮询**：CastPlayer 不派发周期性进度事件 → 投屏时进度条/AB 循环/断点全静默。
  补 500ms `Handler` 轮询（与 ijk 内核同款机制），`prepare()` 启动、`release()` 停止。

### ② Media3ControllerKernel：playlistSize 手工字段违反契约

`playlistSize` 只在 `setPlaylist` 赋值——单项 `prepare()` 路径不更新，`itemCount` 违反
"单项应 1/-1"契约，`next/previous/selectIndex` 依赖它全部失真。修复：删字段，
三处读点直读 `controller.mediaItemCount`（timeline 由 Media3 自动维护，三项路径同源）。

### ③ IjkPlayerKernel：换源 speed 不重投 + prepare 吞 pause

- **lastSpeed 不跨实例**：ijk 的 setSpeed 只对当前 native 实例生效，换源/重连后
  `currentSpeed()` 返回记忆值而实际是 1.0。修复：`onPrepared` 起播后重投 `lastSpeed`。
- **prepare 无条件置 `pendingPlayWhenReady = true`**：PREPARING 期用户 `pause()` 置 false
  后被覆写吞掉，prepared 一到就自动起播。修复：删覆写（起播语义由 `play()` 置位，
  UI 层 prepare 后总是跟 play()，该语义不受影响）。

## 过程记录

- 三内核状态映射曾有三份手写（ijk/media3-bridge/cast）——本次收口为 bridge 单源后，
  cast 侧的 PAUSED 缺失这类"抄写漂移"今后不可能再发生。
- 轮询机制在 ijk 与 cast 各有一份（各 ~20 行）：下沉为共用组件的收益要到第三个
  使用者出现才划算，暂不抽象（与 R38 "可选扩展接口"同款取舍）。

## 遗留（R52 待办池其余项未动）

- 线程模型契约（`@MainThread` 立约 + ijk 同步/异步二选一）：改动面大，需单独一轮。
- 离线下载 LRU / UI 生命周期 / P2 批次 / README 纠偏——见 r52 报告 §五。
