# R62 · 全仓重审（5 批覆盖 40 主源文件 + App 级配置 + 测试网）

> 2026-09-25，接手线重启：拉取 origin/master（=44b249e，工作树干净，R44~R61 持续线可无缝衔接）。
> 本仓已经 R45/R49~R61 多轮走查，历史修复逐项复核**基本无回归**（例外见 A-8）。
> 分五批：A 内核层 / B 会话·数据·播放 / C 离线·预览·渲染·音频 / D UI·MainActivity / E App 级配置·CI·测试网。
> 增量：1 P0 + 9 P1 + 18 P2（部分条目跨视角合并）。

## 结论一览

| 批次 | 结论 | P0 | P1 | P2 |
|---|---|---|---|---|
| A kernel | 有阻断项 | 0 | 4 | 4 |
| B session/playback | 有阻断项 | 0 | 2 | 1 |
| C offline/render/preview | 无 P0 | 0 | 2 | 6 |
| D UI/MainActivity | 有阻断项 | 1 | 2 | 0 |
| E App 级/CI/测试 | 有阻断项→已降级 | 0* | 3 | 7 |

\* E 批原判"签名凭据入库"P0，已本地实证排除：`git ls-files` / `git log --all --` 对
`keystore/` 与 `local.properties` 均无输出——两者只是本地文件，从未入库（release.md "不入库"口径成立）。
**行动项**：仍需在 release.md 补 keystore 备份/轮换/泄露应急一段（当前只写了"放哪"）。

## P0（合入前必修）

- **D-1 平板断点布局从未生效**：`res/values-sw600dp/layout/activity_main.xml` 目录名非法
  （资源类型目录不嵌套），AAPT2 静默忽略 → R27 两栏 UI 是 250 行死文件。
  决定性反证：lint-baseline 的 ButtonStyle/Autofill 行号与 `res/layout/` 版逐行吻合、与 sw600dp 版零吻合。
  修：`git mv` 到 `res/layout-sw600dp/activity_main.xml`；修后 lint 会新增 ~12 条，按约定走
  `tools:ignore`/`@SuppressLint` 不重生成 baseline。`contentScroll` id 仅存在于平板布局，代码无引用，暂无 Binding 问题。

## P1（按功能影响排序）

**A 批 · 内核层（默认 media3 构建）**
1. `Media3ControllerKernel.attachPlayerView` 回挂是空操作：`PlayerView.setPlayer()` 同实例早退 +
   滤镜 Surface 从未清除 → **关滤镜/退小窗后主界面黑屏**。修：先 `player=null` 解绑再回挂，并
   `controller.setVideoSurface(null)`。
2. Cast `importTransferState` 成功路径绕过 `prepare()` → `startPolling()` 未启动 →
   **R59 转移投屏后进度条冻结/AB 失效/断点不落盘（R54 修复被 R59 新路径作废）**；
   空 timeline vacuous truth 还会"转移成功却不播且不再回退"。修：两个内核 import 成功分支补
   `startPolling()`，CastKernel 导出侧空 timeline 返回 null。

**A 批 · ijk 构建（-Pkernel=ijk）**
3. SurfaceView `holder.surface` 判空恒真（Surface 对象构造期即创建）→ `addCallback` 分支不可达，
   小窗场景 100% 把未就绪 Surface 交给 native；修：改判 `surface.isValid` + removeCallback 防重复注册。
4. ENDED 后 `play()`/`seekTo()` 永久死路（状态门卫只收 READY/PAUSED），违反"语义偏向 Media3"契约；
   修：ENDED 分支 seekTo(0)+start+重启轮询。

**B 批 · 会话层**
5. `resumeIfNeeded()` 连播分支不回读断点 → **R56 恢复后连播必从头起播**；
   修：重建队列前把 `positionStore.get(id)` 回写到当前项 copy(startPositionMs)。
