# R79 · 冒烟扩面 B2：明文 HTTP + HLS 轨道 + 小窗循环（2026-12-23）

> 候选轮 B 的后半（R78 完成 B1 ijk+TV，本轮完成 B2）。**工具 + 文档轮：不改 Kotlin 源码/布局/单测口径，不改版本号**（仍在 v1.4.0 之后未发版）。
> `tools/emulator-smoke.ps1` **767 → 1148 行（+381）**；Media3 手机/平板全量分支 **12 → 15 项（S0~S14）**，TV 精简 9 项 / ijk 精简 9 项不变。
> 实测：手机 Media3 **15/15**、平板 Media3 **15/15**、TV **9/9**、手机 ijk **9/9** 全绿。

## 一、三项新断言怎么测

| 断言 | 步骤 | 判定 |
|---|---|---|
| **S11 明文 HTTP 起播** | 脚本选本机空闲端口起临时 Python 静态服务器（`python -m http.server <port> --bind 0.0.0.0 --directory tools`，`-u` 关缓冲）；`Start-AppFresh` 冷启 → 点 `etUrl` 输入 `http://10.0.2.2:<port>/smoke-sample.mp4` → 点 `btnPlayUrl` | 15s 内 `media_session PLAYING` 且 7s 内进度推进；临时服务器日志（`http-server.err.log`）确认 `GET /smoke-sample.mp4`；`finally` 停服务器 |
| **S12 HLS 轨道切换** | `Start-AppFresh` → 点内置 `btnPlayHls`（`test-streams.mux.dev`，模拟器 NAT 可达）→ 等 `PLAYING` + 进度推进 → 媒体键 85 暂停 → 点 `btnTracks` | 轨道对话框标题「轨道」；选项 ≥3 且含 ≥2 档清晰度（实测 7 项：`自动 / 1280x720 / 320x184 / 512x288 / 848x480 / 1920x1080 / audio`）；选 `1920x1080` 后对话框关闭（应用窗口数 2→1）→ 媒体键 85 恢复 `PLAYING` 且 7s 内进度推进 |
| **S13 小窗循环** | `Start-AppFresh -ClearData`（`pm clear` + 重新授权限/`SYSTEM_ALERT_WINDOW`，让 20s 样片从 0 播、给操作留足时间）→ 刷新本地库 → **开播前**把控制栏横滚到 `btnFloat` 记下中心坐标 → 点本地条目 `PLAYING` + 进度推进 → 点小窗 | 6s 内出现悬浮窗（`dumpsys window` 含 `Sys\d+:com.atomcode.androidplayer/` 或 `mAlertWindowSurfaces`）且仍 `PLAYING`；按 HOME 后悬浮窗保留、`PLAYING` 且进度继续推进；按 `wm size`/`wm density` 计算悬浮窗中心（320×180dp、TOP\|END、x=16dp/y=96dp）点回 → MainActivity 8s 内前台、悬浮窗移除、`playerView` 可见（`dumpsys activity top` View 层级 `PlayerView{... V ... 0,0-1080,858 app:id/playerView}`） |

- 序号顺延：原 S11「无崩溃」改为 **S14「无崩溃/进程存活」**（logcat 无 `FATAL EXCEPTION` + 进程存活），覆盖多次重启、HTTP/HLS/小窗切换后的收尾；S11~S13 插在 S10 断点续播之后。
- 小窗按钮坐标在**开播前空闲态**获取：手机竖屏 `btnFloat` 藏在 `HorizontalScrollView` 右侧，新增 `Find-ControllerButton` 自动横向滑动（`uiautomator dump` 找 `android.widget.HorizontalScrollView` 节点→左滑→重新 dump，最多 4 次）；平板 `sw600dp` 两栏下同样通过。
- 悬浮窗触摸点不写死像素：`Get-OverlayTapPoint` 从 `wm size` / `wm density` 与 `FloatWindowController` 固定参数换算（API35 用 `Override size/density` 时取最后一个匹配）。

## 二、R79 踩到的脚本/工具环境坑（非应用缺陷）

1. **Python 重定向日志读锁**：`Start-Process -RedirectStandardError` 打开的日志文件被 python 持有写句柄，`[IO.File]::ReadAllText` 抛 `being used by another process`（`r79-phone-1` S11 失败）。改为 `Read-SharedText`（`FileShare.ReadWrite` 打开读取）；`http-server.err.log` 可正常校验 `GET /smoke-sample.mp4`。
2. **`uiautomator dump` 播放中/暂停后可能拿不到 idle**（`ERROR: could not get idle state.`）：
   - 旧 `Get-UiXml` 不删 `/sdcard/uidump.xml`，dump 失败会读到上一帧旧树当成功（R78 ijk 踩过，R79 又影响 `Find-ControllerButton` 与 S13）。
   - 现在 `Get-UiXml` 先 `rm -f /sdcard/uidump.xml`，检查输出含 `dumped to` 且无 `ERROR`，失败重试 5 次后抛错；仅**留证**场景（`03-playing.xml` / `05-resume.xml`）用 `Get-UiXmlBestEffort` 捕获失败跳过并记日志（截图仍生成；故手机 `r79-phone-4` 无 `03-playing.xml`/`05-resume.xml`，平板 `r79-tablet-1` 有）。
   - 断言不依赖播放中 uiautomator：S12 对话框关闭用 `Get-AppWindowCount`（`dumpsys window` 中 `Window #N: WindowStateAnimator{... com.atomcode.androidplayer ...}` 计数，对话框开=2/关=1）；S13 回主界面后的 `playerView` 可见性用 `dumpsys activity top` 的 View 层级（`PlayerView{hash V... x1,y1-x2,y2 app:id/playerView}`，`V` 可见且尺寸 >0），文本存 `08-float-return-views.txt`。
   - HLS 轨道对话框需在**暂停后**打开（播放中 `uiautomator` 常取不到 idle；暂停后对话框窗口聚焦即可稳定 dump）；选档后媒体键 85 恢复并验证 `PLAYING` + 进度推进。
