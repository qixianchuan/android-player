# R73 · 冒烟脚本扩展：平板两栏 + release 包 + 历史落盘/断点续播 + 跨平台化（2026-12-17）

> 建议路线第二轮（分析 → R72 自动化防线 → **R73 冒烟扩展**）。**纯工具/文档轮：无 app 源码改动、不改版本号。**
> `tools/emulator-smoke.ps1` 514 → **631 行**；断言 **S0~S9（10 项）→ S0~S11（12 项）**（原 S9 无崩溃顺延为 S11）。
> 实测矩阵：手机 debug / 平板 debug / **media3 release（R8 混淆签名包）** 均为 **PASS=12 FAIL=0**；
> 中途抓到并定位两个真实测试坑，顺带发现一个历史标题 UX 缺陷（留 R74）。

## 一、改了什么

| 类别 | 变更 |
|---|---|
| 跨平台（pwsh 7） | `$ExeSuffix`/`$GradlewName` 按 `$IsWindows` 取 `.exe`/`gradlew.bat` 后缀；SDK 探测与 adb/emulator 路径改 `Join-Path`（Linux 回退 `$HOME/Android/Sdk`）；AVD 目录 `%USERPROFILE%\.android` / `$HOME/.android`（并支持 `ANDROID_AVD_HOME`）；`Start-Process -WindowStyle Hidden` 仅 Windows 传；脚本入口显式设 UTF-8 控制台/管道编码 |
| S3 冷启动 | 记录 `am start -W` 的 `TotalTime` 进 S3 明细（耗时趋势线，不设阈值） |
| S4 布局 | 保留 localList 高度断言 + 节点 6/6；若 UI 存在 `contentScroll`（`layout-sw600dp` 平板两栏），新增断言 **`playerContainer.Right ≤ contentScroll.Left`**，输出两栏边界数值；手机仍记「单栏」 |
| S8 后暂停 | 媒体键暂停/恢复测试通过后**先再按一次媒体键暂停**并等 `PAUSED`，再留证/落盘（见 §二 根因） |
| **S9 历史与断点落盘**（新） | HOME（触发 onStop `saveProgressNow`）→ 等 3s 落盘 → `am force-stop` 杀进程 → 重启 → 8s 内轮询 UI 找历史行 `（断点 M:SS）` 且断点 ≥2s；证据 `04-history.xml/png` |
| **S10 断点续播**（新） | 重启后点「本地」刷新（按 `androidplayer-smoke.mp4（MM:SS ·` 区分本地行与历史行）→ 点选本地条目 → 12s 内 `PLAYING` 且 `media_session.position ≥ 断点秒×1000 − 2500ms`；证据 `05-resume.xml/png` |
| **S11 无崩溃/进程存活**（原 S9） | 移到断点续播之后，覆盖「杀进程重启后」的 logcat FATAL 扫描与 pid 存活；证据 `06-final.png` |
| 其它 | S7 的 `am start` stderr 重定向掉无害 warning；脚本头部说明/参数示例补平板与 release 用法 |

## 二、踩坑与根因（本轮真实发现）

### 1. 95% 完成规则与"慢留证"冲突 → 断点被当"看完"清掉（曾导致 S9 失败 4 次）
- 现象：S8 后执行 `uiautomator dump` + 截屏，模拟器上这组留证可耗 **~9s**（实测 S8 结束时 pos≈7.2s，
  到 S9 按 HOME 前 `media_session` 已到 **16.3s**）；20s 样片被推到片尾，越过 `PlaybackPositionStore.save`
  的 **95% 看完阈值**后按完成规则删除断点；中间一次 SharedPreferences 只剩首个轮询周期的 213ms 落盘，
  重启历史显示 `断点 0:00`，最坏则整条历史消失。
- 修法：**S8 通过后立刻再按一次媒体键 85 暂停**（Wait `PAUSED`，实测停在 ~7.3–8.2s）再留证/落盘；
  HOME 后等待从 1.2s 提到 3s，给 `onStop saveProgressNow + SharedPreferences.apply` 留足落盘余量。
- 结果：S9 稳定读到断点 7s（`1000000058（断点 0:07）`），S10 续播 pos≈7.5–8.2s（见 §三）。

