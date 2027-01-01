# Changelog

> 版本节点以 git tag 为准；迭代细节见 [docs/ROADMAP.md](docs/ROADMAP.md) 与 [docs/learning/](docs/learning/)

## 未发版（R81 R64 挂账 2 销项：onStop 落盘读数，2027-01-01）

> 代码轮，不改版本号（仍在 v1.4.0 之后未发版）。明细见 [R81 落盘判据说明](docs/notes/r81-onstop-persist-staleness.md)。

- **落盘判据**：`SessionPersistence` 从「活体永远优先」改为「**新鲜活体 > 内存缓冲 > 陈旧活体**」——新增公开判据 `isLivePositionStale`（活体比最近一次 500ms 轮询样本落后**超过**容差即陈旧），容差 `LIVE_STALENESS_TOLERANCE_MS = KernelPollingDriver.DEFAULT_INTERVAL_MS × 2` = **1000ms**（从内核轮询默认间隔派生）
- **调用侧**：`PlaybackSession.persistCurrent` **只在活体被采信时才出队缓冲样本**——onStop 是连续两次落盘（`saveProgressNow()` + `releaseKernel()`），改信缓冲时提前出队会让第二次落盘退回陈旧读数；「读不到有效位置仍返回 `null`、不动既有记录」不变量保持
- **用例**：+2（R64 原始数字活体 170ms / 缓冲 19.8s → 断言落 19.8s；容差三点边界 999 / 1000ms 信活体、1001ms 信缓冲）+ **变异验证**（判据改回旧规则恰这两条转红）；`./gradlew testDebugUnitTest` **21 文件 194 用例 0 失败**（192→194）
- **口径**：源码 8383 行 / 59 文件、MainActivity 850、lint baseline 61 均不变；`docs-check` **19/19**。证据等级 B（判据链路静态复核 + 单测实证，未上机复现）

## 未发版（R80 冒烟脚本审查，2026-12-26）

- 修复 `-KeepAppData` 在安装冲突和 S13 中失效的问题；指定序列号仅允许在线模拟器。S11 限回环监听并核对成功响应；S12 按不同分辨率计数。
- 文档检查显式按 UTF-8 读取，修复断链报错及轮次全缺时误通过。见 [R80 回归说明](docs/notes/r80-smoke-review.md)。

## 未发版（R79 冒烟扩面 B2：明文 HTTP + HLS 轨道 + 小窗循环，2026-12-23）

> 候选轮 B 后半（B2）；工具 + 文档轮，未改 Kotlin 源码/布局/版本号（仍在 v1.4.0 之后未发版）。明细见 [docs/notes/r79-smoke-b2-http-hls-float.md](docs/notes/r79-smoke-b2-http-hls-float.md)。

- **`tools/emulator-smoke.ps1` 767 → 1148 行（+381）**：Media3 手机/平板全量分支 **12 → 15 项（S0~S14）**，TV 9 项 / ijk 9 项不变；原 S11「无崩溃」顺延 S14
- **S11 明文 HTTP**：脚本挑空闲端口起临时 Python 静态服务器（`--bind 0.0.0.0 --directory tools`，`-u`），`etUrl` 输入 `http://10.0.2.2:<port>/smoke-sample.mp4` → `btnPlayUrl` → `PLAYING` + 进度推进；服务器日志确认 `GET /smoke-sample.mp4`；`finally` 停服务器
- **S12 HLS 轨道**：`btnPlayHls`（`test-streams.mux.dev`）起播 + 进度推进 → 暂停 → `btnTracks` 打开「轨道」对话框（7 项：自动 / 1280x720 / 320x184 / 512x288 / 848x480 / 1920x1080 / audio）→ 选 `1920x1080` → 窗口数 2→1 确认关闭 → 媒体键 85 恢复 `PLAYING` + 进度推进
- **S13 小窗循环**：清数据后本地起播 → 开播前横滚控制栏记 `btnFloat` 坐标 → 点小窗 → 悬浮窗出现且 `PLAYING` → HOME 后悬浮窗保留、进度继续推进 → 按 `wm size/density` 换算悬浮窗中心点回 → MainActivity 前台、悬浮窗移除、`dumpsys activity top` 确认 `playerView` 可见
- **脚本稳定性修复（非应用缺陷）**：Python 重定向日志用 `FileShare.ReadWrite` 读取；`Get-UiXml` 先删旧 `/sdcard/uidump.xml` 并校验 `dumped to`；`uiautomator` 播放中/暂停偶发 `could not get idle state` → 留证 best-effort，断言改 `dumpsys window` 窗口计数与 `dumpsys activity top` View 层级
- **实测矩阵（debug）**：手机 Media3 **15/15**（212s）、平板 Media3 **15/15**（113s）、TV **9/9**（36s）、手机 ijk **9/9**（57s）
- **门禁**：`testDebugUnitTest` 21 文件 192 用例、`lintDebug` 0/0（baseline 61 不变）、`assembleDebug` 默认 media3 重建 24,072,097 B；`docs-check` 19/19；notes 39→40 篇。候选 A/B1/B2/C 全部完成；Cast 真机 / 弱网仍手工，未跑 release 冒烟/`assembleRelease`

## 未发版（R78 冒烟扩面 B1：ijk 基础起播 + TV 镜像，2026-12-23）

> 候选轮 B 前半（B1）；工具 + 布局资源轮，未改 Kotlin 源码/版本号（仍在 v1.4.0 之后未发版）。明细见 [docs/notes/r78-smoke-b1-ijk-tv.md](docs/notes/r78-smoke-b1-ijk-tv.md)。

- **`tools/emulator-smoke.ps1` 631 → 767 行**：内核自动判定（zip 查 `lib*/libijk*.so`）+ TV 判定（`pm list features` 含 `android.software.leanback`）；S5 后分三路——Media3 手机/平板 12 项、TV 9 项、ijk 9 项；`SYSTEM_ALERT_WINDOW` 安装后预授（为 B2 小窗）
- **TV 镜像实测暴露并修复布局缺陷**：新增 `app/src/main/res/layout-land/activity_main.xml`（276 行，两栏 0.60/0.40）；TV 1080p（sw540dp）此前不命中 `layout-sw600dp` 落竖屏单栏导致 `localList` 0 高、`localHeader`/`cacheBar` 重叠；修复后 TV S4 `752x269px`、`1152 ≤ 1168`
- **冒烟断言适配**：TV 分支 9 项（两栏 + Leanback 入口解析 + DPAD_CENTER 暂停/恢复 + 无崩溃，绕开模拟器 HOME SurfaceView `BufferQueue abandoned` 与媒体键 85 路由问题）；ijk 分支 9 项（播放中 uiautomator 旧无障碍树 → 改 native logcat `FFP_MSG_VIDEO_RENDERING_START` / `ijkmp_pause` / `ijkmp_start` / `FFP_MSG_COMPLETED`）；手机/平板 S7 新增 `Wait-WindowFocused`（API 35 `dumpsys window` 的 `mCurrentFocus`）
- **实测矩阵（debug）**：手机 Media3 **12/12**（81s）、平板 Media3 **12/12**（70s）、TV Media3 **9/9**（36s，`ap_tv_api34`）、手机 ijk **9/9**（55s）
- **门禁**：`testDebugUnitTest` 21 文件 192 用例、`lintDebug` 0/0（baseline 61 不变）、`assembleDebug` 默认 media3 重建通过；`docs-check` 19/19；notes 38→39 篇。边界：未跑 release 冒烟/`assembleRelease`，B2（HLS 轨道/明文 HTTP/小窗循环）留待 R79

## v1.4（R77 发版，覆盖 R64~R77 累计，2026-12-22，tag `v1.4`）

> 继 `v1.3`（R63，2026-10-01）之后的首个版本节点，覆盖 **R64~R77 共 14 轮**。
> `v1.3` 对应的源码带着 **启动即崩缺陷**（R64 修复的构造期读 SharedPreferences P0），R64~R76 共 13 轮修复/收口一直未发版；
> 本次统一对齐 `versionCode` / `versionName` / git tag / CHANGELOG 四处口径。明细见 [docs/notes/r77-v1.4-release.md](docs/notes/r77-v1.4-release.md)。

### 版本对齐（aapt2 实证）
- `versionCode` 3 → **4**；`versionName` `1.3.0` → **`1.4.0`**（`-Pkernel=ijk` 变体为 `1.4.0-ijk`）
- media3 release badging：`versionCode='4' versionName='1.4.0'`；ijk release：`versionCode='4' versionName='1.4.0-ijk'`；debug：`4 / 1.4.0`
- annotated tag **`v1.4`** 指向本轮提交；约定不变：功能轮不改版本号，带 tag 的版本必须同时抬 `versionCode`

### 主要修复与能力（R64~R76）
- **上机 P0**：R64 修「MainActivity 构造期读 SharedPreferences 启动即崩」+「DefaultPreloadManager 漏 Cache 队列 ≥2 项 NPE」
- **质量收口**：R65 1 P2 + 15 P3（ENDED 后轮询恢复 `PollingPolicy`、下载列表主线程 I/O、平板两栏溢出等）；R66 3 低危（prepare 契约如实、Media3 release 幂等、下载查询 executor）；R67 4 P2 + 4 P3（Cast 状态派发 `StateDispatchPolicy`、崩溃日志后台读盘、`session.release()` 等）；三轮全仓/增量复核后无未修代码缺陷
- **工程化**：R69/R73 模拟器冒烟脚本 12 项断言（手机/平板/release 三组全绿）；R72 分支 CI 补 `-Pkernel=ijk` 门禁 + `tools/docs-check.ps1` 19 项自检；R68/R75 文档口径与现状页颗粒度对齐
- **架构与体验**：R70 MainActivity 1168 → 850 行；R71 三内核轮询骨架 `KernelPollingDriver`；R74 历史/收藏标题 `MediaTitleResolver` 修复 + `PlayerDialogs` 648 → 92 行门面 + 28 条单测；R76 文案资源化（中文硬编码 17 行 19 处 → 0，`strings.xml` 149 条 + 1 array）+ 可访问性/焦点补齐
- **R77 发版复验顺手刷新陈旧 lint 基线**：68 → **61**（R70/R74 后 12 条旧条目失配：7 条死条目清除、5 条同 ID 存量告警重新落锚；全量 61 条 = 21 errors + 40 warnings）

### 门禁与产物（最终代码）
- 测试 **21 文件 / 192 用例 / 0 失败**；lint **0 errors / 0 warnings**（baseline 61 全命中 0 失配）；源码 59 文件 / 8307 行、MainActivity 850 行
- **debug APK** 21,516,660 B；**media3 release**（R8 + 签名）**4,469,883 B**（SHA256 `B1A35503…3351C`）；**ijk release** **18,864,274 B**（SHA256 `9A6D760D…54CF`）
- 模拟器冒烟三组 **12/12**：手机 debug 96s（`20261222-130846`，S3 2694ms / S10 pos=7693ms）、平板 debug 94s（`20261222-131027`，两栏 540≤556 / S10 7510ms）、media3 release 93s（`20261222-131208`，S3 540ms / S10 7344ms）；首次 debug 因模拟器宿主 Quickstep ANR 对话框遮挡 S4 失败，应用无崩溃，重跑通过
- `tools/docs-check.ps1` **PASS=19 FAIL=0**；mapping 归档于本地 `build/release-v1.4.0/`（build 不入库）

## R76 文案资源化 + 可访问性 / 焦点补齐，2026-12-22

> 候选轮 A（R75 登记）。**代码轮：不改版本号（versionCode 3 / versionName 1.3.0）。** 明细见 [docs/notes/r76-i18n-a11y.md](docs/notes/r76-i18n-a11y.md)。