6. `playPlaylist()` 预写 `currentMediaId` 破坏 `onMediaItemChanged` 的"source.uri != currentMediaId"守卫 →
   **R57 AB 跨项重置失效 + 旧项缓冲丢失**；修：入口处（releaseKernel 前）主动落盘旧项 + 重置循环。

**C 批 · 渲染/预览**
7. `EffectRenderView` RENDERMODE_WHEN_DIRTY 下所有参数 setter 不 `requestRender()` →
   **暂停态调色/缩放完全无响应（画面纹丝不动）**；修：setter 统一收口 markDirty()。
8. `SeekFrameFetcher.release()` 不 shutdown executor → "Service 保活、Activity 划掉重进"路径
   每轮泄漏一条非守护线程；修：release() 补 `executor.shutdown()`。

**D 批 · UI**
9. 触控锁未屏蔽双指缩放/平移（scaleDetector 与 multiTouch pan 无 touchLocked 守卫），
   与"拦截一切触摸"宣称矛盾——记忆坑（multiTouch 显式复位）的旁路。
10. 小窗/Cast 模式 `onStop` 早退跳过 saveProgressNow，划掉 App 走 `onDestroy` 全程无落盘 →
    断点回退到开小窗之前；修：onDestroy 里 releaseKernel 前补一次 `session.saveProgressNow()`。

**E 批 · CI/门禁**
11. **Gitee Go 主 CI 无 Android SDK 供给环节**（无 sdkmanager/ANDROID_HOME/local.properties 生成），
    而 GitHub 版 R45 注释证明团队踩过此坑——主 CI 门禁是否真的绿过，仓库内无任何证据支持。
    须先在 Gitee 流水线页核实历史构建结果；修复=命令前显式装 SDK 并写 sdk.dir。
12. `-Pkernel=ijk` 分支不在任何流水线门禁内（IjkPlayerKernel 是 R49/R51/R52/R54 高发地却无人编译）；
    修：MasterPipeline 追加 `assembleRelease -Pkernel=ijk` 作门禁五。
13. **测试网与风险区错配：离线路由零用例**（R52 P0 + R55→R58 两轮返工区）；
    `OfflineFirstDataSource` scheme 判据 / `isFragmentCached` 精确匹配 / id=uri 主键契约均可抽纯函数补测
    （照 StreamTypes 的 R33 方法论，6-8 用例）。

## P2 摘要（18 项，详见各批原始记录）

- A5 直播"能握手即断流"退化为无限 1s 重连（reconnectAttempt 每 prepared 归零架空 MAX_ATTEMPTS）
- A6 `TrackSelectionMapper.select` 不校验轨道类型，manifest 刷新窗口内可锁错轨
- A7 ijk 单项 prepare 不入队，itemCount/currentIndex 违反 PlaylistSelectable"单项为 1"契约（R54 半截）
- A8 CastKernel 无 onMediaItemTransition 派发 → 投屏连播旧项断点记错 mediaId
- A 附注：ijk"回调在 native 线程"注释与事实不符（EventHandler 绑构造线程 Looper，实际主线程），
  docs/learning/07 L105 同源纠正，防下轮据此误加守卫
