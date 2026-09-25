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
- **mapping.txt 归档**：`app/build/outputs/mapping/release/mapping.txt`，每次发版必须随版本留存，否则混淆后崩溃堆栈无法回溯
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
- [x] 混淆开启回归（R37 代码侧：R8 全量跑通 + keep 规则就位；真机行为回归并入上行冒烟项）
- [ ] versionCode 递增 + tag

## R45 走查后的真机验收项（编译/单测验不出来，必须上机）

按"最可能翻车"排序，前四项是本轮改动直接触碰的功能：

- [ ] **清晰度/音轨切换**（P0 修复）：用 HLS/DASH 测试流（如 `SAMPLE_HLS`）打开轨道对话框，
      应能看到**多个档位**（如 240p/720p/1080p）而不是只有一条；逐个切换后画面分辨率确实变化，
      且"自动"选项能恢复自适应码率（切回后码率随网络波动）
- [ ] **Android 13+ 通知**（P0 修复）：首次启动应弹通知权限；授权后播放中切后台，
      通知栏出现媒体通知且能暂停/继续；下载任务有进度通知
- [ ] **Android 12 及以下的本地库**（P0 修复）：低版本设备上点"本地"应弹出存储权限并正常授权，
      授权后能刷出视频列表（此前是静默 denied、永远空列表）
- [ ] **控制栏两行布局**（P2 修复）：竖屏下第一行（播放/上下集/进度条/时间/全屏）完整可见，
      进度条有实际宽度不再被压成 0；第二行次要按钮可横向滚动且都能点到；
      拖动进度条时缩略图浮窗不压住控制栏
- [ ] 断点续播与历史：播放中途退出再进，历史条目显示断点位置且点选从断点起播
- [ ] 小窗/投屏/滤镜互斥路径：小窗返回主界面后画面正常（不黑屏），投屏时不弹小窗
- [ ] 直播重连（V1.8 liveConfirmed 路径）：直播流断网应表现为"缓冲中"并按 1s/2s/4s/8s 退避重连，
      恢复网络后续播；对照检查点播流起播失败应直接报错，而非静默转圈（这是 R47 修复的回归点）
- [ ] 平板（sw600dp）：右侧列表滚到底最后一行不被缓存栏遮挡
- [ ] 播放队列：本地文件夹整组连播，切换上下集时前一项的断点正确保存

## R47~R51 新增的真机验收项（纯逻辑改动，编译/单测覆盖不到运行时行为）

- [ ] **ijk 直播重连是否真的触发**（R47/R50 引入 `liveConfirmed` 显式门卫后新增的重点）：
  用直播流（`duration<=0`）制造网络抖动（切飞行模式再恢复），应看到「缓冲中」表现并自动恢复，
  而不是弹错误；**反向也要验**：点播流在 prepared 前断网，必须**弹错误**而不是静默转圈重试
  —— 这是 R47 的核心目标，也是本次改动最需要真机确认的一条
- [ ] **判定的前提本身要成立**：`liveConfirmed` 依赖 ijk 的 `duration` 语义——部分直播流可能
  返回一个大正数而非 0，那样会被判成点播、重连永不触发。真机上请确认直播流进入时
  seekBar 被禁用且显示「● 直播」徽标（即 duration 确实为 0/负），再看重连行为
- [ ] **音轨粒度**（R50b）：多音轨流打开轨道对话框，同语言多编码档应能分别列出
  （如 `en · 立体声 · 128kbps` 与 `en · 5.1 · 384kbps`），且选择后声道确实切换
- [ ] **崩溃脱敏**（R50a/R51）：制造一次崩溃后取 `cacheDir/crash/*.txt`，
  确认其中不含 `/data/user/0`、`/storage/emulated/0`、宿主用户名（应为 `<id>` / `<user>` 占位），
  但类名与行号完整可读
- [ ] **下载失败可重试**（R51）：制造一次下载失败（断网后加下载任务，或播放中途断网），
  在下载管理里点失败任务应出现「重试下载」且点击后回到排队/下载中；
  播放器上对同一视频点「下载」也应能重新入队（而不是提示"已在下载列表"）；
  重试不应从头下载（已缓存分片应被复用）
- [ ] **点媒体通知能回到 App**（R51 F11）：播放中切后台，点通知栏那条媒体通知应把 App 带回前台
  （而不是毫无反应）；若 App 已在前台，不应叠出第二个界面实例
- [ ] **明文 HTTP 流可播**（R51 F10）：在自定义地址栏输入一个 `http://` 流（如局域网
  `http://192.168.x.x:8080/xxx.mp4`，或用 http 的公开测试流）应能正常起播；
  这条同时验证 `usesCleartextTraffic` 生效——**若这条挂了，先怀疑明文策略而不是流本身**
