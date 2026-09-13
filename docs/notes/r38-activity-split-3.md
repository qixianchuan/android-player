# R38 · MainActivity 拆解（三）：小窗 / Cast / PiP 控制器

> 2026-09-12 · V1.5 架构健康续（R36 真机冒烟推迟后的代码侧延续）。
> 主题：把 R34/R35 之后剩下的三个纯 UI 关注点拆出 Activity，Activity 只留装配与生命周期转发。

## 一、抽出的三个控制器（ui/ 包）

| 控制器 | 收口内容 | 行权 |
|---|---|---|
| `FloatWindowController` | WindowManager 悬浮窗创建/移除、拖动坐标、单击回前台、渲染转移（enter/exit/destroy） | 悬浮窗全部状态（floatMode/floatRoot/拖动坐标） |
| `CastSessionController` | CastContext 能力探测、SessionManagerListener 全量回调、onStart/onStop 监听注册注销 | 会话事件 → 时机（Host 回 Activity 执行 enterCast/exitCast） |
| `PipController` | supportsPip 探测 + autoEnterEnabled 参数计算下发 | PiP 参数计算（回调 onPictureInPictureModeChanged 是 Activity 自身方法，留 Activity） |

设计取舍：
- **Host 接口只用于 CastSessionController**——它的回调需要 Activity 的 session/渲染资源，必须外抛；
  小窗与 PiP 自包含（单击回前台用 `activity.startActivity` 即可，不引回调样板）。
- **`castMode` 留在 Activity**：它是纯 UI 状态（截图禁用、onStop 不断开），不属会话事件流。

## 二、顺带闭环：PlayerViewAttachable 可选扩展接口

拆小窗前发现三处 `when (k) { is Media3ControllerKernel -> attachPlayerView; is IjkPlayerKernel -> attachPlayerView }`
两分支完全相同——因为两内核各自定义了 `attachPlayerView` 且**签名还不一致**（Media3 可空 / ijk 非空），
UI 层只能类型分叉。按 06 草案 §四"差异能力走可选扩展"（MuteSelectable 同款）新增
`PlayerViewAttachable.attachPlayerView(view: PlayerView?)`：
- ijk 参数改可空 + `null -> attachSurface(null)` 解绑语义
- MainActivity 三处 `when` 分叉 + `attachRender` 全部收敛为 `(k as? PlayerViewAttachable)?.attachPlayerView(...)`
- 内核类型 import（IjkPlayerKernel/Media3ControllerKernel）从 MainActivity 移除（EQ 探测一处改全限定名）

## 三、验证

- `assembleDebug` + `testDebugUnitTest`（20/20）全绿
- MainActivity：1513 → **1345 行**（-168）；旧符号（floatMode/floatRoot/castContext 裸引用/sessionManagerListener/updatePipParams）零残留
- 行为保持：小窗互斥 PiP 的判定改为 Activity 从 `floatController.floatMode` 读取后传入
  `pipController.update(playing, floatMode)`——PiP 不反向依赖小窗控制器

## 四、已知取舍 / 遗留

- **PiP 的 floatMode 由调用方传入**而非 PipController 自己读小窗状态：避免 ui/ 控制器间横向依赖，
  代价是调用方需记得传（当前 3 处调用点）。
- 08 文档 R35 的"MainActivity ≤ 500 行"目标仍未达（现 1345 行）：剩余大头是
  工具面板/滤镜对话框/收藏/历史/下载管理等对话框装配逻辑，属"UI 编排"而非可独立测试的关注点，
  继续拆收益递减——留待 V2.0 候选池评估（Compose 迁移可一并重排）。
- R39（Robolectric 查证 + PositionStore >95% 清除规则用例）为 V1.5 下一轮。

## 后记（2026-09-13）

- 本文撰写时的"现 1345 行"已非现状：R45 走查完成拆解四（`ui/PlayerDialogs`，13 个
  对话框/面板收口）与拆解五（`ui/LibraryAdapters`），MainActivity 降至 **约 932 行**，
  拆解过程中的 lint baseline 搬移与 @UnstableApi 边界取舍见
  [r45-code-review.md](r45-code-review.md) §9。
- 本轮引入的 `exitFloat` 漏回接主 PlayerView 黑屏回归，已在评审后修复（commit 5501352）；
  对应真机验收项见 [release.md](release.md) "R45 走查后的真机验收项"。
