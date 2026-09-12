# Changelog

> 版本节点以 git tag 为准；迭代细节见 [docs/ROADMAP.md](docs/ROADMAP.md) 与 [docs/learning/](docs/learning/)

## v1.2（当前，R29~R44 十六轮迭代全部完成）

- **V1.1 工程地基**（R29~R30）：Media3 1.4.1 → 1.11.0 升级（`assembleDebug`/`test` 全绿 +
  Bonus 落地：网络流缩略图 R32a、DefaultPreloadManager 邻项预载 R32b、Player.mute R32c）；
  崩溃脱敏（上报前裁剪路径/URI）；Git 低频提交约定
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

## v1.0（R11~R28 十八轮迭代全部完成）

- **V0.7 交互深化**（R17~R19）：长按 2x（抬起恢复/滑动让位）、双击区域化（±10s/暂停）、
  AB 循环、逐帧步进、截图存相册（PixelCopy）、均衡器（audioSessionId，Media3 内核）
- **V0.8 内容生态**（R20~R22）：收藏体系（JSON 存储）、字幕样式面板（大小/颜色/背景）、
  本地库搜索（MediaStore LIKE）
- **V0.9 工程质量**（R23~R25）：队列邻项预加载（官方 PreloadConfiguration）、崩溃落盘
  （PlayerApp）、播放事件日志链（AnalyticsListener）、EventBridge 单测 4 用例全绿 + CI test
  ——**单测首杀真 bug**：直播自愈分支因 IOException 继承关系永不可达（V0.3 起），已修复
- **V1.0 发布准备**（R26~R28）：深色主题确认（DayNight）+ 无障碍补齐、
  sw600dp 大屏两栏布局、release 签名构建（keystore 不入库）、发布流程文档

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
