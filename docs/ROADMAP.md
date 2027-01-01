# AndroidPlayer 开发路线图

> 定位：通用视频播放器（本地视频 + 网络 URL 全能播放）
> 技术栈：Kotlin + Android View 体系
> 内核策略：以 Media3 (ExoPlayer) 为主内核，进阶后引入 ijkplayer 作为第二内核
> 当前状态（2027-01-01 对齐；迭代至 R81。逐轮流水不在此罗列——见下方各轮小节与 [learning/04](learning/04-10轮学习迭代计划.md) 进度表）：
> - **阶段**：质量阶段（R61 起）。静态走查已收敛——R62 / R63 / R65 三轮全仓 + R66 增量复核 + R67 独立复核，**无未修代码缺陷**；R64 首次上机兑现真机冒烟缺口（2 P0 + 1 P1）；R78/R79 补齐 ijk 起播、Android TV 镜像、明文 HTTP、HLS 轨道、小窗循环冒烟；R81 销掉 R64 挂账 2（onStop 落盘读数停在起播瞬间）。余项为需真机 / Gitee 页面 / 外部环境的验证（见 [learning/09](learning/09-架构总览与模块地图.md) §八）。版本 **v1.4.0**（tag v1.4 = R77），R64~R76 修复已随 v1.4 发布（上一节点 v1.3 的源码带启动即崩缺陷）
> - **当前批次**：工程收口批次（R68~R74 已完成；R75 现状页颗粒度对齐；R76 文案资源化 + 可访问性/焦点补齐；R77 v1.4.0 发版完成；R78 冒烟扩面 B1：ijk 基础起播 + TV 镜像完成；R79 冒烟扩面 B2：明文 HTTP + HLS 轨道 + 小窗循环完成；R80 冒烟脚本审查完成；**R81 R64 挂账 2 销项完成**）——冒烟矩阵 Media3 手机/平板 **15 项**、TV 9 项、ijk 9 项全绿，文档自检 19 项、MainActivity 1168 → 850 行、三内核轮询骨架合一、历史标题修复 + `PlayerDialogs` 拆解、main 用户可见中文硬编码清零（`strings.xml` 149 条 + 1 array）。基线：源码 59 文件 8383 行、单测 21 文件 194 用例、lint 0 errors / 0 warnings（baseline 61）、五道门禁全绿
> - **下一步**：候选 A / B1 / B2 / C 全部完成、R64 两条挂账均销项；见本文件「下一步（R82 起）」——剩余仅待所有者拍板（pwsh 7 桌面 PATH / 崩溃上报目标）与外部条件项（Cast 真机、弱网等）
>
> 📚 配套文档：[docs/learning/](learning/README.md)（学习总览、迭代计划与进度表、**09 架构总览与模块地图**）·
> [docs/notes/](notes/README.md)（工程决策与坑索引）

## 一、学习资料清单（先学后写）

### 官方文档（第一优先级）
- Media3 入门：https://developer.android.com/media/media3/exoplayer/hello-world
- ExoPlayer Codelab：https://codelabs.developers.google.com/codelabs/exoplayer-intro
- Media3 各专题页（列表播放 / MediaSession / 缓存 / 字幕）：developer.android.com 的 media 章节下逐页过
- 官方 demo 源码：https://github.com/androidx/media → `demos/main`，重点读 `PlayerActivity`

### 开源项目源码阅读（按顺序）
1. **dkplayer**（gitee.com/tcy020/dkplayer）— 结构最清晰，通读学架构分层
2. **GSYVideoPlayer**（gitee.com/CarGuo/GSYVideoPlayer）— 功能最全，重点读它的
   《项目解析说明》doc/GSYVIDEO_PLAYER_PROJECT_INFO.md，学多内核切换、列表播放实现
3. **iPlayer**（github.com/hty527/iPlayer）— 轻量对照，看三内核切换与无缝转场
4. **ijkplayer**（github.com/bilibili/ijkplayer）— 进阶：FFmpeg/JNI/so 编译

### 基础知识补充
- 音视频基础：掘金《移动开发者必知的音视频基础知识》1、2
- 选型参考：搜 "ijkplayer 与 ExoPlayer 的真实性能与场景边界"（决策矩阵）
- 关键概念自查清单：硬解(MediaCodec) vs 软解(FFmpeg)、HLS/DASH、IJK 四种模式
  (0/1/2/3 对应 PlayerView/TextureView/SurfaceView/无渲染)、Surface 与解码器绑定

## 二、迭代规划

### V0.1 最小可播（~1 周）
- [x] 建工程：Kotlin、View 体系、ViewBinding
- [x] 集成 androidx.media3（exoplayer + ui + hls）
- [x] 用默认 PlayerView 播放：本地 asset 视频 + 网络直链 mp4（当前为 MP4/HLS/DASH 三按钮直播测试流，asset 源 V0.2 前补充）
- [x] 理解并正确处理 Player 生命周期：onStart 绑定 / onStop pause / onDestroy release
- [x] 验收：一个 Activity，输入 URL 或选本地文件即可播放（自定义 URL 输入 + MIME 自动识别已补全）
- 工程说明：源码在 `app/`，版本目录 `gradle/libs.versions.toml`；云端开发配置 `.devcontainer/`（Codespaces 自动装 Android SDK）与 `.github/workflows/build.yml`（push 自动编译出 APK artifact）

### V0.2 自定义控制器（1~2 周，工作量最大）
- [x] 弃用默认 control view，自定义 Controller 层：播放/暂停、进度条、时长/剩余时间
- [x] 手势：单击显隐控制栏、双击播放暂停、水平滑快进、左侧上下滑亮度、右侧上下滑音量
- [x] 横竖屏：全屏切换（按钮）+ 重力感应 + 方向锁（全屏按钮切横竖、右上角锁钮锁定/解锁，状态持久化）
- [x] 锁屏按钮（V0.5 收尾补齐）：触控锁——锁定后拦截一切触摸（含手势/按钮）防误触，双击解锁
- 参考：dkplayer 的 Controller 抽象；GSY 的手势处理（docs/learning/03 R6 小结已实测落地）
- 验收：完整手势交互流畅，无状态错乱（如暂停态手势误触）——待真机/模拟器验证

### V0.3 架构化 + 本地视频库
- [x] 抽象内核接口层（KernelPlayer，照 06 草案"最小稳定核心+可选扩展"），Media3Kernel 为第一个实现
- [x] 播放状态机统一管理（KernelState 7 态：IDLE/PREPARING/BUFFERING/READY/PLAYING/PAUSED/ENDED）
- [x] 错误处理：结构化 KernelError（NETWORK/PROTOCOL/DECODE/UNSUPPORTED/UNKNOWN 分类）+ Toast 提示（自动重试 V0.4 完善）；BEHIND_LIVE_WINDOW 直播自愈
- [x] 本地视频扫描：MediaStore API 拿全盘视频列表（权限动态申请 READ_MEDIA_VIDEO）
- [x] 文件夹分组浏览、排序（V0.5 补齐：BUCKET_DISPLAY_NAME 分组 + 名称/大小/时长循环排序）
- [x] 进度轮询收口到内核层（onProgressChanged 事件驱动，UI 零轮询）
- 验收：App 启动后点"本地"刷新列表、点选即播 ✅（代码层完成，真机验证待环境）；网络流三按钮（MP4/HLS/DASH）继续可用

### V0.4 播放体验完善
- [x] 记忆播放位置（断点续播）：PlaybackPositionStore（mediaId 主键、>95% 清除、防抖、直播跳过），prepare 支持 startPositionMs
- [x] MediaSession 集成：PlaybackService（媒体所有权归 Service）+ Media3ControllerKernel（MediaController 驱动）；后台播放、通知栏控制、线控
- [x] 画中画 PiP：autoEnterEnabled 随播放状态更新（暂停态不自动进入）、模式回调切 UI
- [x] 外挂字幕（SRT/WebVTT）：KernelMediaSource 字幕轨 + 控制器"字幕"按钮 + 系统文件选择器（MIME 按扩展名兜底）
- [x] 音轨/清晰度切换：TrackSelectable 可选扩展接口（06 草案 §四）+ Media3 实现 + 控制器"轨道"按钮对话框
- 依据：docs/learning/07 专题一/二/三/四；事件翻译桥抽取为 Media3EventBridge（Media3Kernel 本地实例方案退役，播放统一走 Service）
- 验收：播放中回桌面声音继续、通知栏可控制；滑回主屏自动进 PiP；再次点选同视频从断点续播；字幕/轨道切换可选（代码层完成，真机验证待环境）

### V0.5 进阶能力（按兴趣选做）
- [x] 边播边缓存：PlaybackCache 应用级单例（SimpleCache + LRU 256MB 驱逐）+ CacheDataSource.Factory 注入 DefaultMediaSourceFactory（V0.5 第一项）
- [x] 视频比例切换：控制器"比例"按钮循环 FIT/FILL/ZOOM/FIXED_WIDTH/FIXED_HEIGHT（resizeMode）
- [x] 倍速播放：SpeedSelectable 扩展接口（档位+查询）+ Media3 PlaybackParameters / ijk setSpeed（soundtouch 变速不变调）+ 倍速对话框
- [x] 引入 ijkplayer 第二内核：IjkPlayerKernel 实现 KernelPlayer（playWhenReady 模拟、onInfo 状态机、Surface 桥接渲染分离）+ KernelFactory.USE_MEDIA3 编译期开关——验证了 06 草案抽象成立
- [x] 播放历史：PlaybackPositionStore 加 meta（mediaId|title|ts）+ allHistory 倒序 + 历史列表点选续播 + 一键清空（含断点）
- [x] 缓存管理：SimpleCache.cacheSize O(1) 展示 + 清空按钮
- [x] 镜像、亮度滤镜（GL 渲染管线 EffectRenderView：解码器→SurfaceTexture(OES)→着色器，镜像/亮度 uniform + FIT 缩放；双内核经 attachSurface 通吃，播放中实时切换）
- [x] 小窗悬浮播放（渲染转移：悬浮窗内新 PlayerView 接管内核渲染；单击回应用/拖动移窗/权限引导；与 PiP 自动进入互斥）
- [x] Android TV 焦点适配（Leanback 桌面入口 + banner、媒体键/OK 键播放控制、列表行焦点高亮）
- ijk 已知限制（07 坑清单）：外挂字幕/轨道切换不实现（弱支持，能力探测自动隐藏）；双声道音量 no-op；currentSpeed 为记忆值非查询
- 本批已知限制：cacheInfo 不实时刷新（onCreate/清空后刷新）；锁定态下点全屏按钮会临时切到方向未锁定状态（解锁回自动感应）；滤镜模式下小窗不可用（互斥）；滤镜 FIT 缩放仅适应模式；小窗内无播放控制（单击即返回）

