# 02 · Media3 核心 API 精讲

> Media3 是 ExoPlayer 的新家（AndroidX 化 + 更大生态）。老教程里的 `com.google.android.exoplayer2` 已停止维护，
> 新代码一律用 `androidx.media3.*`。本篇是"用官方内核"必须吃透的部分，读完即可支撑 V0.1/V0.2 开发。

## 1. 依赖与版本约定

```kotlin
// build.gradle.kts (app)
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.0") // 播放核心
    implementation("androidx.media3:media3-ui:1.11.0")        // PlayerView 等 UI 组件
    implementation("androidx.media3:media3-exoplayer-hls:1.11.0")   // 播 HLS 才需要
    implementation("androidx.media3:media3-session:1.11.0")   // MediaSession/后台播放（V0.4）
}
```

要点：
- **所有 media3 模块必须同一版本**。
- 对照表（老→新）要心里有数：`SimpleExoPlayer` → `ExoPlayer`；`StyledPlayerView` → `PlayerView`；`exoplayer2` 包 → `media3` 包。

## 2. 三大件：Player / MediaItem / PlayerView

### 2.1 Player（播放器实例）

```kotlin
private var player: ExoPlayer? = null

fun initPlayer(context: Context) {
    player = ExoPlayer.Builder(context)
        .build()
}
```

规则：
- `ExoPlayer` 实例**必须从单个线程（默认主线程）访问**——所有方法、回调都在主线程，不要在子线程调它。
- 用完必须 `player.release()`，否则占用解码器资源，系统可能拒绝后续播放。

常用控制 API（一览）：

| API | 作用 |
|---|---|
| `play()` / `pause()` | 播放/暂停 |
| `seekTo(positionMs)` | 跳转进度 |
| `setPlaybackParameters(PlaybackParameters(speed))` | 倍速 |
| `setRepeatMode(REPEAT_MODE_ONE/ALL/OFF)` | 循环模式 |
| `duration` / `currentPosition` / `bufferedPosition` | 时长/当前进度/缓冲进度（毫秒） |
| `isPlaying` / `playbackState` | 状态查询 |
| `setVolume()` | 音量（0~1，流内音量，区别于系统音量） |

### 2.2 MediaItem（要播的内容）

一切媒体（本地文件、URL、HLS 直播流）都抽象成 `MediaItem`：

```kotlin
// 最简：一个 URL
val item = MediaItem.fromUri("https://example.com/video.mp4")

// 完整形态：带元数据、字幕、MIME 提示
val item = MediaItem.Builder()
    .setUri(uri)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle("直播流")
            .setArtist("可选")
            .build()
    )
    .setMimeType(MimeTypes.APPLICATION_M3U8)  // 网络流类型不明确时显式指定
    .build()

player.setMediaItem(item)
player.prepare()   // 开始加载（解析、缓冲）
player.play()      // 缓冲到可播即开始
```

要点：
- `prepare()` 和 `play()` 是两步：prepare 触发装载，play 到 READY 后真正出声画。
- 本地文件用 `Uri.fromFile()` 或 MediaStore 的 content Uri；assets 用 `"asset:///video.mp4"`。
- **播放列表就是 setMediaItems(list)**，顺序播放、`seekToNext()` 都原生支持，不需要自己写队列。

### 2.3 PlayerView（UI 容器）

```xml
<androidx.media3.ui.PlayerView
    android:id="@+id/player_view"
    android:layout_width="match_parent"
    android:layout_height="200dp"
    app:use_controller="true" />
```

```kotlin
findViewById<PlayerView>(R.id.player_view).player = player
```

要点：
- `PlayerView` 内部封装了视频 Surface（默认 SurfaceView，`app:surface_type="texture_view"` 可切 TextureView——**列表播放场景要切**）、控制栏、字幕视图。
- `use_controller=false` 时它就是个纯渲染容器——这正是 V0.2 自定义控制器的起点：**保留 PlayerView 当渲染层，控制器自己写**。
- 一个 Player 只能绑定一个渲染视图；切换页面注意先解绑。

## 3. 事件监听与状态机（V0.2 的核心知识）

### 3.1 五种 playbackState

