# R52 全仓走查报告（整体代码 + 文档）

> 轮次：R52　｜　日期：2026-09-19　｜　范围：全仓（kernel / playback / session / offline / ui / render / preview / audio / data / util / 构建配置 / 清单 / 文档）
> 方式：分 7 批走查 → 每条崩溃级问题**先独立读码核实再改** → 改后 `:app:compileDebugKotlin` 验证通过。
> 证据等级：**A** = 已读源码/编译验证确认；**B** = 依据 media3/AGP 官方行为推导，未真机复现；**C** = 待真机验证。

## 一、结论先行

- 代码整体分层清晰、抽象基本未泄漏（`as?` 能力探测、双内核 + Cast 三内核），但存在**多处"崩溃级"与"高频可感知功能错误"**。
- 本轮修复：**5 个 P0（崩溃/不可播）+ 2 个 P1（高频可感知）+ 1 处注释口径**，均已编译通过。
- 其余 P1/P2 见第五节"待办清单"，本轮按"仅崩溃级 + 指定两个 P1"的范围**未改**，留档待后续。
- 构建配置/清单走查**未发现 P0**；确认 `local.properties` 与 `keystore/` 未被 git 跟踪（无版本泄露）。

---

## 二、已修复（P0，崩溃 / 功能不可用）

| # | 文件 | 根因 | 证据 |
|---|---|---|---|
| P0-1 | `kernel/IjkPlayerKernel.kt` | `play/pause/seekTo/setSpeed/attachSurface` 先捕获 `val p = player` 再 `mainHandler.post{}`；`doPrepare` 换源/重连会 `releasePlayer()` 释放旧实例，队列里排到的 lambda 对已 release 的 native 句柄调 `p.seekTo/setSpeed/setSurface` → SIGSEGV（Kotlin `catch(IllegalStateException)` 拦不住）。`play/pause` 有 `state` 门卫侥幸挡住，其余三个没有 | A |
| P0-2 | `kernel/Media3ControllerKernel.kt` | `doSetPlaylist` 直接 `c.setMediaItems(items, startIndex, ...)`，空列表或 `startIndex` 越界触发 Media3 `assertIndexInRange` 抛异常崩主线程；ijk 侧 R45 已加守卫，Media3 未同步 | A |
| P0-3 | `preview/SeekFrameFetcher.kt` | 本地抽帧 `MediaMetadataRetriever().apply{ setDataSource(...) }` 在单线程 `executor.execute{}` 内**裸调用**（网络分支 `FrameExtractor` 才有 try/catch）。`setDataSource` 抛 IOException/IAE 等冲出 Runnable → 线程未捕获异常杀进程；**拖动进度条即触发** | A |
| P0-4 | `render/EffectRenderView.kt` | `onSurfaceCreated`（GL 线程）里 `buildProgram/compileShader` 失败 `throw IllegalStateException`，`GLThread` 不捕获 Renderer 回调异常 → 杀进程；诱因是片元着色器用 `sampler2D` 采样 `GL_TEXTURE_EXTERNAL_OES`（规范要求 `samplerExternalOES`），严格驱动编译/链接失败 | A（编译侧）/ C（真机黑屏） |
| P0-5 | `playback/OfflineFirstDataSource.kt` | 经 `DefaultMediaSourceFactory.setDataSourceFactory()` **整体替换**基础工厂，对**所有 scheme** 一律走 offline/online 两条链，而其上游都是 `DefaultHttpDataSource`；`content://`/`file://` 落到 `new URL(...)` → `MalformedURLException` → **本地视频与外挂字幕不可播**（README「本地全能播放」名不副实） | A（代码）/ B（media3 DefaultHttpDataSource 行为） |

**修法要点**
- P0-1：`post{}` 内重新读 `player` 并 `if (player !== p) return@post` 身份校验；起播交 `pendingPlayWhenReady`、新项 Surface 交 `doPrepare` 末尾统一挂。
- P0-2：`if (items.isEmpty()) return` + `startIndex.coerceIn(0, items.size-1)`。
- P0-3：后台任务体整体 `runCatching{}.getOrNull()` 收口降级为"无预览帧"；`setDataSource` 失败时清空 `retriever` 字段，避免半初始化坏实例被复用。
- P0-4：`sampler2D`→`samplerExternalOES`；`buildProgram/compileShader` 失败返回 0 并 `Log.e`，`onSurfaceCreated` 见 0 提前 return、`onDrawFrame` 见 0 直接 return（降级不崩）。
- P0-5：`open()` 先判 scheme，仅 `http/https` 走离线/缓存路由，其余 `DefaultDataSource.Factory(appContext).createDataSource()`（系统按 scheme 分发 content/file/asset/resource）。