### 每期收尾
- 打 git tag（v0.1、v0.2…）；CHANGELOG 记一行
- 遇到的坑记录到 docs/notes/

### V0.6 列表与体系化（R11~R16 配套，2026-09-12 启动）
> 轮次目标/产出/验收详见 docs/learning/04 文档 V0.6 轮次章节；真机验收与开发双线并行。
- [x] 播放列表/连播（R11）：PlaylistSelectable 可选扩展接口（Media3 原生 timeline / ijk 队列模拟），本地文件夹整组连播 + 队列对话框 + 上一集/下一集
- [x] 滤镜扩展 + 双指缩放（R12）：对比度/饱和度/色温 uniforms + ScaleGestureDetector
- [x] 离线下载（R13）：DownloadManager/DownloadService，与 SimpleCache 数据面打通
- [x] 进度缩略图预览（R14）：Media3 1.4.1 支持度查证先行（无官方 API），降级 MMR 即时抽帧（本地资源启用）
- [x] Cast 投屏（R15）：media3-cast 集成（CastKernel 第三内核）
- [x] 直播深化（R16）：直播语义 + 低延迟 HLS + V0.6 复盘

### V0.7 交互与体验深化（R17~R19，规划 2026-09-12）
- [x] 长按倍速 + 双击区域化快进快退（R17）
- [x] AB 循环 / 逐帧步进 / 截图存相册（R18）
- [x] 音量增益 / 均衡器 EQ / 音画偏移查证（R19）

### V0.8 内容生态（R20~R22，规划 2026-09-12）
- [x] 收藏与自定义播放列表（接入 R11 队列体系）（R20）
- [x] 字幕延迟调节 + 样式 + 多字幕切换（R21，延迟无官方 API 查证后暂缓，样式落地）
- [x] 媒体库搜索筛选 + 大集合性能（R22，MediaStore LIKE + 内存过滤，取舍记 notes）

### V0.9 工程质量（R23~R25，规划 2026-09-12）
- [x] 列表预加载 + 启动性能（R23）
- [x] 崩溃捕获/本地落盘 + AnalyticsListener 日志链（R24）
- [x] 内核接口可测性：fake/Robolectric/CI 测试与缓存（R25，单测首杀自愈分支真 bug）

### V1.0 发布准备（R26~R28，规划 2026-09-12）✅ 完成
- [x] 深色主题 + 无障碍走查（R26）
- [x] 平板/折叠屏断点布局 + 分屏验证（R27）
- [x] 签名/release/混淆逐项验证 + V1.0 复盘，打 v1.0（R28）

### V1.1 工程地基（R29~R30，2026-09-12，依据 docs/learning/08）✅ 完成
- [x] 构建链修复（R29）：wrapper 三件套入库（此前缺失）+ 腾讯镜像 + 本机基线构建绿；CI 验证待 gitee 镜像仓库启用
- [x] 平台合规（R30）：AGP 8.9.1 + Gradle 8.11.1 + compileSdk/targetSdk 34→36 + edge-to-edge insets 避让（API 36 禁用 opt-out）+ DownloadService onTimeout（dataSync 6h 上限）；编译+单测全绿

### V1.2 依赖现代化（R31~R32，规划 2026-09-12）
- [x] Media3 1.4.1 → 1.11.0 升级（R31，breaking changes 全清单查证先行；零代码适配，唯一连带坑是 Kotlin 插件需对齐 2.2.10，见 docs/notes/media3-1.11-upgrade.md）
- [x] 升级红利变现（R32）：官方抽帧闭环网络流缩略图（R32a）/ DefaultPreloadManager 邻项预加载（R32b）/ Player.mute() 静音（R32c）——全部编译验证通过

### V1.3 架构健康（R33~R35，2026-09-12）✅ 完成
- [x] 测试网扩容（R33）：4 用例 → 20（纯逻辑抽出 StreamTypes/HistoryMetaCodec/PreloadPolicy，顺带抓到 guessMime 不剥离 fragment 的真 bug）
- [x] MainActivity 拆解（R34~R35）：媒体库层 LibraryRepository + 播放会话层 PlaybackSession（Host 接口分离 UI 回调；行数微增但 Activity 不再直接持有内核/队列/AB 状态；DI 决策=继续手动注入，见 docs/notes/v1.3-architecture-notes.md）

### V1.4 发布质量（R36~R37，2026-09-12）
- [ ] 真机全功能冒烟（R36，**推迟**——需真机，排在 R38~R39 代码侧收尾之后；release.md 清单；混淆后首轮需重点回归 ijk 内核与 Cast）
- [x] 混淆开启回归（R37 代码侧：R8 + shrinkResources + ijk JNI keep 规则 + mapping.txt 归档约定；assembleRelease 全绿，真机行为回归并入 R36 冒烟）

### V1.5 架构健康续（R38~R39，2026-09-12，R36 推迟后的代码侧延续）
> R38 拆 R34/R35 剩余的两个纯 UI 关注点（08 文档 R35 点名的 Cast 会话此前被并入 R37 轮次外，本轮补齐）；R39 给 PlaybackPositionStore 的 >95% 清除规则补真测试（R33 规划项中唯一未兑现的，此前因无 Android 依赖注入手段搁置）。
- [x] MainActivity 拆解（三）（R38）：浮动小窗 FloatWindowController + Cast 会话 CastSessionController + PiP 参数 PipController，顺带 PlayerViewAttachable 统一双内核 attachPlayerView 签名（1513 → 1345 行；详见 docs/notes/r38-activity-split-3.md）
- [ ] 测试网补强（R39）：Robolectric 引入查证（依赖成本 vs SharedPreferences 测试收益）+ PlaybackPositionStore >95% 清除规则用例

### V1.6 工程质量冲刺（R39~R44，规划 2026-09-12，六轮均无需真机）
> 延续"先织网、再拆楼、最后发布质量"排序；候选池两项（ijk 直播重连 / Compose 调研）本轮销账，R42 把 R29 遗留的"CI 验证"补齐（远端在 Gitee，.github workflow 不会触发，改配 Gitee Go）。
- [x] 测试网补强（R39）：Robolectric 4.16 引入拍板（支持 SDK 36，测试数 20→32）+ PlaybackPositionStore >95% 清除规则/防抖/直播跳过/历史聚合真用例
- [x] ijk 直播重连（R40）：ReconnectPolicy 指数退避纯函数（1s→2s→4s→8s 封顶、仅 duration<=0 重连）+ IjkPlayerKernel onError 接入（网络类错误静默重试，BUFFERING 表现；prepared 归零、release 撤销；候选池销账一；review 修正 MAX_ATTEMPTS 3→4 使 8s 封顶可达）
- [x] Lint 基线（R41）：`lintDebug` 全量跑（70 errors）→ 修 NewApi/MissingPermission/Manifest 3 类 + `lint-baseline.xml` 锁定 65 处存量 UnstableApi，abortOnError 门禁就位
- [x] CI 门禁（R42）：Gitee Go 流水线 `.workflow/MasterPipeline.yml` + `BranchPipeline.yml`（JDK 17 / Gradle 8.9，assembleDebug + testDebugUnitTest 双门禁，gradle 缓存按 toml checksum；需在 Gitee 仓库"流水线"页启用后生效）
- [x] Compose 迁移查证（R43）：决策=暂缓（media3-ui-compose 1.11 官方自认未与 media3-ui 对等；迁移需重写控制器/重接滤镜/改造悬浮窗，收益不足；状态持有器与 PlayerPool 可后续单独引入；详见 docs/notes/r43-compose-decision.md；候选池销账二）
- [x] 版本收尾（R44）：versionCode 2 / versionName 1.2.0 + CHANGELOG v1.2 段 + tag v1.2（V1.6 全轮完成）

### V1.7 代码走查修复（R45，2026-09-13）
> v1.2 打 tag 后的一轮全仓 code review：重点不是"代码写得丑不丑"，而是**宣称的功能是否真的可达**——
> 走查发现 4 类"功能在、路径不通"的问题（清晰度切换锁死第 0 档、通知权限从未申请、控制器连接泄漏、
> 长视频缓冲条溢出），全部修复并补测试网（37 → 50 用例）。
- [x] 轨道切换修复（R45a）：`availableTracks` 一组只出一条 + `selectTrack` 固定选 0 号轨 → 自适应流
  多档清晰度实际只能锁最低档并关掉 ABR；改按 (组下标, 组内轨下标) 两维枚举与选择，抽
  `TrackSelectionMapper` 纯逻辑 + 13 用例；同类型多组时的 `setDisabledTrackTypes` 一并去掉
  （Media3 里禁用的类型不会被 override 救回）
- [x] 通知权限修复（R45b）：`POST_NOTIFICATIONS` 只声明、从未运行时申请 → Android 13+ 媒体通知
  （后台播放/通知栏控制/线控）与下载通知全部静默不显示
- [x] 连接竞态修复（R45c）：`Media3ControllerKernel` 的 `buildAsync` future 未持有 → release 后
  回调仍把 controller 赋值回来，快速切源每次泄漏一个活控制器
