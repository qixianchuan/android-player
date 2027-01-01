# android-player 学习文档体系

> 目标：不搭环境、不写业务代码，先把"视频播放器"这件事学透。
> 所有文档持续迭代：每篇末尾有"迭代记录"，本 README 末尾登记整体版本。
> 搭配 `../ROADMAP.md` 阅读（那是开发路线，这里是学习路线）。

## 一、学习方法论

1. **概念先行**：先在脑子里建立"一条视频是怎么被播出来的"的完整流水线认知，再看任何 API / 源码都不慌。
2. **对照阅读**：官方文档（讲"怎么用"）与开源项目源码（讲"怎么组织"）交替进行，每学一个概念就去真实项目里找它的影子。
3. **输出倒逼输入**：每读完一个项目/一篇文档，把"它解决了什么问题、怎么分层"用自己的话补进对应文档的"读后小结"，这就是文档的迭代。
4. **问题驱动**：遇到不懂的概念（比如 BufferQueue、DRM）先记进 `99-问题清单.md`，集中攻坚，不在原地卡死。

## 二、文档索引（阅读顺序即编号顺序）

| 编号 | 文档 | 内容 | 状态 |
|---|---|---|---|
| 01 | [音视频基础概念](01-音视频基础概念.md) | 播放流水线、封装/编码、硬解软解、流媒体协议、渲染 | ✅ 初稿 |
| 02 | [Media3 核心API精讲](02-Media3核心API精讲.md) | Player/MediaItem/PlayerView 三大件、事件与状态机、生命周期、常用配置 | ✅ 初稿 |
| 03 | [开源播放器源码阅读指南](03-开源播放器源码阅读指南.md) | 通用三层架构、dkplayer/GSY/iPlayer/ijkplayer 逐个怎么读 | ✅ 初稿 |
| 04 | [10轮学习迭代计划](04-10轮学习迭代计划.md) | 每轮目标/内容/产出/验收 + 进度追踪表（学习主线，照此推进） | ✅ 初稿 |
| 05 | [在线测试与实验方案](05-在线测试与实验方案.md) | 免本地环境的学习实验：测试流 URL、hls.js 在线演示、云端模拟器、云编译；**§5.5 javap 离线查证（R63 回填，查 AAR 内部语义的唯一手段）** | ✅ 初稿 |
| 06 | [内核抽象层设计草案](06-内核抽象层设计草案.md) | R8 核心产出：KernelPlayer 接口、状态机、可选扩展接口、双内核能力对照（服务 V0.3） | ✅ 初稿 |
| 07 | [功能专题笔记](07-功能专题笔记.md) | 专题一~十六：各功能的原理 + API + 坑；**专题十七 框架层踩坑集（R63 回填，GLSurfaceView/PlayerView/SimpleCache/DownloadService/集合等价关系/注释字面量等"按文档写就会错"的坑）** | ✅ 初稿 |
| 08 | [接手盘点与多轮迭代规划](08-接手盘点与多轮迭代规划.md) | V1.0 后接手：资产盘点/代码评估/生态查证（Media3 1.11、targetSdk 36）+ V1.1~V2.0 八轮规划（2026-09-12） | ✅ 初稿 |
| 09 | [架构总览与模块地图](09-架构总览与模块地图.md) | **当前代码长什么样**：分层模块地图、内核抽象与 6 个可选接口能力边界、构建基线（含内核开关）、测试地图（21 文件/194 用例）、MainActivity 拆解轨迹（1413→850）、文档地图、遗留清单（2026-12-22 同步至 R77） | ✅ 持续迭代 |
| 99 | [问题清单](99-问题清单.md) | 学习中产生的疑问，待集中解决 | ✅ 初稿 |

## 三、工作模式：边学习 · 边规划 · 边迭代（循环）

本仓库的核心工作方式是一个循环，每轮 10 轮学习迭代（04 文档）就是一次循环：

```
        ┌──────────────────────────────────────────────┐
        │                                              │
        ▼                                              │
   ① 学习输入 ──────► ② 实验/验证 ──────► ③ 文档沉淀   │
   官方文档/源码      05 方案免环境实测     读后小结/修订  │
        │                       │                │
        │                       ▼                ▼
        │              ④ 规划反哺 ◄────── ⑤ 问题清单消项
        │              发现新知识点 → 调整 04 计划与 ROADMAP
        └──────────────────────────────────────────────┘
```