## 三、已修复（P1，高频可感知）

| # | 文件 | 根因 | 证据 |
|---|---|---|---|
| P1-A | `PlayerControllerView.kt` | `multiTouch` 在 `ACTION_POINTER_DOWN` 置 `true`，但 `ACTION_UP/CANCEL` 只复位了 `pendingGestureSeek/longPressBoost/firstTouch`，**从不复位 `multiTouch`**；`if (!multiTouch) gestureDetector.onTouchEvent()` 从此恒假 → 双指缩放一次后，单击显隐/双击播放快进/长按 2x/滑动亮度音量 seek 全部永久失效（View 不重建不恢复，而 `configChanges` 挡住旋转使 View 长期不重建） | A |
| P1-B | `kernel/Media3ControllerKernel.kt` + `session/PlaybackSession.kt` | `next/previous/selectIndex` 走 `controller.seekTo(新项,0)`；Media3 先派发 `onPositionDiscontinuity(SEEK)`（position=0）**早于** `onMediaItemTransition`，此时 `currentMediaId` 仍是旧项 → `onProgressChanged(0)` 把 `progressBuffer[旧id]` 覆盖为 0 → 紧接 `onMediaItemChanged` 用 0 去 `positionStore.save`，命中 `positionMs<=0` 分支 `remove(key).remove(meta)` → **旧项断点 + 历史一起被删** | A（代码链）/ B（media3 派发顺序） |

**修法要点**
- P1-A：`ACTION_POINTER_UP` 时 `if (event.pointerCount <= 2) multiTouch = false`（抬起后只剩一根即退出多指态）；`ACTION_UP/CANCEL` 兜底再置 `false`。
- P1-B：内核层只转发"同项 seek"的进度（`oldPosition.mediaItemIndex == newPosition.mediaItemIndex`）；会话层 `onMediaItemChanged` 落盘旧项时 `if (pos > 0)` 才 `save`（0 绝不清既有断点，完成态清理由 `onStateChanged(ENDED)` 负责）。

## 四、已修复（口径）

- `app/proguard-rules.pro` 顶部注释：内核选择由"编译期常量 `KernelFactory.USE_MEDIA3`"改为"`BuildConfig.USE_MEDIA3_KERNEL`（`-Pkernel=` 注入、R8 常量折叠）"，与 R51 源码事实对齐。

## 五、待办清单（本轮范围外，未改）

### P1
- **双内核一致性**（B）
  - `CastKernel` 手写状态映射缺 `PAUSED`（`STATE_READY`+`!playWhenReady` 映成 READY 而非 PAUSED），且不轮询派发 `onProgressChanged` → 投屏时进度条/AB 循环/断点全静默。建议复用 `Media3EventBridge.stateOf` 并补 500ms 轮询（轮询可下沉为三内核共用组件）。
  - `Media3ControllerKernel.playlistSize` 是手工字段，单项 `prepare()` 不更新 → `itemCount`/`currentIndex` 违反契约（单项应 1/-1）；`next/previous` 依赖它。建议直接读 `controller.mediaItemCount`。
  - ijk 换源后 `lastSpeed` 未重投新实例，`currentSpeed()` 与实际不一致；`prepare()` 无条件置 `pendingPlayWhenReady=true` 会吞掉 PREPARING 期的 `pause()`。
  - ijk 与 Media3 线程模型不一致：ijk 部分方法 `post`、`next/previous/selectIndex/setLooping` 同步；Media3 全线假定主线程。建议在 `KernelPlayer` KDoc 立 `@MainThread` 契约并二选一贯彻。
