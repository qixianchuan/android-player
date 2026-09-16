# R51 代码走查报告（R46~R50 增量审查，2026-09-16）

> 范围：`b0f415c`（R45 走查收尾）之后的 6 个提交 —— R46 文档轮（`6853f81`）、
> R47/R48 代码+CI（`0259e91`）、两次文档同步（`0e1bca1` / `c8b49dd`）、
> R49 自走查修复（`7adc9b9`）、R50 遗留收口（`66f3ac4`）。
> 口径沿用 R45/R49：**不问"代码丑不丑"，只问"宣称的功能是否真的可达、门禁是否真的在跑"**，
> 逐行对比 diff + 回读上下文 + 实跑四道门禁复验。

## 结论速览

R47~R50 的方向全部正确（R45 遗留的建议确实在被逐条销账），R49 的自走查也很有质量
（自己抓到 P0 泄漏 + P1 失效）。但**四道门禁里有一道是红的，而且连续两轮没人跑**——
CI 一推就会在门禁三挂掉。

| # | 严重度 | 问题 | 影响面 | 处置 |
|---|---|---|---|---|
| F1 | **P0** | `lintDebug` 在 HEAD 上失败（2 errors） | CI 门禁三必失败；R48 刚加的门禁形同虚设 | 已修 |
| F2 | P3 | `reconnectAttempt` 注释称"换源清零"但代码从不复位 | 换源后首个网络错误退避档位偏高（4s 而非 1s） | 已修 |
| F3 | P3 | 5 条 lint 基线条目失配（R45 拆解五的遗留） | lint 报 5 个"新增" warning（不拦构建，但污染报告） | 已修（重落基线） |
| F4 | P3 | 文档数字漂移：README 写"8 文件 57 用例"（实际 9/68）、release.md 写"存量 65 处"（实际 63） | 接手者按错数字判断现状 | 已修 |
| F5 | P3 | `CrashRedactor` 只掩 Windows 家目录，Unix 形态（`/home/`、`/Users/`）漏掩 | 与其自称的"宿主/构建机用户名"目标不符；CI 是 ubuntu、开发者可能用 macOS | 已修 + 补 4 用例 |
| F6 | P2 | 下载**失败态无法重试**：管理对话框只给"删除"，播放器"下载"按钮只提示"已在下载列表" | 下载失败后用户只能删掉再加一遍；且**直觉修法（加"继续"走 resumeDownloads）是假按钮** | 已修（改用重新 addDownload）+ 消掉 2 条遗留基线 |
| F7 | P3 | `EffectRenderView` 的 Surface 交接竞态（两个方向都捕获了易失对象） | 关滤镜/EGL 重建窗口内内核被挂回已释放或已停用的 Surface → 黑屏 | 已修 |
| F8 | P2 | release APK 里 **76%（13.6MB）是永远用不到的 ijk native 库** | 包体 18.0MB → **实测降到 4.2MB**（−76%）；R8 已证明 ijk 内核是死代码 | 已修（开关提为 Gradle 属性，代码侧与 native 打包同源；双向构建均实测） |
| F9 | P3 | `PlayerDialogs.Host` 的 `var effectEnabled` 其 setter 从未被调用 | 暴露了一个不存在的写入口（R8 usage.txt 反查 + grep 双重确认） | 已修（收窄为 `val`） |
| F10 | P2 | 清单无 `usesCleartextTraffic`/NSC → **明文 HTTP 流被平台拦掉** | README 宣称"网络 URL 全能播放"，但 NAS/局域网的 `http://` 点播一律失败（表现为笼统的 NETWORK 错误） | 已修（显式放开，附权衡说明与回退方式） |
| F11 | P2 | `MediaSession` 未设 `sessionActivity` → **点媒体通知不回 App** | 通知栏控制里"点通知回前台"这条最基础的路径失效；系统媒体控件/车机的"打开应用"入口同理 | 已修（挂 PendingIntent + SINGLE_TOP） |

## 详细发现

### F1（P0）· lint 门禁在 HEAD 上是红的 —— 而且连续两轮验证都没跑它