- [x] 本地视频权限（R45d）：申请写死 `READ_MEDIA_VIDEO`（API 33 才有）→ 低版本静默 denied，
  本地库永远空；改按版本选权限名 + 识别 Android 14 部分授权
- [x] 控制栏布局（R45d）：15 按钮 + 权重进度条单行 → 竖屏溢出后进度条 0 宽、行尾按钮不可点；
  改两行（播控/进度一行 + 次要功能横向滚动）
- [x] 边界修复（R45e）：`PlayerControllerView` 缓冲条 `bufferedPercentage * max` 整型溢出
  （> 约 5.96 小时媒体）；`IjkPlayerKernel.setPlaylist(emptyList())` 抛 IllegalArgumentException
- [x] MainActivity 拆解（四）（R45g）：13 个对话框/面板中 10 个收口 `ui/PlayerDialogs`
  （Host 回调套路，1357 → 1053 行）；离线下载与字幕样式因踩 @UnstableApi 边界留在 Activity
  （已记录原因）；搬移后重落 lint baseline（MainActivity 83 → 75 条）
- [x] MainActivity 拆解（五）（R45h）：两个 RecyclerView Adapter 收口 `ui/LibraryAdapters`
  （137 行），Activity 1053 → **932 行**（累计 1357 → 932）
- [x] 工程收口（R45f）：`.devcontainer` 平台包 34 → 36（compileSdk 36 后容器内构建必失败）；
  CI 门禁补 `lintDebug`（`abortOnError` 此前只在本地生效）；README/设计草案文档同步

### V1.8 遗留收口（R47~R50，2026-09-13 本地接手线）
- [x] ijk 直播判定显式化（R47）：ReconnectPolicy 改 liveConfirmed 三分态（未 prepared / 点播 / 确认直播），
  修 r45 遗留 §2 点播起播失败被静默重连；ReconnectPolicyTest 迁移至新语义（notes/v1.8-live-gate.md）
- [x] CI 加 assembleRelease 门禁（R48）：双流水线补 R8 混淆路径回归网（遗留 §4 销项）
- [x] **V1.8 增量走查与回归修复（R49）**：R47 手工编辑误删 `doPrepare` 的 `releasePlayer()` 与
  `currentSource` 赋值 → 修掉 P0 原生播放器泄漏（换源/连播/重连 6 个调用点）与 P1 单项直播重连失效；
  顺带修 ReconnectPolicy 负 attempt 位移溢出、测试重复用例、CI gradle 版本漂移（8.9→8.11.1）。
  编译 + 57 用例全绿；沉淀 notes/r49-code-review.md（含本机 `--daemon` 构建结论）
- [x] **遗留清单收口（R50）**：崩溃日志脱敏（`util/CrashRedactor`，遗留 §5）/ 音轨粒度细化
  （展示名带声道与码率，遗留 §6）/ 直播判定时序边界（`ReconnectPolicy.isLiveStream` + onError 重算，
  销 R49 未修复项 1）；真机冒烟（§1）仍开放。测试 57 → **68 用例全绿**；沉淀 notes/r50-legacy-closure.md
- [x] **R46~R50 增量走查（R51，2026-09-16）**：发现 **lint 门禁在 HEAD 上是红的**（P0）——
  R50b 读 `Format.bitrate`（media3 1.11 仍 @UnstableApi）触发 `abortOnError`，
  而 R48 刚把它接进 CI，推上去必红；根因是 R49/R50 两轮的本地验证都漏跑 `lintDebug`
  （与本节 §三"三绿方可提交"的约定相悖）。修：调用点 `@SuppressLint` 豁免（不扩 baseline）、
  `reconnectAttempt` 换源复位、重落基线（清 R45 拆解五的 5 条失配）、文档数字纠偏。
  四道门禁复跑全绿；沉淀 notes/r51-code-review.md
- [x] **R51 包体收口**：内核开关由源码常量提为 Gradle 属性 `-Pkernel=media3|ijk`，
  同时驱动 `buildConfigField` 与 `jniLibs.excludes`（代码侧与 native 打包同源）；
  release APK **18.0MB → 4.2MB（−76%）**，`-Pkernel=ijk` 仍可完整打包（实测）

- [x] **R53 数据/日志修复**：销 R52"数据/日志"组 4 项 P1——播放日志空 timeline IOOBE（runCatching 降级）/
  收藏脏 JSON 清空（两层容错 + `favorites_corrupt_backup` 备份原文）/ 脱敏跨行吞栈（`[^\r\n\\]+`）/
  URL 凭据脱敏（`<credentials>@`，host 保留）；测试网 72 → 81（notes/r53-data-log-fixes.md）

- [x] **R54 双内核一致性修复**：销 R52"双内核一致性"组 3 项 P1——CastKernel 缺 PAUSED 映射
  （收口 `Media3EventBridge.stateOf` 单源）+ 500ms 进度轮询 / Media3 playlistSize 手工字段改直读
  `mediaItemCount` / ijk 换源重投 lastSpeed + prepare 不再吞 PREPARING 期 pause
  （线程模型契约留独立轮；notes/r54-kernel-consistency.md）

- [x] **R55 离线下载修复**：销 R52"离线下载"组 2 项 P1——LRU 静默删用户下载
  （`NoOpCacheEvictor` + cacheDir→filesDir + `isCompleted` 字节复核）/ 自适应流下载 id 恒 miss
  （`isCompletedForStream` 同目录前缀打捞，路由点切换；notes/r55-offline-fixes.md）

- [x] **R56 生命周期修复**：销 R52"UI 生命周期"主项——onStop 释放内核后 onStart 不重连
  （Home 返回黑屏/控制失效）；`PlaybackSession.resumeIfNeeded()` 幂等重建（连播整队列/单项断点），
  onStart 接入（notes/r56-lifecycle-resume.md）

- [x] **R57 P2 集中清扫**：字幕 MIME（未知扩展不再当 SRT / 带参 text/plain 剥参数）/
  Equalizer 优先级 0→15 / AB 循环跨项重置 / jcenter 镜像 `includeGroup` 精确限定 /
  README 纠偏；测试网 81 → 83（notes/r57-p2-sweep.md）

### R67 接手复核（2026-11-08）
> 接手后的独立一轮全仓 code review：不预设 R66「不需要再走全量」的结论，按层逐文件重读，
> 并把「注释与实现是否一致」当作一等判据。结论 **8 项**（4 P2 + 4 P3，**无 P0/P1**），全部修复；
> 测试 145 → 152；五道门禁全绿；模拟器端到端实证通过。明细见 [notes/r67-code-review.md](notes/r67-code-review.md)。
- [x] **K-1（P2）Cast 状态派发重复 + 倒退**：三家内核只有 Media3 判重（`setState` 首行
  `if (newState == currentState) return`），Cast/ijk 都无条件派发。Cast 的 `prepare()` 链上
  连发多个回调 + R63 B-9 末尾补的 PREPARING → 重复派发（B-9 的「两次 PLAYING」即此类，
  当时只改派发入口未去重）甚至倒退。**结构性收口**：抽 `kernel/StateDispatchPolicy` 纯函数
  （`shouldDispatch` / `shouldSupplementPreparing`）+ 两内核接入。同族路径漏网第六例
- [x] **K-2（P3）`prepared` 标志位置与自身注释矛盾**：R63 B-9 注释写「若**不先**置…」，
  实现却放在 setMediaItem/prepare/play 之后，守卫在自称要覆盖的窗口内没生效
- [x] **S-1（P3）`castToCurrentStream` 恒假析取项**（编译器告警 `Condition is always 'false'`）
- [x] **S-2（P3）`PlaybackSession.release()` 无调用方**：`progressBuffer.clear()` 从未执行，
  正是 R63 C-4 要防的「陈旧条目把看完的媒体复活成有断点」
- [x] **D-1（P2）`onTaskRemoved` 注释与实现不符**：文档写 `pauseAllPlayersAndStopSelf`，实现只
  `stopSelf()`。javap 实测官方默认实现即为前者，按文档语义落地
- [x] **U-1（P2）崩溃日志查看器主线程读盘**：R66 修了下载列表与日志写盘，漏了这一条；
  `readText()` 无上界。新增 `crashIoExecutor` + `onDestroy` 回收
- [x] **U-2（P3）MIME 常量重复定义**：删 MainActivity 的副本，统一引 `util/StreamTypes`；
  顺带修 R63 E-11 留下的 `SUBTITLE_MIME_TYPES` 缩进破损
- [x] **R-1（P3）`EffectRenderView.viewW/viewH` 缺 `@Volatile`**：R63 F-5 扩到主线程读后无可见性保证
- [x] 顺带：`IjkPlayerKernel.setListener` 参数名对齐接口（原名会让具名实参调用方编译失败）

### R68 文档提升轮（2026-12-16）
> 纯文档轮：无代码改动、不改版本号。R67 之后代码未再提交，静态走查已收敛；本轮把漂移的文档账本对回代码并归位错位索引。
> 明细见 [notes/r68-docs-round.md](notes/r68-docs-round.md)。
- [x] **口径复测校正**：源码 **7770 行 / 46 文件**（原记 7307）、MainActivity **1168 行**（原记 1158）、单测 17 文件 152 用例、lint baseline 75、notes 29 篇；09 §二 模块图 14 处文件行数、§四 lint 存量、§五 测试地图（补 MainActivityLaunchTest 行）同步
- [x] **台账补齐**：04 进度表补 R67 行；README/ROADMAP 轮次范围 R1~R63 → R1~R67；learning/README 迭代记录补 R64~R67（v1.36~v1.39）
- [x] **索引与顺序修复**：notes/README 把掉在「维护约定」之后的 r58~r63 六行移回「按用途选篇」表；04 进度表 R64~R67、09 迭代记录 R66/R67 按轮次归位；learning/README 09 索引行同步至 R68
- [x] **自检**：全仓文档本地链接 0 失效；notes 29 篇在 notes/README 与 09 §七 全覆盖；零代码改动（diff 仅 *.md）

