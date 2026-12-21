# R74 · 历史标题修复 + PlayerDialogs 拆解 + 纯逻辑单测（2026-12-18）

> 建议路线第三轮（R73 冒烟扩展之后）。**代码轮：不改版本号（versionCode 3 / versionName 1.3.0）。**
> 三件事：① 修 R73 冒烟实测发现的历史标题数字 id 缺陷（贯通历史/收藏/队列）；② `ui/PlayerDialogs.kt` 648 行按职责拆为
> 门面 + 6 个实现文件 + 纯逻辑（`PlayerDialogLogic` / `EffectScale`）；③ 补 28 条纯 JUnit 单测。
> 指标：源码 **58 文件 / 8217 行**（+9 文件 / +278 行）；MainActivity **844 → 846**；单测 **20 文件 / 187 用例**（+2 文件 / +28 例）；lint baseline **68 不变**。

## 一、历史标题缺陷修复（R73 冒烟发现的遗留）

- **现象**：本地视频历史列表显示 `1000000058（断点 0:07）` 而非 `androidplayer-smoke.mp4（断点 0:07）`。
- **根因**：`PlaybackSession.recordHistory` 以 `mediaId.substringAfterLast('/')` 当标题；本地视频 `mediaId` 是
  `content://media/external/video/media/<numericId>`，末段即 MediaStore 数字 id。同一写法还在收藏添加、旧版队列标签里各有一份。
- **修法**（结构性收口，不再各写一份）：
  - 新增 `util/MediaTitleResolver.kt`（73 行）：解析优先级 **显式标题 → `content://` 按 URI 查 `MediaStore.MediaColumns.DISPLAY_NAME` → 回退 URI 末段**
    （回退先去 `?query`/`#fragment`；查询异常/无权限吞掉回退，标题失败不影响播放）。核心决策抽 `resolveWith(mediaId, preferredTitle, lookup)`（纯 JVM 可测）。
  - `KernelMediaSource` 增可选字段 `title: String? = null`；`MainActivity.onLocalVideoSelected` 用 `LocalVideo.name` 给整组队列每个 source 填标题；
    `PlaybackSession.playUrl(url, mimeType, title?)` / `playPlaylist` / `onMediaItemChanged` 透传 `source.title`；
    `PlaybackSession` 新增 `currentMediaTitle`，`recordHistory` 统一走解析器后 `saveMeta`。
  - 收藏/工具面板：添加收藏用 `session.currentMediaTitle`（空白时走解析器），不再手写 `substringAfterLast`；
    队列对话框标签用 `source.title` 优先；历史/收藏**存量旧记录**若标题为纯数字，显示层按 `mediaId` 重查 `DISPLAY_NAME`（只改显示，不改写存储；
    该条下次播放时 `recordHistory` 会把真标题写回 meta）。
  - **冒烟回归收紧**：`tools/emulator-smoke.ps1` S9 从"只匹 `（断点 M:SS）`"恢复为**同时锁文件名 + 断点**（`androidplayer-smoke.mp4（断点 0:07）`）。
- **验证**：phone debug + media3 release 两组冒烟 S9 均显示 `androidplayer-smoke.mp4（断点 0:07）`；`MediaTitleResolverTest` 11 例守住优先级/异常回退/query-fragment 剥离/数字 id 识别。

## 二、PlayerDialogs 拆解（648 → 门面 92 + 6 实现 + 纯逻辑）