```
STATE_IDLE ──prepare()──▶ STATE_BUFFERING ──▶ STATE_READY ──播完/错——▶ STATE_ENDED
   ▲                          （加载中）           （可播放/播放中）        （到末尾）
   └──────────── stop()/错误 ←──────────────────────┘
```

| 状态 | 含义 | UI 典型反应 |
|---|---|---|
| `IDLE` | 未 prepare 或已 stop | 显示封面/占位 |
| `BUFFERING` | 加载中（起播/seek/网络慢） | 转圈 loading |
| `READY` | 可立即播放 | 隐藏 loading，显示进度 |
| `ENDED` | 播放到底 | 显示重播/下一个 |
| `IDLE+error` | 出错（见 3.3） | 错误提示 |

**你的自定义控制器本质上就是"把这 5 个状态 + 播放进度翻译成 UI"**。这是个重要的设计视角。

### 3.2 监听器

```kotlin
player.addListener(object : Player.Listener {
    override fun onPlaybackStateChanged(state: Int) {
        // 状态机变化：控制 loading 显隐等
    }
    override fun onIsPlayingChanged(isPlaying: Boolean) {
        // 注意与 state 区分：READY 且正在播 isPlaying=true；暂停时 state 仍是 READY
    }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // 播放列表切到下一个条目
    }
    override fun onVideoSizeChanged(videoSize: VideoSize) {
        // 拿到视频宽高比 → 调整画面容器比例
    }
})
```

易错点：
- `onPlaybackStateChanged(READY)` ≠ 正在播放。判断"真正在播"用 `isPlaying`。
- 进度条更新**不靠回调**（没有逐帧回调），需要在 UI 里起一个主线程 Handler 每 500ms 轮询 `currentPosition`。这是几乎所有播放器 UI 的通用做法。

### 3.3 错误处理

```kotlin
override fun onPlayerError(error: PlaybackException) {
    // error.errorCode 细分：网络超时/源不存在/解码失败/DRM...
    // 常见策略：网络类错误 → 提示+重试；解码类 → 提示不支持
}
```

自动重试的正规做法不是 catch 后重新 prepare，而是配置 `DefaultLoadControl`/`DefaultMediaSourceFactory` 的 LoadErrorHandlingPolicy（V0.3 再深入）。

## 4. 生命周期：最容易出 bug 的地方

官方推荐模式（Activity 场景）：

```kotlin
override fun onStart() {
    super.onStart()
    if (Util.SDK_INT >= 24) initPlayer()   // API24+ 允许后台创建
}
override fun onResume() {
    super.onResume()
    if (Util.SDK_INT < 24 || player == null) initPlayer()
}
override fun onPause() {
    super.onPause()
    if (Util.SDK_INT < 24) releasePlayer()  // API24- 必须在 onPause 释放
}
override fun onStop() {
    super.onStop()
    if (Util.SDK_INT >= 24) releasePlayer()
}
```

记忆要点：
- **API 24+**：onStart 创建 / onStop 释放（后台可短暂存活）；
- **API 24-**：onResume 创建 / onPause 释放。
- release 时置空引用、`playerView.player = null`，防止泄漏解码器。
- 暂停 ≠ 释放：切后台若还想继续播（音频续播）是 MediaSession 的事（V0.4），普通视频 App 进后台即 pause。
- **surface 生命周期**：切到后台 Surface 会被销毁，恢复时可能黑屏——`PlayerView` 会自动处理 surface 重绑，但自定义渲染层时要自己处理 `onSurfaceDestroyed`。

## 5. 常用配置（V0.1 就该知道的）

```kotlin
val player = ExoPlayer.Builder(context)
    .setSeekBackIncrementMs(10_000)          // 快退步长
    .setSeekForwardIncrementMs(10_000)       // 快进步长
    .setAudioAttributes(AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build(), /* handleAudioFocus= */ true)   // 音频焦点：来电话自动暂停
    .build()
```

- **音频焦点**必须处理（`handleAudioFocus=true` 一行搞定），否则和音乐 App 抢声音体验极差。
- 快进快退步长由播放器统一控制，控制器按钮直接调 `seekBack()`/`seekForward()`。
- 进度记忆：自己存 `currentPosition`（DataStore/数据库），下次 `setMediaItem(item, startPositionMs)` 直接断点续播——V0.4 功能，但 API 现在就记住。