- **文案资源化（main 用户可见中文硬编码清零）**：非注释行中文硬编码 17 行 19 处 → **0**；`strings.xml` 126 → **149 条 + 1 个 string-array**：
  - `MainActivity` 字幕样式：`arrayOf("白色","黄色","青色")` → `R.array.subtitle_colors`（3 个颜色 string + array）；`字幕大小 + " ${size}sp"` → `subtitle_size_value`
  - `DownloadController` 下载列表 8 状态 → 新增 `ui/DownloadStateText.kt`（38 行，状态→string 资源映射，未知态回退、仅下载中/已暂停带百分比），列表项改 `download_item_format`；`Download.STATE_*` 常量引用按 R51 约定就地 `@SuppressLint("UnsafeOptInUsageError")`
  - `TrackSelectionMapper` 声道标签 → 可注入 `AudioChannelLabels(mono, stereo, multiChannelFormat)` + `DEFAULT` 英文兜底 + `audioLabels(context)`；`Media3ControllerKernel.availableTracks()` 注入 `appContext` 资源
  - `LibraryRepository` 兜底文件夹 → `local_folder_other`；`LibraryAdapters` 历史/文件夹/视频行 → `history_item_format` / `local_folder_label` / `local_video_row`；新增 `ctrl_prev_desc` / `ctrl_next_desc` 等
  - `CastKernel` 日志改英文、`IjkPlayerKernel` 两处行尾注释引号改为「」以统一扫描口径
- **可访问性 / 焦点补齐**：`view_player_controller.xml` 的 `btnPrev`（`‹‹`）/`btnNext`（`››`）加 `contentDescription`（上一集/下一集）；`gestureTip` 加 `android:accessibilityLiveRegion="polite"`；`HistoryAdapter`/`VideoAdapter` 可点击行 `isFocusable=true`、标题/空态行 `false`（TV/键盘可达 + `list_row_focus` 生效）
- **单测 +5**：新增 `ui/DownloadStateTextTest` 3 例（7 状态映射 / 未知态回退 / 进度标记）；`TrackSelectionMapperTest` +2（可注入声道标签与多声道格式 / 默认英文兜底）→ **21 文件 192 用例 0 失败**
- **验证（最终代码）**：五道门禁全绿 —— `testDebugUnitTest` **21 文件 192 用例**；`lintDebug` **0 errors / 0 warnings**（baseline **68 不变**）；`assembleDebug` **24,062,126 B**；`assembleRelease` media3 **4,469,879 B**；`assembleRelease -Pkernel=ijk` **18,864,274 B**；debug 冒烟 **PASS=12** 89s（`build/emulator-smoke/20261222-082923/`，S3 1565ms、S5 行格式正常、S9 文件名+0:07、S10 7343ms）；media3 release 冒烟 **PASS=12** 78s（`20261222-083330/`，S3 **358ms**、S10 7346ms）；`docs-check` 19/19 PASS
- **指标**：源码 **59 文件 / 8307 行**（+1 文件 / +90 行）；MainActivity **850**（+4）；`strings.xml` 149 条 + 1 array；notes 36→37 篇
- 边界：仅新增中文默认资源，英文/多语言翻译未做；未跑 TalkBack 全流程自动断言（静态属性 + 冒烟回归）；TV 遥控器真机仍手工；pwsh 7 在代理会话沙箱可用（7.6.4），桌面 PATH 待确认

## R75 现状页颗粒度对齐，2026-12-21

> 「先拉取，对齐颗粒度」：fetch 对表后把现状页压成「阶段 / 当前批次 / 下一步」，逐轮流水不留在现状页。
> **纯文档轮：无代码改动、不改版本号。** 明细与换下原文归档见 [docs/notes/r75-status-granularity.md](docs/notes/r75-status-granularity.md)。

- **现状页三处压成三级**：README「当前阶段」309 字符单行流水 → 阶段 / 当前批次 / 下一步三条；ROADMAP 顶部「当前状态」882 字符逐轮罗列 R62~R74 → 三条；09 §一「产品状态」945 字符 → 三级摘要。换下原文逐字归档在 notes/r75 附录 A / B
- **09 页首流水归位**：15 行口径纠偏与逐轮复测流水压成 1 行指针（明细本就在 09 文末迭代记录）
- **顺手订正 5 处**：README 轮次范围 R1~R73 → R1~R75；ROADMAP「待验证」条目的 R64 时期过期表述（平板右栏溢出 R65 已销 / "R65 可用模拟器继续"）改为当前清单；09 §六标题 844 → 846、§七账本指针 R1~R70 → R1~R75；notes/r74 所记「全仓 219 处硬编码中文」按可复现口径订正为 main 源码 17 行 19 处（用户可见 18 处）
- **登记下一步**：ROADMAP 新增「下一步（R76 起）」——三个候选轮的颗粒度（A 文案资源化 + 可访问性 / C v1.4 发版 / B 冒烟扩面）、仍开放的外部条件项、待所有者拍板 4 项；ROADMAP §三 补「现状页颗粒度约定」
- **验证**：`docs-check` **PASS=19 FAIL=0**（本机 pwsh 7 随工具链迁移丢失，经 PowerShell 5.1 + 内存补丁代跑，仓库脚本未改）；口径 8217/58、846、20/187、68 复测不变
- 边界：候选 B（冒烟扩面）在 pwsh 7 装回前无法开跑；存量历史 / 收藏数字标题不批量改写存储（R74 边界不变）；Linux 冒烟实跑、Gitee 流水线实核仍留后续
- 台账同步：04 进度表 R75 行 + 变更记录、learning README v1.47 + 09 索引行、09 数据口径/§一/§六/§七/§八/迭代记录、notes README r75 行、README/ROADMAP

## R74 历史标题修复 + PlayerDialogs 拆解 + 纯逻辑单测，2026-12-18

> 建议路线第三轮：修复 R73 冒烟发现的历史标题数字 id 缺陷、拆解 648 行的 `PlayerDialogs`、补纯逻辑单测。
> **代码轮：不改版本号（versionCode 3 / versionName 1.3.0）。** 明细见 [docs/notes/r74-player-dialogs-and-titles.md](docs/notes/r74-player-dialogs-and-titles.md)。

- **修复历史标题数字 id 缺陷（贯通历史/收藏/队列）**：新增 `util/MediaTitleResolver.kt`（73 行）——解析优先级 **显式标题 → `content://` 查 MediaStore `DISPLAY_NAME` → URI 末段**（去 `?query`/`#fragment`，权限/查询异常安全回退）；`KernelMediaSource` 增可选 `title`，`MainActivity.onLocalVideoSelected` 传 `LocalVideo.name`；`PlaybackSession.playUrl/playPlaylist/onMediaItemChanged` 透传 `source.title` 并维护 `currentMediaTitle`；收藏/工具面板/队列标签统一使用解析标题；历史与收藏的存量数字标题在显示层按 `mediaId` 重查修复（下次播放写回真标题）
- **冒烟断言收紧**：`tools/emulator-smoke.ps1` S9 恢复同时锁文件名与断点（`androidplayer-smoke.mp4（断点 0:07）`）
- **`ui/PlayerDialogs.kt` 648 → 92 行门面**：拆出 `EffectDialog`(90)/`ToolsDialog`(195)/`EqualizerDialog`(88)/`FavoritesDialog`(76)/`PlaybackOptionDialogs`(81)/`CrashLogDialog`(123) + 纯逻辑 `PlayerDialogLogic`(77，含 `EffectScale`) + `DialogSupport`(9)；公开方法/Host 契约不变，MainActivity 接线零改动；`"(读取失败)"` 迁入 `strings.xml` 的 `crash_read_failed`（126→127 条）
- **新增 28 条纯 JUnit 单测**：`util/MediaTitleResolverTest` 11 例（优先级/回退/异常/query-fragment/旧数字标题识别）、`ui/PlayerDialogLogicTest` 17 例（直播逐帧门卫、边界钳制、A-B 循环决策、滤镜刻度、均衡器/倍速/崩溃条目格式化）
- **验证（最终代码重跑）**：五道门禁全绿 —— `testDebugUnitTest` **20 文件 187 用例 0 失败**；`lintDebug` **0 errors / 0 warnings**（baseline **68 不变**）；`assembleDebug` 22.9MB；`assembleRelease` media3 **4,460,439 B**；`assembleRelease -Pkernel=ijk` **18,854,982 B**；debug 冒烟 **PASS=12** 83s（`build/emulator-smoke/20261218-085654/`，S3 1492ms、S9 文件名+0:07、S10 7271ms）；media3 release 冒烟 **PASS=12** 82s（`20261218-085926/`，S3 436ms、S9 文件名+0:07、S10 7311ms）；`docs-check` 19/19 PASS
- **指标**：源码 **58 文件 / 8217 行**（+9 文件 / +278 行）；MainActivity **846**（+2）；单测 **20 文件 187 用例**；notes 34→35 篇
- 边界：存量历史/收藏数字标题仅显示层重查，不批量改写存储（该条下次播放写回 meta）；全仓硬编码中文资源化、Linux 冒烟实跑、Gitee 流水线实核仍留后续

## R73 冒烟脚本扩展，2026-12-17

> 建议路线第二轮：平板两栏 + release 包 + 历史落盘/断点续播 + 跨平台化。
> **纯工具/文档轮：无 app 源码改动、不改版本号。** 明细见 [docs/notes/r73-smoke-extension.md](docs/notes/r73-smoke-extension.md)。

- **`tools/emulator-smoke.ps1` 514 → 631 行，断言 10 → 12 项（S0~S11；原 S9 无崩溃顺延 S11）**：S3 记录 `am start -W` TotalTime；S4 增加平板两栏断言（存在 `contentScroll` 时 `playerContainer.Right ≤ contentScroll.Left`）；S8 后先媒体键暂停再留证；新增 **S9 历史与断点落盘**（HOME→force-stop 杀进程→重启后历史行 `（断点 M:SS）` ≥2s）与 **S10 断点续播**（重启刷新本地库→点选→PLAYING pos ≥ 断点−2.5s）；S11 无崩溃/进程存活覆盖重启后
- **跨平台化（pwsh 7）**：`$ExeSuffix` / `$GradlewName` 分平台；SDK 探测与 AVD 目录分平台（支持 `ANDROID_AVD_HOME`）；`-WindowStyle Hidden` 仅 Windows；入口显式设置 UTF-8 控制台/管道编码
- **实测三组全绿（PASS=12 FAIL=0）**：手机 debug 98s（`build/emulator-smoke/20261217-120348/`：S3 2186ms、S9 `断点 0:07`、S10 pos 7576ms）/ 平板 debug 90s（`20261217-120535/`：S4 `playerContainer 右缘 540 ≤ contentScroll 左缘 556`、localList 644x640、S10 7963ms）/ **media3 release 4.3MB（R8 混淆签名）** 93s（`20261217-120909/`：S3 505ms、S9 0:07、S10 7619ms）；前置旧脚本平板基线 10/10（`20261217-112913/`）
- **踩坑与根因（已写入脚本注释）**：① 模拟器 uiautomator+截屏耗时 ~9s，20s 样片被推到 >95% 完成阈值导致断点被清（中间一次只剩 213ms → 历史显示 0:00）；改 S8 后立即暂停再留证，断点稳定 7s+；② Windows 隐藏子进程默认代码页导致 `adb exec-out` 的中文 UI XML 被误解码、`[xml]` 解析失败；改脚本入口显式 UTF-8
- **顺带发现产品缺陷（留 R74）**：历史列表标题显示 MediaStore 数字 id（`1000000058（断点 0:07）`）而非文件名——`PlaybackSession.recordHistory` 取 `mediaId.substringAfterLast('/')`；脚本 S9 断言只匹配 `（断点 M:SS）`
- 边界：仍只覆盖 Media3 APK（debug/release）；ijk/Cast/TV/HLS 明文/小窗/弱网仍手工；Linux 代码路径未实机验证
- 台账同步：04 进度表 R73 行 + 变更记录、learning README v1.45 + 09 索引行、09 数据口径/§一/§四/§七/迭代记录、notes README r73 行、README/ROADMAP/CHANGELOG

## R72 工程自动化轮，2026-12-17

