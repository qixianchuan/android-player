# 发布流程（R28）

## 签名
- keystore：`keystore/release.keystore`（**不入库**，gitignore 覆盖 `keystore/`；
  R62 经 `git ls-files`/`git log --all --` 双重实证从未有提交记录，凭疑已排除）
- 凭据：`local.properties`（gitignored）四项：`RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD`
- `app/build.gradle.kts` 读 local.properties 组装 signingConfigs；未配置时 release 回退未签名（CI 场景）
- **备份与应急（R62 行动项落账）**：
  - 备份：keystore + local.properties 四项凭据存**离机加密副本**（密码管理器/加密盘，双地点）；
    丢失即无法给存量安装发升级包，等同断更；
  - 轮换：签名密钥身份**不可轮换**（Android 按签名校验升级），只能走 Play App Signing
    平台密钥托管类流程或全新应用重发布；日常只轮换 local.properties 中的口令引用，
    keystore 口令泄露则需重签并重走渠道审核；
  - 应急：确认泄露 → 立即改 Play Console App Signing 密钥（若已托管）；自签分发则停用旧渠道、
    新包名重发并公告；同步检查仓库历史确认未连带提交（本仓口径：凭据只存 local.properties，
    任何情况下不得提交）

## 构建
- `gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`（未配置签名时回退未签名 APK）
- R37 混淆已开启（R8 + shrinkResources）：keep 规则见 `app/proguard-rules.pro`（行号保留）与
  R62 拆出的 `app/proguard-ijk.pro`（ijk JNI 边界，仅 -Pkernel=ijk 构建时随开关注入）；
  自有代码无反射/JNI/Parcelable，media3/play-services 自带 consumer rules
- **mapping.txt 归档**：`app/build/outputs/mapping/release/mapping.txt`，每次发版必须随版本留存，否则混淆后崩溃堆栈无法回溯（R77 v1.4 已留存 `build/release-v1.4.0/mapping-v1.4.0-media3.txt` 与 `mapping-v1.4.0-ijk.txt`，build/ 本地保留不入库）
- **usage.txt 也值得扫一眼**（R51 补充）：同一目录下的 `usage.txt` 列出 R8 **删除**的类与成员，
  是免费的死代码/未用成员信号源——R51 靠它发现①ijk 内核整个类被删（但 13.6MB native 库仍在包里，
  见 r51-code-review.md F8）②`PlayerDialogs.Host` 有个从未被调用的 setter（F9）
- **已知的包体问题（R51，已解决）**：此前 release APK 18.0MB 中 13.6MB（76%）是 ijk 的 native 库，
  而 `KernelFactory.USE_MEDIA3 = true` 已让 ijk 内核成为 R8 死代码。R51 把内核开关提为
  Gradle 属性 `-Pkernel=media3|ijk`（默认 media3），由它**同时**驱动 `buildConfigField`
  与 `packaging.jniLibs.excludes`——**实测 release 18.0MB → 4.2MB（−76%）**，
  且 `-Pkernel=ijk` 仍能完整打包（9 个 `.so` 全部回来）。详见 r51-code-review.md F8
- 已知警告（无功能影响）：R8 解析 Kotlin metadata 报 warning——Kotlin 2.2.10 比 AGP 8.9.1 内置 R8 新，
  仅损失 Kotlin 元数据级优化；AGP 升级时自愈

## Lint 基线（R41）
- `lintDebug` 已设 `abortOnError = true` + 基线 `app/lint-baseline.xml`：存量 media3 `@UnstableApi`
  等告警锁进基线（**R51 实测：63 条 UnsafeOptInUsageError / 共 118 条**，数字随修复递减，不要写死），
  **新增** lint Error 仍会拦截构建
