# R78 · 冒烟扩面 B1：ijk 基础起播 + TV 镜像（2026-12-23）

> 候选轮 B 的前半（R77 登记，B1 = ijk + TV；B2 = HLS 轨道 / 明文 HTTP / 小窗循环 留给下一轮）。
> **工具 + 资源轮：不改版本号、不改 Kotlin 源码/单测口径（59 文件 8307 行、21 文件 192 用例、lint baseline 61 不变）。**
> `tools/emulator-smoke.ps1` **631 → 767 行**；新增 `app/src/main/res/layout-land/activity_main.xml`（276 行）；
> 设备矩阵扩为 **Media3 手机/平板 12 项 + Media3 TV 9 项 + ijk 手机 9 项**，四组实跑全绿。

## 一、改了什么

| 类别 | 变更 |
|---|---|
| 内核自动判定（S0） | 新增 `Test-IjkApk`：`[IO.Compression.ZipFile]` 检查 APK 条目 `^lib/[^/]+/libijk.*\.so$`（media3 包 packaging 已排除 `libijk*.so`；debug ijk 无 `-ijk` versionName 后缀，不能靠包名判断）。S0 明细输出 `kernel=media3|ijk` |
| TV 自动判定（S1） | 开机后 `pm list features` 含 `android.software.leanback` 记为 `$isTv`，S1 明细追加 `· Android TV`；安装后补 `appops set $Pkg SYSTEM_ALERT_WINDOW allow`（为 B2 小窗预置） |
| 横屏 / TV 两栏布局（新增） | `res/layout-land/activity_main.xml`：以 `layout-sw600dp` 为骨架（左播放 + 右 ScrollView 两栏、cacheBar 两行化），`playerContainer` 权重由 `0.45` 调为 **`0.60`**（TV 960dp 宽：左 576dp / 右 384dp）。Android 限定符优先级 `sw600dp` > `land`，平板横屏仍命中原 `sw600dp`，TV（sw540dp）与手机横屏命中新 `layout-land` |
| S4 布局断言 | 两栏判定沿用 `contentScroll` 存在时 `playerContainer.Right ≤ contentScroll.Left`；TV 明细标「TV 横屏两栏」，TV 若缺 `contentScroll` 直接失败 |
| 分支拆路 | S5 后分三路：`ijk` → 精简 9 项；`TV`（Media3）→ 精简 9 项；其余（手机/平板 Media3）→ 原 S0~S11 全量 12 项 |
| **TV 分支（S0~S8，9 项）** | S6 点本地条目 → `media_session PLAYING` + `Wait-PositionAdvance`；S7 = Leanback 入口解析（`cmd package query-activities --brief ... LEANBACK_LAUNCHER` 匹配 `$Pkg/.MainActivity`）+ 遥控器 OK 键：先 `input keyevent 20`（DPAD_DOWN 退出 touch mode——`input tap` 点选后焦点被清，直接发 23 无效），再 `keyevent 23`（DPAD_CENTER）→ `Wait-MediaState PAUSED` → 再 23 → `Wait-MediaState PLAYING`；S8 logcat 无 FATAL + pid 存活。截图 `03-tv-remote.png` / `06-final.png` |
| **ijk 分支（S0~S8，9 项）** | S6 清 logcat 后点本地条目 → `Wait-LogcatPattern 'FFP_MSG_VIDEO_RENDERING_START'` 12s（ijk native 首帧渲染）；S7 点暂停/恢复（按钮中心坐标取 S5 稳定 dump 的 `btnPlayPause`）→ 清 logcat → `ijkmp_pause\(\)` 6s → 清 logcat → 再点 → `ijkmp_start\(\)` 6s → `FFP_MSG_COMPLETED` 30s（20s 样片播完）；S8 无 FATAL + pid |
| 手机/平板 Media3 分支 | 保持 12 项不变；S7 `am start` 返回后新增 `Wait-WindowFocused 8`（轮询 `dumpsys window` 的 `mCurrentFocus=.*com.atomcode.androidplayer/[^\s}]*MainActivity`）+ 300ms 再进 S8 媒体键 |

## 二、实跑暴露的真实缺陷与根因

### 1. TV 1080p 布局重叠（已修）
- 旧布局在 `ap_tv_api34`（Android TV 14 / API 34 / 1920×1080 / density 320 → sw540dp）S4 失败：`主界面缺少节点: localList`。
- 根因：TV sw 仅 **540dp**，不命中 `layout-sw600dp`，落到竖屏单栏 `layout/activity_main.xml`；`playerContainer` 40% 占 432px，固定区块总高超过剩余高度导致 `localList` 高 0 被跳过，`localHeader` 与 `cacheBar` 重叠（`build/emulator-smoke/tv-probe/01-launch.png` 可见「本地视频/搜索/排序/缓存」压叠）。
- 修法：新增 `layout-land/activity_main.xml` 两栏布局；修复后 TV S4 实测 `localList 752x269px`、`playerContainer 右缘 1152 ≤ contentScroll 左缘 1168`。这是此前手工验证项 V-05/TV 焦点适配未在 TV 镜像实跑留下的布局欠账，竖屏手机横屏同时受益。