> 仓库整体分析后的第一轮落地：分支 CI 门禁对齐 + 文档自检脚本 + README 瘦身。
> **纯工具/文档/配置轮：无 app 源码改动、不改版本号。** 明细见 [docs/notes/r72-docs-ci-round.md](docs/notes/r72-docs-ci-round.md)。

- **分支 CI 补齐门禁五**：`.workflow/BranchPipeline.yml` 增加独立一步 `./gradlew assembleRelease -Pkernel=ijk --no-daemon --stacktrace`，与 MasterPipeline 对齐（`-Pkernel` 是全局 Gradle 属性，必须单独调用）；此前分支只验 media3，ijk 编译回归拖到合入 master 才暴露
- **新增 `tools/docs-check.ps1`（253 行，pwsh 7 跨平台只读）**：19 项自检——本地 Markdown 链接 / notes 索引覆盖 / 09 数据口径（源码行数·文件数、MainActivity 行数、单测文件数·用例数、lint baseline 数，另核 §一 代码规模·最大文件与 §五 测试地图标题）/ README 行宽≤400 与测试口径 / 轮次台账一致（04·09·CHANGELOG）/ CI 门禁对齐（Master·Branch 均含 `-Pkernel=ijk`）；任一失败退出码 1
- **修复文档漂移**：README 测试口径 `17 文件 152 用例` → **18 文件 159 用例**；`app/build.gradle.kts` lint 注释存量 `65` → **68**（附 R70 来源）
- **README 瘦身**：顶部"当前阶段"由 25 行/单行 785 字符压缩为 3 条摘要（最长行 318 字符）；历史指向 ROADMAP/CHANGELOG；工程结构/目录树补 `tools/docs-check.ps1` 与 R1~R72
- **验证**：`pwsh tools/docs-check.ps1` **PASS=19 FAIL=0 SKIP=0**（同步台账前/后各跑一次）；`assembleDebug` 复核 build 脚本可解析；源码 49 文件/7939 行、MainActivity 844、单测 18/159、lint baseline 68 均不变；notes 32 → **33 篇**
- 台账同步：04 进度表 R72 行 + 变更记录、learning README v1.44 + 09 索引行、09 数据口径/§一/§四/§七/迭代记录、notes README r72 行、README/ROADMAP/CHANGELOG

## R71 三内核进度轮询骨架收口，2026-12-16

> 架构提升第 3 步（三步路线收尾）：Media3 / ijk / Cast 各一份的 500ms 主线程轮询复制品合并为 `KernelPollingDriver`。
> **纯重构：无行为变化、不改版本号。** 明细见 [docs/notes/r71-kernel-polling-driver.md](docs/notes/r71-kernel-polling-driver.md)。

- **新增 `kernel/KernelPollingDriver.kt`（95 行）**：`start(immediate = false)` 幂等启停（`immediate=true` 保留 Media3「立即首 tick」；默认延迟一个间隔保留 ijk/Cast 口径）、`stop()` 幂等撤销未执行 tick + 失效 Runnable 执行早退、`onTick` 内 stop 不续排；`Scheduler` 抽象默认主 Looper `Handler`，测试可注入假调度器（纯 JUnit）
- **三内核收口（合计 −35 行）**：`Media3ControllerKernel` 477→463（删仅服务轮询的 `mainHandler` / `pollingStarted` / `progressRunnable` / `companion(POLL_INTERVAL_MS)`，`startPolling` → `start(immediate = true)`）；`IjkPlayerKernel` 680→669（删 `POLL_INTERVAL_MS` / `polling` / `pollRunnable`；**保留 `mainHandler`** 给 doPrepare/play/pause/seekTo/重连）；`CastKernel` 298→288（删 `mainHandler` / `polling` / `pollRunnable` / `POLL_INTERVAL_MS`，companion 只留 `TAG`）；`PollingPolicy` 启停判据职责不变
- **新增 `kernel/KernelPollingDriverTest.kt`（7 用例）**：默认延迟首 tick / immediate 立即首 tick / tick 续排 / start 幂等 / stop 撤销 + 失效 Runnable 空跑 / stop 后可重启并切换模式 / onTick 内 stop 不续排 / 自定义间隔；0.012s 全过 → 单测 **18 文件 / 159 用例**（+7），源码 **49 文件 / 7939 行**（+60：Driver 带 KDoc）
- **验证**：五道门禁全绿 —— `assembleDebug`（21,557,024 B）/ `testDebugUnitTest`（18 文件 **159 用例 0 失败**）/ `lintDebug`（0 errors / 0 warnings，baseline 68 不变）/ `assembleRelease`（4,460,019 B·media3；`mapping.txt` 实测含 `KernelPollingDriver`）/ `assembleRelease -Pkernel=ijk`（18,854,566 B，单独调用）；**R69 模拟器冒烟 10/10**（冷启 62s，证据 `build/emulator-smoke/20261216-191013/`，S6 `pos 44→3130ms`、S7 `3130→6131ms` 证明 Media3 立即首 tick 轮询端到端正常）
- 边界：冒烟脚本只覆盖 Media3 debug；ijk / Cast 运行时不在脚本内（ijk 改动为纯骨架替换，由驱动单测 + 编译 + release·ijk 构建兜底；真机手工回归仍列 09 §八 开放项）
- 台账同步：04 进度表 R71 行 + 变更记录、learning README v1.43 + 09 索引行、09 数据口径/§一/§二/§五/§七/迭代记录、notes README r71 行、README/ROADMAP/CHANGELOG

## R70 MainActivity 拆解，2026-12-16

> 架构提升第 2 步：本地媒体库 + 下载面板自 MainActivity 抽出。**纯重构：无行为变化、不改版本号。**
> 明细见 [docs/notes/r70-mainactivity-split.md](docs/notes/r70-mainactivity-split.md)。

- **新增 `ui/LocalLibraryController`（214 行 / 18 函数）**：本地视频库（刷新 / 排序循环 / 搜索 300ms 防抖 / `VideoAdapter` 挂载）、读取权限（按版本选权限名 + Android 14 部分授权识别 + `onRequestPermissionsResult` 主体）、播放历史 / 清空、缓存占用展示 / 清空、`lastGrouped` 收口；点播组队与队列模型（`KernelMediaSource` + 断点）仍归 Activity，经 Host `onLocalVideoSelected(video, group)` / `onHistorySelected(mediaId)` 回传
- **新增 `ui/DownloadController`（219 行 / 6 函数）**：当前媒体发起下载 + 失败态重试（R51）、下载管理对话框（R66 后台查询 + 主线程回填 + `isDestroyed` 守卫）、状态相关操作（暂停/恢复/播放/重试/删除；R63 E-09 全局指令提示）、`downloadExecutor` / `mainHandler` 收口 + `release()`；经 Host 取 `currentMediaId` / `playUrl`，下载层不反向依赖会话层
- **MainActivity 1168 → 844 行（−324，−27.7%；77 → 65 函数）**：生命周期/装配、字幕样式（@UnstableApi 边界）、滤镜渲染切换、小窗/Cast/PiP/对话框、TV 按键仍留在 Activity；源码 46 文件/7770 行 → **48 文件/7879 行**（净 +109 行：控制器保留原注释与 Host 样板）
- **lint 连带处理**：3 处迁出的 `@UnstableApi` 调用（`OfflineStore.downloads` / `PlaybackCache.clearAll` / `PlaybackCache.currentSizeBytes`，各 2 条 = 6 条）按 R51 约定就地 `@SuppressLint("UnsafeOptInUsageError")`，不扩 baseline；`lint-baseline.xml` 清 6 条失配死条目 **74 → 68**（并校正此前文档"75 条"多计 1 条）；lint 0 errors / 0 warnings（21+47=68 全命中、0 unmatched）；顺带清掉两行孤儿 KDoc 与一处乱码注释
- **验证**：五道门禁全绿 —— `assembleDebug`（APK 21,557,024 B）/ `testDebugUnitTest`（17 文件 **152 用例 0 失败**）/ `lintDebug`（0/0，baseline 68）/ `assembleRelease`（4,460,019 B）/ `assembleRelease -Pkernel=ijk`（18,854,566 B，单独调用）；**R69 模拟器冒烟 10/10**（冷启 57s，证据 `build/emulator-smoke/20261216-172843/`；抽离后共跑两轮均 10/10）
- 台账同步：04 进度表 R70 行 + 变更记录、learning README v1.42 + 09 索引行、09 数据口径/§一/§二/§四/§六/§七/§八/迭代记录、notes README r70 行、README/ROADMAP/CHANGELOG

## R69 模拟器冒烟脚本化，2026-12-16

> 架构提升第 1 步：把 R64/R65 的手工模拟器冒烟固化为一条命令。**纯工具/文档轮：app 源码零改动、不改版本号。**
> 用法与边界见 [docs/notes/r69-emulator-smoke.md](docs/notes/r69-emulator-smoke.md)。

- **新增 `tools/emulator-smoke.ps1`（514 行）+ `tools/smoke-sample.mp4`（129KB 20s 彩条）**：`pwsh tools/emulator-smoke.ps1` 自动完成「冷启/复用 AVD → 装 debug 包 → 清数据并重新授权 → 冷启动 → 主界面布局 → 本地库刷新 → 点播 → HOME 后台 → 媒体键暂停/恢复 → 无崩溃扫描 → 证据归档」；证据落 `build/emulator-smoke/<时间戳>/`（gitignored）
- **S0~S9 十项断言**：其中 S4 含 R64-F-3 回归断言 **`localList` 高度 ≥40px**；S6/S7 用 `dumpsys media_session` 的 `PLAYING` + 位置推进判定（模拟器 SurfaceView 截图黑帧，不用截图判播放）；S9 扫 `FATAL EXCEPTION`
- **把 R64/R65 的环境教训写进脚本**：`-no-window -gpu host -no-snapshot-save`（swiftshader 解码挂起）、`am force-stop` 后单次启动（防多实例假象）、按 `package=com.atomcode.androidplayer` 过滤会话、`pm clear` 会重置权限（须先清后 `pm grant`）、`PlaybackState.position` 约每 3s 才刷新（用 7s 轮询等推进）
- **实测**：复用在线 AVD 34~35s、冷启 57~59s，4 轮均 **PASS=10 FAIL=0**；负向自检（`-Apk` 不存在）立即 `FAIL` 且退出码 1
- **边界**：只覆盖 Media3 主内核 debug 包；ijk（无 MediaSession）/ release 混淆 / Cast / TV / HLS 轨道·明文 HTTP·小窗循环·弱网 / 平板两栏仍为手工项（09 §八）
- 台账同步：04 进度表补 R69 行、learning README 补 v1.41、09 文档计数 notes 30 篇 + 迭代记录、notes README 索引、README/ROADMAP/CHANGELOG

## R68 文档提升轮，2026-12-16

> 纯文档轮：**无代码改动、不改版本号**。前置为同日 `8834713` 文档口径对齐（R67 补账）；明细见 [docs/notes/r68-docs-round.md](docs/notes/r68-docs-round.md)。

- **口径复测校正**：09 源码 7307 → **7770 行 / 46 文件**、MainActivity 1158 → **1168 行**；§二 模块图 14 处文件行数、§四 lint 存量（87→75）、§五 测试地图（16/145 → **17/152**，补 `MainActivityLaunchTest` 行）、notes 计数（26→28→29 篇）同步；并附可复现取值命令
- **台账补齐**：04 进度表补 R67 行；README 目录说明与 ROADMAP 顶部状态的轮次范围 R1~R63 → R1~R67；learning/README 迭代记录补 R64~R67 四条（v1.36~v1.39）
- **索引与顺序修复**：`docs/notes/README.md` 把掉在「维护约定」之后的 r58~r63 六行表格行移回「按用途选篇」表；04 进度表 R64~R67 与 09 迭代记录 R66/R67 按轮次归位；learning/README 的 09 索引行同步（17/152、1413→1168、同步至 R68）
- **新增**：`docs/notes/r68-docs-round.md`（本轮审计方法 + 可复用的文档自检清单）；各台账补 R68 行
- 自检：全仓文档本地链接 0 失效；notes 29 篇在 notes/README 与 09 §七 全覆盖；diff 仅 `*.md`