### R69 模拟器冒烟脚本化（2026-12-16）
> 架构提升第 1 步：把 R64/R65 的手工模拟器冒烟固化为一条命令。**纯工具/文档轮，app 源码零改动、不改版本号。**
> 用法与边界见 [notes/r69-emulator-smoke.md](notes/r69-emulator-smoke.md)。
- [x] **`tools/emulator-smoke.ps1`（514 行）+ `tools/smoke-sample.mp4`**（129KB 20s 彩条）：默认自动冷启/复用 `ap_phone_api35`（`-no-window -gpu host -no-snapshot-save`），装 debug 包，清数据并重新授权，跑完自动 `adb emu kill`
- [x] **S0~S9 十项断言**：APK 就绪 / 模拟器就绪 / 安装 / 冷启动 / 主界面布局（**`localList` 高度 ≥40px**，R64-F-3 回归）/ 本地库刷新找到自带测试片 / 本地点播（`media_session` `PLAYING` + 进度推进）/ HOME 后台仍推进 / 媒体键暂停恢复 / 无 `FATAL EXCEPTION`
- [x] **内建环境教训**：`-gpu host`（swiftshader 解码挂起）、force-stop 单次启动（防多 Activity 假象）、按 `package=` 过滤会话、`pm clear` 会重置权限须后置 `pm grant`、`PlaybackState.position` 约 3s 才刷新一次（进度断言用 7s 轮询而非固定 sleep）
- [x] **实测**：复用 AVD 34~35s / 冷启 57~59s，4 轮均 **PASS=10 FAIL=0**；负向自检（APK 不存在）立即 exit 1；证据归档 `build/emulator-smoke/<时间戳>/`（summary/UI dump/截图/logcat/media_session/activity）
- [x] **边界**：仅覆盖 Media3 debug 包；ijk / release 混淆 / Cast / TV / HLS 轨道·明文·小窗·弱网 / 平板两栏仍为手工项（09 §八）

### R70 MainActivity 拆解：本地库 + 下载面板收口（2026-12-16）
> 架构提升第 2 步（承接架构评估三步路线）：R69 冒烟脚本先织好回归网，本轮按 R38/R45 的 `Host` 回调模式抽出两个内聚块。
> **纯重构：无行为变化、不改版本号。** 明细见 [notes/r70-mainactivity-split.md](notes/r70-mainactivity-split.md)。
- [x] **`ui/LocalLibraryController`（214 行 / 18 函数）**：本地视频库（刷新 / 排序循环 / 搜索 300ms 防抖 / `VideoAdapter`）、读取权限（R45 按版本选权限名 + R63 E-12 部分授权识别 + `onRequestPermissionsResult` 主体）、播放历史 / 清空、缓存条展示 / 清空、`lastGrouped` → 状态收口控制器，点播组队与队列模型仍归 Activity（Host `onLocalVideoSelected(video, group)`）
- [x] **`ui/DownloadController`（219 行 / 6 函数）**：当前媒体下载 + 失败重试（R51）、下载管理对话框（R66 后台查询 + 主线程回填 + `isDestroyed` 守卫）、暂停/恢复/播放/重试/删除（R63 E-09 提示）、`downloadExecutor` / `mainHandler` 收口 + `release()` → 经 Host 拿 `currentMediaId` / `playUrl`，不反向依赖会话层
- [x] **MainActivity 1168 → 844 行（−324，−27.7%；77 → 65 函数）**：字段/接线改动（两控制器 lazy 字段、`onCreate` 三处通用接线回迁 Activity、`onRequestPermissionsResult` 转发壳、`onDestroy` 改调两个 `release()`）；源码 46/7770 → **48 文件 / 7879 行**
- [x] **lint 连带**：3 处迁出的 `@UnstableApi` 调用（`OfflineStore.downloads` / `PlaybackCache.clearAll` / `PlaybackCache.currentSizeBytes` 各 2 条）按 R51 约定就地 `@SuppressLint("UnsafeOptInUsageError")`，不扩 baseline；`lint-baseline.xml` 清 6 条失配死条目 **74 → 68**（校正此前"75 条"多计 1 条）；lint 0 errors / 0 warnings（21+47=68 全命中、0 unmatched）
- [x] **验证**：五道门禁全绿（assembleDebug / test 17 文件 152 用例 0 失败 / lint 0-0 / assembleRelease 4,460,019 B / assembleRelease `-Pkernel=ijk` 18,854,566 B 单独调用，产物体积与 R64/R65/R67 记录一致）+ **R69 冒烟 10/10**（`pwsh tools/emulator-smoke.ps1` 冷启 57s，证据 `build/emulator-smoke/20261216-172843/`；抽离后共跑两轮均 10/10）

### R71 三内核进度轮询骨架收口 `KernelPollingDriver`（2026-12-16）
> 架构提升第 3 步（三步路线收尾：R69 冒烟网 → R70 UI 层拆解 → R71 内核横切骨架）。**纯重构：无行为变化、不改版本号。**
> 明细见 [notes/r71-kernel-polling-driver.md](notes/r71-kernel-polling-driver.md)。
- [x] **新增 `kernel/KernelPollingDriver.kt`（95 行）**：三内核共用的 500ms 主线程轮询骨架——`start(immediate = false)` 幂等启停（`immediate=true` 保留 Media3「立即首 tick」口径；默认延迟一个间隔保留 ijk/Cast 口径）；`stop()` 幂等撤销未执行 tick + 失效 Runnable 执行早退；`onTick` 内 stop 不再续排；`Scheduler` 抽象（默认 `HandlerScheduler` 主 Looper Handler；测试注入假调度器，纯 JUnit 不需 Robolectric）
- [x] **三内核收口**：`Media3ControllerKernel` 477→463（删仅服务轮询的 mainHandler / pollingStarted / progressRunnable / companion）、`IjkPlayerKernel` 680→669（保留 mainHandler 给 prepare/play/pause/reconnect）、`CastKernel` 298→288（删仅服务轮询的 mainHandler / polling / pollRunnable / POLL_INTERVAL_MS）——三份 `startPolling/stopPolling/pollRunnable` 复制品合一，合计 −35 行
- [x] **新增 `kernel/KernelPollingDriverTest.kt`（7 例）**：默认延迟首 tick / immediate 立即首 tick / tick 续排 / start 幂等 / stop 撤销 + 失效 Runnable 空跑 / stop 后可重启并切换模式 / onTick 内 stop 不续排 / 自定义间隔；**0.012s 全过** → 单测 **18 文件 / 159 用例**（+7）
- [x] **验证**：五道门禁全绿（assembleDebug 21,557,024 B / test 159 用例 0 失败 / lint 0 errors·0 warnings，baseline 68 不变 / assembleRelease 4,460,019 B·media3，`mapping.txt` 实测含 `KernelPollingDriver` / assembleRelease `-Pkernel=ijk` 18,854,566 B 单独调用）+ **R69 冒烟 10/10**（冷启 62s，证据 `build/emulator-smoke/20261216-191013/`，S6 `pos 44→3130ms` 证 Media3 立即首 tick 路径端到端正常）
- [x] **边界**：冒烟脚本只覆盖 Media3 debug；ijk/Cast 运行时不在脚本内（ijk 改动为纯骨架替换，由驱动单测 + 编译 + release·ijk 构建兜底；真机手工回归仍列 09 §八 开放项）

### R72 工程自动化轮：分支 CI 补齐 ijk 门禁 + `tools/docs-check.ps1` + README 瘦身（2026-12-17）
> 仓库整体分析后的第一轮落地（建议路线 R72）。**纯工具/文档/配置轮：无 app 源码改动、不改版本号。**
> 明细见 [notes/r72-docs-ci-round.md](notes/r72-docs-ci-round.md)。
- [x] **分支 CI 门禁对齐**：`.workflow/BranchPipeline.yml` 在 4 道门禁后补门禁五 `./gradlew assembleRelease -Pkernel=ijk --no-daemon --stacktrace`（独立一次调用，不能与 media3 release 合并），displayName 同步；此前分支只验 media3，ijk 编译回归要到合入 master 才暴露（R71 刚改过 ijk）
- [x] **新增 `tools/docs-check.ps1`（253 行，pwsh 7 跨平台只读）**：19 项检查——① 全仓 Markdown 本地链接；② notes 在 notes/README 与 09 §七 的覆盖 + 09 篇数；③ 09 数据口径 6 数字（源码行数/文件数、MainActivity 行数、单测文件数/用例数、lint baseline 数）+ §一 代码规模/最大文件 + §五 测试地图标题（用例数取 `build/test-results` XML，未跑测试时 SKIP）；④ README 单行 ≤400 字符 + `**N 文件 N 用例**` 口径；⑤ 轮次台账一致（04 最大 R = 09「同步至 Rxx」= CHANGELOG 顶部）；⑥ Master/Branch 均含 `-Pkernel=ijk` 门禁；任一失败 exit 1
- [x] **修复已发生的文档漂移**：README 测试口径 `17 文件 152 用例` → `18 文件 159 用例`；`app/build.gradle.kts` lint 注释存量 `65` → `68`（附 R70 来源与就地豁免约定）
- [x] **README 瘦身**：顶部"当前阶段"由 25 行/单行 785 字符压成 3 条摘要（当前阶段 + 历史与规划链接 + 版本号约定），最长行 785 → **318 字符**；工程结构/目录树补 `tools/docs-check.ps1` 与 R1~R72
- [x] **验证**：`pwsh tools/docs-check.ps1`（同步台账前 19/19 PASS，同步后仍 **PASS=19 FAIL=0 SKIP=0**）；`assembleDebug` 复核 build 脚本可解析；源码 49 文件/7939 行、MainActivity 844、单测 18/159、baseline 68 均不变；notes 32 → **33 篇**