**证据**：

1. 在 HEAD（`66f3ac4`）上实跑 `./gradlew :app:lintDebug`：
   ```
   Lint found 2 errors, 5 warnings (63 errors, 49 warnings filtered by baseline)
   BUILD FAILED
   ```
2. 两条 error 都指向同一行、同一个 token：
   ```
   TrackSelectionMapper.kt:131: Error: This declaration is opt-in ... [UnsafeOptInUsageError]
                   if (format.bitrate > 0) add("${format.bitrate / 1000}kbps")
                              ~~~~~~~              ~~~~~~~
   ```
   R50b 为了给音轨展示名附码率，读了 `Format.bitrate`——而它在 media3 1.11 仍是 `@UnstableApi`。
   （同一个 `labelOf` 里的 `Format.channelCount` 没被标记，是稳定 API；只有 `bitrate` 中招。）
3. 项目 `app/build.gradle.kts` 里 `lint { abortOnError = true }` → 该 error 直接中断构建；
   而 R48 刚把 `lintDebug` 加进两条 CI 流水线（门禁三）→ **推上去必红**。

**根因不在这一行代码，而在验证习惯**：

| 轮次 | 笔记里的验证命令 | 是否含 lint |
|---|---|---|
| R49（`r49-code-review.md`） | `gradle assembleDebug`、`gradle testDebugUnitTest` | ❌ |
| R50（`r50-legacy-closure.md`） | `gradle assembleDebug testDebugUnitTest --daemon` | ❌ |

R45 把 lint 做成门禁、R48 把它接进 CI，但本地验证模板一直没同步加上它——
于是"门禁加了但没人跑"，与 R49-D5（CI gradleVersion 不匹配导致门禁起不来）是同一类问题的变体。

**修复**：在**调用点**用 `@SuppressLint("UnsafeOptInUsageError")` 显式豁免，并写明理由
（实测 lint 8.9.1 接受该抑制；`lintDebug` 随即转绿）。**没有**往 `lint-baseline.xml` 加条目：
基线的语义是"存量待清"，而新增用法应当是一次就地可见、可被 review 的决定——
这也正是 R41 定的"新增按 Error 拦截"想要的效果。若将来 media3 把 `bitrate` 转稳，删掉该注解即可。

**顺带修的流程**：`docs/notes/release.md` 增加两条——
① 单点新增用法用 `@SuppressLint` 而非扩基线；② **本地验证命令必须包含 `lintDebug`**（附本次教训）。

### F2（P3）· `reconnectAttempt` 注释与代码不一致：换源从不复位

字段注释写着"prepared 成功归零；**换源/释放清零**"，但全文件只有三处写操作：
初始化 `0`、`onError` 里 `+= 1`、`onPrepared` 里 `= 0`——**换源与释放都不复位**。

**影响**：直播 A 退避到第 2 次（`reconnectAttempt = 2`）后用户切到直播 B，
B 的首个网络错误会按 `nextDelay(2, true)` 拿到 **4s** 而非 1s；极端情况下连切几次源后
新源只剩一两次重试机会。危害小，但属"注释宣称的行为没实现"。

**修复**：在 `doPrepare` 的 `if (!keepLiveFlag)` 分支里补 `reconnectAttempt = 0`
（与 `liveConfirmed`/`preparedOnce` 同处复位），并把字段注释改成与实现一致。
**重连路径（`keepLiveFlag = true`）必须保留计数**，否则退避永不推进、退化成 1s 无限重试。

### F3（P3）· 5 条基线条目失配（R45 拆解五的遗留，我的锅）

R45 拆解五把两个 Adapter 移出 `MainActivity` 后，`NotifyDataSetChanged`×2 与 `SetTextI18n`×3
这 5 条基线条目留在了 MainActivity 名下 → lint 视为"已修复"（信息级），同时在
`LibraryAdapters.kt` 里报出 5 个**新增 warning**。因为 warning 不拦构建（只有 error 才 abort），
拆解五那轮 `lintDebug` 是绿的，我就没察觉。

