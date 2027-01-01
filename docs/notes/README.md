# docs/notes 索引（工程决策与坑）

> learning/ 是"学什么、怎么规划"，本目录是"**做过什么决定、踩过什么坑**"——按主题查阅，一篇一个主题。
> 每篇文末/开头标注轮次与日期，可回溯到 ROADMAP 对应轮次与 git commit。

## 按用途选篇

| 你要做什么 | 先看这篇 | 内容 |
|---|---|---|
| 冒烟测试如何保留数据 | [r80-smoke-review.md](r80-smoke-review.md) | R80：安装冲突、二次清场与离线回归 |
| **排查 / 改「断点落盘读数不对」**（onStop 停在起播瞬间、活体读数与缓冲打架） | [r81-persist-stale-live.md](r81-persist-stale-live.md) | R81：R64 挂账 2（P1）收口——落盘判据由「活体优先」改为「可信来源优先」（活体落后缓冲 >1000ms 即判陈旧，改信 500ms 轮询样本）；调用侧 `persistCurrent` 配套保留被采信的缓冲样本，否则 onStop 的两次连续落盘会自我覆盖；+2 纯 JVM 用例（192→194），含变异验证与"向后拖动 >1s 的已知取舍" |
| **改 README 状态行 / ROADMAP 当前状态 / 09 产品状态（现状页）** | [r75-status-granularity.md](r75-status-granularity.md) | R75：现状页颗粒度约定——只保留「阶段 / 当前批次 / 下一步」，逐轮流水进各轮小节与 04 / CHANGELOG；含换下原文归档（附录 A/B）、过期指针与不可复现数字订正、pwsh 7 缺失时 docs-check 的 5.1 代跑法 |
| **改 UI 文案 / 加可访问性属性 / 查字符串资源与焦点约定** | [r76-i18n-a11y.md](r76-i18n-a11y.md) | R76 文案资源化 + 可访问性/焦点补齐（候选 A）：main 中文硬编码 17 行 19 处→0（`strings.xml` 149 条 + 1 array）；声道标签 `AudioChannelLabels` 注入、`DownloadStateText` 状态映射；符号按钮 contentDescription、`gestureTip` live region、列表行可获焦；+5 单测（21 文件 192 用例）；双冒烟 12/12 |
| **发版 / 查版本节点与 lint 基线刷新（v1.4）** | [r77-v1.4-release.md](r77-v1.4-release.md) | R77 v1.4.0 发版（候选 C）：versionCode 3→4 / versionName 1.4.0 / tag `v1.4` / CHANGELOG 顶段（R64~R77 累计）/ aapt2 实证；陈旧 lint 基线 68→61 刷新（7 死条目 + 5 条同 ID 存量重新落锚）；三组冒烟 12/12；mapping 归档 `build/release-v1.4.0/` |
| **跑 ijk / TV 冒烟 / 查 TV 布局与 ijk 日志断言** | [r78-smoke-b1-ijk-tv.md](r78-smoke-b1-ijk-tv.md) | R78 冒烟扩面 B1：内核自动判定 + TV 精简 9 项 + ijk 精简 9 项；`layout-land/activity_main.xml` 修复 TV 1080p（sw540dp）单栏重叠；ijk 断言改 native logcat（FFP_MSG_VIDEO_RENDERING_START / ijkmp_pause / ijkmp_start / FFP_MSG_COMPLETED）；四组 debug 冒烟全绿 |
| **改冒烟 B2 断言 / 查明文 HTTP、HLS 轨道、小窗循环与 uiautomator 坑** | [r79-smoke-b2-http-hls-float.md](r79-smoke-b2-http-hls-float.md) | R79 冒烟扩面 B2：Media3 手机/平板 12→**15 项**；S11 临时 Python HTTP + `10.0.2.2` 明文起播、S12 HLS 轨道对话框（7 项含 5 档清晰度+audio，选 1920x1080 后恢复 PLAYING）、S13 小窗→HOME→点小窗回主界面；`uiautomator` 播放中 idle 失败用 `dumpsys window`/`activity top` 断言规避；手机/平板 15/15、TV 9/9、ijk 9/9 |
| **做文档轮 / 查文档自检与口径来源** | [r68-docs-round.md](r68-docs-round.md) | R68：文档提升轮——口径复测 + 台账/索引修复 + 文档自检清单（链接/数字/顺序一键复核） |
| **改 UI 前做回归 / 跑模拟器冒烟** | [r69-emulator-smoke.md](r69-emulator-smoke.md) | R69：模拟器冒烟脚本化——`tools/emulator-smoke.ps1` 一条命令跑完冷启→布局→本地点播→HOME 后台→媒体键→无崩溃（10 项断言，约 35~60s，证据入 `build/emulator-smoke/`） |
| **接手 MainActivity / 查拆解到哪一步了** | [r70-mainactivity-split.md](r70-mainactivity-split.md) | R70：MainActivity 拆解（架构提升第 2 步）——本地库/历史/缓存 → `ui/LocalLibraryController`(214)，下载 → `ui/DownloadController`(219)；**1168→844 行**，lint 基线 74→68，五道门禁 + R69 冒烟 10/10 |
| **动内核 / 查三家轮询骨架在哪** | [r71-kernel-polling-driver.md](r71-kernel-polling-driver.md) | R71：三内核轮询骨架收口（架构提升第 3 步）——`kernel/KernelPollingDriver`(95) 合并三份 500ms 轮询复制品，Media3 立即首 tick / ijk·Cast 延迟首 tick 双口径；+7 条纯 JUnit 用例；源码 49 文件/7939 行、单测 18 文件/159 用例；冒烟 10/10 |
| **改 CI / 跑文档自检 / 防口径漂移** | [r72-docs-ci-round.md](r72-docs-ci-round.md) | R72：工程自动化轮——BranchPipeline 补 `-Pkernel=ijk` 门禁；`pwsh tools/docs-check.ps1` 19 项自检（链接/索引/09 口径/README/台账/CI）；修复 README 17/152→18/159 与 build.gradle 65→68；README 瘦身；无 app 源码改动 |
| **改冒烟脚本 / 做上机回归 / 平板或 release 验证** | [r73-smoke-extension.md](r73-smoke-extension.md) | R73：冒烟脚本扩展——S0~S11 十二项（S4 平板两栏 / S9 历史断点落盘 / S10 断点续播 / S11 无崩溃 / S3 TotalTime）；手机 debug / 平板 / media3 release 三组 12/12；跨平台化；95% 完成规则与 UTF-8 两个踩坑根因；历史标题数字 id 留 R74 |
| **历史/收藏标题解析 / 改播放对话框 / 抽弹窗纯逻辑** | [r74-player-dialogs-and-titles.md](r74-player-dialogs-and-titles.md) | R74：历史标题修复（`MediaTitleResolver` 显式标题→MediaStore DISPLAY_NAME→URI 末段；存量数字标题显示修复）；`PlayerDialogs` 648→92 行门面 + 6 实现文件 + `PlayerDialogLogic`/`EffectScale`；新增 28 条单测（187 用例）；冒烟 S9 锁文件名；五道门禁 + 双冒烟 12/12 |
| **接手后独立复核 / 查"注释说的和代码做的是不是一回事"** | [r67-code-review.md](r67-code-review.md) | R67：接手后独立一轮全仓 review（不预设 R66 结论，按层逐文件重读）——**8 项（4 P2 + 4 P3，无 P0/P1）**。核心是 Cast 状态派发的**重复 + 倒退**（三家内核只有 media3 判重 → 抽 `StateDispatchPolicy` 纯函数结构性收口）；其余 4 条属**注释与实现矛盾**（CastKernel.prepared 标志位置 / onTaskRemoved 只 stopSelf / PlaybackSession.release 无调用方 / 恒假析取项）。测试 145→152；模拟器实证通过 |
| **判断"要不要再走查一轮" / 查契约与实现谁说了算** | [r66-code-review.md](r66-code-review.md) | R66：R64/R65 增量定点复核（不走全量）——**3 项全低危**，无 P0/P1。抓到**契约文本与实现矛盾**（`prepare()` 契约写「不得自动起播」但 Media3/Cast 都自带 play）+ release 幂等漏补（R63 B-8 声称三家统一实际只补两家）+ 下载查询线程无界。**「同族路径漏网」第四、五例，且首次漏在契约文本而非代码路径**；结论：当前不需要再走一轮全量 |
| **刚做完一轮走查/修复 / 复验时被"假象"误导过** | [r65-code-review.md](r65-code-review.md) | R65：第三次全仓走查（五批）——**1 P2 + 15 P3 全销**，无 P0/P1。P2 是「ENDED 停轮询只停不恢复」的**同族路径漏网第三例**（结构性收口 `PollingPolicy`）+ 模拟器端到端实证；两条验证方法教训（**多 Activity 实例叠加 + dumpsys 取旧会话可伪造"UI 冻结"假象**；Gradle `UP-TO-DATE` 会让产物早于源码）|
| **第一次上机/模拟器 / 查"为什么 App 一启动就崩"** | [r64-emulator-regression.md](r64-emulator-regression.md) | R64：模拟器回归首轮——**63 轮从未上过机**，一轮抓出 2 P0（构造期读 prefs 启动即崩 / DefaultPreloadManager 无 Cache 队列播放全灭）+ 1 P1（竖屏本地列表被挤成 0 高）；附模拟器环境结论（SurfaceView 黑帧合成缺陷、swiftshader 解码挂起、强杀数据回滚） |
| **接手遗留项 / 看哪些坑已收口** | [r50-legacy-closure.md](r50-legacy-closure.md) | R50：崩溃脱敏 / 音轨粒度细化 / 直播判定时序边界三项收口；`setAverageBitrate` javap 结论 |
| **审查新提交 / 接手别人的改动** | [r57-p2-sweep.md](r57-p2-sweep.md) | R57：P2 清扫五项——字幕 MIME 乱码/带参漏兜底、EQ 优先级、AB 跨项残留、jcenter 镜像 content 限定（includeGroup 精确匹配坑）|
| | [r56-lifecycle-resume.md](r56-lifecycle-resume.md) | R56：后台返回重连——onStop 释放后 onStart 黑屏（resumeIfNeeded 幂等重建，断点续播） |
| | [r55-offline-fixes.md](r55-offline-fixes.md) | R55：离线下载——LRU 静默删用户下载（NoOp+filesDir+字节复核）/ 自适应流分片 uri 路由恒 miss（同目录前缀打捞） |
| | [r54-kernel-consistency.md](r54-kernel-consistency.md) | R54：双内核一致性——Cast 缺 PAUSED+无进度轮询（映射收口 stateOf 单源）/ playlistSize 契约 / ijk 换源 speed 不重投、prepare 吞 pause |
| | [r53-data-log-fixes.md](r53-data-log-fixes.md) | R53：销 R52"数据/日志"4 项 P1——播放日志空 timeline 崩溃 / 脏 JSON 清空收藏（两层容错+备份）/ 脱敏跨行吞栈 / URL 凭据泄漏；测试网 72→81 |
| | [r52-code-review.md](r52-code-review.md) | R52：全仓走查（整体代码+文档）——修掉 5 个 P0（ijk native UAF / media3 列表守卫 / 抽帧线程崩溃 / GL 着色器崩溃 / 本地 `content://` 不可播）+ 2 个 P1（`multiTouch` 手势永久失效 / 跨项 seek 误删断点历史）；余下 P1/P2 留档 |
| | [r51-code-review.md](r51-code-review.md) | R51：审 R46~R50 增量——**lint 门禁在 HEAD 上是红的**（P0，根因是验证漏跑 lint）+ 下载失败无法重试（P2，且直觉修法是假按钮）/ 重连计数不复位 / 基线失配 / 脱敏漏 Unix 家目录 / GL 视图 Surface 交接竞态 / 文档数字漂移 |
| | [r49-code-review.md](r49-code-review.md) | R49：审 V1.8 增量（发现的 P0 泄漏与 P1 重连失效 + 修法）+ **本机构建 `--daemon` 结论** |
| 升级 Media3 / 排查 "incompatible version of Kotlin" | [media3-1.11-upgrade.md](media3-1.11-upgrade.md) | R31/R32：跨 7 minor 升级（零代码适配）+ 三项官方红利变现（官方抽帧/DefaultPreloadManager/mute）+ **javap 离线查证路径** |
| 改架构 / 拆 MainActivity / 纠结要不要引 DI | [v1.3-architecture-notes.md](v1.3-architecture-notes.md) | R33~R35：可测性重构（抽纯函数）→ 拆媒体库层/会话层；DI 决策=手动注入 |
| 理解 ui/ 控制器为何这样切分 | [r38-activity-split-3.md](r38-activity-split-3.md) | R38：小窗/Cast/PiP 三控制器 + `PlayerViewAttachable` 统一双内核签名（含"Host 接口只给谁用"的取舍） |
| 考虑 Compose 迁移 | [r43-compose-decision.md](r43-compose-decision.md) | R43：决策=暂缓 + 官方对等性现状 + **三条复评触发条件** |
| 发版前 / 想知道有哪些"藏着的问题" | [r45-code-review.md](r45-code-review.md) | R45：全仓走查 4 类"功能在、路径不通"（轨道/通知权限/连接竞态/边界）+ 确认非问题清单 + 未修复项 |
| 构建/编译报奇怪错误 | [v0.5-pitfalls.md](v0.5-pitfalls.md) | 版本目录 alias 规则、jcenter 已死、Tracks.Group 是包装类、Media3 API 迁移、GL 管线与小窗坑 |
| 查直播重连为什么不再静默重试 / ijk 出错策略 | [v1.8-live-gate.md](v1.8-live-gate.md) | R47/R48：直播判定显式化（liveConfirmed 三分态，遗留 §2 销项）+ CI assembleRelease 门禁（遗留 §4 销项） |
| 本地库数据量涨了 / 想引 Paging3 | [v0.8-search-notes.md](v0.8-search-notes.md) | R22：MediaStore LIKE + 内存过滤的取舍与**推翻条件** |
| 打包发布 / 签名 / 混淆 | [release.md](release.md) | keystore 与凭据管理（不入库）、release 构建、发布检查清单 |
| 本机构建跑不动 / 命令模板 | [media3-1.11-upgrade.md §二](media3-1.11-upgrade.md) + ROADMAP V1.1 | R29/R30 的环境事实：wrapper 缺失修复、Gradle 命令模板（隔离缓存 + 重试参数）、safe-delete 钩子绕法 |
| 离线 HLS 播放卡缓冲/缓存膨胀排查 | [r58-second-review.md](r58-second-review.md) | R58 独立二审：R49~R57 修复核验 + 前缀打捞废弃论证 + 分片级精确路由 |
| 查投屏怎么带整个队列/速度/轨道 | [r59-transfer-state.md](r59-transfer-state.md) | R59：PlayerTransferState 查证与 TransferStateSelectable 落地（setToPlayer 不触发加载的坑） |
| 排障想看应用崩在哪 / 把崩溃发给开发者 | [r60-crash-viewer.md](r60-crash-viewer.md) | R60：崩溃日志查看器（工具面板入口，脱敏落盘→查看→分享→清除闭环） |
| 规划下一期前想知道候选池还剩什么 | [r61-v20-scan.md](r61-v20-scan.md) | R61：Compose/弹幕/DRM/Room 四项快查结论与排期建议 |
| 接手全仓重审 / 查 R62 发现清单与分批修复排期 | [r62-full-review.md](r62-full-review.md) | R62：全仓重审 5 批（1 P0 平板布局死资源 + 黑屏/断点/轮询/门禁等 13 P1 + 18 P2）；历史修复核验无大回归，凭据入库疑云实证排除 |
| 接手新一轮走查 / **想知道"为什么 R62 会漏"** | [r63-code-review.md](r63-code-review.md) | R63：四批走查 + 单位迁移专项（4 P0 + 16 P1 + 38 P2）。**核心产出是"同族路径漏网"失效模式**——R62 单条修复大多对，但根因只修在最先被发现的那条路径上（PlatformScheduler 隐式 Intent 崩溃是 R62 修出来的 P0） |

## 当前架构长什么样

→ [docs/learning/09-架构总览与模块地图.md](../learning/09-架构总览与模块地图.md)（分层模块地图 / 内核能力边界 / 测试地图 / 拆解轨迹）

## 维护约定

- 新笔记命名：`r<轮次>-<主题>.md`（工程决策）/ `v<版本>-<主题>.md`（版本阶段收尾）/ `<主题>-notes.md`（主题性取舍）。
- 每篇必须有：轮次与日期、结论先行、证据等级（A 实测 / B 推导 / C 待验证）。
- 新增笔记后在本索引加一行（"你要做什么 → 先看这篇"）；**新行加在「按用途选篇」表内，不要在文末追加**（R68 发现 r58~r63 六行曾掉在「维护约定」之后）。