# R61 · V2.0 候选池快查（四项一次算清账，2026-09-23）

> 候选池四项（Compose / 弹幕 / DRM / Room）逐项快查，给下一期规划打底。
> 查证手段受限说明：developer.android.com 与 github.com 本机不通，官方文档类结论
> 以 r43 引用的官方原文为准并标注"待复核"；代码类结论用 maven 元数据 / jar 清单 / javap 实证。

## 1. Compose 迁移复评 → **维持暂缓**（r43 三条件未满足）

- 1.11 生态**已就绪**：`media3-ui-compose`（PlayerSurface/ContentFrame）与
  `media3-ui-compose-material3`（Player/MiniController/buttons 全套）均已发布（本次
  maven 元数据 + jar 清单实证），r43 §三"可即插部分"（buttons 状态持有器）成立；
- 但 parity 未确证（官方原文"not yet at parity"引自 r43，本轮无法在线复核最新表述，
  保守维持假设）；信息流/短视频需求不存在；整体 Compose 化无新决策；
- 成本侧不变：控制器 561 行重写 + EffectRenderView 重接线 + 悬浮窗改造；
- **行动建议**：无。buttons 状态持有器在手势改造时按需单独引入。

## 2. 弹幕 → **降级为长期项**（依赖链受阻实证）

- DanmakuFlameMaster 三渠道（repo1 / aliyun public / jitpack metadata）**全 404**：
  原发布在已死的 jcenter，JitPack 构建链又依赖 github 源码（本机网络不通，CI 也不通）；
- 备选：自绘弹幕（Canvas overlay + 对象池 + 碰撞算法）约等于重写一个小渲染引擎，
  成本远超一个"学习型播放器"该在此处投入的比例；
- **结论**：候选池保留但降级；若未来有硬需求，优先评估"自带弹幕数据的内置源"
  （本地弹幕 JSON + 自绘），绕开依赖链问题。

## 3. DRM → **API 可用，成本在资产**（低优先）

- Media3 1.11 全套 DRM 会话类在场（`ClearKeyUtil` / `DefaultDrmSession*`，
  jar 清单实证）；ClearKey 不需要 DRM 服务器 license（本地 JSON 响应即可）；
- 真实成本：制作加密资产（shaka-packager 打包 + clearkey 响应文件）+ DRM 事件 UI——
  是一条完整专题，演示价值（学 DRM 流程）与用户价值（本地播放器几乎用不到 DRM）不匹配；
- **结论**：保留候选池，排期建议=最后。

## 4. Room 数据层 → **维持未触发**（引用 v0.8-search-notes 的推翻条件）

- 触发条件（媒体量万条级 / 跨设备同步）均未出现，维持。

## 排期建议（给下一期规划打底）

候选池四项快查后，**可排期的正向项**只剩：
1. 真机全功能冒烟（§1，需真机）；
2. 崩溃上报通道（§5 后半，需定上报目标）；
3. 深水区自研项（音画偏移 / ijk 播放器级功能扩展）按需评估。
项目已进入"功能完备、以质量与验证为主"的阶段——规划重心从"加功能"转向
"真机回归 + 混淆开启回归（R37 遗留）+ 候选池按需启动"。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-23 | R61 初稿：候选池四项快查（Compose 维持暂缓/弹幕降级长期/DRM 低优先/Room 未触发）+ 排期建议 |
