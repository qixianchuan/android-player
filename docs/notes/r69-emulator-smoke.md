# R69 · 模拟器冒烟脚本化（架构提升第 1 步，2026-12-16）

> 架构评估（2026-12-16 对话）把「缺自动化上机回归网」列为第一优先级：R64/R65 的手工模拟器验证
> 只存在于笔记与操作记忆里，每次要重新摸索；而「拆 MainActivity」这类 UI 重构正卡在「需上机回归背书」。
> 本轮把那条冒烟链路固化为**一条命令**：`pwsh tools/emulator-smoke.ps1`。
>
> **纯工具/文档轮：app 源码零改动，不改版本号。**

## 一、交付物

| 文件 | 说明 |
|---|---|
| `tools/emulator-smoke.ps1` | 模拟器冒烟脚本（PowerShell 7，514 行）：启动/复用 AVD → 装包 → 清场授权 → 冷启动 → 布局断言 → 点播 → 媒体键 → HOME 后台 → 无崩溃 → 归档证据 |
| `tools/smoke-sample.mp4` | 自带测试片（129,653 B，20s 彩条 testsrc；R64 的 ffmpeg 生成素材）——脚本把它推成 `/sdcard/Movies/androidplayer-smoke.mp4` 并触发媒体库扫描，不依赖 AVD 历史素材 |
| `build/emulator-smoke/<时间戳>/` | 每次运行的证据目录（gitignored）：`summary.txt`、UI dump `*.xml`、截图 `*.png`、`logcat.txt`、`media_session.txt`、`activity.txt`、模拟器日志 |

用法：

```powershell
pwsh tools/emulator-smoke.ps1                 # 默认：无模拟器在线则冷启 ap_phone_api35，测完 adb emu kill
pwsh tools/emulator-smoke.ps1 -KeepEmulator   # 保留模拟器（下次直接复用，约 35s；冷启约 60s）
pwsh tools/emulator-smoke.ps1 -Build          # 先跑 gradlew :app:assembleDebug 再测（源码有改动时用）
pwsh tools/emulator-smoke.ps1 -Avd ap_tablet_sw600dp -Serial emulator-5554
```

参数：`-Avd`（默认 `ap_phone_api35`）· `-Serial` · `-Apk` · `-Build` · `-KeepEmulator` · `-KeepAppData` ·
`-SdkDir`（默认读 `local.properties` 的 `sdk.dir`）· `-ArtifactsDir` · `-BootTimeoutSec`（默认 180）。
退出码：全过 `0`，任一断言失败 `1`（失败步骤以 `FAIL`/`XX 中断` 写在 `summary.txt`）。

## 二、检查项（S0~S9）

| ID | 检查 | 判定依据 |
|---|---|---|
| S0 | 测试对象 | APK 存在，记录文件名/体积/构建时间 |
| S1 | 模拟器就绪 | `sys.boot_completed=1` + bootanim stopped；记录 serial / Android 版本 / API |
| S2 | 安装 APK | `adb install -r -t` 输出 `Success`；冲突时自动卸载重装；记录 versionName（当前 1.3.0） |
| S3 | 冷启动 | `am force-stop` → `pm clear` → 重新 grant 权限 → `am start -W` 返回 `Status: ok`，`topResumedActivity` 是 `MainActivity`，`pidof` 非空 |
| S4 | 主界面布局 | UI dump 里 `playerContainer/controllerView/etUrl/btnPlayUrl/localList/btnRefreshLocal` 六节点齐全；**`localList` 高度 ≥ 40px**（R64-F-3「竖屏列表 0 高」回归断言） |
| S5 | 本地库刷新 | 点 `btnRefreshLocal`，10s 内列表出现 `androidplayer-smoke.mp4` 条目 |
| S6 | 本地播放 | 点条目 → `dumpsys media_session` 该 app 会话到 `PLAYING` → 轮询等 `position` 推进（7s 内） |
| S7 | HOME 后台播放 | 按 HOME 后 7s 内会话仍 `PLAYING` 且 `position` 继续增长 → `am start` 回前台，`topResumedActivity` 恢复 |
| S8 | 媒体键暂停/恢复 | `input keyevent 85` → `PAUSED`；再按一次 → `PLAYING` |
| S9 | 无崩溃/进程存活 | `logcat`（启动前已清）无 `FATAL EXCEPTION` 命中本包；收尾 `pidof` 在 |

## 三、脚本里固化的模拟器环境事实（R64/R65 踩坑结论）