- **学习输入**（①②）：按 04 的当轮内容读文档/源码，用 05 的免环境方案做可观察实验；
- **文档沉淀**（③）：产出写进对应文档的"读后小结"，修订过时表述，各文档迭代记录加一行；
- **规划反哺**（④⑤）：学习中冒出的新知识点、坑、设计想法 → 更新 04 进度表、99 问题清单、必要时修订 `../ROADMAP.md`；
- **提交节奏**：攒批提交，不逐次小 commit（每完成 2~3 轮迭代提交一次）。

### ★ 走查轮特有的一条纪律：「同族路径漏网」（R63 总结，代价是整整一轮）

前六十轮的修复都落在"某条路径"上，而 R62/R63 才暴露出一个**系统性**的失效模式：

> **识别出一个根因，只在它最先被发现的那条代码路径上修掉，同族路径留着。**

R62 的 32 条修复**单条大多是对的**（R63 复核 30 条 = 修对 14 / 不彻底 14 / 引入问题 2），
但 R62 之后仍存在 4 个 P0 + 16 个 P1。典型例子：

| 根因 | 修了 | 漏了 |
|---|---|---|
| 换内核前必落盘 | `playPlaylist` 入口 | `playUrl` 入口、`exitCast` 出口 |
| ijk 事件契约 | `itemCount` 计数侧 | `onMediaItemChanged` 事件侧 |
| 触控锁拦截一切触摸 | scaleDetector + 双指 pan | `ACTION_UP` 的 seek |
| AudioFx 异常防护 | `safeEngine` 自检 | 对话框里 6 处裸 native 调用 |
| 重连终态可达性 | 让"放弃重连"可达 | 该终态无状态收尾 |

**它能连续通过四批自审的原因**：每批只看自己那层，而同族路径往往**跨层**
（会话层的 `playUrl` 与 Activity 层的 `exitCast`）或**同函数不同行**（6 处 EQ 调用）。

**所以走查轮要多做两件事**：
1. **每定一个根因，强制列出全部同族入口/出口**（照 ROADMAP §三 的两个必答问题）；
2. 优先**结构性收口**而不是逐点打补丁——R63 把落盘收进 `releaseKernel` 本身，
   于是两个 P0 **零改动**被兜住（判据：改一处，剩下几处是否自动成立？）

**同源的第二条**：不变量要**收进唯一写入口**。AB 循环的 `a < b` 此前只在
`toggleLoop()` 校验一次，"开启后改 A/B 点"就能造出 `a > b` 导致播放被每 500ms
`seekTo` 钉死。修法不是"再补一个校验"，而是放进 setter。

**查证手段**见《05》§5.5（javap 离线查证）——R63 的 4 个 P0 里 1 个、16 个 P1 里 6 个
是靠它定性的；**框架层踩坑集**见《07》专题十七。

## 四、四周学习计划（建议节奏）

- **第 1 周**：01 基础概念 + 02 前半（三大件）。目标：能说清"点开一个 URL 后系统里发生了什么"。
- **第 2 周**：02 后半（事件状态机/生命周期）+ 官方文档 hello-world 与 Codelab 通读。目标：能画出 Player 状态流转图。
- **第 3 周**：03 指南，精读 dkplayer 源码（结构最清晰）。目标：能画出它的三层架构图并讲清 Controller 抽象。
- **第 4 周**：精读 GSYVideoPlayer 的《项目解析说明》，对照 iPlayer 看多内核切换。目标：能回答"如果我要支持两个内核，接口该怎么抽象"——这正好是 V0.3 的设计题。

## 五、迭代记录

