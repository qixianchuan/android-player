# R53 · P1 数据/日志修复（2026-09-16）

> 销 R52 走查报告 §五"数据/日志"组 4 项。四项全是确定性兜底缺陷：纯代码修 + 单测验证，零真机依赖。
> 验证：`testDebugUnitTest` **81/81 全绿**（原 72 + 新增 9）。

## 修复清单

### ① LoggingAnalyticsListener 空 timeline IOOBE（P1）

`log()` 无条件 `eventTime.timeline.getWindow(...)`——空 timeline（`onPlayerError`/prepare 期）
会抛 IOOBE。日志是旁路组件，却能把播放主流程带崩。修复：`runCatching` 降级为 `mediaId=-`。

### ② FavoritesStore 脏 JSON 清空收藏（P1）

旧实现 `runCatching { JSONArray(json) }.getOrDefault(emptyList())`：org.json 对**整个数组**
严格校验，一条坏元素毒化全表 → 返回空表 → 后续 `add/remove` 把空表**回写**，用户收藏真丢。
修复为两层：
1. 严格解析 + 逐条 `entry()` 容错（字段缺失只跳该条）；
2. 整体非法 → 先把原文备份到 `favorites_corrupt_backup` 独立 key（回写前保住现场），
   再按顶层 `{…}` 粒度正则打捞，坏对象各自跳过。

教训：`runCatching` 包住 JSONArray 构造不等于"逐条容错"——org.json 的校验粒度是整个文档。

### ③ CrashRedactor Windows 路径跨行吞栈（P1）

`[^\]+` 不排除换行：行尾路径 `C:\Users\<user>`（无尾分隔符）会把**下一行栈帧整段吞进
`<user>` 占位符**，恰好毁掉脱敏最该保留的排障信息。修复：用户名段改 `[^\r\n\\]+`。
教训：写"排除字符类"正则时先问自己"换行在不在排除集里"——栈文本天然多行。

### ④ CrashRedactor URL 内嵌凭据脱敏（P1）

崩溃栈的网络异常 message 常带完整 URL，NAS 凭据随栈泄漏（与 R50"脱敏不妨碍排障"的
定位性原则一致：掩 `user:pass` → `<credentials>`，**host 保留**）。
新增 `URL_CREDENTIALS` 正则，对 `https?://user:pass@host` 生效；无凭据 URL 原样。

## 测试

- `CrashRedactorTest` +4：跨行吞栈回归守卫、无尾分隔符路径、URL 凭据掩码（host 保留）、无凭据不动
- `FavoritesStoreTest` 新建（Robolectric）+5：往返、单条脏跳过、缺字段跳过、整体非法当空、
  脏 JSON 后 add 有备份且新写正常
- 测试网：72 → **81**

## 过程记录（教训两则）

- Robolectric 下 `createPackageContext` 返回的 context `applicationContext == null`，
  直接 NPE——SharedPreferences 测试老实用 application context 即可。
- 改函数签名（`Result` → 直接返回）后，调用点的 `.getOrDefault` 会以
  `Unresolved reference` 的形式漏出来——先编译再跑测试，别攒。

## 遗留（R52 待办池其余项未动）

- 双内核一致性 / 离线下载 LRU / UI 生命周期 / P2 批次 / README 纠偏——见 r52 报告 §五。
