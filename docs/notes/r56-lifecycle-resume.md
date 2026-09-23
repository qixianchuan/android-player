# R56 · UI 生命周期修复：后台返回重连（2026-09-19）

> 销 R52 走查报告 §五"UI 生命周期"组主项（onStop 释放不重连）。纯代码修复 + 单测验证（81/81 全绿）。

## 修复

### onStop 释放内核后 onStart 不重连（P1，用户感知最强）

旧链路：`onStop` → `saveProgressNow()` + `releaseKernel()`（注释："返回 App 后重新点选即从断点恢复"）——
这是**产品决定而非用户预期**：Home 键回个微信再回来，画面黑、所有控制失效，必须重进媒体库点选。
同屏（PiP 内嵌）、画中画路径另有守卫，此路径是主体验。

修复两件：
- `PlaybackSession.resumeIfNeeded()`：内核为空且有未完内容时重建——连播中整队列
  `playPlaylist(currentPlaylist, idx)`（落回断点位），单项走 `playUrl(id)`（断点由
  `saveProgressNow` 已落盘）。幂等：内核仍在（小窗/Cast 模式 onStop 未释放）即短路。
- `MainActivity.onStart` 在 Cast 监听挂载后调用 `session.resumeIfNeeded()`。

## 设计取舍

- **不做"后台继续播"**：释放内核意味着后台音频停止。真正的后台播放需要
  MediaSessionService + 前台通知（R52 报告另列），属新功能而非修复——本轮不做，
  语义仍是"离开即暂停，回来断点续播"，与现有注释承诺一致。
- **重连幂等放 session 层**：UI 层判断"是否需要重连"要复刻 floatMode/castMode 状态，
  session 用 `kernel != null` 一个判据覆盖所有模式（谁释放谁负责，session 只看结果）。

## 真机验证项（编译/单测验不出来，并入 release.md 冒烟清单）

播放中按 Home → 回 App：应自动从断点继续（画面/控制/进度条全部活着）；
连播队列中 Home 往返：应落回当前项断点且上下集仍可切。

## 遗留（R52 待办池其余项未动）

- onSaveInstanceState（UI 态恢复）/ 起播入口守卫 / 线程模型契约 / P2 批次 / README 纠偏。