| 新文件 | 行数 | 职责 |
|---|---|---|
| `ui/PlayerDialogs.kt` | 92 | **门面 + Host 契约**（公开 API 全部保持不变；MainActivity 接线零改动） |
| `ui/EffectDialog.kt` | 90 | 滤镜参数面板（亮度/对比度/饱和度/色温/镜像/复位/关闭） |
| `ui/ToolsDialog.kt` | 195 | 工具面板（AB 循环/逐帧/截图/静音/收藏/字幕样式/崩溃日志入口）；PixelCopy 截图 |
| `ui/EqualizerDialog.kt` | 88 | 均衡器逐频段 SeekBar（AudioFx.safeCall 收口不变） |
| `ui/FavoritesDialog.kt` | 76 | 收藏管理（新增旧版数字标题显示修复） |
| `ui/PlaybackOptionDialogs.kt` | 81 | 播放队列 / 轨道 / 倍速选择（队列标题用 `source.title`） |
| `ui/CrashLogDialog.kt` | 123 | 崩溃日志查看/分享/清除 + 单线程读盘 executor（`release()` 委托回收） |
| `ui/PlayerDialogLogic.kt` | 77 | **纯逻辑**：`formatTimeMs` / `frameStepTarget`（含直播 `duration<=0` 门卫）/ `loopToggleAction` / `screenshotFileName` / `formatFrequency` / `formatBandLevel` / `speedLabel` / `speedCheckedIndex` / `crashLogLabel` + `EffectScale` 刻度换算 |
| `ui/DialogSupport.kt` | 9 | 共用 `AppCompatActivity.toast(resId)` |

- 拆后 9 文件合计 831 行（较原 648 行 +183，为文件头/import/拆出 KDoc 与纯逻辑所增；行为保持不变，公开入口逐一对照）。
- 文案资源化小补：崩溃日志读取失败占位 `"(读取失败)"` → `strings.xml` 的 `crash_read_failed`（126 → **127 条**）。

## 三、测试与验证（全部在最终代码上重跑）

| 项 | 结果 |
|---|---|
| `testDebugUnitTest` | **20 文件 187 用例 0 失败**（新增 `util/MediaTitleResolverTest` 11 例、`ui/PlayerDialogLogicTest` 17 例；纯 JUnit，不依赖 Android Context） |
| `lintDebug` | **0 errors / 0 warnings**，baseline **68 不变**（拆分/新增文件未引入新告警，也未失配） |
| `assembleDebug` | BUILD SUCCESSFUL（22.9MB）；**debug 冒烟 PASS=12 FAIL=0，83s**（`build/emulator-smoke/20261218-085654/`：S3 TotalTime=1492ms、S9 `androidplayer-smoke.mp4（断点 0:07）`、S10 pos=7271ms） |
| `assembleRelease`（media3，R8 签名） | **4,460,439 B**；**release 冒烟 PASS=12 FAIL=0，82s**（`build/emulator-smoke/20261218-085926/`：S3 436ms、S9 文件名+0:07、S10 pos=7311ms） |
| `assembleRelease -Pkernel=ijk` | BUILD SUCCESSFUL（**18,854,982 B**）；跑完后已重建默认 media3 release，工作区保留 media3 产物 |
| `pwsh tools/docs-check.ps1` | 同步台账后 **PASS=19 FAIL=0 SKIP=0** |

> 中途曾先跑过一轮 debug/release 冒烟（`20261218-084858` / `20261218-085149`），随后补了"存量旧记录数字标题显示修复"
> （`LocalLibraryController` / `FavoritesDialog`），因此最终代码上的五道门禁与两组冒烟均已**重跑**，上表为最终结果。

## 四、边界与后续

- 历史/收藏旧记录的显示已按 `mediaId` 重查 `DISPLAY_NAME`，但不批量改写 SharedPreferences（下次播放该条会把真标题写回历史 meta）；若 MediaStore 权限被拒/文件已删，回退数字 id 属预期兜底。
- 仍未做：全仓硬编码中文系统性资源化（本行原记「219 处」无法按字面量口径复现；2026-12-21 R75 复测：main 源码**非注释行、引号内含中文**为 **17 行 19 处**，其中用户可见 18 处、日志 1 处——命令与清单见 [r75-status-granularity.md](r75-status-granularity.md) §三）；Linux 跨平台冒烟实跑；Gitee 流水线实核。
- 下一步候选：R75 文案资源化（优先用户可见：MainActivity 字幕颜色名、DownloadController/IjkPlayerKernel 提示语）与可访问性/焦点补齐；或按需做 ijk 基础冒烟。