### R73 冒烟脚本扩展：平板两栏 + release 包 + 历史落盘/断点续播 + 跨平台化（2026-12-17）
> 建议路线第二轮（R72 自动化防线之后）。**纯工具/文档轮：无 app 源码改动、不改版本号。**
> 明细见 [notes/r73-smoke-extension.md](notes/r73-smoke-extension.md)。
- [x] **断言 10 → 12 项（S0~S11，原 S9 顺延 S11）**：S3 记录 `am start -W` TotalTime；S4 增加平板两栏断言（存在 `contentScroll` 时 `playerContainer.Right ≤ contentScroll.Left`，实测 540 ≤ 556）；S8 后先媒体键暂停再留证（避开 95% 完成规则清断点，根因见 notes）；**S9 历史与断点落盘**（HOME→force-stop 杀进程→重启后历史行 `（断点 M:SS）` ≥2s）；**S10 断点续播**（重启刷新本地库→点选→PLAYING pos ≥ 断点−2.5s）；**S11 无崩溃/进程存活**（含重启后 logcat FATAL 扫描）
- [x] **跨平台化（pwsh 7）**：`$ExeSuffix`/`$GradlewName` 分平台；SDK 探测/AVD 目录（`ANDROID_AVD_HOME` / `$HOME/.android`）；`Start-Process -WindowStyle Hidden` 仅 Windows；脚本入口显式设置 UTF-8 控制台/管道编码（修复 Windows 隐藏子进程代码页误解码 UI XML 的坑）；`tools/emulator-smoke.ps1` 514 → **631 行**
- [x] **实测三组全绿**：手机 debug 98s（`20261217-120348`：S3 2186ms、S9 断点 0:07、S10 pos 7576ms）/ 平板 debug 90s（`20261217-120535`：S4 两栏 540≤556、localList 644x640、S10 pos 7963ms）/ **media3 release 4.3MB / R8** 93s（`20261217-120909`：S3 505ms、S9 0:07、S10 pos 7619ms）均 **PASS=12 FAIL=0**；前置旧脚本平板基线 10/10（`20261217-112913`）
- [x] **踩坑根因已固化**：① 留证耗时 ~9s 把 20s 样片推到 >95% 完成阈值→断点被清；改 S8 后暂停再留证；② Windows 隐藏子进程代码页 → `[xml]` 解析失败；改入口显式 UTF-8
- [x] **顺带发现（留 R74）**：历史列表标题显示 MediaStore 数字 id（`1000000058（断点 0:07）`）而非文件名——`PlaybackSession.recordHistory` 用 `mediaId.substringAfterLast('/')`，本地 content URI 末段是数字
- [x] **边界**：仍只覆盖 Media3 APK（debug/release）；ijk/Cast/TV/HLS 明文/小窗/弱网仍手工；Windows 实跑通过，Linux 代码路径未实机验证（接 CI 前需带 KVM 的 Ubuntu runner 实跑）

### R74 历史标题修复 + PlayerDialogs 拆解 + 纯逻辑单测（2026-12-18）
> 建议路线第三轮（R73 冒烟之后）。**代码轮：不改版本号。** 明细见 [notes/r74-player-dialogs-and-titles.md](notes/r74-player-dialogs-and-titles.md)。
- [x] **历史标题缺陷修复**：新增 `util/MediaTitleResolver.kt`（73 行）：显式标题 → `content://` 按 URI 查 MediaStore `DISPLAY_NAME` → URI 末段（去 `?query`/`#fragment`，异常回退）；`KernelMediaSource.title` + `PlaybackSession.playUrl/playPlaylist/onMediaItemChanged/currentMediaTitle` 透传，本地库整组 source 带 `LocalVideo.name`；收藏/工具/队列统一用解析标题；存量数字标题在历史/收藏显示层重查修复；冒烟 S9 恢复同时锁文件名与断点
- [x] **`ui/PlayerDialogs.kt` 648 → 92 行门面**：拆出 `EffectDialog`(90)/`ToolsDialog`(195)/`EqualizerDialog`(88)/`FavoritesDialog`(76)/`PlaybackOptionDialogs`(81)/`CrashLogDialog`(123) + 纯逻辑 `PlayerDialogLogic`(77)/`EffectScale` + `DialogSupport`(9)；公开 API 与 MainActivity 接线不变；`"(读取失败)"` 迁入 strings（`crash_read_failed`，126→127）
- [x] **新增 28 条纯 JUnit 单测**：`MediaTitleResolverTest` 11 例 + `PlayerDialogLogicTest` 17 例；单测 **20 文件 187 用例 0 失败**
- [x] **五道门禁 + 双冒烟全绿（最终代码重跑）**：`testDebugUnitTest` 187/187、`lintDebug` 0/0（baseline 68 不变）、`assembleDebug` 22.9MB、`assembleRelease` media3 4,460,439 B、`assembleRelease -Pkernel=ijk` 18,854,982 B；debug 冒烟 12/12 83s（`20261218-085654`）、release 冒烟 12/12 82s（`20261218-085926`，S3 436ms、S9 `androidplayer-smoke.mp4（断点 0:07）`、S10 7311ms）
- [x] **指标与台账**：源码 58 文件 8217 行（+9 文件/+278 行）；MainActivity 846（+2）；notes 34→35 篇；`docs-check` 同步后台账 19/19 PASS

### R75 现状页颗粒度对齐（纯文档，2026-12-21）
> 「先拉取，对齐颗粒度」：fetch 对表后，把现状页压成「阶段 / 当前批次 / 下一步」，逐轮流水不留在现状页。
> **纯文档轮：无代码改动、不改版本号。** 明细与换下原文归档见 [notes/r75-status-granularity.md](notes/r75-status-granularity.md)。
- [x] **现状页三处压成三级**：README「当前阶段」（309 字符单行流水）→ 阶段 / 当前批次 / 下一步三条；本篇顶部「当前状态」（882 字符逐轮罗列 R62~R74）→ 三条；09 §一「产品状态」（945 字符的 `R51… + … + R74`）→ 三级摘要。换下原文逐字归档在 notes/r75 附录 B
- [x] **09 页首流水归位**：15 行口径纠偏与逐轮复测流水压成 1 行指针（明细本就在 09 文末迭代记录；原文归档 notes/r75 附录 A）
- [x] **顺手订正 5 处**：README 轮次范围 R1~R73 → R1~R75；本篇「待验证」条目里 R64 时期的过期表述（平板右栏溢出 R65 已销 / "R65 可用模拟器继续"）改为当前清单；09 §六标题 844 → 846、§七账本指针 R1~R70 → R1~R75；notes/r74 所记「全仓 219 处硬编码中文」按可复现口径订正为 main 源码 17 行 19 处（用户可见 18 处）
- [x] **登记下一步**：新增「下一步（R76 起）」——三个候选轮的颗粒度、仍开放的外部条件项、待所有者拍板 4 项；§三 工程约定补「现状页颗粒度约定」
- [x] **验证**：`docs-check` **PASS=19 FAIL=0**（本机 pwsh 7 随工具链迁移丢失，经 PowerShell 5.1 + 内存补丁代跑，仓库脚本未改）；口径 8217 / 58、846、20 / 187、68 复测不变

### R76 文案资源化 + 可访问性 / 焦点补齐（候选 A，2026-12-22）
> 候选轮 A（R75 登记）。**代码轮：不改版本号（versionCode 3 / versionName 1.3.0）。** 明细见 [notes/r76-i18n-a11y.md](notes/r76-i18n-a11y.md)。
- [x] **文案资源化**：main 非注释行中文硬编码 17 行 19 处 → **0**；`strings.xml` 126 → **149 条 + 1 个 string-array**（字幕 3 颜色 + 大小格式、下载 8 状态 + 列表项格式、声道标签、本地库文件夹/视频行/历史行格式、上一集/下一集描述）
- [x] **纯逻辑标签注入**：`TrackSelectionMapper.AudioChannelLabels(mono, stereo, multiChannelFormat)` 可注入 + `DEFAULT` 英文兜底 + `audioLabels(context)`；`Media3ControllerKernel.availableTracks()` 注入 `appContext` 资源；新增 `ui/DownloadStateText`(38 行) 状态→string 资源映射（未知态回退、仅下载中/已暂停带百分比），`DownloadController` 改用它
- [x] **可访问性 / 焦点补齐**：`btnPrev/btnNext` 加 `contentDescription`（`ctrl_prev_desc`/`ctrl_next_desc`）；`gestureTip` 加 `accessibilityLiveRegion="polite"`；`HistoryAdapter`/`VideoAdapter` 可点击行 `isFocusable=true`、标题/空态行 `false`；`LibraryAdapters` 行文案走资源格式串；`CastKernel` 日志改英文、`IjkPlayerKernel` 两处行尾注释引号规范化
- [x] **单测 +5**：新增 `ui/DownloadStateTextTest` 3 例（7 状态映射 / 未知态回退 / 进度标记）；`TrackSelectionMapperTest` +2（可注入声道标签与多声道格式 / 默认英文兜底）→ 单测 **21 文件 192 用例 0 失败**
- [x] **五道门禁 + 双冒烟全绿**：`testDebugUnitTest` 192/192；`lintDebug` 0/0（baseline 68 不变）；`assembleDebug` 24,062,126 B；`assembleRelease` media3 **4,469,879 B**；`assembleRelease -Pkernel=ijk` **18,864,274 B**；debug 冒烟 **12/12** 89s（`20261222-082923`，S3 1565ms、S5/S9 格式正常、S10 7343ms）；media3 release 冒烟 **12/12** 78s（`20261222-083330`，S3 **358ms**、S10 7346ms）
- [x] **指标与台账**：源码 **59 文件 / 8307 行**（+1 文件/+90 行）；MainActivity **850**（+4）；notes 36→37 篇；`docs-check` 同步后 19/19 PASS