## R67，2026-11-08）

> 接手后的独立一轮全仓 code review（不预设 R66「不需要再走全量」的结论，逐层重读）。
> 结论 **8 项**（4 P2 + 4 P3，**无 P0/P1**），全部修复。功能轮不改版本号，随下个 tag 一并抬 versionCode。

- **K-1（P2）Cast 状态派发重复 + 倒退，三家内核语义不对称**：Media3 的 `setState` 首行自带
  `if (newState == currentState) return`，而 CastKernel 的 `emitState` 与 IjkPlayerKernel 的
  `state` setter 都**不判重**。Cast 侧 `prepare()` 链上 CastPlayer 连发多个回调，配合 R63 B-9
  末尾补的显式 PREPARING，会重复派发（B-9 记录的「投屏起播收到两次 PLAYING」正是此类，
  当时只改派发入口、**没去重**）甚至状态倒退（链上已到 PLAYING 又补 PREPARING）。
  **结构性收口**：新增纯函数 `kernel/StateDispatchPolicy`（`shouldDispatch` /
  `shouldSupplementPreparing`）纳入测试网，两内核同时接入。属「同族路径漏网」第六例
- **K-2（P3）CastKernel.prepare() 的 `prepared` 标志位置与它自己的注释矛盾**：R63 B-9 注释原文写
  「若**不先**置 `prepared` 标志…」，实现却把赋值放在 setMediaItem/prepare/play **之后** ——
  守卫在它自称要覆盖的窗口内根本没生效。置位移到链前，末尾补发改判「链上是否派发过」
- **S-1（P3）`castToCurrentStream` 恒假析取项**：`transferred` 已蕴含 `exported != null`，
  故 `!transferred || exported == null` 的第二项恒为 false（编译器告警）。语义等价改写
- **S-2（P3）`PlaybackSession.release()` 全仓无调用方**：其 KDoc 是「全量释放 =
  `releaseKernel()` + `progressBuffer.clear()`」，而 onDestroy 调的是只做前一半的
  `releaseKernel()` —— 缓冲收尾从未执行，正是 R63 C-4 要防的「陈旧条目把看完的媒体复活成有断点」。
  改调 `session.release()`（幂等）
- **D-1（P2）`PlaybackService.onTaskRemoved` 注释与实现不符**：KDoc 与行注释都写「即停
  （`pauseAllPlayersAndStopSelf`）」，实现只调 `stopSelf()`——绕过 MediaSessionService 的
  「暂停全部播放器」收尾。**javap 实测**官方默认实现正是
  `if (!isPlaybackOngoing || !isAnySessionPlaying) pauseAllPlayersAndStopSelf()`。按文档语义落地
- **U-1（P2）崩溃日志查看器整条链路在主线程读盘**：R66 修了下载列表（D-3）与日志写盘（D-1），
  **漏了崩溃日志**——菜单的 `crashFiles()` 与详情/分享的 `readText()`；后者无上界，栈文件可达
  数百 KB。新增 `crashIoExecutor` 后台读 + 主线程回填（`isDestroyed` 守卫），`onDestroy` 回收。
  目录扫描**有意**留在主线程（工具面板需同步布尔决定是否列出该项），取舍写在代码注释
- **U-2（P3）MainActivity 重复定义 HLS/DASH MIME 常量**：`util/StreamTypes` 已是唯一来源，
  删重复定义直接引用；顺带修掉 R63 E-11 留下的 `SUBTITLE_MIME_TYPES` 缩进破损（整块贴在 0 列）
- **R-1（P3）`EffectRenderView.viewW/viewH` 缺 `@Volatile`**：R63 F-5 把 `computeFitScale` 的
  调用方扩到主线程后，这两个字段变成 GL 线程写、主线程读却无可见性保证（同类的
  `videoWidth`/`videoHeight`/`rotationDegrees` 都是 `@Volatile`）。缺了它可能用陈旧视口算 fitScale
  去钳 offset，旋转/分屏后画面拖出视口且不自愈——正是 F-5 要修的症状的另一形态
- 顺带纠偏：`IjkPlayerKernel.setListener` 参数名 `l` → `listener`（与接口一致；原名会让
  具名实参调用方编译失败）
- 测试 145 → **152**（新增 `StateDispatchPolicyTest` 7 用例）；lint **0/0**（基线 75 条不变）；
  五道门禁全绿；模拟器实证：安装/启动/工具面板/崩溃日志后台读盘端到端通过
- 复核确认无问题的项（避免下轮重复劳动）：全仓 5 个执行器回收路径齐全、
  `MediaController.release()` 自带幂等门（R66 门卫冗余但正确）、`setToPlayer` 不触发加载、
  `PollingPolicy` 三内核对称、`SeekFrameFetcher` 代数防过期完备、ijk 六处 native 调用的
  身份守卫齐全

## R66，2026-10-13）

> R64/R65 增量定点复核（不走全量——R65 已收敛到 1 P2 + 15 P3，边际收益递减）。
> 结论 **3 项、全低危**（1 P3 + 2 P4，**无 P0/P1**），全部修复。
> 功能轮不改版本号，随下个 tag 一并抬 versionCode。

- **纠 KernelPlayer.prepare() 契约矛盾（P3）**：契约写「不得自动起播」，但 Media3 与 Cast
  两个内核的 `prepare()` 都自带 `play()`，只有 ijk 等 `play()` —— R65 K-4 记录了矛盾却没修，
  把契约写成了实现不遵守的样子。当前不可观测（3 个调用点中 2 个 prepare+play 成对，
  第 3 个 fallback 恒为 CastKernel），改为如实记录三内核真实语义并警告
  「prepare 后必须补 play」不成立。属「同族路径漏网」第四例——前三个漏在代码路径，
  这个漏在契约文本上
- **补 Media3ControllerKernel.release() 幂等门卫（P4）**：R63 B-8 声明三家统一为幂等释放，
  实际只补了 ijk / Cast —— 又漏一族。当前不可达（会话层 release 后即置 null），
  属不变量修复；`MediaController.release()` 对已释放实例的二次调用语义未定义，不该依赖
- **下载列表查询改用单线程 executor（P4）**：R65 D-3 移出主线程时用了裸 `Thread{}.start()`，
  每点一次按钮建一个无界线程，且与仓内已有两处正确参照（D-1 单线程 executor、
  R62 `SeekFrameFetcher` 的 shutdown + runCatching）不一致 —— 同族路径漏网第五例。
  改为 `downloadExecutor` 并在 onDestroy `shutdown()`（不 `shutdownNow`，
  中断在跑的 SQLite 查询比留下残余任务更糟）
- **R65 的 15 项 P3 逐项复核后维持原判**，无一需回退或补强；R64 三项修复无同族遗留
  （全仓无第二处构造期 prefs 读点）
- 三项均无有效单测面（契约文本非代码；release 幂等性在无门卫时也无副作用，测试两头都绿；
  executor 是平台调用），按 mutation-verify 惯例**不加永远绿的测试**
- 测试 **145 / 0**（不变）；lint **0 / 0**（基线 74 条不变）；源码 45 文件 / 7574 行

## R65，2026-10-13）

> 第三次全仓走查（五批）。功能轮不改版本号，随下个 tag 一并抬 versionCode。

- **走查结论**
- **走查结论**：1 P2 + 15 P3，**无 P0/P1**（代码已相当干净），16 项全部修复；
  分五批按架构层走 — kernel / playback·session·data·offline / UI / render·preview·audio /
  tests·build，高危结论用五问回校。详见 docs/notes/r65-code-review.md
- **修 K-3（P2）**：Media3/Cast 内核「ENDED 停轮询」只停不恢复 —— 播完点重播/拖进度条后
  视频正常播放但**进度条/时间码冻结、AB 失效、断点停更**（R63 B-12 引入；ijk 侧 R62 早有
  显式恢复，属「同族路径漏网」第三例）。修法为结构性收口：新增纯函数
  `PollingPolicy.shouldRestartAfterEnded` + 两内核 `setState/emitState` 接入，
  避免再次逐点打补丁
- **K-3 模拟器端到端实证**：播完→重播，全链路插桩日志显示
  `restart polling after ENDED` 且 tick 从 0 持续推进至 19498ms；截图时间码
  00:19 → 00:02 → 00:06、按钮恢复「暂停」（插桩代码验证后已移除）
- **修 R64 挂账1（P2）**：平板 sw600dp 右栏水平溢出 —— playerContainer 0.55→0.45 +
  cacheBar 两行化（给系统字体放大留余量）；uiautomator 实测 0 越界、按钮不再竖排换行
- **其余 14 项 P3**：直播态逐帧 seekTo(0) 回跳 / TV 媒体键无 duration 钳制（ijk 超尾误切集）/
  搜索无防抖 / 悬浮窗可拖出屏幕 / 日志主线程写盘 / 死常量 1003 /
  **下载列表主线程 I/O（R63 F-17 挂账销项）** / ijk 失败实例未释放 / ijk 派发线程不一致 /
  prepare 契约未写明 / GL 释放死分支 / 预览尺寸常量口径 / 测试注释与 README 数字
- **验证方法教训（本轮主要产出）**：①反复 `am start` 叠多个 Activity 实例会让
  "播放中"与"读到的 UI"不是同一个实例，配合 `dumpsys` 取到旧会话可伪造出"UI 冻结"假象 ——
  交互验证前先 `am force-stop` 单次启动；②关键门禁（release / ijk 变体）Gradle 可能报
  `UP-TO-DATE` 而产物早于源码，须 `--rerun-tasks` 复验并核对产物体积
- 测试 139 → **145**（新增 PollingPolicyTest 6 用例）；lint **0/0**（基线 87 → 74 条，
  清掉 13 条因 `showDownloadsDialog` 重构而失配的死条目）；五道门禁全绿

## R64，2026-10-05）

> 模拟器回归轮（首次上机）。功能轮不改版本号，随下个 tag 一并抬 versionCode。

- **修复 2 P0**：①MainActivity 构造期读 SharedPreferences 启动即崩（2026-09-11 V0.2 收尾入库，
  63 轮从未上过机所以未暴露；唯一读点收进 onCreate，并新增裸构造回归测试）
  ②DefaultPreloadManager 漏配 Cache——±1 邻项预缓存档必经 PreCacheHelper，队列 ≥2 项即 NPE
  静默灭掉一切播放；`setCache(PlaybackCache)` 修复，"邻项预缓存秒开"特性首次真正生效
- **修复 1 P1**：竖屏固定区块把本地视频列表挤成 0 高（R30 insets 欠账兑现），
  播放器高度占比 0.56 → 0.40
- 模拟器实测通过：安装/启动、本地播放、队列连播、断点周期落盘、后台媒体通知、点通知回 App、
  ijk x86_64 起播（V-03）、release 混淆冒烟、平板 sw600dp 两栏激活且列表无遮挡（V-04）
- 测试 138 → 139；五道门禁全绿；候选缺陷（平板右栏溢出 P2 / onStop 落盘读数 候选 P1）
  与模拟器环境结论见 docs/notes/r64-emulator-regression.md

## v1.3（R46~R63 累计，2026-10-01，tag `v1.3`）

> 继 `v1.2`（R29~R44）之后的第二个版本节点，覆盖 **60 个提交**（R45~R63）。
> **本次一并修掉一个积累已久的口径缺陷**：`versionCode` 从 V0.1 初始提交起一直是 `2`，
> 60 个提交未动过 —— 应用商店与系统**拒绝同 versionCode 覆盖安装**，
> 而 `versionName` 已随文档写到 v1.2.1。本次起 versionCode → 3，四个层面（versionCode /
> versionName / git tag / CHANGELOG 段）首次真正对齐。
> **约定**：功能轮里不改版本号；**打 tag 的那一轮必须同时抬 versionCode**。