- 基线随代码进版本库；修掉一处后基线里对应条目失效即可（lint 自动忽略已修复条目）
- 已修复：PipController NewApi（API 31 分支）、下载服务通知 MissingPermission（checkSelfPermission）、Manifest touchscreen optional
- 注意：`@file:OptIn(UnstableApi)` 对 AGP lint 无效（反而每文件多报 1 个 error），基线才是正解
- **R51 补充：确有必要的单点新增用法，用 `@SuppressLint("UnsafeOptInUsageError")` 在调用点豁免**
  （R51 实测 lint 8.9.1 接受该抑制），不要为此扩 baseline——基线的语义是"存量待清"，
  新增用法应当是一次就地可见、可被 review 的决定。示例见 `TrackSelectionMapper.labelOf`。
- **R51 教训：改完代码务必把 `lintDebug` 纳入本地验证命令**。R48 给 CI 加了 lint 门禁，
  但 R49/R50 两轮的验证记录都只跑 `assembleDebug + testDebugUnitTest`，
  结果 R50 引入的 2 个 lint Error 一直没人发现——CI 一推就红（详见 notes/r51-code-review.md）

## 发布检查清单
- [x] debug + release 双构建通过
- [ ] 真机全功能冒烟（连播/滤镜/下载/投屏/直播/EQ/截图；混淆开启后的首轮冒烟重点：ijk 内核播放、Cast 投屏）
  —— **R64 起改为模拟器路线**：API 35 x86_64 模拟器已跑完大半（安装/冷启动、本地播放、
  队列连播、断点持久化、后台媒体通知、点通知回 App、ijk 起播、release 混淆冒烟全 ✅，
  证据矩阵见 [r64-emulator-regression.md](r64-emulator-regression.md) §二）；下述验收区逐项标注了
  模拟器已覆盖（✅）/仍待真机或弱网（⬜）
- [x] 混淆开启回归（R37 代码侧：R8 全量跑通 + keep 规则就位；R64 模拟器已装 release 包实测：安装/启动/播放 UI 正常 0 崩溃）
- [x] versionCode 递增 + tag（v1.4 完成：R77 将 versionCode 3→4、versionName 1.3.0→1.4.0、annotated tag `v1.4`，aapt2 badging 实测 `4 / 1.4.0`、ijk `4 / 1.4.0-ijk`；上一节点 v1.3 首次修复 versionCode 停滞 60 个提交的问题；约定：每个带 tag 的版本必须同时抬 versionCode，否则同 versionCode 无法覆盖安装）

## R45 走查后的真机验收项（编译/单测验不出来，必须上机）

> R64 模拟器回归后逐项标注：✅=模拟器已实证（证据见 r64/r65 笔记）；⬜=仍待真机/弱网环境。

按"最可能翻车"排序，前四项是本轮改动直接触碰的功能：

- [ ] ⬜ **清晰度/音轨切换**（P0 修复）：用 HLS/DASH 测试流（如 `SAMPLE_HLS`）打开轨道对话框，
      应能看到**多个档位**（如 240p/720p/1080p）而不是只有一条；逐个切换后画面分辨率确实变化，
      且"自动"选项能恢复自适应码率（切回后码率随网络波动）（R64：HLS 轨道对话框未走到）
- [x] ✅ **Android 13+ 通知**（P0 修复）：R64 实测后台媒体通知（MediaStyle 卡片：暂停/进度/上下曲/
      输出切换）+ 点通知回 App 均通过；首装权限弹窗当时未单独记录，仅此小项存疑
- [ ] ⬜ **Android 12 及以下的本地库**（P0 修复）：低版本设备上点"本地"应弹出存储权限并正常授权，
      授权后能刷出视频列表（此前是静默 denied、永远空列表）（R64 用 API 35 模拟器，低版本路径未覆盖；
      本地列表显示本身已由 F-3 修复实证）
- [ ] ⬜ **控制栏两行布局**（P2 修复）：竖屏下第一行完整可见、进度条有实际宽度、第二行可横向滚动
      （R64 未单独验证；竖屏本地列表 0 高的 F-3 已实证修复，属同屏不同区块）