### R77 v1.4.0 发版轮（候选 C，2026-12-22，tag `v1.4`）
> 「先拉取 对齐颗粒度 然后推进」：`pull --ff-only` 确认本地/远端都在 `335056c`（R76）、现状页口径一致后执行候选 C。明细见 [notes/r77-v1.4-release.md](notes/r77-v1.4-release.md)。
- [x] **拉取对齐**：`fetch` + `pull --ff-only` 已是最新（`335056c`）；before 现状页 R76 口径核对一致（test 21/192、source 59/8307、MainActivity 850、baseline 68），先对齐再推进
- [x] **版本对齐（aapt2 实证）**：`versionCode 3 → 4`、`versionName 1.3.0 → 1.4.0`（ijk 变体 `1.4.0-ijk`）；badging 确认 `versionCode='4' versionName='1.4.0'`；annotated tag **`v1.4`**；CHANGELOG 顶段 `## v1.4（R64~R77 累计）`，历史轮次标题去掉「未发版」前缀
- [x] **发版复验刷新陈旧 lint 基线（68 → 61）**：改版本触发重配后 `lintDebug` 报 5 warnings + 12 条旧基线失配（R70/R74 拆解迁移后位置/代码行变化，7 条死 + 5 条同 ID 存量告警）；用全量 lint 报告重建 `app/lint-baseline.xml`（21 errors + 40 warnings = 61 条全命中），恢复后 `lintDebug` **0 errors / 0 warnings**、0 失配；`build.gradle.kts` 注释同步
- [x] **五道门禁**：`testDebugUnitTest` **21 文件 192 用例 0 失败**；`lintDebug` **0/0（baseline 61）**；`assembleDebug` **21,516,660 B**；`assembleRelease` media3 **4,469,883 B**（SHA256 `B1A35503…3351C`）；`assembleRelease -Pkernel=ijk` **18,864,274 B**（SHA256 `9A6D760D…54CF`）；mapping 留存 `build/release-v1.4.0/`
- [x] **三组冒烟 12/12**：手机 debug 96s（`20261222-130846`，S3 2694ms / S10 7693ms）；平板 debug 94s（`20261222-131027`，两栏 `540 ≤ 556`、localList 644x640 / S10 7510ms）；media3 release 93s（`20261222-131208`，S3 540ms / S10 7344ms）。首次手机 debug 因模拟器宿主 **Quickstep ANR 对话框**遮住主界面在 S4 失败（`20261222-130742`，应用无 FATAL），重跑 12/12
- [x] **文档与自检**：新增 notes `r77-v1.4-release.md`（notes 37→38 篇）；README / ROADMAP / 09 §一 版本更新为 v1.4.0；`docs-check.ps1` 台账正则兼容版本段标题；`docs-check` **PASS=19 FAIL=0**
- [x] **提交与发布**：commit `chore(release): R77 v1.4.0 — versionCode 3→4 / tag v1.4 + lint 基线刷新 68→61`，annotated tag `v1.4`，push `master` + tag 到 Gitee

### R78 冒烟扩面 B1：ijk 基础起播 + TV 镜像（工具 / 资源轮，2026-12-23）
> 「能推进的都帮我完成吧」：R77 后剩余候选 B 拆 B1（ijk + TV）/ B2（HLS + 明文 + 小窗），本轮完成 B1。明细见 [notes/r78-smoke-b1-ijk-tv.md](notes/r78-smoke-b1-ijk-tv.md)。
- [x] **TV 镜像环境 + 真实布局缺陷修复**：下载 `system-images;android-34;android-tv;x86`、新建 AVD `ap_tv_api34`（tv_1080p，1920×1080 density 320 → sw540dp）；首跑暴露 TV 落竖屏单栏导致 `localList` 0 高、`localHeader`/`cacheBar` 重叠 → 新增 `res/layout-land/activity_main.xml`（276 行，两栏 0.60/0.40；sw600dp 平板仍命中原布局）；TV S4 实测 localList 752x269、`1152 ≤ 1168`
- [x] **`tools/emulator-smoke.ps1` 631 → 767 行**：内核自动判定（zip 查 `lib*/libijk*.so`，debug ijk 无 `-ijk` 后缀）+ TV 判定（`pm list features` 含 leanback）；S5 后按 ijk / TV / 手机平板 Media3 分流；TV 9 项（Leanback 入口 + DPAD_CENTER 暂停/恢复，绕开模拟器 HOME SurfaceView `BufferQueue abandoned` 与媒体键 85 路由问题）；ijk 9 项（播放中 uiautomator 取旧树 → 改 native logcat：`FFP_MSG_VIDEO_RENDERING_START` / `ijkmp_pause` / `ijkmp_start` / `FFP_MSG_COMPLETED`）；手机/平板 S7 新增 `Wait-WindowFocused`（API 35 `dumpsys window windows` 无 `mCurrentFocus`，改 `dumpsys window`）
- [x] **四组 debug 冒烟全绿**：手机 Media3 **12/12**（81s，`r78-phone-media3-3`）、平板 Media3 **12/12**（70s，`r78-tablet-media3-2`）、TV Media3 **9/9**（36s，`r78-tv-debug-4`）、手机 ijk **9/9**（55s，`r78-phone-ijk-4`）
- [x] **门禁与文档**：`testDebugUnitTest` 21 文件 192 用例、`lintDebug` 0/0（baseline 61 不变）、`assembleDebug` 默认 media3 重建通过；新增 notes `r78-smoke-b1-ijk-tv.md`（notes 38→39 篇）；README/ROADMAP/09/04/CHANGELOG 同步；`docs-check` 19/19 PASS；未改 Kotlin 源码/版本号
- 边界：TV 精简分支不跑 HOME 后台/媒体键/断点历史；TV 右栏搜索框 384dp 宽度偏窄待评估；B2 未做

### R79 冒烟扩面 B2：明文 HTTP + HLS 轨道 + 小窗循环（工具 / 文档轮，2026-12-23）
> 候选 B 后半（R78 完成 B1）。明细见 [notes/r79-smoke-b2-http-hls-float.md](notes/r79-smoke-b2-http-hls-float.md)。
- [x] **`tools/emulator-smoke.ps1` 767 → 1148 行（+381）**：Media3 手机/平板 12 → **15 项（S0~S14）**；TV 9 项 / ijk 9 项不变；S11~S13 插在 S10 断点续播之后，原 S11「无崩溃」顺延 S14
- [x] **S11 明文 HTTP**：脚本挑空闲端口起临时 Python 静态服务器（`--bind 0.0.0.0 --directory tools`，`-u`），`etUrl` 输入 `http://10.0.2.2:<port>/smoke-sample.mp4` → `btnPlayUrl` → `PLAYING` + 进度推进；临时服务器日志确认 `GET /smoke-sample.mp4`；`finally` 停服务器
- [x] **S12 HLS 轨道**：`btnPlayHls`（`test-streams.mux.dev`）起播 + 进度推进 → 暂停 → `btnTracks` 打开「轨道」对话框（实测 7 项：自动/1280x720/320x184/512x288/848x480/1920x1080/audio）→ 选 `1920x1080` → 窗口数 2→1 确认关闭 → 媒体键 85 恢复 `PLAYING` + 进度推进
- [x] **S13 小窗循环**：清数据后本地起播 → 开播前横滚控制栏记 `btnFloat` 坐标 → 点小窗 → 悬浮窗出现且 `PLAYING` → HOME 后悬浮窗保留、进度继续推进 → 按 `wm size/density` 换算悬浮窗中心点回 → MainActivity 前台、悬浮窗移除、`dumpsys activity top` 确认 `playerView` 可见
- [x] **脚本稳定性修复（非应用缺陷）**：Python 重定向日志加 `FileShare.ReadWrite` 读取（修 `r79-phone-1` 读锁失败）；`Get-UiXml` 先删旧 `/sdcard/uidump.xml` 并校验 `dumped to`（修旧树误读导致 `btnFloat` 找不到）；播放中/暂停偶发 `could not get idle state` → 留证用 best-effort 跳过，断言改 `dumpsys window` 窗口计数与 `dumpsys activity top` View 层级
- [x] **四组 debug 回归**：手机 Media3 **15/15**（212s，`r79-phone-4`，热机复用）、平板 Media3 **15/15**（113s，`r79-tablet-1`）、TV 9/9（36s，`r79-tv-1`）、手机 ijk 9/9（57s，`r79-phone-ijk-1`）
- [x] **门禁与文档**：单测 21/192、lint 0/0（baseline 61）、`assembleDebug` 默认 media3 重建 24,072,097 B；无应用源码/资源/版本改动；notes 39→40 篇；README/ROADMAP/09/04/CHANGELOG 同步；`docs-check` 19/19 PASS
- 边界：S11 需本机 Python、S12 需模拟器外网可达 `test-streams.mux.dev`；Cast 真机/弱网仍手工；未跑 release 冒烟/`assembleRelease`

### R80 冒烟脚本审查（2026-12-26）

- [x] 保护保留模式下的应用数据，收紧设备、HTTP 与轨道断言，增加[无设备回归](notes/r80-smoke-review.md)。未改应用版本。

### R81 R64 挂账 2 销项：onStop 落盘读数（代码轮，2027-01-01）

> 明细见 [notes/r81-onstop-persist-staleness.md](notes/r81-onstop-persist-staleness.md)。不改版本号。

- [x] **判据**：`SessionPersistence` 落盘决策从「活体永远优先」改为「**新鲜的活体 > 内存缓冲 > 陈旧的活体**」——
  新增公开判据 `isLivePositionStale`（活体比最近一次 500ms 轮询样本落后**超过**容差即陈旧），
  容差 `LIVE_STALENESS_TOLERANCE_MS = KernelPollingDriver.DEFAULT_INTERVAL_MS × 2` = **1000ms**（2 个轮询周期，从内核轮询默认间隔派生）