## 6. 读后小结（随学习迭代）

### R2 · 读官方《使用入门 hello-world》+《创建基本的媒体播放器应用》（playback-app）

对正文各节的印证与增量：

1. **官方五步法（印证 §2 全节）**：依赖 → 创建实例 → 附加到视图 → prepare+MediaItem → release。与 §2 的顺序完全一致，可作为 V0.1 的实现清单直接照做。
2. **`Player` 是接口，ExoPlayer 只是默认实现（重要架构视角）**：官方明确说"可以用内置的 ExoPlayer，也可以构建自己的自定义实现"——Media3 顶层就是一个 `Player` 接口。这正是 03 三层架构"内核可替换"思想的官方版本，直接服务 R8 的内核抽象设计。
3. **创建时机（增量，修正 §4 的理解）**：官方说实例可以在 `onCreate()` 创建（Activity/Fragment/Service 皆可），但 **prepare 必须在前台**：API 24+ 在 `onStart()`、API 23- 在 `onResume()`——即"创建"和"准备"可以分开，§4 的成对模式针对的是完整重建场景，二者不矛盾。
4. **`setHandleAudioBecomingNoisy`（增量）**：除音频焦点外，Builder 还可设置"拔出耳机自动暂停"（audio output device disconnected）——V0.2 体验细节，一行配置。
5. **播放列表导航 API 命名更新（印证 §2.2）**：官方推荐 `seekToNextMediaItem()` / `seekToPreviousMediaItem()`（旧名 `next()`/`previous()` 已被取代）；`setShuffleModeEnabled` 随机播放也原生支持。
6. **MediaItem → MediaSource 的转换（增量，协议层扩展点）**：播放器内部把 MediaItem 转成 MediaSource；也可用 `setMediaSource(s)` 直接提供——将来做边播边缓存代理、自定义协议时从这里切入（V0.5）。
7. **UI 自动同步（印证 §2.3）**：界面组件（PlayerView/PlayerControlView）绑定播放器后"会相应地更新"——状态→UI 的翻译由 View 层自动完成，自定义控制器时要接管的就是这套同步逻辑。
8. **工程细节**：依赖 media3 的模块必须开 Java 8（`compileOptions targetCompatibility VERSION_1_8`）；国内网络访问 developer.android.com 可能超时，镜像站 developer.android.google.cn 可用（已记入 05 实验日志 E2）。

## 迭代记录（本篇）

| 日期 | 变更 |
|---|---|
| 2026-09-11 | 初稿：三大件、状态机、监听器、生命周期、常用配置 |
| 2026-09-11 | R2：读官方 hello-world/playback-app，补读后小结 8 条（Player 接口化/prepare 前台时机/MediaSource 扩展点等） |
| 2026-09-11 | R3：读官方《监听播放器事件》，补 R3 小结（isPlaying 三条件/错误回调时序/onEvents 与单回调选型/协程监听/PlayerMessage）+ 自测题参考答案 |

## R3 · 读官方《播放器事件（listening-to-player-events）》沉淀

### 手画状态流转图（R3 验收产出）

```
                playWhenReady=false
        ┌─────────── 暂停(仍 READY) ◄──┐
        │                              │ play()
        ▼                              │
 STATE_IDLE ──prepare()──► STATE_BUFFERING ──首帧就绪──► STATE_READY ──播到底──► STATE_ENDED
   ▲  ▲                        ▲   │buffer耗尽/seek                        │              │
   │  │        错误(onPlayerError 先于状态切换触发)                     play()│◄──seekTo重入──┘
   │  └────────────────────────┴────────────────────────────────────────────┘
   └── stop() / release()（任何状态可达）
```

**"正在播放"的精确判定**：`isPlaying == true` 当且仅当**三条件同时满足**：
1. `playbackState == STATE_READY`；2. `playWhenReady == true`；3. `playbackSuppressionReason == NONE`（无抑制，如音焦丢失）。
不要自己拼条件，直接用 `isPlaying` / `onIsPlayingChanged`。