- B3 `castToCurrentStream` fallback 未先落盘即取旧断点（投屏丢进度）
- C3 `clampOffset` 未算 FIT scale，留边视频可拖出全屏
- C4 EGL 重建时先 release 旧 Surface、内核下一轮才换挂（反向窗口未堵）
- C5 AudioFx 瞬时失败被固化为永久"不支持"，EQ 主线程裸查可崩
- C6 CrashRedactor Windows 段允许 `/`，混合分隔符过度脱敏（R53 修复本体稳固）
- C7 下载终结通知共用单 id
- C8 下载全链 foreground=false + getScheduler()=null，退后台停滞无自动恢复
- C 附：filesDir 空间不足无预检/无分类（建议 StatFs 下限校验）
- E-P2：proguard ijk keep 不随 -Pkernel 同源；KernelFactory 折叠依赖 R8 member-value propagation
  （建议直读 BuildConfig）；CI 缓存 key 漏 `~/.m2`（Robolectric）与 wrapper 版本因子，
  build.yml 兜底 `--gradle-version 8.7` 与 R49 结论矛盾；ic_launcher 一图三用
  （通知小图标纯色块 / TV banner 尺寸不符 / 无 adaptive-icon）；lint 豁免策略漂移
  （baseline 93 处含 6 条 GradleDependency，Manifest 位置化条目对行号敏感）；
  三条"看着绿不承重"用例（PreloadPolicy 常量自比 / ReconnectPolicy 同源比 / 94% 只断 >0）；
  `isReturnDefaultValues` 全局开关理由过期；产物不带内核标识（崩溃日志无法区分双内核二进制）；
  cleartext 注释未覆盖 R13 下载落盘路径（补口径即可，不收紧）。
- B/E 交叉：`allowBackup="true"` × R55 filesDir 下载缓存 → 大文件+DownloadIndex 进有配额云备份，
  超限连带收藏/断点全部备不上；需 backup_rules/data_extraction_rules 排除或 noBackupFilesDir。

## 分批修复建议（下一轮起的排期）

> **R62 轮内已全部修完（见下方"修复勾账"），原 R63/R64/R65 排期方案作废。**

1. **R63 数据正确性批**：B5/B6/B10 + A2（断点/AB/进度链路，用户可感知最强）；
2. **R64 渲染回挂批**：A1/A3 + C7/C8 + D9（黑屏与触控锁旁路）；
3. **R65 门禁与地基批**：E11/E12/E13 + D1（P0 布局）+ P2-allowBackup；
4. P2 长尾随批带走。每批合入前跑四道门禁（assembleDebug + testDebugUnitTest + lintDebug + assembleRelease）。

## 修复勾账（2026-09-25，指令"修吧 全修完"）

全部 P0/P1/P2 逐项落码，代码内均有 `R62` 注释标记带根因论证：

- **P0 D-1**：`git mv` 到 `res/layout-sw600dp/activity_main.xml`（目录名非法→AAPT 开始真正编译该布局）。
- **A 批**：A1 回挂绕开 PlayerView 同实例早退；A2 两内核 importTransferState 补 startPolling + 空 timeline 导出 null；
  A3 SurfaceView 改判 isValid + removeCallback 防重；A4 ENDED 恢复 play/seekTo；A5 reconnectBudget 接
  `ReconnectPolicy.effectiveAttempt`（新增纯函数）；A6 select 加 expectedType 把关；A7 单项 prepare 收口入队
  （结构相等保留整队）；A8 CastKernel 派发 onMediaItemTransition；附注 native 线程注释纠正。
- **B 批**：B5 resumeIfNeeded 连播回读断点；B6 playPlaylist 入口旧项落盘+AB 重置；B3 castToCurrentStream 先 saveProgressNow。
- **C 批**：C3 clampOffset 按 fitScale 限幅；C4 EGL 旧对象接管后再释放；C5 AudioFx 异常分型+safeEngine 自检重建
  （PlayerDialogs EQ 对话框同步改造）；C6 CrashRedactor Windows 段排除 `/`；C7 per-task 通知 id+REMOVING 取消；
  C8 下载链 foreground=true + PlatformScheduler（javap 实证 1.11 无 SystemJobScheduler，需 Manifest 补
  PlatformSchedulerService 声明与 RECEIVE_BOOT_COMPLETED）；C 附 isOutOfSpace 失败分类文案；C8 抽帧 executor.shutdown。
- **D 批**：D9 scaleDetector/双指平移加 !touchLocked；D10 onDestroy 补 saveProgressNow；图标三拆分
  （ic_stat_download / tv_banner / 原 launcher 不动）。