- [x] **调用侧**：`PlaybackSession.persistCurrent` 改走带来源的 `resolvePersistPosition`，**只有活体被采信时才出队缓冲样本**——
  onStop 是连续两次落盘（`saveProgressNow()` + `releaseKernel()`），改信缓冲时提前出队会让第二次落盘退回陈旧活体
- [x] **不变量保持**：读不到有效位置仍返回 `null`、不动既有记录（`save` 对 pos≤0 是删除语义）
- [x] **用例 2 条**：R64 原始数字（活体 170ms / 缓冲 19.8s → 断言落 19.8s）+ 容差三点边界（落后 999 / 1000ms 信活体、1001ms 信缓冲）
- [x] **变异验证**：判据改回"活体永远优先"→ 恰这两条转红（15 例中 2 failed）；还原后全绿
- [x] **门禁**：`./gradlew testDebugUnitTest` **21 文件 194 用例 0 失败**（192→194）；源码 8383 行 / 59 文件、MainActivity 850、lint baseline 61 均不变
- 边界：证据等级 **B**（判据链路静态复核 + 单测实证，未上机复现 A 级）；"两路都停在起播瞬间"无法识别（需额外时间戳）

### 下一步（R82 起；R81 完成，2027-01-01 更新）

> 颗粒度约定：**一轮一事**、一个提交、五道门禁 + 冒烟 + 台账同步；现状页（README 状态行 / 本篇顶部 / 09 §一）只保留「阶段 / 当前批次 / 下一步」，逐轮流水进上方各轮小节与 04 / CHANGELOG。

**候选轮（A / C / B1 / B2 全部完成）**

| 序 | 候选 | 颗粒度 | 前置 / 阻塞 |
|---|---|---|---|
| A | ~~文案资源化 + 可访问性 / 焦点补齐~~ **✅ R76 已完成** | 已完成：中文硬编码清零 + a11y/焦点补齐 + 5 条单测 | — |
| C | ~~v1.4 发版轮~~ **✅ R77 已完成（tag `v1.4`）** | 已完成：versionCode 4 / versionName 1.4.0 / tag / CHANGELOG 收口 + 三组冒烟 + lint 基线刷新 | — |
| B1 | ~~冒烟扩面：ijk 基础起播 + TV 镜像~~ **✅ R78 已完成** | 已完成：内核/TV 自动判定 + `layout-land` 两栏修复 + 四组 debug 冒烟（12/12、12/12、9/9、9/9） | — |
| B2 | ~~冒烟扩面：HLS 轨道 · 明文 HTTP · 小窗循环（V-07）~~ **✅ R79 已完成** | 已完成：Media3 手机/平板 15 项（S11 明文 HTTP / S12 HLS 轨道 / S13 小窗循环）+ 四组回归（15/15、15/15、9/9、9/9） | — |

不建议先做：MainActivity 再拆（850 行，剩余是生命周期 / 渲染接线 / 对话框入口，09 §六 判断继续拆收益递减）。

**仍开放，但不由代码轮解决**

- 需外部环境：Cast 真机（GMS + Chromecast；V-06 / V-09）、Gitee 流水线实核（V-01 / V-02' / V-13，需 Gitee 页面）、Linux 冒烟实跑（需带 KVM 的 Ubuntu runner）
- 候选缺陷：~~onStop 落盘读数停在起播瞬间（R64 挂账 2，候选 P1）~~ **✅ R81 已销项**（落盘判据"可用 ≠ 新鲜"+ 调用侧只在活体被采信时出队缓冲；+2 单测 + 变异验证，194 用例；证据等级 B，未上机复现）
- 长期项：崩溃上报通道（需先定上报目标）、V2.0 候选池（Compose 暂缓 / 弹幕 / DRM / Room，R61 结论）

**待所有者拍板（R75 登记，R79 更新）**

1. ~~是否现在发 v1.4~~ **✅ R77 已发（tag `v1.4`）**
2. ~~何时启动候选 B（冒烟扩面）~~ **✅ R78 完成 B1（ijk + TV）、R79 完成 B2（明文 HTTP + HLS 轨道 + 小窗循环）**
3. **是否把 pwsh 7 装回桌面 PATH**——工具链迁移后桌面终端没有；代理会话的沙箱运行时自带 `pwsh 7.6.4`，R76/R77/R78/R79 冒烟与 docs-check 已实际运行通过
4. **崩溃上报目标**——定不下来则该长期项保持开放

### 接手后续航 · 规划依据（R29 起）
> 逐轮目标/产出/验收的设计依据与排序逻辑见 [docs/learning/08-接手盘点与多轮迭代规划.md](learning/08-接手盘点与多轮迭代规划.md) §五；
> **当前状态与模块地图**见 [docs/learning/09-架构总览与模块地图.md](learning/09-架构总览与模块地图.md)。
> 各版本段的勾选状态以本章节上方条目为准（本段只作导航，不再重复维护清单），
> 逐轮账本见 [docs/learning/04](learning/04-10轮学习迭代计划.md) 进度追踪表，工程决策与坑见 [docs/notes/](notes/README.md)。

## 三、工程约定
- 语言：Kotlin；minSdk 24 / targetSdk 最新稳定；单 module 起步，V0.3 后按需拆分
- 内核依赖统一在版本目录（libs.versions.toml）管理
- 所有网络测试源可用公开测试流（如 Google 的测试 HLS 地址）+ 本地文件双覆盖
- **构建基线**：Gradle 8.11.1 / AGP 8.9.1 / Kotlin 2.2.10 / SDK 36（版本矩阵升级前先查证官方要求）；
  wrapper 三件套已入库，勿依赖全局 gradle
- **质量门禁**：`assembleDebug` + `testDebugUnitTest` + `lintDebug` 三绿方可提交；
  release 路径（R8 + ijk keep）需另跑 `assembleRelease`
  —— R51 教训：门禁写在这里不等于会被执行，R49/R50 两轮就漏跑了 `lintDebug`（详见 notes/r51-code-review.md）
- **lint 豁免策略**（R51 补充）：确有必要的单点 `@UnstableApi` 用法，用
  `@SuppressLint("UnsafeOptInUsageError")` 在调用点豁免并写明理由，**不要扩 `lint-baseline.xml`**
  —— 基线的语义是"存量待清"，新增用法应是一次就地可见、可被 review 的决定
- **本机构建**（safe-delete 钩子环境）命令模板与坑：见 [docs/learning/09](learning/09-架构总览与模块地图.md) §四
- **文档维护**：轮次记录进 04 进度表；工程决策与坑进 docs/notes/（同步其索引 README）；
  架构与模块变化进 09；README/CHANGELOG 随版本节点同步
- **现状页颗粒度约定（R75 新增）**：README 状态行 / 本篇顶部 / 09 §一 只保留「阶段 / 当前批次 / 下一步」三层，逐轮流水进各轮小节与 04 / CHANGELOG；每轮收尾只更新「当前批次」与「下一步」。约定与换下原文归档见 [notes/r75-status-granularity.md](notes/r75-status-granularity.md)
- **修复前自检两问（R63 新增，来自本轮最核心的发现）**：
  R62 的 32 条修复**单条大多是对的**（30 条复核 = 修对 14 / 不彻底 14 / 引入问题 2），
  却反复栽在同一件事上——*识别出一个根因，只在它最先被发现的那条代码路径上修掉，
  同族路径留着*。它能连续通过 R62 四批自审，是因为每批只看自己那层，
  而同族路径常跨层或同函数不同行。所以任何一条修复提交前必答：
  1. **同族入口/出口还有哪些？逐个列出来**（例：根因是"换内核前必落盘"，
     那就列全 `playUrl` / `playPlaylist` / `castToCurrentStream` / `exitCast` / `release`）
  2. **这个修复在主场景下真的生效了吗？**（R62 的 `PlatformScheduler` 装上了，
     但 `updateScheduler` 字节码显示它只在"等网络"时建 Job —— 联网主场景下前后行为完全相同）
  > 更彻底的解法是**结构性收口**而不是逐点打补丁：R63 把落盘收进 `releaseKernel` 本身，
  > 于是两个 P0 零改动被兜住。判断标准见下条。
- **不变量要收进唯一写入口**：R63 C-6 的 AB 区间 `a < b` 此前只在 `toggleLoop()` 校验一次，
  "开启后改 A/B 点"就能造出 `a > b` 导致播放被每 500ms `seekTo` 钉死。
  修法不是"再补一个校验"，而是把不变量放进 setter —— 任何写入口都自动维持它。
- **声称做过的事必须能一键复现**（R63 拦下两次）：
  ① 文档里的"实测"要给出取值命令（09 那次行数高估 15~23% 且来源不可复现）；
  ② 门禁要真跑过 —— `-Pkernel=ijk` 是全局 Gradle 属性，一次调用里写两个 `assembleRelease`
  会把两变体都构建成 ijk 而日志照样 `BUILD SUCCESSFUL`，必须分两次调用并交叉验证产物
- **先确认"观测对象是你以为的那个"**（R65 新增，三次被假象误导后立约）：
  验证一步比修复更容易骗自己，这三条坑都真实发生过：
  1. **多 Activity 实例叠加**：反复 `am start` 会叠多个 `MainActivity`，播放由实例 N 的会话
     驱动而 uiautomator 读的是上层实例 N+1 的界面 → 可伪造出"视频在播但 UI 冻结"。
     交互验证前先 `am force-stop` 再单次启动。
  2. **`dumpsys` 的"第一条"可能是旧会话**：`dumpsys media_session` 里历史 `PlaybackState`
     与当前会话混排，`grep -m1` 取到旧条目 → 状态判读全错。按 `ownerPid` / 当前前台实例过滤。
  3. **Gradle `UP-TO-DATE` 可能让产物早于源码**（插桩进出后尤其明显）：
     关键门禁（release / ijk 变体）用 `--rerun-tasks` 或分两次独立调用复验，
     并核对产物体积与时间戳（R65 实测 4.46MB / 18.85MB 与 R64 记录一致）。
  > 配套习惯：插桩日志要**打到链路每一层**（kernel → session → host → View），
  > 否则"哪一跳断了"只能靠猜。R65 正是靠三层日志把 K-3 的排查范围缩到真实断点之外。