### 版本对齐
- `versionCode` 2 → **3**（此前停滞 60 个提交，实际后果是无法覆盖安装）
- `versionName` `1.2.0` → **`1.3.0`**（`-ijk` 后缀机制不变）
- 补齐 `v1.3` tag 注释（8 个 tag 此前全部无发布说明，本次补 annotated + 说明）

### 走查与修复（R62 / R63）
- **R62**：全仓重审 **1 P0 + 13 P1 + 18 P2** 全销 —— 播放器视图重挂、Cast 转移轮询、
  ijk ENDED/Surface/重连预算、会话恢复与 AB 持久化、渲染脏通知/钳制/EGL、
  下载分任务通知 + PlatformScheduler、离线路由抽出并补测、PreloadPolicy µs→ms 单位回归、CI SDK 供给
- **R63**：全仓走查发现 **4 P0 + 16 P1 + 38 P2**，**七批全部销项**（4 P0/16 P1 全销，P2 销 37，
  余 C-9 以决策记录结清）。测试 107 → **138**，**lint 由 7 warnings 归零**

### R63 三个 P0（均为"走查抓出、而非新增缺陷"）
- 断点链路三连：`playUrl` 入口不落盘 / Cast index 越界错写 mediaId / `exitCast` 不落盘
- **R62 修出来的新崩溃**：PlatformScheduler 发隐式 Intent 而 service 无 `<intent-filter>`
  （javap 实证无 `setClass()`）→ 补 9 个 action 的 `<intent-filter>`，与 Media3 常量池逐字比对

### 核心产出：两个失效模式（这是本版本真正的交付物）
1. **「同族路径漏网」** —— R62 的 32 条修复单条大多对（复核 30 条 = 修对 14 / 不彻底 14 /
   引入问题 2），但根因只修在最先被发现的那条路径上。已立为工程约定，每修必答两问：
   ①同族入口/出口还有哪些 ②这修复在主场景下真生效了吗。
   **本版本内复发到第 4 次**（E-13 改了 3 份 CI 配置，漏了 `.devcontainer/` 那份拷贝）。
2. **「凭印象写框架语义」** —— 连续 3 次（E-11 / C-10 / C-10 的测试签名），
   每次都伤到修复本身，其中 C-10 那次引入的是**静默** bug（seek/retry 重开后
   `onBytesTransferred` 失效，不崩不报错不掉日志）。已沉淀硬约定：
   **不查字节码就不要对框架契约下判断，更不要写进报告让别人照着改。**

### 文档
- 新增 `docs/notes/r63-code-review.md`（R63 全仓报告 + 两条误判台账）
- `05` 新增 §5.5 javap 离线查证方法 + §5.5.5~5.5.8 三次误判全过程当反面教材
- `07` 新增专题十七「框架层踩坑集」9 小节
- `09` 架构地图重建（14 文件 / 138 用例）

### 门禁
- 五道门禁全绿；测试 **14 文件 / 138 用例 / 0 失败**；lint **0 errors / 0 warnings**
- media3 release APK 4,458,731 B；ijk release APK 18,853,278 B

## R63 全仓走查 + 七批销项（2026-09-29

> 走查发现 4 P0 + 16 P1 + 38 P2，**七批修复后 4 P0 + 16 P1 全销、P2 销 37**（余 C-9 以决策记录结清）；测试 107 → **134**、**lint 由 7 warnings 归零**；
> 核心产出是失效模式分析（见下）与人手拦下的一次门禁假绿。详见 notes/r63-code-review.md。

- **最重要的发现不是某条 bug，是 R62 的系统性失效模式「同族路径漏网」**：
  R62 的 32 条修复**单条大多是对的**（30 条复核 = 修对 14 / 不彻底 14 / 引入问题 2），
  但反复出现同一模式：*识别出一个根因，只在它最先被发现的那条代码路径上修掉，同族路径留着*。
  七组对照：换内核落盘（修 `playPlaylist`，漏 `playUrl` / `exitCast`）· ijk 事件契约
  （修计数侧，漏事件侧）· 触控锁（守了缩放/平移，漏 `ACTION_UP` 的 seek）·
  EQ 防护（守了自检，漏 6 处裸调用）· EGL 顺序（跨线程无 happens-before，推理错误）·
  CI 可达性（全走 `dl.google.com`，与本仓自己在回避的镜像口径矛盾）·
  重连终态（让"放弃重连"可达，却没给终态收尾）。
  配套两个必答问题写进报告 §二：**①同族入口/出口还有哪些，逐个列出来；
  ②这个修复在主场景下真的生效了吗。**
- **4 个 P0（3 个断点链路 + 1 个 R62 修出来的新崩溃）**：
  - `playUrl()` 入口不落盘 → 切源时断点永久丢失（落盘原先只挂在 `onMediaItemChanged`，
    而该回调要等新内核 prepare 成功才派发 —— 连接失败路径必然不落盘）
  - `onMediaItemChanged` 越界静默 `return` → Cast 下把新项进度写到旧项的 key 上
  - `exitCast()` 不落盘 → 投屏整段进度蒸发（R62 B3 补了进入侧，出口侧漏）
  - **PlatformScheduler 发隐式 Intent 而 `PlayerDownloadService` 无 `<intent-filter>` → 崩进程**。
    javap 实证 `onStartJob` 字节码 `new Intent(action) + setPackage()`（**全程无 `setClass()`**），
    且 `updateScheduler` 证实 Job 只在"等网络/等存储"时创建 —— 无网下载等网络恢复时崩；
    连带发现 R62 声称的"服务被杀后重驱动"在**联网主场景下压根是 no-op**
- **P1 摘录**：ijk `setPlaylist` 不起播（整组连播永远停在首帧）· ijk 不派发
  `onMediaItemChanged`（断点/R56 恢复/下载全失效）· ijk 出错后永久卡 BUFFERING
  （播放键点了没反应）· ijk 换 View 不摘旧宿主（时序性黑屏）· `exitFloat` 传 null
  让"null = 解绑"契约**全项目从未执行过** · Cast 转移恒返回 true（两端都不播且无提示）·
  AB 循环 `a >= b` 每 500ms `seekTo` 钉死播放 · Cast 会话后台结束 → 黑屏且只能杀进程 ·
  端到端修法是**把"换内核前必落盘"收进 `releaseKernel` 本身**，让 C-1/C-3 零改动被兜住
- **抽两个纯函数对象**（照 R33 方法论，零 Android 依赖）：`session/SessionPersistence`
  （落盘决策，"读不到位置就**不写**"这条不变量此前只在注释里、无测试守护）
  与 `session/AbLoop`（AB 区间不变量）。新增 23 用例，**其中一条当场抓到本轮自己实现的漏洞**
  （`isSourceChange("a", null)` 误判为换源）
- **单位迁移专项（A 批，结论：干净）**：全仓扫 `Us`/`µs` 标识符与所有 media3 时间 API
  调用点，除 R62 已修的 `PreloadPolicy` 外**无第二处**地雷
- **门禁操作教训（人手拦下的一次假绿）**：`-Pkernel=ijk` 是**全局 Gradle 属性**，
  `gradlew assembleRelease assembleRelease -Pkernel=ijk` 会把两个变体**都构建成 ijk**，
  日志照样 `BUILD SUCCESSFUL` —— 看起来跑了两道门禁，实际只有一道。
  两个变体必须**分两次调用**验证，交叉验证手段是比 APK 体积 + 读 merged_manifest 的
  versionName（1.2.0 vs 1.2.0-ijk）。已写进 docs/learning/09 §四
- **一条拒绝采纳的建议**：报告建议"CI 改用国内 Android SDK 镜像"，但本机无法验证任何镜像的
  目录布局（腾讯镜像返回 400），凭印象往 CI 写地址正是本轮纪律所禁止 ——
  改为 SDK 源可用 `ANDROID_SDK_REPO_BASE` 配置 + 失败信息直接给出三条排查路径
- **遗留**：38 条 P2 长尾未修；13 项待验证（多数需真机 / Gitee 流水线页面）

## R62 全仓重审 + 逐项修复（2026-09-25，记账补录于 09-29

> 五批覆盖 40 个主源文件 + App 级配置 + 测试网，1 P0 + 13 P1 + 18 P2 全部落码；详情见 notes/r62-full-review.md。

- **P0 · 平板断点布局从未生效**：`res/values-sw600dp/` 目录名非法（资源类型目录不可嵌套），
  AAPT2 静默忽略 → R27 的两栏 UI 是 250 行死文件。`git mv` 到 `res/layout-sw600dp/`。
  反证手段可复用：lint-baseline 的行号与 `res/layout/` 版逐行吻合、与 sw600dp 版零吻合。
- **内核层**：①`attachPlayerView` 回挂是空操作（`setPlayer()` 同实例早退 + 滤镜 Surface 未清）
  → 关滤镜/退小窗后主界面黑屏；②Cast/Media3 `importTransferState` 绕过 `prepare()` 致 `startPolling()`
  未启动 → R59 转移投屏后进度冻结/AB 失效/断点不落盘（**R54 的修复被 R59 新路径作废**），
  空 timeline 的 vacuous truth 还会"转移成功却不播"；③SurfaceView 判 `holder.surface` 判空恒真
  （对象构造期即创建）→ 改判 `isValid` + `removeCallback`；④ENDED 后 `play()`/`seekTo()` 死路。
- **会话层**：`resumeIfNeeded()` 连播分支不回读断点（R56 恢复后连播必从头起播）/
  `playPlaylist()` 预写 `currentMediaId` 破坏 `onMediaItemChanged` 守卫（R57 AB 跨项重置失效）。
- **渲染/预览/音频**：`EffectRenderView` 在 `RENDERMODE_WHEN_DIRTY` 下 setter 不 `requestRender()`
  （暂停态调色完全无响应）/ `clampOffset` 未算 FIT scale（留边视频可拖出全屏）/ EGL 重建时旧 Surface
  先于内核换挂 / AudioFx 瞬时失败被固化为永久"不支持" / `SeekFrameFetcher.release()` 漏 `shutdown`。
- **离线**：下载通知改 per-task id、下载链补 `foreground=true` + `PlatformScheduler`（javap 实证
  media3 1.11 **无** `SystemJobScheduler`，须补 `PlatformSchedulerService` 声明）。
- **UI**：触控锁未屏蔽双指缩放/平移（与"拦截一切触摸"宣称矛盾）/ 小窗·Cast 模式 `onStop` 早退跳过
  落盘（断点回退到开小窗之前）/ 通知小图标、TV banner、launcher 一图三用（拆分三份）。
- **门禁与地基**：Gitee Go 主 CI **无 Android SDK 供给环节**（是否真绿过无仓库内证据）→ 补 sdkmanager
  + `sdk.dir`；`-Pkernel=ijk` 首次纳入门禁（门禁五）；抽 `OfflineRouting` 纯函数 + **8 用例**补
  离线路由零覆盖区（R52 P0 + R55→R58 两轮返工区）；缓存 key 补 wrapper 因子与 `~/.m2`；
  `KERNEL_NAME` 进 BuildConfig（崩溃日志可区分双内核二进制）；`allowBackup` 撞 R55 的 filesDir
  下载缓存 → 补 backup_rules / data_extraction_rules 排除。
- **修复中另抓出一项 review 漏网回归（承重级）**：media3 1.11 把 `PreloadStatus` 全链从 µs 迁到 ms
  （字段 `durationUs`→`durationMs`），签名未变、编译器静默放过 → `NEIGHBOR_CACHE_US = 5_000_000`
  按 ms 解释 = 5000 秒 ≈ 邻项**全量预下载**。改 `NEIGHBOR_CACHE_MS = 5_000L`。
- **测试网**：83 → **11 文件 107 用例**（含 3 条"看着绿不承重"用例整改）；Robolectric `@Config(sdk=[34,36])`。
- **遗留**：①Gitee 流水线历史构建结果需在页面上核实；②R62 的回挂/黑屏/离线路由三块改动待实机验证
  （挂 R36 冒烟清单）；③真机项仍开放。