- [x] ✅ 断点续播与历史：R64 实测周期落盘 9.7s→19.8s 精准推进（10s 节流）+ 自动连播 testsrc
      并从断点 19s 续播；>95% 播完自动清历史也通过
- [ ] ⬜ 小窗/投屏/滤镜互斥路径：小窗返回主界面不黑屏、投屏时不弹小窗（R64 小窗循环未走到；投屏需 Cast 设备）
- [ ] ⬜ 直播重连（V1.8 liveConfirmed 路径）：直播断网应"缓冲中"按 1s/2s/4s/8s 退避重连、恢复后续播；
      对照点播起播失败应直接报错（R64 弱网项未走到；R63 C-6 Cast 自愈已修复待验）
- [x] ✅ 平板（sw600dp）：R64 V-04 实测布局激活、列表/缓存栏无遮挡（当时发现右栏溢出新 P2，
      R65 已修——playerContainer 0.55→0.45 + 缓存栏两行化，uiautomator 实测 0 越界）
- [x] ✅ 播放队列：R64 实测本地文件夹整组连播（sintel→testsrc 自动续播）+ 切换后断点正确保存

## R47~R51 新增的真机验收项（纯逻辑改动，编译/单测覆盖不到运行时行为）

> 同样按 R64 模拟器实证标注（✅/⬜）。

- [ ] ⬜ **ijk 直播重连是否真的触发**（R47/R50 引入 `liveConfirmed` 显式门卫后新增的重点）：
  用直播流（`duration<=0`）制造网络抖动（切飞行模式再恢复），应看到「缓冲中」表现并自动恢复，
  而不是弹错误；**反向也要验**：点播流在 prepared 前断网，必须**弹错误**而不是静默转圈重试
  —— 这是 R47 的核心目标，也是本次改动最需要真机确认的一条（R64 弱网项未走到）
- [ ] ⬜ **判定的前提本身要成立**：`liveConfirmed` 依赖 ijk 的 `duration` 语义——部分直播流可能
  返回一个大正数而非 0，那样会被判成点播、重连永不触发。真机上请确认直播流进入时
  seekBar 被禁用且显示「● 直播」徽标（即 duration 确实为 0/负），再看重连行为
  （R64 仅实证了 ijk 点播起播 V-03，直播语义未覆盖）
- [ ] ⬜ **音轨粒度**（R50b）：多音轨流打开轨道对话框，同语言多编码档应能分别列出
  （如 `en · 立体声 · 128kbps` 与 `en · 5.1 · 384kbps`），且选择后声道确实切换
- [ ] ⬜ **崩溃脱敏**（R50a/R51）：制造一次崩溃后取 `cacheDir/crash/*.txt`，
  确认其中不含 `/data/user/0`、`/storage/emulated/0`、宿主用户名（应为 `<id>` / `<user>` 占位），
  但类名与行号完整可读（R64 未主动制造崩溃；R60 崩溃查看器已提供应用内入口，验证更方便）
- [ ] ⬜ **下载失败可重试**（R51）：制造一次下载失败（断网后加下载任务，或播放中途断网），
  在下载管理里点失败任务应出现「重试下载」且点击后回到排队/下载中；
  播放器上对同一视频点「下载」也应能重新入队（而不是提示"已在下载列表"）；
  重试不应从头下载（已缓存分片应被复用）
- [x] ✅ **点媒体通知能回到 App**（R51 F11）：R64 实测通过（后台媒体通知卡片 + 点击回前台均正常）
- [ ] ⬜ **明文 HTTP 流可播**（R51 F10）：在自定义地址栏输入一个 `http://` 流（如局域网
  `http://192.168.x.x:8080/xxx.mp4`，或用 http 的公开测试流）应能正常起播；
  这条同时验证 `usesCleartextTraffic` 生效——**若这条挂了，先怀疑明文策略而不是流本身**
  （R64 明文 HTTP 项未走到）