| 日期 | 版本 | 变更 |
|---|---|---|
| 2026-09-11 | v0.1 | 建立体系：学习总览 + 01 基础概念 + 02 Media3 API + 03 源码阅读指南 + 99 问题清单 |
| 2026-09-11 | v0.2 | 新增《04-10轮学习迭代计划》（R1~R10 + 进度追踪），学习进入轮次化推进 |
| 2026-09-11 | v0.3 | 新增《05-在线测试与实验方案》；README 增补"边学习·边规划·边迭代"循环工作模式 |
| 2026-09-11 | v0.4 | R1 验收通过：01 补读后小结 7 条+自测题参考答案；05 完成实验 E1（HLS 主播放列表实测） |
| 2026-09-11 | v0.5 | R2 验收通过：02 补读后小结 8 条（官方 hello-world/playback-app）；05 完成 E2（官方文档镜像域可达性），沉淀"官方文档走 google.cn 镜像"经验 |
| 2026-09-11 | v0.6 | R3 验收通过：02 补官方《监听播放器事件》沉淀（状态流转图、isPlaying 三条件、onEvents 选型、PlayerMessage、EventLogger）+ 自测题参考答案；R1+R2 首批已提交推送（9ad50a5） |
| 2026-09-11 | v0.7 | R4 验收通过：01 补协议→MediaSource 实现映射、SimpleCache/CacheDataSource 边播边缓存机制、HTTP 栈可替换；99 清单消项 1 条（代理缓存 vs SimpleCache）。R3+R4 攒批待提交 |
| 2026-09-11 | v0.8 | R5 验收通过：03 补 dkplayer 内核抽象实测（AbstractPlayer 接口清单、Android/Exo 两内核翻译差异、最小公倍数设计）；仓库补齐根 README.md 与 .gitignore；R5 攒批待提交 |
| 2026-09-11 | v0.9 | R6 验收通过：03 补 dkplayer 状态机与手势实测（10 态×3 形态两轴、手势门卫/半屏分屏/UP 才 seek/组件化分发）+ V0.2 控制器设计要点 |
| 2026-09-11 | v1.0 | R7 验收通过：03 补 GSY 精读（六层结构、Manager 单活跃内核与桥模式、ListVideoUtil 列表播放 View 移栽/几何保存/动画全屏原理）。R7 攒批待提交 |
| 2026-09-11 | v1.1 | R8 验收通过：新增《06-内核抽象层设计草案》（iPlayer IMediaPlayer 对照、KernelPlayer 核心接口+可选扩展、"最小稳定核心"结论）；04 计划产出编号修正（草案 05→06、专题笔记 06→07） |
 | 2026-09-11 | v1.2 | R9 验收通过：新增《07-功能专题笔记》（MediaSessionService 后台播放/断点续播/PiP，含官方 API 与坑清单）；字幕官方页 404 记入 99 清单 |
 | 2026-09-11 | v1.3 | R10 验收通过 + 学习阶段完结：03 补 ijkplayer Java 层架构与 module.sh 裁剪体系、路线复盘；07 回填字幕专题（SubtitleConfiguration，99 清单消项）；03 修正 dkplayer 仓库地址。R1~R10 全部验收，随时可启动 V0.1 编码 |