### 2. Windows 隐藏子进程代码页导致 UI XML 解析失败
- 现象：以隐藏窗口/重定向方式运行脚本时，`Get-UiXml` 报 `'com.atomcode.androidplayer' is an unexpected token`
  ——控制台默认代码页非 UTF-8，`adb exec-out cat uidump.xml` 的中文被误解码。
- 修法：脚本顶部 `try { [Console]::OutputEncoding = UTF8; $OutputEncoding = UTF8 } catch {}`（不改变文件内容，仅输出/解码）。
- 说明：前台正常终端运行此前未触发，但 CI / 非交互运行必须显式设置，属跨平台化必要项。

### 3. 顺带发现的产品问题（未在本轮修，留 R74）
- 历史列表行实际显示 **MediaStore 数字 id**（如 `1000000058（断点 0:07）`），不是文件名：
  `PlaybackSession.recordHistory` 用 `mediaId.substringAfterLast('/')` 当标题，而本地视频的
  `mediaId` 是 `content://media/external/video/media/<id>`，末段是数字。
- 因此 S9 断言只匹 `（断点 M:SS）`、不锁标题（脚本注释已说明）。建议 R74：本地 URI 解析 display name
  （或把标题随 `KernelMediaSource` 传入会话）+ 单测。

## 三、实测结果（全部本机 Windows 实跑）

| 场景 | 证据目录 | 结果 | 关键明细 |
|---|---|---|---|
| 改前基线（旧 10 项脚本跑平板） | `20261217-112913` | PASS=10 FAIL=0，71s | 证明旧断言在平板本就能过；R73 再加两栏边界断言 |
| **手机 debug**（`ap_phone_api35`，app-debug 20.6MB） | `20261217-120348` | **PASS=12 FAIL=0，98s** | S3 TotalTime=2186ms；S4 `localList 1080x311px · 单栏`；S9 `1000000058（断点 0:07）（7s）`；S10 `7s → pos=7576ms` |
| **平板 debug**（`ap_tablet_sw600dp`） | `20261217-120535` | **PASS=12 FAIL=0，90s** | S4 `localList 644x640px · 两栏(playerContainer 右缘 540 ≤ contentScroll 左缘 556)`；S9 7s；S10 `7s → pos=7963ms` |
| **media3 release**（签名 + R8，4.3MB/4,460,019 B） | `20261217-120909` | **PASS=12 FAIL=0，93s** | S3 TotalTime=**505ms**；S9 7s；S10 `7s → pos=7619ms`；S11 pid=2328 无 FATAL |
| 中间失败（已定位修复） | `20261217-113944`/`114709`/`115021`/`115548`（S9 历史空或断点 0:00 → §二.1）；`20261217-120047`（UTF-8 解码 → §二.2） | FAIL | 全绿前共 5 次失败运行，根因均已写入脚本注释/本节 |

- release 冒烟前执行了 `gradlew :app:assembleRelease`（默认 media3；R71 后 release 产物曾停在 ijk 变体 18.85MB，重建为 4,460,019 B）。
- R73 无 Kotlin/资源改动，单测/lint/门禁仍沿用 R71 全绿基线（18 文件 159 用例、lint 0/0、baseline 68）；`tools/docs-check.ps1` 同步后台账仍 19/19 PASS。

## 四、边界与后续

- 脚本仍只覆盖 **Media3 主内核 APK**（debug 或签名 release 均经 `-Apk` 可用）；ijk（无 MediaSession）、Cast 真机、TV 镜像、
  HLS 轨道/明文 HTTP/小窗循环/弱网仍为手工项（09 §八）。
- 跨平台：Windows 实跑三组全绿；Linux 代码路径按 pwsh 7 写法处理（无 `.exe`、`$HOME` AVD、条件 WindowStyle、UTF-8），
  但**未在 Linux 实机跑过**（本机无 Linux/KVM 模拟器环境）；接 CI 前需在带 KVM 的 Ubuntu runner 上实跑一次。
- 下一步：R74 `PlayerDialogs`（648 行）拆分 + 文案资源化（顺带修 §二.3 历史标题缺陷 + 补对应单测）。