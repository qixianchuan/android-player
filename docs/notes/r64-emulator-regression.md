# R64 · 模拟器回归轮（2026-10-05）

> 本轮首次补上 R36 起一直推迟的"真机冒烟"缺口——用 Android 模拟器（API 35 x86_64，
> Pixel 6 手机 AVD + Nexus 7 2013 平板 AVD）跑通安装→启动→播放→后台→断点全链路。
> **一轮抓出 2 个 P0 + 1 个 P1**，全部修复并落回归网；另沉淀 2 个候选缺陷与一整套
> 模拟器环境结论。

## 一、修复（3 处，全部有运行时实证）

### F-1（P0，启动即崩）MainActivity 构造期读 SharedPreferences

- **现象**：安装后启动 100% 崩溃，"AndroidPlayer keeps stopping"。logcat：
  `NullPointerException: getSharedPreferences on a null object reference`，
  栈顶 `MainActivity.<init>(MainActivity.kt:321)`。
- **根因**：`private var orientationLocked = prefs.getBoolean(...)` 是**属性初始化器**，
  在构造期强制触发 `prefs` lazy——而 Activity 实例化时 `attachBaseContext` 未执行，
  base context 必为 null。
- **历史**：该行 2026-09-11（V0.2 收尾，507934fb）入库——**App 自诞生 63 轮从未在任何
  真机/模拟器上成功启动过**。编译、139 条单测、四轮全仓走查都覆盖不到构造期；
  R36 真机冒烟自 R45 起一直挂账，直到本轮才兑现。
- **修法**：属性只留 `= false`，唯一读点收到 `onCreate` 开头（写入口仍只有
  `onToggleOrientationLock`，不变量唯一写入口原则不变）。
- **回归网**：新增 `MainActivityLaunchTest`——JVM 上裸构造 MainActivity（Robolectric 仅供
  main looper），构造器/属性初始化器里任何 base-context 误用都会 NPE 转红。
  **已做变异验证**：把原 bug 注入 → 用例红；还原 → 绿。
  （刻意不做 `Robolectric.buildActivity` 全生命周期：AppCompat 1.7 主题初始化在 Robolectric
  资源管线下因 `abc_vector_test` 抛 NotFoundException——APK 侧 aapt2 dump 证实资源在表里，
  属测试环境资源合并问题，与本缺陷无关；全流程网待该环境问题解决后补。）
- **同族排查**：grep 全仓属性初始化器直触 context 的写法，仅此一处（其余都在函数体内）。

### F-2（P0，队列播放全灭）DefaultPreloadManager 未配 Cache

- **现象**（修复 F-1 后立即暴露）：点本地视频/HLS，App 无任何反应——无异常弹窗、
  无错误回调，`dumpsys audio` 无活跃音轨；偶发能起播时队列连播、断点一切正常。
- **根因链**（logcat + javap 双实证）：
  1. logcat：`MediaSessionStub: Session operation failed ← ExecutionException:
     NullPointerException: DefaultPreloadManager wasn't configured with a Cache`，
     栈底 `PlaybackService.syncPreloadQueue(PlaybackService.kt:125)`。
  2. javap `DefaultPreloadManager`：该 NPE 在**预缓存分支**抛出——`PreloadStatus.stage == -1`
     （预缓存档）时要求 `preCacheHelperFactory` 非空，而该工厂**只在
     `Builder.setCache()` 被调用时创建**。
  3. `PreloadPolicy.targetFor` 的 ±1 邻项档返回 `specifiedRangeCached(5s)` = 预缓存档。
- **触发条件**：队列 ≥2 项且存在 ±1 邻居 → `onTimelineChanged → syncPreloadQueue →
  manager.add/setCurrentPlayingIndex` 抛 NPE → 会话操作整体失败 → 播放停在 IDLE。
  **本地点击 = 整文件夹入队**（onLocalVideoClick），两集即触发；单文件队列无邻居所以不炸。