3. **临时 HTTP 服务器进程清理**：全局 `$script:HttpServerProc` + `Stop-SmokeHttpServer`，S11 的 `finally` 与脚本总 `finally` 双重兜底；Python 解析顺序 Windows `py -3` → `python3` → `python`（本机 `Get-Command python` 是空 Source 别名，直接取会失败；`py` 实测可用，日志显示 Python 3.12）。

## 三、实测结果（2026-12-23，本机 Windows）

| 场景 | 证据目录 | 结果 | 关键明细 |
|---|---|---|---|
| **手机 Media3 debug** | `build/emulator-smoke/r79-phone-4/` | **PASS=15 FAIL=0，212s**（复用已在线 `emulator-5554`，热机；首轮 `r79-phone-1` 因日志读锁失败、`-2` 因旧 uiautomator 树找不到 btnFloat、`-3` 因严格 dump 在 S8 失败，均修复后重跑） | S11 HTTP `pos 29→3038ms` + 服务器日志 `GET /smoke-sample.mp4`；S12 轨道 7 项（`1920x1080`）恢复后 `pos 3446→8989ms`；S13 开小窗 `pos=3162ms` → HOME 后 `3162→6167ms` → 回主界面 `playerView` 可见；S14 pid=6468 无 FATAL |
| **平板 Media3 debug** | `build/emulator-smoke/r79-tablet-1/` | **PASS=15 FAIL=0，113s**（脚本冷启并收尾关闭） | S4 两栏 `540 ≤ 556`、localList 644x640；S11 HTTP `31→3031ms`；S12 轨道 7 项选 `1920x1080` 后 `3144→6825ms`；S13 `3182ms`→HOME 后 `3182→6193ms`→回主界面 `playerView` 可见；S14 pid=2927 |
| **TV Media3 debug** | `build/emulator-smoke/r79-tv-1/` | **PASS=9 FAIL=0，36s** | 回归 B1 TV 分支不受 Get-UiXml/新增函数影响：S4 两栏 `1152 ≤ 1168`、localList 752x269；S7 LEANBACK_LAUNCHER + DPAD_CENTER PAUSED→PLAYING；S8 pid=2670 |
| **手机 ijk debug**（`-Pkernel=ijk`，APK 34.4MB） | `build/emulator-smoke/r79-phone-ijk-1/` | **PASS=9 FAIL=0，57s** | S0 kernel=ijk；S6 `FFP_MSG_VIDEO_RENDERING_START`；S7 `ijkmp_pause → ijkmp_start → FFP_MSG_COMPLETED`；S8 pid=2017 |

- 回归门禁（最终工作区）：`assembleDebug` 默认 media3 重建 **24,072,097 B**（23.0MB）；`testDebugUnitTest` **21 文件 192 用例**；`lintDebug` **0 errors / 0 warnings**（baseline 61 不变）；`docs-check` 19/19。
- 新增证据文件：`06-http.png`、`07-hls-track.xml/png`、`07-hls-playing.png`、`08-float-home.png`、`08-float-return-views.txt/png`、`http-server.err.log/out.log`；收尾截图 `06-final.png` 改名 `09-final.png`（原 `06-final.png` 无文档引用）。
- 手机 `05-resume.xml`/`03-playing.xml` 本次因 uiautomator idle 失败按 best-effort 跳过；平板两组均产出。

## 四、边界与后续

- **依赖**：S11 需要本机 Python（`py -3` / `python3` / `python`）与空闲端口，模拟器经 `10.0.2.2` 访问宿主；S12 需要模拟器能访问外网 `test-streams.mux.dev`（当前 NAT 可达，若离线会在 20s 等待 `PLAYING` 失败）；S13 需要 `SYSTEM_ALERT_WINDOW`（脚本安装/清数据后均 `appops set ... allow`）。
- **范围**：B2 三项只进 Media3 手机/平板全量分支；TV 精简 9 项、ijk 精简 9 项保持原样（TV 网络/Cast/ijk HLS 未纳入）。Cast 真机投屏、弱网、TV 媒体键 85 路由、TV HOME SurfaceView 模拟器缺陷仍为外部/手工项。
- 候选 A/B1/B2/C 全部完成；`docs/ROADMAP.md`「下一步」只剩待所有者拍板（pwsh 7 桌面 PATH、崩溃上报目标）与外部条件项。
- 未跑 release 冒烟与 `assembleRelease`（工具/文档轮，无应用代码/资源/版本变更；release 路径留给后续发版轮复验）。