| 2026-09-11 | v1.4 | V0.5 四轮迭代（比例/倍速/ijk 第二内核/本地分组排序）：06 草案抽象经 IjkPlayerKernel 实测成立（playWhenReady 模拟、能力探测隐藏弱支持项）；沉淀 ijk 已知限制：holderCallback 只加不移除、loop 需 prepare 前设置、currentSpeed 为记忆值 |
| 2026-09-11 | v1.5 | V0.1/V0.2 验收收尾 + V0.5 续（URL 输入/重力感应方向锁/播放历史/缓存管理）：断点 store 扩 meta 三字段（mediaId\|title\|ts，哈希键不可逆故 meta 存原始 mediaId）；SimpleCache.cacheSize 增量记账 O(1)；方向锁 LOCKED 语义=冻结锁定瞬间方向，FULL_SENSOR 才重力感应 |
| 2026-09-12 | v1.6 | V0.5 收官批次（新接手环境 + 全项清零）：修复 master 不可编译的基线问题（版本目录 `_`+纯数字段 alias 规则、jcenter 构件迁往阿里云镜像、Tracks.Group 为包装类非子类、Media3 1.4.1 API 迁移三连：withSpeed/getCacheSpace/removeResource）；V0.2 触控锁屏收尾；新增 GL 滤镜管线（render/EffectRenderView，SurfaceTexture→OES→着色器，双内核 attachSurface 通吃）、小窗悬浮（渲染转移方案）、TV 焦点适配；坑沉淀 docs/notes/v0.5-pitfalls.md；tags v0.1~v0.5 补齐 |
| 2026-09-12 | v1.7 | 启动 V0.6 轮次（R11~R16 规划落盘 04 文档：列表连播/渲染进阶/离线下载/缩略图预览/Cast/直播）；R11 验收：07 专题五（两流派对比 + timeline API 实测 + PlaylistSelectable 设计决策），实现文件夹整组连播/队列对话框/上下集/自动连播 + 旧项断点缓冲落盘 |
| 2026-09-12 | v1.8 | R12 验收：07 专题六（片元滤镜链公式/手势门卫/NDC 坑），实现对比度/饱和度/色温三 uniform + 双指缩放平移复位；R11+R12 攒批提交 |
| 2026-09-12 | v1.9 | R13 验收：07 专题七（下载三层模型/1.4.1 Service 无回调走 Manager.Listener/缓存分离/dataSync 权限）；实现离线下载（下载/暂停/恢复/删除 + 前台通知）+ OfflineFirstDataSource 离线优先路由（已完成下载断网可播） |
| 2026-09-12 | v1.10 | R14 验收：07 专题八（1.4.1 无官方缩略图 API 查证 + MMR 即时抽帧降级 + 代数防过期）；实现拖动预览浮窗（本地 content:// 启用、网络流降级时间提示） |
| 2026-09-12 | v1.11 | R15 验收：07 专题九（CastPlayer 第三内核模型 + 会话监听官方模式 + mediarouter 包名坑）；实现投屏对话框/会话切换/断点续投/切回本地自动续播 |
| 2026-09-12 | v1.12 | R16 验收 + **V0.6 六轮完结**：07 专题十（直播语义/自愈/状态门卫判定）；实现直播徽标 + seek 禁用；V0.6 复盘落 04（架构扩展性三验证 + 循环模式跑通） |
| 2026-09-12 | v1.13 | **V0.7 启动** + R17 验收：03 R6 增补（onLongPress 事件流/三层让位/直播退化）；实现长按临时 2x（抬起恢复、滑动让位）+ 双击区域化（左-10s/中暂停/右+10s） |
| 2026-09-12 | v1.14 | R18 验收：07 专题十一（轮询判定取舍/PixelCopy 在 android.view 包实证/模式守卫）；实现工具面板（AB 循环/±1 帧/截图存相册） |
| 2026-09-12 | v1.15 | R19 验收 + **V0.7 三轮完结**：07 专题十二（audioSessionId 桥梁/EQ 边界/音画偏移查证）；实现 AudioFx 单例 + EQ 面板（Media3 内核探测） |
| 2026-09-12 | v1.16 | **V0.8 三轮完结**：R20 收藏（07 专题十三，JSON 选型）/ R21 字幕样式（07 专题十四，CaptionStyleCompat 顺序坑 + 延迟负向查证）/ R22 搜索（notes 分页取舍）；攒批提交 |
| 2026-09-12 | v1.17 | **V0.9 三轮完结**：R23 预加载（07 专题十五，官方 API 查证落地）/ R24 崩溃落盘+日志链 / R25 单测 4 用例全绿（07 专题十六）——**单测首杀 V0.3 起自愈分支永不可达真 bug**；CI 加 test 任务 |
| 2026-09-12 | v1.18 | **V1.0 发布就绪**：R26 深色主题（DayNight）+ 无障碍走查 / R27 sw600dp 两栏布局 / R28 签名发布工程（keystore 不入库，docs/notes/release.md）；打 **tag v1.0**，R1~R28 全部验收 |
| 2026-09-12 | v1.19 | **接手轮 + R29**：新增《08-接手盘点与多轮迭代规划》（资产盘点/代码评估/Media3 1.11 与 targetSdk 36 生态查证/V1.1~V2.0 八轮规划）；构建链修复（wrapper 三件套入库 + 腾讯镜像 + 基线构建绿，此前仓库无 gradlew）|
| 2026-09-12 | v1.20 | **R30 平台合规**：compileSdk/targetSdk 34→36 + AGP 8.5.2→8.9.1 + Gradle 8.7→8.11.1；edge-to-edge insets 避让（API 36 禁用 opt-out）；DownloadService.onTimeout（Android 15 dataSync 6h 上限） |
| 2026-09-12 | v1.21 | **V1.2 依赖现代化（R31+R32）**：Media3 1.4.1→1.11.0（跨 7 minor，零代码适配；连带坑=Kotlin 插件须对齐 2.2.10）；三项官方红利变现——官方抽帧闭环网络流缩略图 / DefaultPreloadManager 替换 PreloadConfiguration / Player.mute() 静音。沉淀 docs/notes/media3-1.11-upgrade.md（含 javap 离线查证路径） |
| 2026-09-12 | v1.22 | **V1.3 架构健康（R33~R35）**：测试网 4→20（可测性重构：抽出 StreamTypes/HistoryMetaCodec/PreloadPolicy，抓 guessMime 不剥 fragment 真 bug）；MainActivity 拆解一/二（data/LibraryRepository + session/PlaybackSession）；**DI 决策=继续手动注入，不引 Hilt**。沉淀 docs/notes/v1.3-architecture-notes.md |
| 2026-09-12 | v1.23 | R37 R8 混淆开启（ijk JNI keep 规则 + mapping 归档）+ **R38 拆解三**：ui/ 三控制器（FloatWindow/CastSession/Pip）+ `PlayerViewAttachable` 统一双内核渲染签名（1513→1345 行）。沉淀 docs/notes/r38-activity-split-3.md |
| 2026-09-12 | v1.24 | **V1.6 工程质量冲刺（R39~R44）+ tag v1.2**：Robolectric 4.16 引入（用例 20→32）/ ijk 直播重连 ReconnectPolicy / Lint 基线门禁 / Gitee Go CI（.workflow/）/ Compose 调研决策=暂缓（r43 笔记）/ versionName 1.2.0 |
| 2026-09-13 | v1.25 | **R45 全仓代码走查**：修 4 类"功能在、路径不通"（清晰度锁死第 0 档 / 通知权限从未申请 / MediaController 连接竞态泄漏 / 缓冲条整型溢出等边界）+ 拆解四/五（ui/PlayerDialogs、ui/LibraryAdapters，1357→932 行）；测试 37→50。沉淀 docs/notes/r45-code-review.md |
| 2026-09-13 | v1.26 | **R46 文档轮**：新增《09-架构总览与模块地图》（分层模块地图/内核能力边界/测试地图 8 文件 57 用例/拆解轨迹/文档地图）；新增 docs/notes/README.md 索引；补本文件索引与迭代记录、04 进度表 R31~R45、07 迭代记录；清理 ROADMAP 重复章节 |
| 2026-09-13 | v1.27 | **V1.8 遗留收口（R47+R48）**：R47 ijk 直播判定显式化（liveConfirmed，r45 §2 销项）；R48 CI 补 assembleRelease 门禁（r45 §4 销项）。沉淀 docs/notes/v1.8-live-gate.md |
| 2026-09-14 | v1.28 | **R49 V1.8 增量走查**：发现并修复 R47 误删 `releasePlayer()`/`currentSource` 引入的 P0 泄漏与 P1 单项直播重连失效，另修 3 项（负 attempt 位移溢出/测试重复/CI gradle 版本漂移）；编译 + 57 用例全绿；沉淀 docs/notes/r49-code-review.md（含本机 `--daemon` 构建结论，09 §四命令模板已更新） |
| 2026-09-14 | v1.29 | **R50 遗留清单收口（三项）**：崩溃日志脱敏（`util/CrashRedactor`）/ 音轨粒度细化（展示名带声道与码率）/ 直播判定时序边界（`ReconnectPolicy.isLiveStream` + onError 重算）；测试 57 → **68 用例全绿**；沉淀 docs/notes/r50-legacy-closure.md（含 `setAverageBitrate` javap 结论）；真机冒烟仍开放 |
| 2026-09-16~20 | v1.30 | **R51~R57 走查销项序列**：R51 增量走查 11 发现（lint 门禁红根因=验证漏跑 / 包体 18.0→4.2MB −76% / 下载重试查证等）+ R52 全仓走查修 5 P0 + 2 P1 + R53~R57 分组销项（数据日志 / 双内核一致性 / 离线下载 / 生命周期 / P2 清扫）；测试 68 → **83**；沉淀 notes/r51~r57 七篇 |
| 2026-09-23 | v1.31 | **R58~R61 收口与转向**：R58 独立二审（前缀打捞废弃 → 分片级精确路由）/ R59 PlayerTransferState 官方投屏转移（第 6 可选接口）/ R60 崩溃日志查看器（本地闭环）/ R61 候选池四项快查（**规划转质量阶段**）；沉淀 notes/r58~r61 四篇 |
| 2026-09-24 | v1.32 | **接手线文档同步**：04 进度表补 R51~R61（修复 R59~R61 误追加错位 + 删 R47/R48 重复行）、09 全面同步至 R61 实测口径（6068 行/40 文件、10/83、baseline 94）、CHANGELOG 补 R52/R58~R61 五段、ROADMAP 补 R60/R61、主 README 阶段表述更新、本文件 09 索引行更新 |
| 2026-09-25 | v1.33 | **R62 全仓重审与逐项销项**：五批走查 40 主源文件 + App 级配置 + 测试网，1 P0 + 13 P1 + 18 P2 全部落码（P0=平板断点布局目录名非法致 R27 两栏 UI 从未编译；含回挂黑屏、R59 转移绕过 prepare 令 R54 轮询作废、µs→ms 承重回归）；测试 83 → **107 用例**；沉淀 notes/r62-full-review.md |
| 2026-09-29 | v1.34 | **接手线重启 + R62 记账补录 + 09 口径纠偏**：五道门禁本机复跑全绿（含门禁五 `-Pkernel=ijk`）、测试实测 11 文件 107 用例 0 失败；CHANGELOG/ROADMAP/04/本文件补 R62 登记（v1.32 那轮五处均漏登）。**顺带查出 v1.32 记的 09 代码行数口径与其自身 commit 的实际代码对不上（高 15%~23%，疑为估算）**，本次全部按 `Get-Content \| Measure-Object -Line` 重新实测替换（5173 行/41 文件、MainActivity 799、lint baseline 87、11/107） |
| 2026-09-29 | v1.35 | **R63 四批走查 + 七批销项**：发现 4 P0 + 16 P1 + 38 P2，**4 P0 + 16 P1 全销 / P2 销 37**（余 C-9 以决策记录结清：维持 32 位 hashCode，把理由写进 KDoc，因为换 key 等于存量断点全丢），测试 107 → **134**、lint 归零（新增 `SessionPersistence` 13 例 + `AbLoop` 10 例两个纯函数对象）。**核心产出是失效模式分析而非单条 bug**：R62 的 32 条修复单条大多对（复核 30 条 = 修对 14 / 不彻底 14 / 引入问题 2），却反复「**同族路径漏网**」——根因只修在最先被发现的那条路径上；据此给工程约定新增两个必答问题：**①同族入口/出口还有哪些，逐个列出来 ②这个修复在主场景下真的生效了吗**。另拦下一次**门禁假绿**（`-Pkernel=ijk` 是全局属性，一次调用里写两个 `assembleRelease` 会把两变体都构建成 ijk 而日志照样绿）。**不再有未修代码缺陷**，余 13 项待验证（多数需真机 / Gitee 页面）；沉淀 notes/r63-code-review.md |
| 2026-10-05 | v1.36 | **R64 模拟器回归（首次上机）**：63 轮从未上过机，一轮抓出 2 P0（构造期读 prefs 启动即崩 / DefaultPreloadManager 无 Cache 队列播放全灭）+ 1 P1（竖屏本地列表被挤成 0 高）；V-03 ijk 起播与 release 混淆冒烟实测通过；新增 MainActivityLaunchTest 裸构造回归网；测试 138→139；沉淀 notes/r64-emulator-regression.md |
| 2026-10-13 | v1.37 | **R65 全仓走查（五批）+ 16 项修复**：1 P2 + 15 P3 全销、无 P0/P1；P2 为「ENDED 停轮询只停不恢复」→ 抽 `PollingPolicy` 结构性收口 + 模拟器端到端实证；销 R64 挂账（平板右栏溢出）与 R63 F-17；测试 139→145、lint 基线 87→74；沉淀 notes/r65-code-review.md |
| 2026-10-13 | v1.38 | **R66 增量定点复核 + 3 项修复**：不走全量，只复核 R64/R65 增量代码 + 猎杀同族路径漏网；1 P3 + 2 P4 全低危（prepare 契约文本矛盾 / Media3 release 缺幂等门卫 / 下载查询裸线程）；结论当前不需要再做一轮全量走查；测试 145、lint 基线 74；沉淀 notes/r66-code-review.md |
| 2026-11-08 | v1.39 | **R67 接手后独立全仓复核 + 8 项修复**：不预设 R66 结论、按层逐文件重读，把注释与实现一致性当一等判据；4 P2 + 4 P3、无 P0/P1（核心 Cast 状态派发重复+倒退 → 抽 `StateDispatchPolicy` 收口，同族路径漏网第六例）；测试 145→152；lint 0/0、基线 75；五道门禁全绿 + 模拟器实证；沉淀 notes/r67-code-review.md |
| 2026-12-16 | v1.40 | **R68 文档提升轮**：09 数据口径按实测校正（7770 行/46 文件、MainActivity 1168、17 文件 152 用例、baseline 75、notes 28→29 篇）；台账补 R67 行与 R1~R67 范围；本文件 09 索引行同步 + 迭代记录补 R64~R67；notes 索引把错位到「维护约定」之后的 r58~r63 六行移回「按用途选篇」表；04 进度表与 09 迭代记录顺序纠正；新增 notes/r68-docs-round.md（审计方法 + 文档自检清单） |
| 2026-12-16 | v1.41 | **R69 模拟器冒烟脚本化（架构提升第 1 步）**：新增 `tools/emulator-smoke.ps1`（514 行）+ `tools/smoke-sample.mp4`（20s 彩条 129KB）——一条命令完成冷启/复用 AVD→装包→清场授权→冷启动→布局断言（含 R64-F-3 localList 高度）→本地库刷新→点播→PLAYING+进度推进→HOME 后台→媒体键暂停恢复→无崩溃→证据归档；内建 R64/R65 环境教训（-gpu host -no-window / force-stop / 按包过滤会话 / pm clear 后重新授权 / 每 3s 才刷新的 PlaybackState 轮询）；4 次实测 10/10 PASS（冷启 57~59s、复用 34~35s）+ 负向退出码自检；app 源码零改动；沉淀 notes/r69-emulator-smoke.md |
| 2026-12-16 | v1.42 | **R70 MainActivity 拆解（架构提升第 2 步）**：本地媒体库/历史/缓存 → `ui/LocalLibraryController`（214 行），离线下载/下载管理 → `ui/DownloadController`（219 行）；**MainActivity 1168 → 844 行（−324，77→65 函数）**，行为不变；3 处迁出的 `@UnstableApi` 调用就地 `@SuppressLint`，lint baseline 清 6 条失配死条目 74→68（并校正此前"75 条"）；源码 46/7770 → 48/7879；五道门禁全绿 + R69 冒烟 10/10；沉淀 notes/r70-mainactivity-split.md |
| 2026-12-16 | v1.43 | **R71 三内核进度轮询骨架收口（架构提升第 3 步）**：新增 `kernel/KernelPollingDriver.kt`（95 行，`start(immediate)` 保留 Media3 立即首 tick / ijk·Cast 延迟首 tick 双口径；`Scheduler` 抽象可测）；三内核 −35 行（Media3 463 / ijk 669 / Cast 288）；源码 49 文件 7939 行；新增 `KernelPollingDriverTest` 7 例 → 单测 18 文件 159 用例全过；lint 0/0（baseline 68）；五道门禁 + R69 冒烟 10/10（62s）；沉淀 notes/r71-kernel-polling-driver.md |
| 2026-12-17 | v1.44 | **R72 工程自动化轮**：BranchPipeline 补门禁五 `-Pkernel=ijk`；新增 `tools/docs-check.ps1`（19 项自检：链接/notes 索引/09 口径/README 行宽与测试口径/轮次台账/CI 门禁对齐）；修复 README 测试口径 17/152→18/159 与 build.gradle lint 注释 65→68；README 当前阶段 25 行/785 字符 → 3 条（最长行 318 字符）；无 app 源码改动；沉淀 notes/r72-docs-ci-round.md |
| 2026-12-17 | v1.45 | **R73 冒烟脚本扩展**：`tools/emulator-smoke.ps1` 514→631 行、断言 10→12 项（平板两栏 / release 包 / 历史断点落盘 / 断点续播 / 冷启动 TotalTime）；手机 debug、平板 debug、media3 release 三组均 12/12；跨平台化 + 踩坑根因（95% 完成规则清断点、Windows 代码页 UTF-8）；发现历史标题数字 id 缺陷留 R74；沉淀 notes/r73-smoke-extension.md |
| 2026-12-18 | v1.46 | **R74 历史标题修复 + PlayerDialogs 拆解 + 纯逻辑单测**：`MediaTitleResolver` 贯通历史/收藏/队列（`content://` 查 DISPLAY_NAME，存量数字标题显示层修复）；`ui/PlayerDialogs.kt` 648→92 行门面 + 6 实现文件（Effect/Tools/Equalizer/Favorites/PlaybackOption/CrashLog）+ `PlayerDialogLogic`/`EffectScale`；新增 28 条单测（20 文件 187 用例）；源码 58 文件 8217 行；lint 基线 68 不变；冒烟 S9 锁文件名 12/12；沉淀 notes/r74-player-dialogs-and-titles.md |
| 2026-12-21 | v1.47 | **R75 现状页颗粒度对齐（纯文档）**：「先拉取，对齐颗粒度」——现状页统一压成「阶段 / 当前批次 / 下一步」（README 状态行、ROADMAP 当前状态、09 §一 产品状态），逐轮流水移出现状页并逐字归档；订正 5 处过期指针与 notes/r74「219 处」数字（可复现口径 17 行 19 处）；ROADMAP 登记 R76 起候选轮颗粒度与待所有者拍板 4 项；docs-check 19/19；沉淀 notes/r75-status-granularity.md |
| 2026-12-22 | v1.48 | **R76 文案资源化 + 可访问性 / 焦点补齐（候选 A）**：main 非注释行中文硬编码 17 行 19 处→0；`strings.xml` 126→149 条 + 1 array（字幕颜色/大小、下载 8 状态+项格式、声道标签、本地库/历史行格式、上一集/下一集描述）；`TrackSelectionMapper.AudioChannelLabels` 可注入（内核层 `audioLabels(appContext)`），新增 `ui/DownloadStateText` 状态→资源映射；`btnPrev/btnNext` contentDescription、`gestureTip` live region、历史/本地列表可点击行 `isFocusable=true`；测试 21 文件 192 用例（+5）；源码 59 文件 8307 行、MainActivity 850；五道门禁 + debug/release 冒烟 12/12；沉淀 notes/r76-i18n-a11y.md |
| 2026-12-22 | v1.49 | **R77 v1.4.0 发版轮（候选 C，tag `v1.4`）**：先拉取对齐（本地=远端 `335056c`）；`versionCode 3→4` / `versionName 1.4.0`（ijk `1.4.0-ijk`）/ annotated tag `v1.4` / CHANGELOG `## v1.4（R64~R77 累计）`，aapt2 badging 实证；发版复验暴露陈旧 lint 基线 12 条失配（R70/R74 拆解迁移）→ 全量报告重建 `lint-baseline.xml` 68→61（21 errors + 40 warnings 全命中、0 失配），lint **0/0**；debug 21,516,660 B / media3 release 4,469,883 B / ijk release 18,864,274 B；三组冒烟 12/12（手机 debug 96s / 平板 94s 两栏 540≤556 / release 93s，首次手机 debug 遇 Quickstep ANR 重跑）；`docs-check.ps1` 兼容版本段标题并 19/19；沉淀 notes/r77-v1.4-release.md |