- **历史**：R32b 接入 DefaultPreloadManager 时漏调 `setCache`。首日"能播"是因为当时
  Movies 目录只有 1 个视频、没有邻居——**"邻项预缓存秒开"特性自出生起就是死的**。
- **修法**：`builder.setCache(PlaybackCache.get(this))`——接应用级 SimpleCache 单例，
  与播放链同源（R32b 注释宣称的"预加载与播放两条路径行为相同"至此才成立；
  单目录单实例约束不破坏，用的就是同一实例）。
- **修复后实证**：trace 全链 `IDLE→PREPARING→BUFFERING→PLAYING`；sintel 播完 52s 后
  **自动连播 testsrc 并从其断点 19s 续播**（队列连播 + 断点续播一次验证）；
  后台媒体通知出现且点按返回 App。
- **同族排查**：grep 全仓 `DefaultPreloadManager`，接线点仅 PlaybackService 一处
  （PreloadPolicy 是纯逻辑，已有测试网）。

### F-3（P1，本地列表整段不可见）竖屏固定区块把 localList 挤成 0 高

- **现象**：本地列表刷新后有条目数据（uiautomator 可见）但**屏幕上永远看不到**。
- **根因**：竖屏主布局是平铺 ConstraintLayout：播放器 56% + sourceBar/urlBar/历史 100dp/
  localHeader/cacheBar 全部固定，`localList`（0dp）夹在 localHeader 与 cacheBar 之间。
  R30 insets 适配后根布局上下共让出约 254dp，固定区块总和超出屏幕 →
  **实测 dump：localHeader 底 2181 与 cacheBar 顶 2148 重叠**，localList 被挤成负空间。
  这正是 R30 挂账的"真机观感待验"欠账兑现（R30 前列表也只剩约 1 行高）。
- **修法**：`playerContainer` 高度占比 0.56 → 0.40，释放约 344dp 还给列表
  （16:9 横屏视频满宽只需约 608dp 高，竖屏视频走全屏/比例切换）。
  修复后实测 localList [0,1837][1080,2148] = 311px 可见且无重叠。
- **同族排查**：sw600dp 平板布局是独立文件、结构不同（右栏滚动区），无此问题（V-04 实测）。

## 二、验证矩阵（模拟器实测）

| 项 | 结果 | 证据 |
|---|---|---|
| 安装/授权/冷启动 | ✅ | debug + release 双包；F-1 修复前 100% 崩溃 → 修复后 0 崩溃 |
| 本地播放（media3） | ✅ | trace 全链状态机 + 时间码推进 + AudioTrack |
| 队列连播 | ✅ | sintel→testsrc 自动续播 |
| 断点持久化 | ✅ | 周期落盘实测 9.7s→19.8s 精准推进（10s 节流）；onStop 落盘见 §四 |
| >95% 清记录 | ✅ | 播完条目自动从历史清除 |
| 后台媒体通知 | ✅ | MediaStyle 卡片：暂停键/进度条/上下曲/输出切换，元数据艺术家字段正确 |
| 点通知回 App | ✅ | R51 F11 项通过 |
| ijk 起播（V-03） | ✅ | x86_64 so 加载 + IJKMEDIA k0.8.8 + SDL AudioTrack 实证 |
| release 混淆冒烟 | ✅ | R8 包安装/启动/播放 UI 正常，0 崩溃 |
| 平板两栏（V-04） | ⚠️ | 布局激活、列表与缓存栏无遮挡（release.md 项过）；**新 P2 见 §三** |
| HLS 轨道对话框 / 明文 HTTP / 小窗循环 / 弱网 | ⬜ | 本轮未走到（模拟器时间预算耗尽在两个 P0 上），留 R65 |

## 三、新发现（候选缺陷，均未定级、带证据，建议 R65 处理）