- **启动参数**：`-avd <name> -no-snapshot-save -no-boot-anim -gpu host -no-window`。
  `-gpu host` 必须（swiftshader_indirect 实例的 goldfish c2 解码器会挂起，播放永远停在 prepare）；`-no-window` 实测可跑（headless 也能解码、能 uiautomator）。
- **先 `am force-stop` 再单次 `am start`**：反复 `am start` 会叠多个 MainActivity 实例，制造「视频在播但 UI 冻结」假象（R65 教训一）。
- **会话状态按 `package=com.atomcode.androidplayer` 过滤**：`dumpsys media_session` 第一条可能是其它会话/历史条目（R65 教训二）。
- **本地列表冷启动为空是设计**：必须点「本地」刷新后再找条目。
- **`pm clear` 会重置运行时权限**：顺序必须是 `pm clear` → `pm grant READ_MEDIA_VIDEO` / `POST_NOTIFICATIONS` → 启动；脚本另留「弹窗自动点允许」兜底。
- **播放判定不靠截图**：模拟器上 PlayerView(SurfaceView) 播放时截图是黑帧（合成缺陷非 App 问题），故用 `media_session` 状态 + 进度推进；截图仅作附件。
- **`PlaybackState.position` 不是逐帧刷新**：实测 Media3/MediaSession 约每 3s 推进一次（`position` 与 `updated` 同步变），所以「进度推进」用最长 7s 的轮询（`Wait-PositionAdvance`），不能固定 sleep 后读一次（第一版就栽在这）。
- **收尾只用 `adb emu kill`**（等待退出），不 taskkill qemu——R64 实证强杀会造成模拟器数据回滚。

## 四、本次实测（2026-12-16）

| 运行 | 场景 | 结果 |
|---|---|---|
| `20261216-163023` | 复用在线 AVD（`-no-window` 手工先起） | **PASS=10 FAIL=0**，34s |
| `20261216-163133` | 复用 AVD（重排 S7/S8 顺序后） | **PASS=10 FAIL=0**，35s；S6 `pos 38→3247ms`，S7 `3247→6249ms`，S8 `PAUSED→PLAYING` |
| `20261216-163228` | **冷启全流程**（脚本自起 AVD→测完自关） | **PASS=10 FAIL=0**，57s；S4 `localList 1080x311px` |
| `20261216-163520` | **最终版冷启复跑**（最终脚本） | **PASS=10 FAIL=0**，59s；证据目录 `build/emulator-smoke/20261216-163520/`（summary/3 张截图/3 份 UI dump/logcat/media_session/activity 全齐） |
| `20261216-163402` | 负向自检：`-Apk` 指向不存在的文件 | 立即 `FAIL XX 中断 — APK 不存在`，**退出码 1**（不在无意义设备上耗时） |

额外实测结论：脚本不依赖 AVD 已有素材（自带 `smoke-sample.mp4` 推送 + 扫描）；AVD 已有其他视频（sintel/testsrc）不影响定位（按文件名匹配）；冷启 AVD 后 `localList` 311px、复用带 insets 的 AVD 为 350px，均远高于 40px 断言线。

## 五、覆盖边界（没覆盖的仍是手工项，见 09 §八）

- **只覆盖 Media3 主内核的 debug 包**：ijk 内核无 MediaSession（状态不在 `dumpsys media_session` 里），R64 已手工验过起播；
- 未覆盖：release 混淆包（R8）、Cast 真机投屏、TV 镜像、HLS 轨道对话框 / 明文 HTTP / 小窗循环 / 弱网（R64 挂账）；
- 未覆盖：平板两栏布局断言（`-Avd ap_tablet_sw600dp` 可换 AVD，但本脚本只按手机竖屏节点断言——R65 已手工验过平板 0 越界）；
- 未做：把脚本接进 Gitee CI（Gitee 流水线不外挂模拟器；本地/云主机可用 AVD 跑）。

## 六、账目

- 新增：`tools/emulator-smoke.ps1`、`tools/smoke-sample.mp4`、本篇；台账同步 04 / learning README / 09 / notes README / README / ROADMAP / CHANGELOG。
- app 源码：**零改动**（`git diff --stat` 无 `app/src/main`、`app/src/test`、构建脚本）。
- 下一步（架构提升第 2 步）：有本脚本作回归网后，再起一轮拆 `MainActivity` 的本地媒体库区块（~330 行）与下载面板（~167 行）。