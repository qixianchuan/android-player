# R43 · Compose 迁移查证（决策：暂缓）

> 2026-09-12 · V1.6 工程质量冲刺 · 候选池"Compose 调研"销账。
> 结论先行：**暂不迁移，保持 View 体系**；触发条件与复评清单见 §四。

## 一、media3-ui-compose 现状（1.11.0，随我们已升级的版本提供）

| 事实 | 来源 |
|---|---|
| `media3-ui-compose`（状态持有器 + PlayerSurface/ContentFrame）与 `media3-ui-compose-material3`（现成 Player Composable）均可用 | developer.android.com/media/media3/ui |
| 官方原文：两个 Compose 模块 **"not yet at parity with the media3-ui"** | Media3 UI modules 概览页 |
| 1.11 新增：Player 内容槽（top/center/bottom/errorOverlay）、PlayerDefaults、手势进度条、PlayerPool 短视频预加载 | Media3 1.11 发布博客 |
| demo-compose 官方示例全程未包 AndroidView，纯 Compose 可行 | Compose 入门页 |

## 二、本项目迁移成本盘点

| 现有资产 | 迁移牵连 |
|---|---|
| `PlayerView` + 自研 `MediaControllerView`（手势/进度/工具面板桥接） | 控制器整套重写；PlayerView 的 controller 约定换成 Compose 状态持有器 |
| `EffectRenderView`（OpenGL 滤镜，直接持有渲染面） | PlayerSurface 封装的是 SurfaceView/TextureView，滤镜链需重新接线 |
| `FloatWindowController`（悬浮窗内嵌 PlayerView，R38 刚收口） | 悬浮窗里再放 ComposeView 需 CompositionOwner，复杂度上升 |
| `PipController`/`CastSessionController` | 与 UI 体系无关，不受影响 |
| 内核层 `PlayerViewAttachable`（R38 统一签名） | 签名按 PlayerView 设计，Compose 侧需新扩展点 |

结论：迁移 = 重写控制器 + 重接滤镜渲染 + 悬浮窗改造，三处都是刚稳定下来的代码，**当前收益（声明式 UI）抵不过重写风险**，且官方自己承认未对等。

## 三、可即插的部分（后续按需单独引入）

`media3-ui-compose` 的**状态持有器与 UI 解耦**，不动 UI 体系也能吃到：

- `rememberPlayPauseButtonState` / `rememberProgressState` 等：若控制器逻辑要下沉复用，可引入
- `PlayerPool` + `rememberPooledPlayer`（1.11 新增）：若做短视频流信息页，这是现成方案

即：依赖可以加，View 主体不换。

## 四、复评触发条件（满足其一再启动）

1. media3 官方宣布 ui-compose 与 media3-ui **对等**（跟踪 release notes）
2. 需要全新页面且以信息流/短视频形态为主（PlayerPool 场景直接用 Compose 起）
3. 项目决定做整体 Compose 化（届时连同 R38 遗留的"MainActivity 1345 行"一起重排）

## 五、销账

- 候选池"Compose 调研"→ 已销账（本文档）
- ROADMAP V1.6 R43 勾选；V2.0 候选池保留"Room 数据层 / 弹幕 / DRM"
