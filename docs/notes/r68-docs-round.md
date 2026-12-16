# R68 · 文档提升轮（2026-12-16）

> 纯文档轮：**无代码改动、不改版本号**（版本仍 v1.3 / versionCode 3 / versionName 1.3.0）。
> 前置：同日 `8834713`「文档口径对齐（R67 补账）」——它是本轮的第一批，把 R67 后漂移的数字口径拉回实测。
> 方法：先复测硬指标，再全量扫链接、索引、台账顺序；每条修复都要能用命令或 diff 复现。

## 一、为什么做这一轮

R67（2026-11-08）之后代码再没有提交，静态走查已收敛（R66/R67 结论：不再做一轮全量 code review）。
但这一个月里文档账本漂了：09 的行数口径与实测差 400+ 行、04 进度表缺 R67 行、README/ROADMAP 的轮次范围停在 R63；
本轮把「文档可信度」当作质量项，把能一键算出来的数字全部对回代码，把错位的索引与台账归位。

## 二、口径复测（硬指标）

| 指标 | 文档旧值 | 实测值 | 取值方法 |
|---|---|---|---|
| 源码规模 | 7307 行 / 46 文件 | **7770 行 / 46 文件** | `git grep -c "" HEAD -- "app/src/main/*.kt" "app/src/main/**/*.kt"` 逐文件求和（物理行，含注释/空行与末行无换行） |
| 最大文件 `MainActivity` | 1158 行 | **1168 行** | `(Get-Content app/src/main/java/com/atomcode/androidplayer/MainActivity.kt).Count` |
| 单测用例 | 17 文件 152 用例 ✓ | **17 文件 152 用例** | `app/build/test-results/testDebugUnitTest/TEST-*.xml` 各 `testsuite.tests` 求和（17 个 XML） |
| lint baseline | 75 处 ✓ | **75 条** | `(Select-String app/lint-baseline.xml -Pattern "<issue").Count` |
| notes 正文 | 26 → 28 篇 | **29 篇**（含本篇 r68） | `docs/notes/*.md` 去掉 README 计数 |
| 版本三元组 | v1.3 | **versionCode 3 / versionName 1.3.0 / tag `v1.3`** | `app/build.gradle.kts` + `git tag` |

> 行数口径沿用 09 抬头的约定（物理行）。`git grep -c ""` 比 `wc -l` 多计「末行无换行」的 1 行；
> 与 `(Get-Content 文件).Count` 逐文件求和结果一致（7770）。

## 三、修掉的问题清单

| 编号 | 位置 | 现象 | 修法 |
|---|---|---|---|
| D-1 | `docs/learning/README.md` 09 索引行 | 仍写「测试地图 16 文件/145 用例、拆解轨迹 1413→1126、同步至 R65」 | 改为 17/152、1413→1168、同步至 R68 |
| D-2 | `docs/learning/README.md` 迭代记录 | 停在 v1.35（R63），缺 R64~R67 四轮 + 本轮 | 补 v1.36~v1.40 五行 |
| D-3 | `docs/notes/README.md` | r58~r63 六行表格行掉在「维护约定」之后（不在表内，Markdown 渲染断裂） | 移回「按用途选篇」表；维护约定补「新行加在表内，不要在文末追加」 |
| D-4 | `docs/learning/04` 进度追踪表 | R64~R67 顺序错乱（R66、R67、R65、R64） | 按轮次归位 R64→R65→R66→R67，并补 R68 行 |
| D-5 | `docs/learning/09` 迭代记录 | R66 行排在 R67 行之后 | 对调，按日期/轮次归位；追加 R68 行 |
| D-6 | 前置 `8834713`：09 / 04 / README / ROADMAP | 09 行数 7307 / 1158；§二 14 处文件行数是旧值；§四 lint 存量写 87；§五 标题 16/145 且缺 MainActivityLaunchTest 行；notes 26 篇；04 缺 R67 行；README 目录说明与 ROADMAP 顶部状态停在 R63 | 09 数据整体替换（7770/1168、14 处模块行数、lint 75、17/152、notes 28）并补口径说明；04 补 R67 行；README/ROADMAP 范围同步至 R67 |

本轮同时补齐：04 进度表与变更记录补 R68 行、learning/README 补充 R64~R68 迭代记录、README/ROADMAP/CHANGELOG/09 的轮次表述同步至 R68。

## 四、验证

- **本地链接自检**：遍历全仓 `*.md` 的 Markdown 本地链接（排除 http/mailto/#）逐个 `Test-Path`，结果 **0 失效**。
- **索引覆盖**：`docs/notes` 全部 29 篇正文（不含 README）都在 `docs/notes/README.md` 与 `09` §七文档地图中被引用，无漏网。
- **顺序**：04 进度表 R1~R68 连续升序；各文件迭代记录按日期升序；09 迭代记录 R64→R65→R66→R67→12-16 对齐→R68。
- **未改代码**：`git diff --stat` 仅含 `*.md`（本轮 + 前置提交 `8834713`），源码/构建文件零改动。

## 五、可复用的文档自检清单（下次收尾/文档轮直接跑）

1. **数字三件套**：源码行数与文件数（`git grep -c "" HEAD -- "app/src/main/*.kt" "app/src/main/**/*.kt"`）· 用例数（`app/build/test-results/testDebugUnitTest/TEST-*.xml` 求和）· baseline 条数（`app/lint-baseline.xml` 里 `<issue` 计数）。估算值不要标「实测」；每个数字给命令或文件路径。
2. **本地链接**：正则 `\[[^\]]*\]\(([^)]+)\)` 扫全仓 md，排除 `http:` / `mailto:` / `#`，`Test-Path` 验证。
3. **索引覆盖**：新增 notes 后同时更新 `docs/notes/README.md`「按用途选篇」表（表内追加）与 `09` §七；两处都要能看到新文件名。
4. **台账顺序**：04 进度表按 R 号升序、变更记录与 09 迭代记录按日期升序；新增轮次别插错位置。
5. **一处改动、多处同步**：涉及轮次的改动要同步 `04`（进度行 + 变更记录）· `learning/README`（09 索引行 + 迭代记录）· `09`（§一 + 迭代记录 + 必要时文档计数）· `notes/README`（新笔记行）· `ROADMAP` · `CHANGELOG` · 根 `README`。只改一处就会复现 D-1/D-2。

## 六、账目

| 项 | 数据 |
|---|---|
| 性质 | 纯文档轮（零代码改动，不改版本号） |
| 前置提交 | `8834713`（文档口径对齐，4 文件 +41/−31） |
| 本轮改动 | `docs/notes/README.md`、`docs/notes/r68-docs-round.md`(新)、`docs/learning/README.md`、`docs/learning/04`、`docs/learning/09`、`README.md`、`docs/ROADMAP.md`、`CHANGELOG.md` |
| 自检 | 本地文档链接 0 失效；notes 29 篇索引全覆盖；台账顺序已归位 |
| 下一轮建议 | 仍优先 09 §八 #1 真机 Cast 回归；有新代码再走增量定点复核 |