## R61 V2.0 候选池快查（2026-09-23

> Compose / 弹幕 / DRM / Room 四项一次算清账，给下一期规划打底；纯文档轮（notes/r61-v20-scan.md）。

- **Compose**：维持暂缓——1.11 生态已就绪（`media3-ui-compose(-material3)` maven 实证在架），
  但 parity 未确证、迁移成本不变（控制器 561 行重写 + 滤镜重接线 + 悬浮窗改造）；
- **弹幕**：降级长期项——DanmakuFlameMaster 三渠道（repo1 / aliyun / jitpack）全 404
  （原发 jcenter 已死），自绘成本远超学习型播放器的投入比例；
- **DRM**：低优先——ClearKey 全套 API 在场（jar 清单实证），成本在制作加密资产（shaka-packager）；
- **Room**：维持未触发（万条级媒体量 / 跨设备同步条件均未出现）；
- **规划转向**：功能已完备，重心转"真机回归 + 混淆开启回归（R37 遗留）+ 候选池按需启动"。

## R60 崩溃日志查看器（2026-09-23

> 遗留 #5 的本地闭环：CrashRedactor 落盘前已脱敏（R50/R53），补上"看见它"的入口（notes/r60-crash-viewer.md）。

- **入口**：工具面板"崩溃日志"项，**有崩溃文件才显示**（零噪音）；收口进 `ui/PlayerDialogs`
  （无 @UnstableApi 依赖，符合 R45g 约定）；
- **列表/详情**：时间戳（文件名解析）+ 大小，最近 10 条；等宽字体查看 + 单条删除 + 底部"清除全部"；
- **分享**：ACTION_SEND text/plain 走系统分享面板——脱敏文本无路径隐私，免 FileProvider
  的 authorities 配置与 manifest 变更（MVP 取舍记录在案）；
- 与 PlayerApp 写入端构成完整闭环：**落盘（脱敏）→ 查看 → 分享 → 清除**；
  lint baseline 重落（65 → 94 处，R45g 先例）。

## R59 官方播放状态转移（2026-09-23

> PlayerTransferState（Media3 1.11 新增）落地，销 R32 遗留"Cast 断点续投"（notes/r59-transfer-state.md）。

- **查证**：javap 实测 `fromPlayer` / `setToPlayer`——快照恢复覆盖 **timeline（全队列）、
  当前项+位置、playWhenReady、倍速、轨道选择参数**；
- **落地**：新增可选扩展接口 `kernel/TransferStateSelectable`（能力探测 pattern 第 6 次验证），
  Media3ControllerKernel / CastKernel 双实现；`PlaybackSession.castToCurrentStream`
  本地导出 → Cast 导入，**连播中投屏不再退化成单项断点重投**；
- **边界**：导出状态含非 http 项（本地 content:// 混入队列）不转移——接收端播不了本地文件，
  回退断点重投；exitCast 保持断点续播（非对称设计记录在案）；
- **坑**：`setToPlayer` 只恢复状态**不触发加载**——目标 player 必须显式 `prepare()`。

## R58 独立二审收口（2026-09-23

> 对 R49~R57（28 提交）的独立二审：修复质量逐项核验无新 P0/P1，唯一新发现如下
> （全篇见 notes/r58-second-review.md）。

- **[P2] R55 目录前缀打捞两头不讨好**：打捞前提（播放分片 uri ≠ 缓存 key）成立时，
  CacheDataSource 内部以同 key 查缓存照样 miss → 回源回写产生**无任务元数据的孤儿字节**
  （NoOp 永不驱逐、"删除任务"清不掉，磁盘慢性泄漏）；前提不成立时打捞纯多余；
- **修复**：`OfflineStore.isFragmentCached`（`getKeys().contains(uri)` + 字节复核，
  分片级精确匹配）替代 `isCompletedForStream` 打捞；未命中分片一律走在线链
  （PlaybackCache 边播缓存），不再产生孤儿字节；
- 真机验证项：HLS 下载后断网播放，确认 manifest 与分片两级 key 均以原 uri 命中。

## R57 P2 集中清扫（2026-09-20

> 销 R52 走查 P2 池五项（复核后 ReconnectPolicy 钳位已被 R49 覆盖，不重复改）。测试网 81 → 83。

- **字幕 MIME**：未知扩展一律当 SRT（.ass 解析成乱码）→ 返回 null 交内容探测；
  `text/plain; charset=utf-8` 带参数漏过兜底 → 先剥参数再判定
- **Equalizer 优先级**：构造传 0（最低）→ 15（UI 控制最高），防同 session 其他引擎抢占
- **AB 循环跨项残留**：A/B 点绑定旧项时间轴，切项重置（`onMediaItemChanged` uri 变化时）
- **供应链收窄**：阿里云 jcenter 镜像加 `includeGroup("tv.danmaku.ijk.media")`
  （精确匹配非前缀——写短了会挡掉 ijk 构件，门禁实录见 notes/r57-p2-sweep.md）
- **README 纠偏**：下载语义（暂停/恢复→全量）、路线图版本段（V1.8 / R1~R56）

## R56 生命周期修复（2026-09-19

> 销 R52 走查"UI 生命周期"组主项。

- **后台返回重连**：`onStop` 释放内核后 `onStart` 不重连，Home 返回画面黑、控制全失效；
  新增 `PlaybackSession.resumeIfNeeded()`（幂等，连播整队列重建/单项断点起播），
  `MainActivity.onStart` 接入。语义="离开即暂停，回来断点续播"（真后台播放需
  MediaSessionService，属新功能另立轮）

## R55 离线下载修复（2026-09-18

> 销 R52 走查"离线下载"组两项 P1。

- **LRU 静默删除用户下载**：`LeastRecentlyUsedCacheEvictor(2GB)` 会静默逐出已完成下载
  而 DownloadIndex 仍标 COMPLETED（断网起播卡缓冲不自愈）；改 `NoOpCacheEvictor`
  （永不自动驱逐）+ 目录 cacheDir→filesDir（"清除缓存"不再连带删下载）+
  `isCompleted` 补缓存字节复核
- **自适应流离线路由失效**：下载 id=顶层 manifest uri，播放 open 的是分片 uri，精确匹配
  恒 miss；新增 `isCompletedForStream`（精确 + 同目录前缀打捞），路由点切换

## R54 双内核一致性修复（2026-09-17

> 销 R52 走查"双内核一致性"组 3 项 P1（线程模型契约除外，需单独一轮）。

- **CastKernel 状态映射缺 PAUSED**：手写映射把 READY+!playWhenReady 映成 READY，
  投屏暂停时 UI 拿不到暂停态；修复为复用 `Media3EventBridge.stateOf`（与 media3 内核同源）
- **CastKernel 无进度轮询**：CastPlayer 不派发周期进度事件，投屏时进度条/AB 循环/断点全静默；
  补 500ms 轮询（与 ijk 同款机制，prepare 启动 / release 停止）
- **Media3ControllerKernel playlistSize 违反契约**：手工字段在单项 prepare 路径不更新，
  itemCount/next/previous/selectIndex 全部失真；修复为直读 `controller.mediaItemCount`
- **IjkPlayerKernel 换源 speed 不重投**：ijk setSpeed 不跨 native 实例，换源后
  `currentSpeed()` 与实际不符；onPrepared 起播后重投 `lastSpeed`
- **IjkPlayerKernel prepare 吞 pause**：prepare 无条件置 `pendingPlayWhenReady=true`，
  PREPARING 期用户暂停被覆写、prepared 一到自动起播；删除覆写（起播语义由 play() 置位）

## R53 数据/日志修复（2026-09-16

> 销 R52 走查"数据/日志"组 4 项 P1，全部纯代码修复 + 单测验证（测试网 72 → 81）。

- **播放日志空 timeline 崩溃**：`LoggingAnalyticsListener.log()` 无条件 `getWindow(...)`，
  空 timeline（`onPlayerError`/prepare 期）抛 IOOBE 崩进程——旁路组件带崩主流程；
  修复为 `runCatching` 降级（`mediaId=-`）
- **收藏表脏 JSON 清空**：org.json 对整个数组严格校验，一条坏元素毒化全表 →
  空表被 `add/remove` 回写，收藏真丢；修复为两层容错（逐条跳过 + 整体非法先备份原文
  `favorites_corrupt_backup` 再按 `{…}` 粒度打捞）
- **崩溃脱敏跨行吞栈**：Windows 家目录正则 `[^\]+` 不排换行，行尾路径把下一行栈帧
  整段吞进 `<user>`；修复为 `[^\r\n\\]+`
- **崩溃脱敏 URL 凭据**：补 `https?://user:pass@host` → `<credentials>@`（host 保留，
  延续"脱敏不妨碍排障"原则）

## R52 全仓走查（2026-09-19

> 整体代码 + 文档走查，修掉 **5 个 P0 + 2 个高频 P1**；余下 P1/P2 分组留档，
> 由 R53（数据/日志）→ R57（P2 池）逐组销项。

- **P0 ×5**：ijk native 实例 UAF（五处 player 身份守卫）/ media3 列表越界守卫 /
  抽帧线程崩溃 / GL 着色器崩溃 / 本地 `content://` 不可播；
- **P1 ×2**：`multiTouch` 手势永久失效 / 跨项 seek 误删断点历史；
- 全篇见 notes/r52-code-review.md。

## R51 走查（R46~R50 增量，2026-09-16

> 对 `b0f415c..66f3ac4` 六个提交的增量审查。方向全部正确，但**四道门禁里有一道是红的**。

### 修复
- **lint 门禁在 HEAD 上失败（P0）**：R50b 为音轨展示名读 `Format.bitrate`，而它在 media3 1.11
  仍是 `@UnstableApi` → `lintDebug`（`abortOnError = true`）直接 FAILED，
  R48 刚接进 CI 的门禁三**推上去必红**。修：调用点 `@SuppressLint("UnsafeOptInUsageError")` 显式豁免
  （实测 lint 8.9.1 接受），**不扩 baseline**——基线语义是"存量待清"，新增用法应就地可见可 review
- **`reconnectAttempt` 换源不复位（P3）**：注释称"换源/释放清零"，实际只在 `onPrepared` 归零 →
  直播 A 退避到第 2 次后切到直播 B，B 首个网络错误按 4s 而非 1s 退避。修：`doPrepare` 新源分支补复位
  （重连路径保持计数，否则退避永不推进）
- **5 条 lint 基线条目失配（P3，R45 拆解五遗留）**：Adapter 移出 MainActivity 后其告警换了文件，
  lint 报 5 个"新增"warning（warning 不拦构建故当时未察觉）。修：重落基线，**核对为纯等价迁移**
  （条目 118 不变、类型分布零差异，仅 MainActivity 75→70 / LibraryAdapters +5）
- **文档数字漂移（P3）**：README 的测试数（8 文件 57 用例 → 9 文件 72 用例）、
  release.md 的基线条目数（65 → 63）改为实测值