- **E 批**：E11 两条 Gitee 流水线补 SDK 供给步骤+写 sdk.dir；E12 MasterPipeline 门禁五
  `assembleRelease -Pkernel=ijk`；E13 抽 `OfflineRouting` 纯函数 + OfflineRoutingTest 8 用例；缓存 key 补 wrapper
  因子与 ~/.m2；build.yml 兜底 8.7→8.11.1；proguard-ijk.pro 随开关注入；KERNEL_NAME 进 BuildConfig+崩溃文件
  （release 产物另加 `-ijk` versionNameSuffix）；lint 显式 disable GradleDependency 并删 baseline 6 条重复项；
  备份排除规则 backup_rules/data_extraction_rules 上挂 Manifest（库名 exoplayer_internal.db 经 javap 实证）；
  cleartext 注释补下载口径；isReturnDefaultValues 理由更新。
- **测试网**：不承重断言三条整改（PreloadPolicy 整对象 equals+字面量；ReconnectPolicy 同源比改字面量；
  94% 精确回读）；@Config(sdk=[34,36])；effectiveAttempt/expectedType/混合分隔符新用例。
- **修复中另抓出一项 review 漏网回归（承重级）**：media3 1.11 把 PreloadStatus 全链从 µs 迁到 ms
  （javap：字段改名 durationUs→durationMs，DefaultPreloadManager 内部用 Util.msToUs 反推），而
  `PreloadPolicy.NEIGHBOR_CACHE_US = 5_000_000` 按 ms 解释 = 5000 秒 ≈ 邻项**全量预下载**；签名未变、
  升级时编译器静默放过。改 `NEIGHBOR_CACHE_MS = 5_000L`。

**门禁记录（本机，均绿）**：assembleDebug · testDebugUnitTest（含新用例，Robolectric 34/36 双跑）·
lintDebug（baseline 删 GradleDependency 6 条后仍兼容匹配，新增硬拦仅 MissingPermission 已补）·
assembleRelease · assembleRelease -Pkernel=ijk（门禁五首次本地预验）。

**遗留**：① ~~release.md 补 keystore 备份/轮换/应急一段~~ **已销项**（b910211 文档轮补入 release.md §签名）；
② 真机项仍挂 R36 冒烟清单，其回挂/黑屏/离线路由三块本轮改动需实机验证；③ Gitee 流水线历史构建结果
仍需在页面上核实（E11 只补了供给，"以前是否真绿过"无仓库内证据）。已登记为 09 §八 #8。

## 审阅方法备注

五批均基于 HEAD（44b249e）静态走查；历史修复项（R49/R51/R52/R53/R54/R55/R57/R58）
逐条复核结论：**稳固，除 A2 所列"R54 被 R59 路径作废"外无回归**。
E 批凭据入库疑云已本地实证排除（git ls-files/log 均空）。真机项仍挂 R36 冒烟清单。

## 迭代记录

| 日期 | 变更 |
|---|---|
| 2026-09-25 | R62 初稿：全仓重审 5 批，1 P0 + 9~13 P1 + 18 P2，凭据 P0 实证降级 |
| 2026-09-25 | 修复勾账：全部 P0/P1/P2 落码，另抓 PreloadPolicy µs→ms 回归；五道门禁绿 |
| 2026-09-29 | 接手线重启复核：`origin/master` 无新提交、工作树干净；五道门禁本机复跑仍全绿（含门禁五 `assembleRelease -Pkernel=ijk` 首次本地预验），单测实测 **11 文件 107 用例 0 失败**。**遗留①（keystore 备份/轮换/应急）确认已由 b910211 销项**。同步补 R62 记账欠账（CHANGELOG/ROADMAP/04/learning README/notes 索引五处均未登 R62）；顺带查出 09 架构文档的代码行数口径自 v1.32 起与实际代码整体偏高 15%~23%（详见 99-问题清单同日记录），已全面复测纠偏 |