- **离线下载**（B）：`downloadCache` 用 `LeastRecentlyUsedEvictor(2GB)` 会静默删已完成离线文件（与 `DownloadIndex` 的 COMPLETED 不一致，表现为离线起播卡缓冲且不自愈）→ 改 `NoOpCacheEvictor` + `filesDir`/外置目录 + `isCompleted()` 复核字节存在；HLS/DASH 分片 uri 各异，按顶层 uri 建的下载 id 对分片恒 miss → 离线路由对自适应流失效。
- **数据/日志**（A）：`LoggingAnalyticsListener` 的 `eventTime.timeline.getWindow(...)` 在 `runCatching` 之外，空 timeline（`onPlayerError`/prepare 期）会抛 IOOBE 崩进程；`FavoritesStore.all()` 一条脏 JSON → 整表当空并回写清空用户收藏；`CrashRedactor` 的 Windows 正则 `[^\\]+` 不含 `\s`，跨行吞并可把整段栈吃掉；崩溃日志 URL 内嵌凭据未脱敏（与文档宣称不符）。
- **UI 生命周期**（A）：`MainActivity.onStop` 释放 controller、`onStart` 不重连 → Home 返回后画面黑、控制全失效；float/cast 起播入口未屏蔽 → 小窗/投屏黑屏或双声；截图在主线程 JPEG 编码 + Bitmap 不回收；无 `onSaveInstanceState`（深色模式/字号/语言切换丢搜索词/AB 点/字幕样式等 UI 态）；下载"暂停/恢复"是单任务文案、全量语义。
- **数据层性能**（A）：`LibraryRepository.loadLocalVideos` 同步全量扫描，被 `afterTextChanged` 每字符在主线程触发，无防抖 → 千条级卡顿/ANR。
- **构建/清单/CI**（A）：签名口令 + `keystore/` 明文驻留项目目录（未被 git 跟踪，**无泄露**，但 `git add -f`/打包迁移即泄露）→ 建议移出目录 + CI secret；`configChanges` 缺 `uiMode|density|fontScale|locale`；`allowBackup="true"` 无 `dataExtractionRules`（备份外泄内网 NAS 地址）；GitHub Actions 兜底 `gradle wrapper 8.7` 与 AGP 8.9.1 不兼容；`gradle-wrapper` 走腾讯镜像且无 `distributionSha256Sum`；release `mapping.txt` 未归档。

### P2（择要）
- AB 循环状态跨项/跨源残留不重置；`a<b` 仅在 `toggle` 时校验。
- 悬浮窗可拖出屏幕外再也点不回；用 Activity 的 `WindowManager` 挂 overlay 且 `removeWindow` 吞异常。
- PiP 仅隐藏 4 个容器其余控件挤进小窗；API 26~30 无 `enterPictureInPictureMode()` 入口。
- 滤镜面板调参不 `requestRender`（暂停态无反馈）；`EffectRenderView` GL/ST/Surface 资源不显式释放、无 `glGetError`；FIT 缩放未计入平移 clamp 上限。
- `AudioFx` Equalizer 优先级传 0（UI 控制应传 15）、`numberOfBands==0` 仍算支持。
- `StreamTypes` 未知字幕扩展名一律当 SRT；MIME 比较未剥参数。
- `ReconnectPolicy` 位运算钳位与 `MAX_ATTEMPTS` 硬编码耦合；Media3 内核未复用退避重连（与 ijk 容错体验不一致）。
- `Media3ControllerKernel` 未转发 `onTimelineChanged`/`onPlaybackParametersChanged`；`release()` 中 `listener=null` 后才 `setState(IDLE)`（与 ijk 顺序不一致）。
- 资源：TV `android:banner` 复用 108dp 方形图标（应 320×180）；`usesCleartextTraffic` 应用级放行波及第三方 SDK；Android 16 预测性返回未声明。
- `settings.gradle.kts` 阿里云 jcenter 镜像未加 `content{includeGroup}` 限定（供应链劫持面）。

### 文档（措辞不准）
- README L23「下载（暂停/恢复/删除）」与实际全量语义不符（P1-A 关联）。
- README L41 目录树注 ROADMAP 为「V0.1~V1.7 / R1~R45」，与正文 V1.8、R51/R52 现状矛盾。
- README L3「本地全能播放」在 P0-5 修复前不成立，修复后方成立。

## 六、验证

- `:app:compileDebugKotlin` 通过（改动仅 8 个文件：proguard + 5 源文件 P0 + 3 文件 P1，注：`Media3ControllerKernel`/`PlaybackSession`/`PlayerControllerView` 为 P1 批次）。
- `:app:testDebugUnitTest` 结果见本目录提交说明/对话记录。
- 真机回归（C）建议优先验：本地 `content://` 视频与外挂字幕可播（P0-5）、滤镜开关与画面（P0-4/P1 面板重绘）、拖动进度条预览不再崩（P0-3）、双指缩放后单指手势仍可用（P1-A）、上下集切换后前一项断点保留（P1-B）。
