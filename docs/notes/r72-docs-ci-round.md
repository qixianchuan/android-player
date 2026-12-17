# R72 · 工程自动化轮：分支 CI 补齐 ijk 门禁 + `tools/docs-check.ps1` + README 瘦身（2026-12-17）

> 仓库整体分析（2026-12-17）后的第一轮落地，对应建议路线 R72：先补"自动化防线"与"文档漂移"。
> **纯工具/文档/配置轮：无 app 源码改动、不改版本号。**
>
> 交付：
> 1. `.workflow/BranchPipeline.yml` 补门禁五 `assembleRelease -Pkernel=ijk`（与 Master 对齐）
> 2. 新增 `tools/docs-check.ps1`（文档自检，19 项检查一键跑）
> 3. 修复已发生的两处文档漂移（README 测试口径 17/152 → 18/159；`app/build.gradle.kts` lint 注释 65 → 68）
> 4. README 瘦身：当前阶段 25 行/单行 785 字符 → 3 行摘要（最长行 318 字符），历史指向 ROADMAP/CHANGELOG

## 一、分析发现的三个具体问题

| # | 现象（证据） | 影响 |
|---|---|---|
| 1 | `.workflow/MasterPipeline.yml` 有 5 道门禁，`.workflow/BranchPipeline.yml` 只有 4 道（缺 `assembleRelease -Pkernel=ijk`） | 分支 CI 绿、合入 master 才发现 ijk 编译回归；R71 刚改过 ijk 内核，风险更实 |
| 2 | 文档口径漂移：README 仍写"当前测试 17 文件 152 用例"（实际 18/159）；`app/build.gradle.kts` lint 注释仍写"存量 65 处"（实际 baseline 68） | 口径失真，且 R68 的自检清单靠手工执行，容易再漂 |
| 3 | README 第 7~31 行把 R1~R71 历史压成一条 25 行、单行 785 字符的"当前阶段" | 新读者一屏读不完，当前状态与历史混在一起 |

## 二、改动明细

### 1. 分支 CI 门禁对齐（`.workflow/BranchPipeline.yml`）
- displayName 改为 `assembleDebug + testDebugUnitTest + lintDebug + assembleRelease + 门禁五(ijk)`。
- 在 `assembleRelease` 后新增独立一步：`./gradlew assembleRelease -Pkernel=ijk --no-daemon --stacktrace`。
- 为什么必须单独一次调用：`-Pkernel` 是全局 Gradle 属性，与上面的 media3 release 合并调用会让两个变体都构建成 ijk。

### 2. 新增 `tools/docs-check.ps1`（只读、跨平台 pwsh 7）
把 R68 笔记中的"文档自检清单"固化为 19 项自动检查（任一失败退出码 1）：

| 组 | 检查内容 |
|---|---|
| 1 链接 | 全仓 Markdown 本地相对链接可解析（忽略 http/mailto/#） |
| 2 notes 索引 | 每篇 `docs/notes/*.md` 都出现在 `notes/README.md` 与 `09 §七`；09 的"notes/ **N 篇正文**"与实际一致 |
| 3 09 数据口径 | 解析 09 顶部"数据口径"行 6 个数字（源码行数/文件数、MainActivity 行数、单测文件数/用例数、lint baseline 数），全部与实际比对；另核对 §一 代码规模/最大文件 与 §五 测试地图标题。用例数取 `app/build/test-results/testDebugUnitTest/TEST-*.xml`（未跑测试时 SKIP 并提示） |
| 4 README | 单行 ≤400 字符；`**N 文件 N 用例**` 与实际一致 |
| 5 轮次台账 | 04 进度表最大 R 行 = 09 "同步至 Rxx" = CHANGELOG 顶部"未发版（Rxx…" |
| 6 CI 门禁 | MasterPipeline 与 BranchPipeline 都含 `assembleRelease -Pkernel=ijk` |

### 3. 文档漂移与 README 瘦身
- README 顶部"当前阶段"（原 25 行）重写为 3 条：当前阶段摘要（R72 + R69~R71 三步 + 最近全绿基线）、历史与规划链接、版本号约定；最长行 785 → 318 字符。
- README 测试口径更新为 **18 文件 159 用例**；工程结构/目录树补 `tools/docs-check.ps1`，轮次范围 R71 → R72。
- `app/build.gradle.kts` lint 块注释更新为"存量 68 处（R70 清理失配 6 条并校正：实际 74→68）"+ 就地豁免约定。
- 无 Kotlin/资源改动；仅注释改动的 build 脚本用 `assembleDebug` 验证可解析。

## 三、验证

| 项 | 命令 | 结果 |
|---|---|---|
| 文档自检（同步台账前） | `pwsh tools/docs-check.ps1` | ✅ 19/19 PASS（旧口径 7939/49、844、18/159、68、notes 32、轮次 R71） |
| 文档自检（R72 台账同步后） | `pwsh tools/docs-check.ps1` | ✅ **PASS=19 FAIL=0 SKIP=0**（notes 33、轮次 R72、README 最长行 318；CI 门禁对齐通过） |
| 构建脚本语法 | `gradlew :app:assembleDebug` | ✅ BUILD SUCCESSFUL（仅注释变更；产物/源码不变） |
| 否定验证 | — | `docs-check` 的每项断言都直接读文件后重新计算，不做硬编码期望；口径变动即 FAIL |

> 说明：本轮没有改 Kotlin 源码/资源/测试，R71 已跑过的单测 18/159、lint 0/0、五道门禁与模拟器冒烟 10/10 仍为当前基线（`docs-check` 也会在每次运行时复核 159 等口径）。

## 四、账目与下一步

- 新增：`tools/docs-check.ps1`、本篇；修改：`.workflow/BranchPipeline.yml`、`README.md`、`app/build.gradle.kts`（注释）、台账（09 / 04 / learning README / notes README / ROADMAP / CHANGELOG）。
- 文档：notes 32 → **33 篇**；源码 49 文件/7939 行、MainActivity 844、单测 18/159、baseline 68 均不变。
- 下一步（建议路线）：R73 冒烟扩展（平板 AVD / release 包 / 历史续播）+ 冒烟脚本跨平台化（适配 Linux 后可接 CI）；再往后 R74 `PlayerDialogs` 拆分 + 文案资源化。