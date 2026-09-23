# R58 · 独立二审收口：分片级精确路由（替代 R55 前缀打捞）

> 2026-09-13，本地接手线对 R49~R57（28 提交）做独立二审，分三期：内核层 ✅ /
> 离线·预览·渲染 ✅（1 个新发现）/ 会话·数据·CI ✅。本篇记录唯一发现的修复。

## 二审总体结论

R49~R57 的修复质量过硬：ijk 实例身份守卫（player !== p 五处，防 native UAF）、
R50 实时时长重算（moov 后置 MP4 边界）、R51 跨项 seek 不污染断点缓冲、
R55 三连（NoOp 驱逐/filesDir/字节复核）、R56 生命周期重连、R57 AB 跨项重置——
逐项核验无新 P0/P1。CrashRedactor 的脱敏原则（可定位性优先）与正则边界处理
（跨行吞行修复/URL 凭据/Unix 家目录锚定）是本批质量最高的新增代码。

## 发现 [P2]：R55 目录前缀打捞存在逻辑自洽缺陷 → 已修复为分片级精确路由

**问题链**：
1. 打捞的前提是"播放分片 uri ≠ 缓存 key（顶层 manifest uri）"；
2. 若此前提成立，路由到 offline 链后 `CacheDataSource` 内部以同样 key 查缓存
   **照样 miss** → 回源拉分片 → CacheDataSource 回写 download_cache →
   产生**无任务元数据的孤儿字节**（NoOp 永不驱逐、"删除任务"清不掉，磁盘慢性泄漏）；
3. 若前提不成立（key 与分片 uri 一致），精确匹配本就命中，打捞纯多余。
   → **两头不讨好**。

**修复**：
- `OfflineStore.isFragmentCached(uri)`：`getKeys().contains(uri) && getCachedBytes(uri,0,-1)>0`
  ——分片级精确匹配；删除 `isCompletedForStream`（打捞）；
- `OfflineFirstDataSource.open` 网络分支改走 `isFragmentCached`；未命中分片一律走
  在线链（PlaybackCache 边播缓存），不再产生孤儿字节。

**遗留验证项（真机）**：HLS 下载后断网播放——确认 manifest 与分片两级 key 均以原 uri
命中（HLS 下载器按解析后 uri 缓存，理论上覆盖全链）；若真机出现"分片 key ≠ 播放 uri"
形态，正解是对齐 `DownloadRequest.customCacheKey`，而不是恢复前缀启发式。

## 审阅方法备注

独立二审的定位：不复述该线自己的走查笔记，只核验"修复是否正确、新代码是否引入新问题"。
三期覆盖：kernel 全部 diff / offline+preview+render diff / session+data+CI diff。
本次唯一的修复建议来自对 R55 方案前提的逻辑推演（前提反证法），未依赖运行环境。
