# R55 · 离线下载修复（2026-09-18）

> 销 R52 走查报告 §五"离线下载（B）"两项。纯代码修复 + 单测验证（81/81 全绿），零真机依赖。

## 修复清单

### ① LRU 静默删除用户下载（P1 → 数据丢失级）

`downloadCache` 用 `LeastRecentlyUsedCacheEvictor(2GB)`——下载内容逼近 2GB 时 LRU 会
**静默逐出已完成下载**，而 `DownloadIndex` 仍标 COMPLETED（两套记账脱节）：用户看到
"已下载"，断网起播却永远卡缓冲（离线路由命中缓存 miss 后落回在线链，断网=不可播）。

修复三件套：
- `NoOpCacheEvictor`：下载内容是用户**主动**资产，永不自动驱逐（磁盘管理交给用户删除）
- 目录 `cacheDir/download_cache` → `filesDir/download_cache`：系统"清除缓存"不再连带删下载
- `isCompleted` 复核字节：`getKeys().contains(id) && getCachedBytes(id, 0, -1) > 0`——
  旧目录被外部清掉后 Index 仍是 COMPLETED，不复核就误路由

### ② 自适应流下载 id 恒 miss（P1）

下载 id = 顶层 manifest uri（`…/master.m3u8`），播放时 `open()` 的却是**分片 uri**
（`…/seg1.ts`）——精确匹配永远 miss，离线路由对 HLS/DASH 完全失效。

修复：新增 `isCompletedForStream(uri)`——精确匹配之外按**同目录前缀**打捞
（manifest 与分片共享目录前缀），逐条扫 DownloadIndex（任务数个位数量级，成本可忽略）。
启发式折中已记注释：分片在别的目录/域名的极端 CDN 拓扑仍 miss，此时走在线链不致故障。

## 过程记录

- `Cache.getCachedBytes` 是三参数 `(key, position, length)`，两参调用编译失败——
  media3 API 签名先查再写。
- 磁盘占用展示：`filesDir` 迁移后"清除缓存"按钮不再能释放下载空间，删除入口只有
  下载管理列表——这是有意为之（用户资产 vs 缓存的语义分界），UI 文案待真机轮核对。

## 遗留（R52 待办池其余项未动）

- 线程模型契约（`@MainThread`）/ UI 生命周期 / P2 批次 / README 纠偏——见 r52 报告 §五。
