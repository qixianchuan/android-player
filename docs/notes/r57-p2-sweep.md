# R57 · P2 集中清扫 + README 纠偏（2026-09-22）

> 销 R52 走查报告 §五"P2"批次中可纯代码修的四项 + 文档措辞两项。测试网 81 → 83。

## 修复清单

### ① StreamTypes.guessSubtitleMime 两处（P2）

- **未知扩展一律当 SRT**：`.ass/.ssa` 会被按 SubRip 解析成乱码字幕；改返回 `null`
  （`resolveSubtitleMime` 同步改可空，`subtitleMimeType` 本就可空，media3 侧 `?.let`
  自动跳过——null 时不设 MIME 交 Media3 内容探测）
- **MIME 未剥参数**：`text/plain; charset=utf-8` ≠ `"text/plain"`，带参数的
  text/plain 漏过兜底；先 `substringBefore(';').trim()` 再判定

### ② AudioFx Equalizer 优先级（P2）

构造传 0（官方约定 0=最低）——同 session 其他音效引擎可抢占控制权；改 15（UI 控制最高）。

### ③ AB 循环跨项残留（P2）

`loopPointA/B` 绑定旧项时间轴，切项后残留会形成错误循环区间；`onMediaItemChanged`
换项（uri 变化）时重置三点。

### ④ settings.gradle 镜像 content 限定（P2，供应链）

阿里云 jcenter 镜像加 `includeGroup("tv.danmaku.ijk.media")`——无限定镜像可应答任意
构件坐标，是劫持面。**坑**：`includeGroup` 是精确匹配非前缀——首版写 `tv.danmaku`
把四个 ijk 构件全挡掉（assembleDebug 找不到依赖直接失败），必须写完整组名。

### ⑤ README 纠偏（P3）

- "下载（暂停/恢复/删除）"→ 实际是全量语义（R52 已记），改"删除管理 + 任务列表重试"
- 目录树注 "V0.1~V1.7 / R1~R45" → "V0.1~V1.8 / R1~R56"

## 复核后不改的项

- **ReconnectPolicy 位移钳位**：计划修"硬编码 3 与 MAX_ATTEMPTS 耦合"，读现场发现
  R49 review 已重构（`liveConfirmed` 签名 + 负数 shl 守卫 + `coerceIn(0,3)`），覆盖了
  该问题——不重复改。教训再证：动手前重读现场，计划基于过时版本会做无用功。

## 验证

- `assembleDebug + testDebugUnitTest + lintDebug` 三连全绿，83/83（StreamTypesTest +2）
- 首跑失败即④的组名问题——门禁的价值实录：限定写错立刻暴露，而不是等某天依赖神秘失踪