1. **sw600dp 右栏水平溢出（P2）**：平板两栏的右栏按钮文字竖排截断（MP4→"M P4"）、
   URL 输入框被"播放"按钮挤压、右上"排序"与底部"清空缓存"按钮裁出屏幕。
   bounds 实证：cacheBar [660,1562][1200,1808] 本就超出可视区。截图存 r64-assets。
   属 R27 断点布局激活后的观感欠账（R62 修的是"文件名非法=死文件"，激活后的样式没人看过）。
2. **onStop 落盘读数异常（候选 P1）**：连续三次实测（170/352/141ms）：播放 N 秒后按 HOME，
   onStop 落盘值停在起播瞬间；而**同一内核的周期落盘（10s 节流）读数精准**
   （9.7s/19.8s 两次实测）。trace 另证一次 `am force-stop` 后进程存活 42s（僵尸会话嫌疑）。
   怀疑 force-stop 循环后残留陈旧 session/controller，onStop 瞬间读到旧实例快照；
   需要 persistCurrent 插桩 + dumpsys session 审计定位。真机上是否复现未知（模拟器
   强杀流程本身非典型）。

## 四、模拟器环境结论（避免后人重复踩）

- **SurfaceView 黑帧是模拟器合成缺陷，不是 App 问题**：media3/ijk 两内核 × host-GPU/
  swiftshader 两 GPU 模式 × screencap/screenrecord 两采集，四组合全黑（彩条素材亦黑）；
  同屏 GLSurfaceView（滤镜路径）却正常出图 → 解码/挂接/渲染全链无罪。
  **影响**：模拟器上凡走 PlayerView（SurfaceView）的画面都无法用截图/录屏取证，
  功能判定须改走状态机/时间码/dumpsys。
- **swiftshader 实例的 goldfish c2 解码器会挂起**（HLS/本地全部卡 prepare）；
  host-GPU 实例解码正常。回归请用 `-gpu host`。
- **`adb emu kill` 后 taskkill /F 强杀 qemu 会造成应用数据回滚**（历史/断点消失），
  期间读到的 prefs 不可信；正常 `emu kill` 等待退出即可。
- **本地列表冷启动为空是设计**（手动刷新，标题已注明"点右上按钮刷新"）——
  自动化脚本每次冷启动必须先点刷新再定位行，否则点在空列表上（本轮多次假象来源）。
- **btnPlayPause 的"暂停"是 XML 静态默认文案**——判断播放态不能只看按钮，
  要么触发一次状态迁移要么看时间码/会话。
- 模拟器访问不了 Google 系测试流（DNS 污染），App 内置 SAMPLE_MP4/DASH 按钮在墙内
  环境不可用；HLS（test-streams.mux.dev）可达。本地素材：testsrc 彩条（ffmpeg 生成）+ 
  sintel 预告片（media.w3.org，亮度有暗场，判定渲染勿用首帧）。

## 五、环境资产

- AVD：`ap_phone_api35`（Pixel 6 / API 35）、`ap_tablet_sw600dp`（Nexus 7 2013 / API 35）。
- 测试素材与截图：`~/.zcode/workspace/default/r64-assets/`（不进仓库）：
  testsrc.mp4（彩条 20s）、sintel.mp4、两个 release APK 留档、各阶段截图。
- 自动化脚本模式：uiautomator dump → python 正则取 bounds → input tap；
  判定渲染用 screenrecord + ffmpeg 抽帧（imageio-ffmpeg）而非 screencap。

## 六、账目

- 修复：2 P0 + 1 P1（F-1/F-2/F-3）；新增回归测试 1 条（139 用例）。
- 挂账：平板右栏溢出（P2）、onStop 落盘读数（候选 P1）、HLS 轨道对话框/明文 HTTP/
  小窗循环/弱网四项验证（R65）；Robolectric 全生命周期网（环境问题）。
- 五道门禁全绿：assembleDebug + testDebugUnitTest（139/0）+ lintDebug（0/0）+
  assembleRelease（4.46MB）+ assembleRelease -Pkernel=ijk（18.85MB，单独调用）。