- [x] 独立二审收口（R58）：R55 目录前缀打捞存在跨任务缓存污染（孤儿字节），改分片级精确路由（notes/r58-second-review.md）
- [x] R59：PlayerTransferState 官方化落地（Cast 断点续投升级为全状态转移，R32 遗留销项）
- [x] R60：应用内崩溃日志查看器（列表/详情/分享/清除，遗留 #5 本地闭环销项）
- [x] R61：V2.0 候选池快查（Compose 暂缓 / 弹幕降级 / DRM 低优先 / Room 未触发），规划转向质量阶段
- [x] **R62 全仓重审与逐项销项**（2026-09-25）：分五批走查 40 个主源文件 + App 级配置 + 测试网，
  1 P0 + 13 P1 + 18 P2 全部落码（每处带 `R62` 根因注释）。要点：P0 平板断点布局目录名非法
  （`values-sw600dp` → `layout-sw600dp`，R27 两栏 UI 此前是死文件）；回挂空操作致黑屏；R59 转移投屏
  绕过 `prepare()` 令 R54 轮询修复作废；Gitee CI 补 Android SDK 供给 + `-Pkernel=ijk` 门禁五；
  抽 `OfflineRouting` 补 8 用例（离线路由由零覆盖转为有网）。**修复中另抓出 review 漏网承重回归**：
  media3 1.11 把 `PreloadStatus` 全链 µs→ms，`NEIGHBOR_CACHE_US` 按 ms 解释 = 邻项全量预下载。
  测试 83 → **107 用例**，五道门禁全绿（详见 notes/r62-full-review.md）
- [x] **R63 全仓走查 + 七批销项**（2026-09-29）：四批走查 41 主源文件 + App 配置 + CI + 测试网，
  另加 A 批"单位迁移地雷"专项；发现 4 P0 + 16 P1 + 38 P2，**七批修复后 4 P0 + 16 P1 全销、P2 销 37**
  （余 C-9 以决策记录结清：维持 32 位 hashCode，理由写进 KDoc），测试 107 → **134**、**lint 归零**。详见 notes/r63-code-review.md
  - **核心产出是失效模式而非单条 bug**：R62 的 32 条修复单条大多是对的（复核 30 条 = 修对 14 /
    不彻底 14 / 引入问题 2），但反复出现「**同族路径漏网**」——根因只在最先被发现的那条路径上修掉。
    **工程约定新增两个必答问题**：①同族入口/出口还有哪些，逐个列出来；
    ②这个修复在主场景下真的生效了吗（R62 的 PlatformScheduler 就是在主场景下静默 no-op 的）
  - 4 个 P0：断点链路三连（`playUrl` 入口不落盘 / Cast index 越界错写 mediaId / `exitCast` 不落盘）
    + **一个 R62 修出来的新崩溃**（PlatformScheduler 发隐式 Intent 而 service 无 `<intent-filter>`，
    javap 实证字节码 `new Intent(action) + setPackage()` 无 `setClass()`）
  - 结构性修法：把「换内核前必落盘」收进 `PlaybackSession.releaseKernel` 本身，
    于是 `playUrl` 入口与 `exitCast` 出口两个 P0 **零改动被兜住**
  - 抽两个纯函数对象 `SessionPersistence` / `AbLoop`（R33 方法论），新增 23 用例；
    **其中一条当场抓到本轮自己实现的 `isSourceChange` 漏洞**
  - **门禁操作教训**：`-Pkernel=ijk` 是全局 Gradle 属性，一次调用里写两个 `assembleRelease`
    会把两变体都构建成 ijk 且日志照样绿 —— 必须分两次调用验证
- [x] **P2 长尾**（R63 §五 38 条：37 条已落码 + C-9 决策记录结清 + E-10 复核为误报，R64 记账勾销）
- [ ] **待验证**（2026-12-21 R75 复核：V-03 ijk 起播 ✅、V-04 平板两栏 ✅（R64 实测；右栏溢出 R65 已销）；
  V-05 TV banner 需 TV 镜像、V-07 小窗循环 / V-08 弱网 BUFFERING 需 ijk 场景——模拟器可做，已列入「下一步」候选 B；
  V-01 / V-02' / V-13 需 Gitee 流水线页面，V-06 / V-09 需 GMS 真机 + Chromecast——只能等外部条件；
  ~~R64 候选「onStop 落盘读数停在起播瞬间」~~ **✅ R81 销项**（判据改「新鲜活体 > 缓冲 > 陈旧活体」+ 只在活体被采信时出队缓冲；见 [notes/r81-onstop-persist-staleness.md](notes/r81-onstop-persist-staleness.md)））
- [x] **R64 模拟器回归（首次上机）**（2026-10-05）：兑现 R36 起挂账的真机冒烟缺口。**63 轮从未上过机，
  一轮抓出 2 P0 + 1 P1**：①MainActivity 构造期读 prefs 启动即崩（V0.2 收尾入库；唯一读点收进 onCreate
  + 裸构造回归测试并做变异验证）②DefaultPreloadManager 漏配 Cache——±1 邻项预缓存档必经
  PreCacheHelper，队列 ≥2 项即 NPE 静默灭掉一切播放（setCache(PlaybackCache) 修复；修复后连播/断点/
  媒体通知/点通知回 App 全部实测通过）③竖屏固定区块把 localList 挤成 0 高（R30 insets 欠账兑现；
  播放器 0.56→0.40）。V-03 ijk x86_64 起播 ✅、release 混淆冒烟 ✅。测试 138→**139**，五道门禁全绿。
  模拟器环境结论（SurfaceView 黑帧=合成缺陷、swiftshader 解码挂起、强杀数据回滚）与两个候选缺陷
  见 notes/r64-emulator-regression.md
- [x] **R65 全仓走查（五批）+ 16 项修复**（2026-10-13）：第三次全仓走查，分五批按架构层走
  （kernel / playback·session·data·offline / UI / render·preview·audio / tests·build），
  结论 **1 P2 + 15 P3、无 P0/P1**（代码已相当干净），16 项全部修复。详见 notes/r65-code-review.md
  - **P2 = K-3**：Media3/Cast 内核「ENDED 停轮询」只停不恢复 —— 播完点重播/拖进度条后
    视频正常播放但进度条/时间码冻结、AB 失效、断点停更（R63 B-12 引入；ijk 侧 R62 早有
    显式恢复）→ **「同族路径漏网」第三例**。修法取结构性收口：抽纯函数
    `PollingPolicy.shouldRestartAfterEnded` + 两内核 `setState/emitState` 接入
  - **K-3 模拟器端到端实证**：全链路插桩日志（kernel→session→host）证明
    `restart polling after ENDED` 且 tick 持续推进；截图时间码 00:19 → 00:02 → 00:06、
    按钮恢复「暂停」（插桩验证后已移除）
  - **R64 挂账1（平板右栏溢出 P2）销项**：playerContainer 0.55→0.45 + cacheBar 两行化，
    uiautomator 实测 0 越界；**R63 F-17（下载列表主线程 I/O）销项**；
    R64 挂账2（onStop 落盘读数，候选 P1）维持挂账并给出插桩复现方案
  - 测试 139 → **145**（新增 `PollingPolicyTest`）；lint **0/0**，基线 87 → 74 条
    （清掉 13 条因重构失配的死条目）；五道门禁全绿（4.46MB / 18.85MB）
  - **工程约定新增一条**（§三）：先确认"观测对象是你以为的那个" ——
    多 Activity 实例叠加 / `dumpsys` 取到旧会话 / Gradle `UP-TO-DATE` 产物早于源码
    三个假象在本轮排查中各误导过一次
- [x] **R66 R64/R65 增量定点复核 + 3 项修复**（2026-10-13）：**不走全量**——R65 已收敛到
  1 P2 + 15 P3，边际收益递减；本轮只复核 R64/R65 的增量代码（唯一从未经二次审视的部分）+
  猎杀「同族路径漏网」。结论 **3 项全低危**（1 P3 + 2 P4，无 P0/P1），全部修复。
  详见 notes/r66-code-review.md
  - **契约矛盾（P3）**：`KernelPlayer.prepare()` 写「不得自动起播」，但 Media3/Cast 的
    `prepare()` 都自带 `play()`、只有 ijk 等 `play()` —— R65 K-4 记录了矛盾却没修，
    把契约写成实现不遵守的样子。当前不可观测（3 个调用点：2 个 prepare+play 成对，
    第 3 个 fallback 恒为 CastKernel）→ **同族路径漏网第四例（前三个漏在代码路径，
    这个漏在契约文本上）**
  - **release 幂等漏补（P4）**：R63 B-8 声明三家统一幂等释放，实际只补 ijk/Cast，漏了
    Media3（Cast 的"与另两内核对齐"注释自 R63 起即失真）
  - **下载查询线程无界（P4）**：R65 D-3 用裸 `Thread{}.start()`，每点一次按钮建一个线程，
    且与仓内已有两处正确参照（D-1、R62 SeekFrameFetcher）不一致 → 第五例
  - **R65 的 15 项 P3 逐项复核维持原判**，无一需回退；R64 三项修复无同族遗留
    （全仓无第二处构造期 prefs 读点）；三项均无有效单测面（mutation-verify 惯例：
    不加永远绿的测试）
  - 测试 **145 / 0**（不变）；lint **0 / 0**（基线 74 条不变）；源码 45 文件 / 7574 行
  - **结论：当前不需要再做一轮全量走查**——已三轮全量（R62/R63/R65）+ 一轮上机（R64），
    剩下的是需真机或外部环境的验证项（09 §八）

