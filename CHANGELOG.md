# Changelog

> 版本节点以 git tag 为准；V0.1~V0.5 迭代内容见 [docs/ROADMAP.md](docs/ROADMAP.md)

## v0.5（当前，全项完成）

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