- **崩溃脱敏的家目录覆盖补全（P3）**：`CrashRedactor` 自称掩"宿主/构建机用户名"，实现却只有
  Windows 形态 `C:\Users\<name>\`；CI 是 ubuntu、开发者可能用 macOS，`/home/<name>/` 与
  `/Users/<name>/` 同样会带出用户名。补齐两种 Unix 形态 + Windows 改大小写不敏感；
  Unix 规则锚定到路径起点，避免误伤 `/storage/emulated/0/home/...` 这类应用侧路径
  （脱敏不得妨碍排障），并加防误伤回归用例。测试 6 → 10
- **下载失败后无法重试（P2）**：下载管理对话框对失败任务只给"删除"，播放器"下载"按钮又统一
  提示"已在下载列表"——两个入口都是死胡同。**注意直觉修法（加"继续"走 resumeDownloads）是假按钮**：
  AndroidX 源码里终态任务不在 `DownloadManager` 的 `downloads` 列表内，`syncTasks()` 遇
  `STATE_FAILED` 直接抛异常，`resumeDownloads()` 救不回；正确做法是重新 `addDownload(同一 request)`
  （`mergeRequest()` 按新建处理并置回 QUEUED，缓存分片保留）。已按此实现两处入口，
  并在代码注释里写明"为什么不能用 resume"
- **顺带清掉两条 `SwitchIntDef` 基线**：`PlayerDownloadService` 那个只处理"完成/失败"的 `when`
  补显式 `else -> Unit`（其余状态由基类前台通知负责），失败态 `when` 补 `STATE_REMOVING` 分支；
  lint 基线条目 118 → **92**
- **`EffectRenderView` 的 Surface 交接竞态（P3）**：主线程与 GL 线程共同操作一个 `Surface`，
  两个方向都在 post 时**捕获**了易失对象——`attachKernel` 捕获 Surface（EGL 重建后会交给内核
  一个已释放的 Surface）、`onSurfaceCreated` 捕获 action（期间关滤镜会把内核挂回本视图 →
  黑屏）。统一改为"**post 执行时才取**"；并把"先释放旧对象再赋值新对象"改为"先发布新对象再释放旧的"，
  消除"字段指向已释放 Surface"的窗口
- **`PlayerDialogs.Host` 收窄为只读（P3）**：R8 `usage.txt` 反查 + grep 双重确认，`var effectEnabled`
  的 setter 从未被调用（对话框只读不写渲染模式开关），改 `val` 以免暴露一个不存在的写入口

### 修复
- **明文 HTTP 流被平台拦掉（P2）**：清单里既无 `usesCleartextTraffic` 也无 `networkSecurityConfig`，
  而 targetSdk 28+ 起 cleartext 默认禁止——README 宣称的"网络 URL 全能播放"对 `http://` 不成立，
  NAS/局域网点播（`http://192.168.x.x:8080/...`）一律失败，且用户只看到笼统的 NETWORK 错误。
  已显式放开并在清单注明权衡（应用级放开，做不到只对局域网网段开口子；回退方式已写明）
- **点媒体通知不回 App（P2）**：`MediaSession` 未设 `sessionActivity`，而 media3 的默认通知
  只在它非空时才给通知 `setContentIntent`——通知栏点整条通知毫无反应，系统媒体控件/车机的
  "打开应用"入口同样失效（与 R45 的 `POST_NOTIFICATIONS` 未申请同属"通知链路没在真机验过"）。
  已挂 PendingIntent（`SINGLE_TOP` 防叠实例 + `FLAG_IMMUTABLE`）

### 包体（P2）
- **release APK 18.0MB → 4.2MB（−76%）**：`usage.txt` 显示 R8 早已把 `IjkPlayerKernel` 整个类
  当死代码删除（`USE_MEDIA3` 为 const → else 分支不可达），**但 native 库不归 R8 管**——
  包里仍躺着 13.6MB 的 `libijk*.so`。修法：把内核开关从源码常量提为 Gradle 属性
  `-Pkernel=media3|ijk`（默认 media3），由它**同时**驱动 `buildConfigField` 与
  `packaging.jniLibs.excludes`，代码侧选择与 native 打包策略同源、结构上不会脱节。
  实测：默认包 ijk `.so` 数为 0；`-Pkernel=ijk` 构建成功且 9 个 `.so` 全部回来；
  非法属性值直接报错。**没有**简单粗暴地排除 `.so`——那会让"改一处常量换内核"的既定
  工作流产出一运行就 UnsatisfiedLinkError 的包

### 流程
- **本地验证命令必须含 `lintDebug`**：R49/R50 两轮的验证记录都只跑 `assembleDebug + testDebugUnitTest`，
  F1 因此连续两轮没被发现——已写入 `docs/notes/release.md` 作为固定约定

### 验证
- 修复后四道门禁全绿：`assembleDebug` / `testDebugUnitTest`（9 文件 72 用例）/ `lintDebug`（0 error）/ `assembleRelease`
- 报告：docs/notes/r51-code-review.md

## V1.8（遗留收口，R47~R48，2026-09-13）

### 修复
- **ijk 直播判定显式化**（遗留 §2）：重连判定从"瞬时 duration<=0"改为源级
  `liveConfirmed` 显式标志（prepared 后确认）——此前点播流在 prepared 前失败会被误判为
  直播而静默退避重连，用户只见转圈不见错误；`ReconnectPolicy.nextDelay` 签名迁移，
  测试用例同步（5 例全绿）
### CI
- 双流水线（Master/Branch）加 `assembleRelease` 门禁（遗留 §4）：R8/混淆路径此前无 CI 回归网
### 文档
- 新增 notes/v1.8-live-gate.md；ROADMAP/04/learning README 同步

## R50 遗留收口（2026-09-14

> 处理遗留清单中"无需真机即可解决"的三项（真机冒烟仍开放）。全部为纯逻辑改动，测试网 57 → 68 用例。