### 增量要点（正文 §3 的修正与补强）

1. **状态是 4 个不是 5 个（修正 §3.1）**：IDLE/BUFFERING/READY/ENDED；"出错"不是独立状态——`onPlayerError` 回调在状态转入 `STATE_IDLE` **之前**触发，失败态=IDLE+`playerError` 非空。
2. **重试的正规姿势**：失败后（IDLE）想重播，直接再调 `prepare()` 即可——无需重建实例。
3. **错误细分靠 cause 链**：`PlaybackException.cause` 转 `HttpDataSourceException` → `InvalidResponseCodeException` 可拿响应码/头；ExoPlayer 传的是 `ExoPlaybackException`（含 `type`、`rendererIndex`），V0.3 错误分类的依据。
4. **seek 的事件序列（增量）**：`seekTo()` 触发 `onPositionDiscontinuity(reason=DISCONTINUITY_REASON_SEEK)`（带 seek 前后 `PositionInfo`），随后才可能有 `onPlaybackStateChanged`（seek 不一定引起状态变化）——控制器做 seek 动画/进度防抖要按这个顺序。
5. **单回调 vs `onEvents` 选型**：`onEvents` 总在所有单回调**之后**调用；UI 批量刷新（如同时响应 STATE_CHANGED+PLAY_WHEN_READY_CHANGED）和"要组合读多个 getter"必须用 `onEvents`；需要 reason 参数（如 transition reason）用单回调。**V0.2 控制器结论：UI 更新统一走 `onEvents`，避免每事件各改一遍 UI 造成闪烁。**
6. **协程监听（增量，Kotlin 现代写法）**：`media3-common-ktx` 提供 `player.listenTo(EVENT){}` / `player.listen{}` 挂起扩展，免手动 add/removeListener；回调 lambda 恒在 `applicationLooper` 线程，lambda 内可安全访问 player。本仓库是 View 体系不强制，但值得知道。
7. **定时事件 PlayerMessage（增量）**：`player.createMessage{...}.setPosition(0, 120_000).send()` 可在**指定播放位置**触发逻辑（如 120s 处弹投屏按钮），`setDeleteAfterDelivery(false)` 控制是否每次经过都触发——比 UI 轮询判位置优雅。
8. **调试利器 EventLogger**：`player.addAnalyticsListener(EventLogger())` 一行获得完整事件日志（AnalyticsListener 体系），排查状态问题时必开。

### 自测题参考答案（§7，R3 验收用）

1. `prepare()` 触发装载（解析源、进 BUFFERING）；`play()` 设置 `playWhenReady=true`（READY 后真正出声画）。可以只调一个：只 prepare 不 play=加载但不播（常用于预加载封面/首帧）；只 play 不 prepare 无效（未装载）。官方五步是 `prepare()` 与 `play()` 一起调。
2. BUFFERING 是**状态**（不能立即从当前位置播）；暂停不是状态，是 `playWhenReady=false` 且仍 READY。判断"正在播放"用 `isPlaying`（= READY + playWhenReady + 无抑制）。
3. 逐帧进度没有事件回调，监听器只在状态变化时触发；所以 UI 进度条靠主线程 Handler ~500ms 轮询 `currentPosition`（全行业通用做法）。
4. API 24+ 在 onStart/onStop 成对创建/释放（后台可短暂存活，配合多窗口）；API 23- 在 onResume/onPause（App 一进后台立即让出解码器）。根源：API 24 引入多窗口模式，可见≠前台，资源让出策略变化。
5. 列表选 `texture_view`（普通视图，可做 item 缩放/位移转场动画）；全屏选 SurfaceView（独立图层性能最优）。`PlayerView` 默认 surface_view，需显式切换。

## 自测题

1. `prepare()` 和 `play()` 各自做什么？能不能只调一个？
2. BUFFERING 和"暂停"怎么区分？判断"正在播放"该用哪个属性？
3. 自定义控制器的进度条为什么不靠监听器回调更新？
4. API 24 前后生命周期策略有什么不同？为什么?
5. 列表播放时 PlayerView 的 surface_type 应选什么？为什么？

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-11 | 初稿：三大件、状态机、监听器、生命周期、常用配置 |