**修复**：`updateLintBaseline` 重落。**核对过是纯等价迁移**——条目总数 118 不变、
问题类型分布逐项零差异，仅 `MainActivity 75 → 70`、`LibraryAdapters +5`。

### F4（P3）· 文档数字漂移

- `README.md`：仍写"当前测试 **8 文件 57 用例**"——R50 加了 `CrashRedactorTest` 后实际是 **9 文件 68 用例**
  （CHANGELOG 与 09 架构地图都已更新到 68，只有 README 掉队）
- `docs/notes/release.md`：写"存量 65 处 media3 `@UnstableApi` 锁进基线"——实际 63 条
  （R45 修掉 2 条、后又因重落基线变化）

**修复**：两处改为实测值，并在 release.md 注明"数字随修复递减，不要写死"。

### F5（P3）· `CrashRedactor` 的家目录覆盖只有 Windows 一半

`CrashRedactor` 的 KDoc 与 R50 笔记都声称掩的是"**宿主/构建机用户名**"，
但实现只写了 `C:\Users\<name>\` 一条：

```kotlin
private val HOST_HOME = Regex("""([A-Za-z]:\\Users\\)[^\\]+(\\?)""")
```

而本项目 `.github/workflows/build.yml` 跑在 **ubuntu**、`.devcontainer` 也是 Linux 镜像，
开发者也完全可能用 macOS——`/home/<name>/`、`/Users/<name>/` 同样会把用户名带进日志。
即"目标写了、路径没走通"（R45 走查最常命中那一类）。

**修复**：补 `HOST_HOME_UNIX`（覆盖 `/home/` 与 `/Users/`），Windows 形态改为
`RegexOption.IGNORE_CASE`（栈里可能出现小写盘符/目录名）。两点设计取舍写进了代码注释：

- Unix 规则用 `(^|[\s(])` **锚定到路径起点**（行首/空白后/栈帧左括号后），
  否则 `/storage/emulated/0/home/video.mp4` 这类"应用侧恰好有 home 目录段"的路径会被误伤、
  掩掉文件名片段——脱敏不得妨碍排障；
- 为这条取舍专门加了回归用例 `app side directory literally named home is not over-redacted`。

测试 6 → 10 用例（Linux/macOS 家目录、大小写不敏感、防误伤守卫）。

### F6（P2）· 下载失败后无法重试 —— 而且"直觉修法"是个假按钮

线索来自一条**被基线吞掉的 lint 警告**（`SwitchIntDef`）：

```
MainActivity.kt:650: Warning: Switch statement on an int with known associated constant
missing case Download.STATE_FAILED, Download.STATE_REMOVING
```

去看那段 `when (download.state)`：DOWNLOADING/QUEUED → 暂停、STOPPED/RESTARTING → 恢复、
COMPLETED → 离线播放，**没有 FAILED 分支**（只兜底"删除"）。也就是说：

- 下载管理对话框里，一条失败任务**只能删除**，想重试得先删掉再去播放器点一遍"下载"；
- 而播放器的"下载"按钮对已存在的任务统一提示"该视频已在下载列表"——**第二个死胡同**。

**关键查证（先测后改，避免做出假按钮）**：最直觉的修法是给失败态加一个"恢复下载"
（`sendResumeDownloads`）。我去 AndroidX 源码核实，结论是**那样做点了不会有任何反应**：

- `DownloadManager.syncTasks()` 只遍历内部 `downloads` 列表，而**终态（completed/failed）
  根本不在该列表里**（`putDownloadWithState` 里有 `checkState(state != STATE_COMPLETED
  && state != STATE_FAILED)`）；`syncTasks()` 的 switch 对 `STATE_FAILED` 落到
  `default: throw new IllegalStateException()`。
- 即 `resumeDownloads()`（只把 `downloadsPaused` 置 false 再 `syncTasks()`）**救不回失败任务**。
- 正确做法是**重新 `addDownload(同一 request)`**：`mergeRequest()` 对终态任务按
  "新建下载"处理并置回 `STATE_QUEUED`，随后 `syncQueuedDownload()` 启动它；
  已下载的分片仍在 `SimpleCache` 里，不会从头再来。
- 另外 `DownloadService` 在 1.11 **只有全局** `sendResumeDownloads`，没有按 id 的重试 API
  （`javap` 实查方法表），所以也没有更细的替代路径。

**修复**：失败态 → 新增"重试下载"动作，走 `sendAddDownload(..., download.request, false)`；
`onDownloadCurrent()` 对失败任务改为复用原 request 重新入队（其余状态仍提示"已存在"）。
代码注释里写清了"为什么不能用 resume"，免得后人改回去。

**顺带**：显式处理 `STATE_REMOVING`（无额外动作，仅保留下方"删除"）+ 给
`PlayerDownloadService` 那个只处理"完成/失败"的 `when` 补 `else -> Unit`（其余状态由基类
前台通知负责，属"看着像漏了、其实是有意"），两条 `SwitchIntDef` 基线因此一并消掉。

### F7（P3）· `EffectRenderView` 的 Surface 交接竞态（两个方向）

`EffectRenderView` 是主线程（UI 调用）与 GL 线程（`onSurfaceCreated`/`onDrawFrame`）共同
操作一个 `Surface` 的地方，而它的 KDoc 自己写着"重复调用以最后一次为准"——实现有两处不满足：

**方向一：`attachKernel` 捕获了可能已失效的 Surface**

```kotlin
effectRenderer.existingSurface()?.let { s -> mainHandler.post { attachAction?.invoke(s) } }
```
`s` 在 post 时被捕获。若 post 与执行之间发生 EGL 上下文重建（`onSurfaceCreated` 里旧 ST/Surface
会被释放），交给内核的就是**已释放的 Surface**。

**方向二：`onSurfaceCreated` 捕获了可能已作废的 action**

```kotlin
val action = attachAction
if (action != null && s != null) mainHandler.post { action(s) }
```
`action` 被捕获。若 post 与执行之间用户点了"关闭滤镜"（`deactivate()` 把 `attachAction` 置 null，
Activity 接着把内核挂回 PlayerView），这个迟到的 post 会把内核**重新挂回本视图的 Surface**，
而主界面此时显示的是 PlayerView → **黑屏**，且只有再次开关滤镜或重新起播才能恢复。

**修复**：两处都改成**在 post 执行时才取** Surface 与 `attachAction`（`attachKernel` 原本就是
"执行时再读 action"的写法，这次把 Surface 也纳入同一不变量；`onSurfaceCreated` 反过来对齐）。
顺带把 `onSurfaceCreated` 里"先释放旧 ST/Surface、再赋值新对象"的顺序改为**先建新对象并发布、
再释放旧的**——原顺序在两步之间会暴露一个"字段指向已释放 Surface"的窗口。

严重度定为 P3：需要 EGL 上下文重建（后台被回收、GPU 驱动重置、多窗口尺寸变化等）与用户操作
落在同一个 post 窗口内才会命中，概率低；但命中表现是黑屏，且属于"文件自己声明的不变量没被满足"。

### F8（P2，已修）· release 包里 76% 是永远用不到的 ijk native 库

审 R8 产物时顺手查了 `usage.txt`（此前只归档 `mapping.txt`，没人看这个），发现：

```
com.atomcode.androidplayer.kernel.IjkPlayerKernel          ← 整个类被删除
com.atomcode.androidplayer.kernel.IjkPlayerKernel$Companion
com.atomcode.androidplayer.kernel.IjkPlayerKernel$holderCallback$1
com.atomcode.androidplayer.kernel.IjkPlayerKernel$pollRunnable$1
com.atomcode.androidplayer.kernel.IjkPlayerKernel$textureListener$1
```

原因清楚：`KernelFactory.USE_MEDIA3` 是 `const val true`，`if (USE_MEDIA3) ... else IjkPlayerKernel(...)`
的 else 分支是编译期死代码，R8 把 ijk 内核**整个类连同嵌套类一起删掉**。
**但 native 库不归 R8 管**——`jniLibs` 里的 `.so` 会原样进包。实测 release APK 内容：

| 项目 | 大小 |
|---|---|
| APK 总计 | **18.0 MB** |
| ijk native（`libijkffmpeg` + `libijksdl` + `libijkplayer`，3 个 ABI） | **13.6 MB（76%）** |
| 其余 native（androidx graphics） | 0.04 MB |

分 ABI 看：x86_64 6.5MB、arm64-v8a 4.4MB、armeabi-v7a 3.3MB。

**为什么不能"在 Gradle 里排除 `.so` 就完事"**：项目文档（06 草案 §五）把双内核设计成
"**换内核只改工厂一处**"。若单方面排除 ijk 的 `.so`，那么"把 `USE_MEDIA3` 改成 false 再编译"
这条既定路径就会产出**能编译、一运行就 UnsatisfiedLinkError** 的包——等于用一个隐蔽的坑换 13.6MB。

**修复（单一事实来源）**：把开关从源码常量提为 Gradle 属性 `-Pkernel=media3|ijk`（默认 media3），
**用它同时驱动两侧**：

```kotlin
// app/build.gradle.kts
val kernelName = (findProperty("kernel") as String?)?.lowercase() ?: "media3"
require(kernelName == "media3" || kernelName == "ijk") { "未知的 -Pkernel=$kernelName（可选：media3 / ijk）" }
val useMedia3Kernel = kernelName == "media3"

defaultConfig { buildConfigField("boolean", "USE_MEDIA3_KERNEL", useMedia3Kernel.toString()) }
packaging { jniLibs { if (useMedia3Kernel) excludes += "lib/**/libijk*.so" } }
```
`KernelFactory.USE_MEDIA3` 改为读 `BuildConfig.USE_MEDIA3_KERNEL`——源码里再没有"能改的开关"，
内核选择与 native 打包策略由同一个属性决定，结构上不可能脱节。

**验证（三项，全部实测）**：

| 检查 | 结果 |
|---|---|
| 默认（media3）release APK | ijk `.so` 数 **0**；体积 **18.0MB → 4.2MB（−76%）** |
| `-Pkernel=ijk` 构建 | BUILD SUCCESSFUL，debug APK 含全部 9 个 `libijk*.so`（3 ABI × 3 库） |
| 生成的 BuildConfig | `-Pkernel=ijk` → `USE_MEDIA3_KERNEL = false`；默认 → `= true` |
| 非法属性值 | 立即失败并提示"未知的 -Pkernel=foo（可选：media3 / ijk）" |

**保留项（有意）**：只排除 `.so`，ijk 的 Java 层与 `-keep tv.danmaku.ijk.**` 保留——
`IjkPlayerKernel.kt` 仍要能编译，`-Pkernel=ijk` 的包也必须完整可用。ijk 的 Java 类约 360 个，
dex 增量远小于 13.6MB 的 native 库；若要连 Java 层一起条件化，需把 `IjkPlayerKernel.kt`
也按变体排除出编译，复杂度不值得。

**顺带一条方法论**：`usage.txt` 是**免费的死代码/未用成员信号源**，与 `mapping.txt` 一起归档、
偶尔扫一眼很划算——F8、F9 都是这么找出来的。已写进 `release.md` 的 R8 小节。

### F9（P3）· `PlayerDialogs.Host` 暴露了一个不存在的写入口

`usage.txt` 当时显示 `MainActivity$dialogs$2$1` 只有一个成员被删：

```
com.atomcode.androidplayer.MainActivity$dialogs$2$1:
    public void setEffectEnabled(boolean)
```

grep 复核（独立证据）：`PlayerDialogs` 里 `host.effectEnabled` 只出现在**读取**位置
（`showEffectPanel` 与 `saveScreenshot`），从不赋值。也就是说我在 R45"拆解四"里把它写成了
`var`，实际只需 `val`——多出来的 setter 既无用又误导（让接手者以为对话框会改渲染模式开关）。

**修复**：`Host.effectEnabled` 收窄为 `val`，MainActivity 的匿名实现同步去掉 setter。

### F10（P2）· 明文 HTTP 被平台拦掉：宣称的"网络 URL 全能播放"对 `http://` 不成立

这轮换了个角度——不读代码，直接 `aapt2 dump xmltree` 读**合并后的 release 清单**查安全/功能开关，
结果发现应用级开关里只有 `allowBackup`：

```
A: android:allowBackup=true
（没有 usesCleartextTraffic，也没有 networkSecurityConfig）
```

而 `targetSdk = 36`：**Android 9（API 28）起 cleartext HTTP 默认被禁止**。链条于是断在中间：

| 环节 | 现状 |
|---|---|
| README | 宣称"本地视频 + **网络 URL 全能播放**"、"自定义地址输入" |
| UI | `etUrl` 接受任意字符串，只按扩展名猜 MIME，不拦协议 |
| `SeekFrameFetcher` | 明确把 `http://` 当受支持协议（缩略图走官方抽帧路径） |
| **系统网络层** | **明文被拒** → 播放失败，用户看到的是笼统的 NETWORK 错误，看不出与明文策略有关 |

受害场景很具体：**NAS / 局域网点播**（`http://192.168.x.x:8080/movie.mp4`）、部分公开测试流。

**修复**：`<application android:usesCleartextTraffic="true">`，并在清单里写明权衡。

**权衡（有意为之，非疏漏，已写进清单注释）**：这是**应用级**放开，做不到只对局域网开口子——
`networkSecurityConfig` 的 `domain-config` 只能列具体域名/IP，表达不了 `192.168.0.0/16` 这类网段。
播放器类应用普遍如此（VLC / MX Player 同）。若判断"宁可不要局域网明文"，
删掉该属性即可回到平台默认，但需同时接受局域网明文流不可播。

### F11（P2）· 媒体通知点了不回 App

同一次排查里看 `PlaybackService`：`MediaSession.Builder(this, player).build()` —— **没有
`setSessionActivity(...)`**。而 media3 的 `DefaultMediaNotificationProvider` **只在
`sessionActivity` 非空时才给通知 `setContentIntent`**，所以：

- 通知栏里点整条通知**没有任何反应**（只有播放/暂停等按钮可用）；
- 同一字段也是系统媒体控件、车机、手表上"打开应用"入口的依据，一并失效。

这条与 R45 的"`POST_NOTIFICATIONS` 只声明不申请"是同一族问题：**通知链路从未在真机上验过**，
所以"通知能显示"和"点通知能回来"这两件最基础的事都没人发现有问题。

**修复**：

```kotlin
val sessionActivity = PendingIntent.getActivity(
    this, 0,
    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)
mediaSession = MediaSession.Builder(this, player).setSessionActivity(sessionActivity).build()
```
`SINGLE_TOP` 是必需的：`MainActivity` 用默认 `standard` 启动模式，不加上会在 App 已显示时
又叠一个新实例。加 `FLAG_IMMUTABLE`（API 31+ 对可变 PendingIntent 有强制要求，此处也不需要可变）。

## 已核查、确认不是问题的项（避免误报）
- **R49 的 D1/D2 修复确实到位**：`doPrepare` 开头 `releasePlayer()` 与 `currentSource = source`
  都已恢复；6 个调用点语义正确——`prepare`/`setPlaylist`/切集/上下集/点选/连播全部走
  `keepLiveFlag = false`（重置标志），只有 `reconnectRunnable` 传 `true`。
- **R47/R50 的直播门卫语义自洽**：`isLiveStream = preparedOnce && durationMs <= 0`，
  "prepared 之前恒非直播"不可回退；`onError` 时用实时时长**重算**，能读到时长即纠正为点播。
  我按"点播起播失败 → 不上抛前先静默重连"这个 R47 要修的场景逐条走了一遍状态机，未发现反例。
- **R49-D3 的负 attempt 修复正确**：`coerceIn(0, 3)` 确实挡住 Kotlin `shl` 按 `(n and 63)` 取模
  造成的负延迟。
- **`CrashRedactor` 的三条正则**：多用户号 / `emulated` 用户号 / 宿主用户名；
  `/data/data`（包名）与文件名有意保留——文档已明确这是"可定位性优先"的取舍，非疏漏。
  （覆盖范围不足的问题见 F5，已补；取舍本身成立。）
- **他们的测试断言成立**：`TrackSelectionMapperTest` 用 `setAverageBitrate` 写入、生产代码读
  `format.bitrate`——68 用例全绿说明这条等价关系在 1.11 上实测成立（他们注释里的 javap 结论对）。
- **`Format.channelCount` 是稳定 API**：同一次 lint 运行只标记了 `bitrate`，`channelCount` 未被标记。
- **`allowBackup="true"` 无害**（顺手查过）：`PlaybackCache`（`cacheDir/playback_cache`）与
  `OfflineStore`（`cacheDir/download_cache`）都在 `cacheDir` 下，**不会被自动备份**；
  真正进备份的只有 SharedPreferences（历史/收藏/设置）与 `cacheDir/crash` 之外的少量数据，
  即"恢复历史与收藏"是想要的行为，不存在把下载的视频塞进云端备份的问题。

## 未修复项（建议，留后续）

1. **真机冒烟仍是唯一硬缺口**：本机无设备/无 AVD/无 emulator（R45 已核实），
   `release.md` 的 R45 验收项 + R36 全功能冒烟都还空着。R47 之后**新增**一项重点：
   **ijk 直播重连是否真的触发**——`liveConfirmed` 依赖 ijk 的 `duration` 语义
   （部分直播流可能返回一个大正数而非 0），真机上要专门看这一条。
2. **CI 门禁已四步**（debug + test + lint + release），单次耗时明显上升；
   Gitee Go 上若触及超时，可考虑分支流水线只跑 debug+test、主干跑全量。
3. `onCompletion` 连播路径与 `setPlaylist` 的 index 管理重复（R49 已记为结构问题，非缺陷）。
4. **亮度滑杆只能变暗**：着色器是 `rgb * uBrightness`（取值域 0~1，1 = 原始），所以"亮度"拉满
   只是原始画面，用户无法调亮。KDoc 写明是有意（乘法语义），但 UI 文案叫"亮度"容易让人以为能调亮。
   若要支持调亮需改成叠加/提亮曲线，属**视觉行为变更**，建议真机上看过再定。
5. **`SurfaceTexture`/`Surface` 只在"下一次 `onSurfaceCreated`"里释放**，视图销毁时没有显式释放
   （依赖 `Surface` 的 finalizer 兜底，不是硬泄漏，但 BufferQueue 释放时机会被推迟）。
   要做的话需在 `onDetachedFromWindow` 里经 `queueEvent` 交给 GL 线程释放，而 `GLSurfaceView`
   随后就会销毁 GL 线程，时序上要小心——**建议与真机冒烟一起评估，我没有单方面改**。

## 验证记录

| 命令 | 修复前 | 修复后 |
|---|---|---|
| `:app:lintDebug` | **FAILED**（2 errors） | **BUILD SUCCESSFUL**（0 error） |
| `:app:assembleDebug` | SUCCESSFUL | SUCCESSFUL |
| `:app:testDebugUnitTest` | SUCCESSFUL | SUCCESSFUL（9 文件 **72** 用例 / 0 失败） |
| `:app:updateLintBaseline` | — | 条目 118 → **92**（F6 的两个函数改为调用点豁免、两条 SwitchIntDef 消掉） |
| `:app:assembleRelease` | — | SUCCESSFUL（R8 + shrinkResources） |

基线减少的 26 条已核对**全部落在 MainActivity（70 → 45）与 PlayerDownloadService**，
类型分布变化仅 `UnsafeOptInUsageError 63 → 39`、`SwitchIntDef 2 → 0`，无新增条目。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-16 | 初稿（R51）：审查 R46~R50 增量；发现并修复 1 个 P0（lint 门禁红 + 验证流程漏跑）与 3 个 P3（重连计数不复位 / 基线失配 / 文档数字漂移） |