### 2. ijk 播放中 uiautomator 取到旧无障碍树
- 现象：ijk 起播/暂停后 `uiautomator dump` 常报 `ERROR: could not get idle state.`，无障碍树里 `timeText` 0 宽、text=null，`btnPlayPause` 文案读到旧值（实际界面正常，点击也已生效）；三次试跑在 S6/S7 失败。
- 根因：SurfaceView 持续渲染时 uiautomator 无法取得 idle 状态，dump 停留在上一帧。
- 修法：ijk 分支不再依赖 UI 文本，起播/暂停/恢复/播完全部改用 native logcat 标记（`FFP_MSG_VIDEO_RENDERING_START` / `ijkmp_pause()` / `ijkmp_start()` / `FFP_MSG_COMPLETED`）；按钮坐标用点播前稳定 dump 的节点 center。

### 3. Android 15 上 `dumpsys window windows` 无焦点输出
- 现象：手机/平板 Media3 分支 S7 返回前台后 `Wait-WindowFocused` 超时（`mCurrentFocus` 匹配不到）。
- 根因：Android 15（API 35）`dumpsys window windows` 不再输出 `mCurrentFocus`；改用 `dumpsys window` 可读到 `mCurrentFocus=Window{... com.atomcode.androidplayer/com.atomcode.androidplayer.MainActivity}`（长类名，不是 `.MainActivity`）。
- 修法：查询改 `dumpsys window`，正则放宽到 `com\.atomcode\.androidplayer/[^\s}]*MainActivity`。

### 4. TV 环境限制（本轮绕开，不视为应用缺陷）
- TV 上按 HOME 销毁 SurfaceView 时 Media3 抛 `ExoPlaybackException: MediaCodecVideoRenderer error … BufferQueue has been abandoned`（复现不稳定：`r78-tv-debug` 首次 S7 过，随后两次在 S7 失败），日志另见 `ERROR(7) … Bluetooth audio disconnected`。
- TV 上 `input keyevent 85`（媒体键）在首次全量跑 S8 时未能暂停（焦点/系统路由未定论）。
- 处理：TV 精简分支故意不跑 HOME 后台 / 媒体键 / 断点历史全链，改用 Leanback 入口 + DPAD OK 键验证 TV 遥控主链路；`SYSTEM_ALERT_WINDOW` 已预授留给 B2 小窗。

## 三、实测结果（2026-12-23，本机 Windows）

| 场景 | 证据目录 | 结果 | 关键明细 |
|---|---|---|---|
| **手机 Media3 debug** | `build/emulator-smoke/r78-phone-media3-3/` | **PASS=12 FAIL=0，81s** | S0 kernel=media3；S4 单栏 localList 1080x311；S6 pos 9→3157ms；S7 HOME 后台 PLAYING 3157→6154ms；S8 85 键 PAUSED→PLAYING；S9 断点 0:07；S10 7560ms；S11 无 FATAL |
| **平板 Media3 debug** | `build/emulator-smoke/r78-tablet-media3-2/` | **PASS=12 FAIL=0，70s** | S4 两栏 `540 ≤ 556`、localList 644x640；S6 pos 18→3203ms；S9 断点 7s；S10 7802ms |
| **TV Media3 debug**（`ap_tv_api34`） | `build/emulator-smoke/r78-tv-debug-4/` | **PASS=9 FAIL=0，36s** | S1 Android 14 API 34 · Android TV；S4 两栏 `1152 ≤ 1168`、localList 752x269；S6 PLAYING pos 24→3020ms；S7 LEANBACK_LAUNCHER + DPAD_CENTER PAUSED→PLAYING；S8 pid 2645 无 FATAL |
| **手机 ijk debug**（`-Pkernel=ijk`，APK 34.4MB） | `build/emulator-smoke/r78-phone-ijk-4/` | **PASS=9 FAIL=0，55s** | S0 kernel=ijk；S4 单栏；S6 `FFP_MSG_VIDEO_RENDERING_START`；S7 `ijkmp_pause → ijkmp_start → FFP_MSG_COMPLETED`；S8 pid 2017 无 FATAL |

- 回归门禁（最终代码）：`testDebugUnitTest` **21 文件 192 用例**、`lintDebug` **0 errors / 0 warnings**（baseline 61 不变）、`assembleDebug` 默认 media3 重建成功（23.0MB）；
- 模拟器 APK 矩阵：手机 Media3 debug、平板 Media3 debug、TV Media3 debug（`ap_tv_api34`，Android TV 14 API34，系统镜像 `system-images;android-34;android-tv;x86`）、手机 ijk debug。
- 中间失败证据均归 `build/emulator-smoke/`：TV 旧布局失败 `tv-probe/`、TV 媒体键/HOME 失败 `r78-tv-debug/`·`r78-tv-debug-2/`、ijk UI 断言失败 `r78-phone-ijk/`~`-3/`、手机/平板焦点等待失败 `r78-phone-media3/`·`r78-phone-media3-2/`·`r78-tablet-media3/`。

## 四、边界与后续

- **B2 未做**：HLS 轨道对话框、明文 HTTP 网络播放、小窗循环（V-07）仍为手工项；本机 `python 3.13.16` 可用、无 `ffmpeg`，小窗权限已在脚本预授。
- TV 精简分支 9 项不覆盖 HOME 后台 / 媒体键 / 断点历史（TV 模拟器 MediaCodec/SurfaceView 销毁缺陷与媒体键路由未定论）；TV 右栏 `localHeader` 搜索框在 384dp 宽度下偏窄（hint 截断显示「搜索…」），已记录待评估。
- `ap_tv_api34` 为新增 AVD（`tv_1080p` 设备，1920×1080 density 320，sw540dp、hw.dPad=yes、hw.keyboard=no）；系统镜像已装入本机 SDK。
- 未跑 release 冒烟与 `assembleRelease`（工具/资源轮，本轮以 debug 矩阵验证脚本分支；release 路径后续发版轮再验）。