### 新增
- **崩溃日志脱敏**（`util/CrashRedactor` + `PlayerApp`）：落盘前掩掉设备级标识
  （`/data/user/<n>/` → `<id>`、`/storage/emulated/<n>/`、宿主 `C:\Users\<name>\` → `<user>`），
  包名/文件名/类名行号原样保留（可定位性优先）。为将来接入上报通道做好前置

### 改进
- **音轨粒度细化**（`TrackSelectionMapper.labelOf`）：音轨展示名附**声道布局与码率**
  （`en · 立体声 · 128kbps`、`en · 5.1 · 384kbps`）——此前同语言多编码档展示名逐字相同被折叠成
  一条，用户选不到 5.1/高码率档；现在可区分即逐条展开，展示名仍完全一致时保留折叠兜底

### 修复
- **直播判定时序边界**（`ReconnectPolicy.isLiveStream` + `IjkPlayerKernel`）：判定语义明确为
  "prepared 之前恒非直播（R47 核心不回退）+ prepared 之后按实时时长判定"，并在 **onError 时重算**——
  moov 后置的 MP4 在 prepared 时刻读不到时长（误判直播）的情况，错误发生时若时长已就绪即自动纠正为非直播

### 验证
- `assembleDebug` + `testDebugUnitTest` BUILD SUCCESSFUL；**9 文件 68 用例 / 0 失败 / 0 错误**
- 报告：docs/notes/r50-legacy-closure.md（含 `Format.Builder` 无 `setBitrate`、须用 `setAverageBitrate` 的 javap 实测结论）

## R49 增量走查（V1.8 回归修复，2026-09-14

> 背景：v1.2 tag 后 V1.8 两轮（R47 直播门卫 / R48 CI release 门禁）的增量走查。
> 走查发现 R47 的手工编辑误删了两行关键语句，引入 1 个 P0 与 1 个 P1 回归，已全部修复。

### 修复
- **`doPrepare` 丢失 `releasePlayer()`**（`IjkPlayerKernel`，P0）：换源/列表切集/连播自动切下一项/
  重连共 6 个调用点每次都新建 `IjkMediaPlayer` 而旧实例永不释放 → native 解码器与内存逐次泄漏
  （本地列表整组连播每集泄漏一个原生播放器）。已恢复调用与注释
- **`currentSource` 丢失赋值**（P1）：该字段仍被 `reconnectRunnable` 读取（`playlist.getOrNull(index) ?: currentSource`），
  赋值消失后恒为 null → **单项播放（直链 URL/单个本地文件）的直播重连永久失效**。已随上一条一并恢复
- **`ReconnectPolicy.nextDelay` 负 attempt 位移溢出**（P3）：`shl` 负数按 64 取模 → 返回负延迟使退避失效；
  改 `attempt.coerceIn(0, 3)`，并补负 attempt 用例
- **`ReconnectPolicyTest` 断言重复**（P3）：三分态压成 boolean 后两条用例逐字相同；去重并在注释说明
  "点播与未知态在 policy 层同表现，区分在内核层"
- **CI gradle 版本漂移**（P2）：双流水线 `gradleVersion` 8.9 与项目基线（wrapper 8.11.1 / AGP 8.9.1 要求 ≥8.11.1）
  冲突，新加的 release 门禁可能直接起不来；已改 8.11.1 并注明以 wrapper 为准

### 验证
- `assembleDebug` BUILD SUCCESSFUL（1m34s，APK 35.8MB）
- `testDebugUnitTest` **8 文件 57 用例 / 0 失败 / 0 错误**
- 报告：docs/notes/r49-code-review.md（含本机构建 `--no-daemon` 被沙箱杀、须用 `--daemon` 的环境结论）

## 文档轮（R46，2026-09-13）

> 补齐 R31~R45 大改造后的结构文档（无代码变更）。

### 新增
- **[docs/learning/09-架构总览与模块地图.md](docs/learning/09-架构总览与模块地图.md)**：分层模块地图、
  内核抽象现状与三内核能力矩阵、构建/依赖基线、测试地图（8 文件 57 用例）、MainActivity 拆解轨迹
  （1413 → 934 行）、文档地图、已知遗留与候选池
- **[docs/notes/README.md](docs/notes/README.md)**：notes 索引（"你要做什么 → 先看这篇"）

### 同步
- `docs/learning/README.md`：索引挂 09；迭代记录补 v1.18~v1.26（V1.0 收尾 → R45）；修编号重复
- `docs/learning/04`：进度追踪表补 R31~R46（含 R36 真机冒烟推迟状态）；R31 起轮次详情改为指针（避免双份维护）
- `docs/learning/07`：迭代记录补 R26~R45 沉淀去向（功能类进 notes）
- `docs/learning/99`：已解决的"字幕文档 404"移入已解决区；补记 R45 走查闭环
- `docs/ROADMAP.md`：删除与 V1.1~V1.7 详细章节重复的旧清单（改为导航段）；头部补当前状态；
  工程约定补构建基线与质量门禁
- `README.md`：工程结构按分层重写；测试数统一为实测 **57 用例**（原写 50）；目录结构补 09 与 notes 索引

## v1.2.1（R45 全量代码走查，2026-09-13）

> 背景：v1.2 打 tag 后对全仓做了一轮 code review（重点：宣称的功能是否真的可达），
> 修掉 4 类"功能在、路径不通"的问题，并把轨道映射抽成纯逻辑补测试网（37 → 50 用例）。

### 修复
- **清晰度/音轨切换实际锁在第 0 档**（`TrackSelectable` / `Media3ControllerKernel`）：
  `availableTracks` 此前一组只产出一条（label 取 `getTrackFormat(0)`），`selectTrack` 又固定
  选组内 0 号轨——而自适应流（HLS/DASH 多档清晰度）的全部档位都落在同一个 TrackGroup 里，
  于是"清晰度切换"只能锁到第 0 档（通常码率最低）并顺带关掉 ABR，音轨同理。现按
  (组下标, 组内轨下标) 两维枚举与选择；组内展示名一致时（同语言多编码档音轨）折叠为一条，
  避免 UI 刷屏
- **同类型多组时 `setDisabledTrackTypes` 会禁掉整个类型**：旧实现把"同类型其它组"的类型整体
  禁用，而 Media3 中禁用的类型不会被 override 救回，选完可能反而没有该类型轨道；改为用
  `clearOverridesOfType(type)` 表达同类型组间互斥
- **Android 13+ 通知全部不显示**（`MainActivity`）：`POST_NOTIFICATIONS` 只声明、从未运行时申请，
  导致媒体通知（后台播放/通知栏控制/线控）与离线下载进度通知静默失效；现按 API 分级申请
- **MediaController 异步连接竞态泄漏**（`Media3ControllerKernel`）：`buildAsync` 的 future 未持有，
  release 后回调仍会把 controller 赋值回来，快速切源时每次泄漏一个活控制器；现复用同一次连接、
  ready 回调统一派发，release 时经 `MediaController.releaseFuture` 收尾
- **进度条缓冲条整型溢出**（`PlayerControllerView`）：`bufferedPercentage * seekBar.max` 用 Int 相乘，
  超过约 5.96 小时的媒体会溢出为负（缓冲条错乱）；改 Long 运算
- **本地视频库在 Android 12 及以下永远拉不到**（`MainActivity`）：申请权限写死
  `READ_MEDIA_VIDEO`（API 33 才引入），低版本上是未知权限 → `requestPermissions` 不弹框直接 denied，
  点"本地"永远空列表。改为按版本选权限名，并识别 Android 14 的"仅选中部分媒体"
  （`READ_MEDIA_VISUAL_USER_SELECTED`）
- **控制栏单行挤 16 个控件**（`view_player_controller.xml`）：15 个 `wrap_content` 按钮 + 一个
  `layout_weight=1` 的 SeekBar 同处一行，360dp 竖屏必然溢出 → 进度条被压成 0 宽、行尾按钮被裁到屏外。
  改为两行：播控/进度一行，次要功能一行且可横向滚动（id 不变，Kotlin 零改动）
- **MainActivity 拆解四**（`ui/PlayerDialogs`）：10 个对话框/面板（工具面板、滤镜面板、
  均衡器、收藏、队列、轨道、倍速等）自 Activity 抽出，沿用 FloatWindow/Cast/Pip 控制器的
  Host 回调套路，Activity **1357 → 1053 行**（纯搬移、行为不变）。离线下载与字幕样式
  两处**故意留在 Activity**——它们依赖 media3 1.11 的 @UnstableApi 入口
  （`OfflineStore`/`DownloadService`、`PlayerView.subtitleView`），搬进新文件会让 lint
  baseline 存量条目失配并产生新增 Error；已在代码注释与走查报告记录
- **MainActivity 拆解五**（`ui/LibraryAdapters`）：两个 RecyclerView Adapter
  （`HistoryAdapter` / `Row` / `VideoAdapter`，137 行）自 Activity 抽出，Activity 再降
  **1053 → 932 行**；抽出后只依赖数据模型与 onClick 回调，可独立复用
- **文件夹排序大小写敏感**（`LibraryRepository.groupAndSort`）：`toSortedMap(compareBy { it })`
  用的是 String 自然序（大小写敏感），与组内文件名的 `lowercase()` 排序不一致——ROM 给出的
  bucket 名大小写混用时用户会看到两段各自 alphabetical 的列表。改为大小写无关，
  并补 `LibraryRepositoryTest` 7 用例（50 → 57；这是该纯逻辑自 R34 抽层后首次进测试网）
- **ijk 空队列崩溃**（`IjkPlayerKernel`）：`setPlaylist(emptyList())` 时 `coerceIn(0, -1)` 抛
  IllegalArgumentException，加空队列短路

### 工程
- 新增 `kernel/TrackSelectionMapper`（纯逻辑：Tracks → TrackInfo 列表 / 选择参数构造 /
  自动恢复），配套 `TrackSelectionMapperTest` 13 用例（37 → 50）；其中"同组 Format 语言必须
  一致"是 Media3 `TrackGroup.verifyCorrectness` 的真实约束，由测试夹具暴露
- `.devcontainer/setup-android-sdk.sh`：平台包 34 → 36（compileSdk 36 后容器内构建必失败）
- CI 门禁补 `lintDebug`（此前 lint 只在本地跑，`abortOnError` 门禁在 CI 缺失）

## v1.2（当前，R29~R44 十六轮迭代全部完成）

- **V1.1 工程地基**（R29~R30）：Media3 1.4.1 → 1.11.0 升级（`assembleDebug`/`test` 全绿 +
  Bonus 落地：网络流缩略图 R32a、DefaultPreloadManager 邻项预载 R32b、Player.mute R32c）；
  崩溃落盘（`PlayerApp` 写 `cacheDir/crash/`，本地自取、**无上报通道故未做脱敏**——R45 走查
  修正此处早先"崩溃脱敏"的表述）；Git 低频提交约定
- **V1.2 体验与发布**（R31~R37）：V0.9 遗留收口 + R37 混淆开启（R8 + shrinkResources +
  ijk JNI keep 规则 + mapping.txt 归档约定，release 18.8MB）
- **V1.3 架构健康**（R33~R35）：测试网 4 → 20（纯逻辑抽出 StreamTypes/HistoryMetaCodec/
  PreloadPolicy，单测抓到 guessMime 不剥离 fragment 真 bug）；MainActivity 拆解一/二
  （`data/LibraryRepository` + `session/PlaybackSession`，Host 接口分离 UI 回调）
- **V1.5 架构健康续**（R38~R39）：MainActivity 拆解三（`FloatWindowController` /
  `CastSessionController` / `PipController` + `PlayerViewAttachable` 统一双内核签名，
  1513 → 1345 行）；Robolectric 4.16 引入，PositionStore >95% 清除规则真用例（20 → 32 用例）
- **V1.6 工程质量冲刺**（R40~R44）：ijk 直播重连（`ReconnectPolicy` 指数退避 1s→2s→4s→8s 封顶，
  8s，仅直播流，网络类错误静默重试）；Lint 基线（修 NewApi/MissingPermission/Manifest，
  65 处存量 UnstableApi 锁 baseline + abortOnError 门禁）；Gitee Go CI（`.workflow/`
  构建+单测双门禁）；Compose 查证（决策=暂缓，media3-ui-compose 未对等，
  复评条件见 docs/notes/r43-compose-decision.md）

## V1.0（R26~R28，发布准备；R11~R28 十八轮迭代全部完成，tag v1.0）

- 深色主题确认（DayNight）+ 无障碍补齐、sw600dp 大屏两栏布局、
  release 签名构建（keystore 不入库）、发布流程文档（docs/notes/release.md）

## V0.9 · 工程质量（R23~R25，2026-09-12）

- 队列邻项预加载（官方 PreloadConfiguration）
- 崩溃落盘（PlayerApp 全局 handler → cacheDir/crash/）
- 播放事件日志链（AnalyticsListener → Logcat + 本地文件）
- EventBridge 单测 4 用例全绿 + CI test 任务
  ——**单测首杀真 bug**：直播自愈分支因 IOException 继承关系永不可达（V0.3 起），已修复

## V0.8 · 内容生态（R20~R22，2026-09-12）

- 收藏体系（JSON 存储，FavoritesStore）
- 字幕样式面板（大小/颜色/背景，CaptionStyleCompat）
- 本地库搜索（MediaStore LIKE）

## V0.7 · 交互与体验深化（R17~R19，2026-09-12）

- 长按 2x（抬起恢复/滑动让位）、双击区域化（±10s/暂停）
- AB 循环、逐帧步进、截图存相册（PixelCopy）
- 均衡器（audioSessionId，Media3 内核）

## v0.6（列表与体系化六轮全部完成）

### 新增
- **播放队列/连播**（R11）：`PlaylistSelectable` 可选扩展接口（Media3 原生 timeline /
  ijk 内部队列模拟），本地文件夹整组连播、队列对话框、上一集/下一集、播完自动续播，
  切换时旧项断点经进度缓冲正确落盘
- **滤镜扩展**（R12）：对比度/饱和度/色温 uniforms + 双指缩放平移（offset clamp）+ 面板复位
- **离线下载**（R13）：`PlayerDownloadService`（dataSync 前台）+ DownloadIndex 持久化队列，
  下载/暂停/恢复/删除，独立 2GB 下载缓存与播放缓存物理分离
- **离线优先播放**（R13）：`OfflineFirstDataSource` 按 DownloadIndex 路由——已下载内容断网可播
- **进度缩略图预览**（R14）：`SeekFrameFetcher` MMR 即时抽帧（本地资源启用，网络流降级
  时间提示），代数防过期 + API 分级兼容
- **Cast 投屏**（R15）：`CastKernel` 第三内核（官方 Default Receiver），投屏对话框 +
  会话切换，断点续投/切回本地自动续播
- **直播语义**（R16）：无总时长流自动识别——seekBar 禁用 + 「● 直播」徽标

### 修复
- MainActivity.onDestroy 编辑残留导致的类体提前闭合（R14 过程中发现并修复）

### 文档
- 07 专题五~十（列表/渲染/下载/缩略图/Cast/直播），04 R11~R16 验收 + V0.6 复盘，
  18 轮迭代规划（R11~R28，V0.6~V1.0）落盘

## v0.5（全项完成）

### 新增
- **滤镜**：镜像 + 亮度（GL 渲染管线 `render/EffectRenderView`——解码器 → SurfaceTexture(OES)
  → 着色器（镜像翻 U / 亮度乘系数）→ 屏幕；FIT 缩放含 90/270 旋转交换宽高；
  双内核经 `attachSurface` 通吃，播放中可实时切换/关闭）
- **小窗悬浮播放**：渲染转移方案——悬浮窗内新建 PlayerView 接管内核渲染，
  单击小窗返回应用、拖动移窗；悬浮窗权限引导（`SYSTEM_ALERT_WINDOW`）；与 PiP 自动进入互斥
- **Android TV 焦点适配**：Leanback 桌面入口 + banner、媒体键（播放/暂停/快进/快退）
  与 OK 键播放控制、列表行遥控器焦点高亮
- 触控锁屏（V0.2 收尾遗留）：锁定后拦截一切触摸（含手势/按钮），双击解锁

### 修复（基线不可编译问题，2026-09-12）
- `libs.versions.toml`：`ijkplayer-x86_64` alias 非法（`_` 被版本目录当分隔符且 `64` 为纯数字段，
  访问器无法生成）→ 更名 `ijkplayer-x8664`（Maven 坐标不变）
- `settings.gradle.kts`：ijkplayer 0.8.8 全系构件只发布在已关站的 jcenter，Maven Central 无货
  → 增加阿里云 jcenter 镜像源兜底
- `IjkPlayerKernel`：双 companion object 编译错误（合并）；`setOnInfoListener` 缺 Boolean 返回值
- `Media3ControllerKernel`：`Tracks.Group` 误当 `TrackGroup` 子类（实为包装类，
  经 `mediaTrackGroup` 取底层对象）；`setSpeed` 重复定义；`PlaybackParameters.buildUpon()`
  在 Media3 1.4.1 不存在（改 `withSpeed`）；`setDisabledTrackTypes` 需 `Set`（原传 `List`）
- `PlaybackCache`：`SimpleCache.cacheSize`/`clear()` 在 Media3 无此 API
  → `getCacheSpace()` / `getKeys()+removeResource`
- `MainActivity`：`SpeedSelectable` 接口上调用不存在的 `setSpeed`（该方法在核心接口 `KernelPlayer`）

## v0.4

- 后台播放：MediaSession 集成（PlaybackService 持有播放器）+ 通知栏控制 + 线控
- 断点续播：PlaybackPositionStore（mediaId 主键、>95% 清除、直播跳过）
- 画中画 PiP（autoEnterEnabled 随播放状态更新）
- 外挂字幕（SRT/WebVTT，MIME 按扩展名兜底）
- 音轨/清晰度切换（TrackSelectable 可选扩展接口）
- 播放统一走 Service，Media3Kernel 本地实例方案退役，事件翻译桥抽取为 Media3EventBridge

## v0.3

- 内核抽象层 KernelPlayer（"最小稳定核心 + 可选扩展接口"，照 06 草案）
- 播放状态机统一（KernelState 7 态）+ 结构化错误分类 + 直播自愈
- 本地视频库：MediaStore 扫描 + 权限动态申请 + 进度轮询收口内核层

## v0.2

- 自定义控制器：播放/暂停、进度条、单击显隐、双击播放暂停
- 手势：水平滑快进（抬起才 seek）、左半屏亮度、右半屏音量
- 全屏切换 + 方向锁（SharedPreferences 持久化）

## v0.1

- 最小可播：Media3 + 默认 PlayerView，本地 asset + 网络直链（MP4/HLS/DASH）
- 自定义 URL 输入 + MIME 自动识别；Player 生命周期正确处理
- 云端开发配置：.devcontainer + GitHub Actions 自动编译出 APK
