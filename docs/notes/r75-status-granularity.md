# R75 · 现状页颗粒度对齐（纯文档，2026-12-21）

> 触发：「先拉取，对齐颗粒度」——先 fetch 对表，再把现状页压成「阶段 / 当前批次 / 下一步」。
> **纯文档轮：无代码改动、不改版本号。** 对表结果：本地 = 远程 = `b33be04`（R74），工作树干净，无其他分支。
>
> 结论先行：
> 1. 现状页统一为三级颗粒度；逐轮流水只进各轮小节与 04 / CHANGELOG（约定见 §一）。
> 2. 顺手订正 5 处过期指针 + 1 处不可复现数字（§三）。
> 3. R76 起的候选轮颗粒度与 4 项待所有者拍板已登记在 [ROADMAP](../ROADMAP.md)「下一步（R76 起）」。
> 4. 环境事实：本机 pwsh 7 已随工具链迁移丢失，冒烟脚本当前跑不了（§四）。

## 一、现状页颗粒度约定

| 层 | 回答什么 | 放什么 | 不放什么 |
|---|---|---|---|
| 阶段 | 处在哪个大阶段、是否收敛 | 阶段名 + 收敛判断（哪几轮、结论）+ 版本 / 发版状态 | 逐轮的 P0/P1 计数与改动清单 |
| 当前批次 | 最近一个批次是什么、做完没有 | 批次名 + 轮次范围 + 一句话产出 + **当前基线数字** | 每轮的实现细节 |
| 下一步 | 接下来做什么、卡在哪 | 候选轮（含颗粒度与前置）/ 外部条件项 / 待所有者拍板 | 已销项的历史 |

- **现状页**指三处：README「阶段 / 当前批次 / 下一步」、ROADMAP 顶部「当前状态」、09 §一「产品状态」。三处口径必须一致；数字以 09 页首「数据口径」为准，由 `tools/docs-check.ps1` 逐项核对（README 单行 ≤400 字符、`**N 文件 N 用例**`、04 最大 R = 09「同步至」= CHANGELOG 顶部）。
- **逐轮流水**的去处：ROADMAP 各轮小节（一轮一个 `### Rnn`）、04 进度表与变更记录、CHANGELOG、09 文末迭代记录、learning/README 迭代记录。
- **换下原文不删除**：从现状页移出的文字逐字进本篇附录。
- 维护动作：每轮收尾只更新「当前批次」与「下一步」；阶段名只在阶段切换时改。

## 二、改了什么

| 页面 | 原状（`b33be04`） | 现状 |
|---|---|---|
| README「当前阶段」 | 309 字符单行，按轮罗列 R69~R74 的实现细节 | 「阶段 / 当前批次 / 下一步 / 历史与规划」四条；README 最长行变为第 32 行 243 字符 |
| ROADMAP 顶部「当前状态」 | 882 字符一段，逐轮罗列 R62~R74 的计数与数字 | 三条（阶段 / 当前批次 / 下一步）+ 指向「下一步」小节 |
| 09 §一「产品状态」 | 945 字符一个单元格：`R51~R57 … + R58 … + … + R74` | 三级摘要 + 指向 ROADMAP「下一步」 |
| 09 页首 | 20 行：数据口径 + 行数口径 + 15 行纠偏 / 逐轮复测流水 | 6 行：数据口径 + 行数口径 + 1 行指针 |
| ROADMAP「下一步」 | 无（候选散在 notes 各篇的「下一步候选」） | 新增小节：候选轮表 + 外部条件项 + 待所有者拍板 |

证据等级：A 实测（长度为 Python `len()` 字符数，改前数字取自 `b33be04`）。

## 三、顺手订正（过期指针与数字核对）

| # | 位置 | 原文 | 订正 | 证据 |
|---|---|---|---|---|
| 1 | README「历史与规划」 | `R1~R73 各轮` | `R1~R75` | R74 已完成而范围未抬（A） |
| 2 | README 目录树两处 | `R1~R74` | `R1~R75` | 同上（A） |
| 3 | ROADMAP「待验证」 | "另有 R64 新候选：平板右栏溢出（P2）… R65 可用模拟器继续" | 平板右栏溢出 R65 已销；V-05 / V-07 / V-08 列入候选 B；外部条件项单列 | ROADMAP R65 小节（A） |
| 4 | 09 §六标题 / §七 | `1413 → 844 行` / `R1~R70 全轮次账本` | `1413 → 846 行` / `R1~R75` | 09 §一 最大文件 846；04 已有 R71~R74 行（A） |
| 5 | [r74](r74-player-dialogs-and-titles.md) §四 | `全仓 219 处硬编码中文` | main 源码 **17 行 19 处**（用户可见 18 / 日志 1） | 复测命令见下（A） |

**「219 处」复测**（口径：非注释行、双引号内含汉字）：

```bash
python - <<'EOF'
import re, os
pat = re.compile(r'"[^"\n]*[\u4e00-\u9fff][^"\n]*"')
for dp, _, fn in os.walk('app/src/main/java'):
    for f in fn:
        if f.endswith('.kt'):
            for i, line in enumerate(open(os.path.join(dp, f), encoding='utf-8'), 1):
                if line.strip().startswith(('//', '*', '/*')): continue
                if pat.findall(line): print(f, i, pat.findall(line))
EOF
```

结果 17 行 19 处：下载状态 8（`DownloadController`）、字幕颜色名 3（`MainActivity`）、声道标签 3（`TrackSelectionMapper`）、ijk 状态 2（`IjkPlayerKernel`）、"其他" 文件夹名 1（`LibraryRepository`）、历史行格式 1（`LibraryAdapters`）、日志 1（`CastKernel`）。

同一正则**不跳过注释行**时 main 为 233 处——原记 219 应是含注释 / KDoc 的粗计（B 推导：无法逐字复现原口径）。资源化的真实工作量比台账描述小一个数量级，候选 A 据此定为小轮。

## 四、环境事实：pwsh 7 缺失与 docs-check 代跑法

- 本机（2026-12-21）`pwsh` 不在 PATH；`C:\Program Files\PowerShell`、`C:\tools`、`D:\software`、`~/.workbuddy/binaries` 均无，只有 Windows PowerShell 5.1。R69~R74（12-16~12-18）曾在本机跑过 pwsh 7，判断为随工具链整体迁移丢失（`F:\environment` / `F:\software` 已不存在）。
- 影响：`tools/emulator-smoke.ps1` 首行 `#requires -Version 7.0`，**冒烟脚本当前无法运行**（候选 B 的阻塞点）；`tools/docs-check.ps1` 的目标环境也是 pwsh 7。
- 代跑法（不改仓库脚本）：把脚本按 UTF-8 读入内存，给三处裸 `Get-Content` 补 `-Encoding UTF8` 后用 scriptblock 调用并显式传 `-RepoRoot`——5.1 默认按 ANSI 代码页读文件，会把 `TEST-*.xml` 里的中文用例名读坏（表现为第 82 行 `[xml]$doc = Get-Content …` 抛 InvalidCastToXmlDocument）。本轮改前改后均以此法跑出 PASS=19 FAIL=0。
- 可选的后续改进（未做，属工具轮）：给 `docs-check.ps1` 那三处 `Get-Content` 直接加 `-Encoding UTF8`（pwsh 7 / 5.1 均兼容）。

## 五、验证

| 项 | 结果 |
|---|---|
| `docs-check`（改前，`b33be04`） | PASS=19 FAIL=0 SKIP=0（README 最长行 = 第 7 行 309 字符） |
| `docs-check`（改后） | PASS=19 FAIL=0 SKIP=0 |
| 口径复测 | 源码 8217 行 / 58 文件、MainActivity 846、单测 20 文件 187 用例、lint baseline 68——与 R74 一致（本轮无代码改动） |
| diff 范围 | 仅 `*.md`（含本篇新增） |

## 附录 A：09 页首换下原文（逐字，`b33be04` 第 9~23 行）

```text
> 2026-10-13 纠偏两处：①此前声明的 `Get-Content | Measure-Object -Line` **实际不计空行**
> （实测：4 行含 1 空行 → 计 3），所以下文旧值比物理行低约 15%，"含注释与空行"的措辞有误；
> ②R64 记的"41 文件"与其自身 commit（c6e7823）实际的 **44 个 main .kt** 对不上（来源不可复现）。
> 本次按上述命令重新实测并整体替换——**引用本篇数字前请以本口径为准**。
> 2026-12-16 再复测：R67 行文所记 7307 / 1158 与实测不符，按 `git grep -c "" HEAD -- "app/src/main/*.kt" "app/src/main/**/*.kt"` 逐文件求和为
> **7770 行 / 46 文件**、MainActivity **1168 行**（与 `(Get-Content 文件).Count` 一致，含末行无换行的文件也计 1 行），本篇已整体替换。
> 2026-12-16 R70 复测：拆解后 **7879 行 / 48 文件**、MainActivity **844 行**（1168→844，−324）；lint baseline **68 处**
> （R70 从 74 条清掉 6 条随抽离失配的 MainActivity 死条目；此前文档记 75 为多计 1 条）。
> 2026-12-16 R71 复测：抽 `KernelPollingDriver` 后 **7939 行 / 49 文件**、单测 **18 文件 159 用例**（152 + 7 新增）；MainActivity 844、lint baseline 68 不变。
> 2026-12-17 R72 复测：纯工具/文档轮（分支 CI 补 ijk 门禁、`tools/docs-check.ps1`、README 瘦身），
> 源码/测试/baseline 口径不变（7939/49、844、18/159、68）；notes 32→33 篇。
> 2026-12-17 R73 复测：冒烟扩展（平板两栏 / release 包 / 历史落盘 / 断点续播 / 跨平台化），无 app 源码改动；
> 源码/测试/baseline 口径仍不变（7939/49、844、18/159、68）；notes 33→34 篇。
> 2026-12-18 R74 复测：历史标题修复（`MediaTitleResolver`）+ `PlayerDialogs` 拆分（648 → 门面 92 + 6 实现 + 纯逻辑）；
> 源码 **8217 行 / 58 文件**（+9 文件 / +278 行）、MainActivity **846**、单测 **20 文件 187 用例**（+2 文件 / +28 例）、baseline **68 不变**；notes 34→35 篇。
```

## 附录 B：现状句与订正条目换下原文（逐字，`b33be04`）

**B1 README「当前阶段」**

```text
- **当前阶段**：**应用版本 1.3.0（最新 tag `v1.3`），迭代至 R74**——R74 修 R73 发现的历史标题数字 id 缺陷（`MediaTitleResolver` 贯通历史/收藏/队列）+ `ui/PlayerDialogs` 648→92 行门面拆解为 6 个对话框实现 + 纯逻辑单测；测试 **20 文件 187 用例**、lint **0 errors / 0 warnings**（baseline 68）、五道门禁 + 冒烟 debug/release 均 12/12；R73 冒烟脚本扩展（S0~S11 + 跨平台化）；R72 工程自动化轮；R69~R71 收尾架构提升三步
```

**B2 ROADMAP「当前状态」**

```text
> 当前状态：**v1.3**（tag v1.3=R63；迭代至 R74；**R74 为历史标题修复 + PlayerDialogs 拆解 + 纯逻辑单测**——`MediaTitleResolver` 贯通历史/收藏/队列、`PlayerDialogs` 648→92 行门面 + 6 实现文件 + 28 条新单测；源码 58 文件 8217 行、单测 20 文件 187 用例、baseline 68 不变）。R62 全仓重审、R63 七批走查（4 P0 + 16 P1 全销 / P2 销 37）、R64 模拟器回归首轮（2 P0 + 1 P1）、R65 全仓走查（1 P2 + 15 P3 全销）、R66 增量定点复核（1 P3 + 2 P4）、R67 接手后独立全仓复核（4 P2 + 4 P3，无 P0/P1；`StateDispatchPolicy` 收口）、R68 文档提升轮（口径复测 + 台账/索引修复）、R69 模拟器冒烟脚本化（`tools/emulator-smoke.ps1` S0~S9 十项断言）、R70 MainActivity 拆解（`ui/LocalLibraryController` + `ui/DownloadController`；1168→844 行）、R71 三内核轮询骨架收口（`kernel/KernelPollingDriver` + 7 条单测；159 用例）、R72 工程自动化轮（分支 CI 门禁五对齐 + `tools/docs-check.ps1` 19 项自检）、R73 冒烟扩展（12 项断言 × 手机/平板/release 三组全绿）、R74 历史标题修复 + PlayerDialogs 拆解（测试 187 用例、双冒烟 12/12）——**不再有未修的代码缺陷**，静态走查已收敛；余项为需真机/Gitee 页面的验证（见 learning/09 §八），R36 真机冒烟部分开放。**versionCode 2→3**：此前停滞 60 个提交，同 versionCode 无法覆盖安装）
```

**B3 09 §一「产品状态」**

```text
| 产品状态 | **v1.3**（tag v1.3），迭代至 **R74**——R51~R57 走查销项序列 + R58 二审收口 + R59/R60 功能闭环 + R61 规划转质量阶段 + R62 全仓重审 + R63 七批走查（4 P0 + 16 P1 全销 / P2 销 37）+ **R64 模拟器回归首次上机（2 P0 + 1 P1）** + **R65 第三次全仓走查（1 P2 + 15 P3 全销，P2 = 重播进度冻结）** + R66 增量定点复核（1 P3 + 2 P4）+ **R67 接手后独立全仓复核（4 P2 + 4 P3，无 P0/P1；`StateDispatchPolicy` 收口 Cast 状态派发）** + **R68 文档提升轮（2026-12-16，纯文档：口径复测 + 台账/索引修复，无代码改动）** + **R69 模拟器冒烟脚本化（2026-12-16，`tools/emulator-smoke.ps1` 十项断言；app 源码零改动）** + **R70 MainActivity 拆解（本地库→`ui/LocalLibraryController`、下载→`ui/DownloadController`；1168→844 行，行为不变，R69 冒烟 10/10 回归）** + **R71 三内核进度轮询骨架收口（`kernel/KernelPollingDriver`，三份复制品合一；行为不变，159 用例 + 冒烟 10/10）** + **R72 工程自动化轮（分支 CI 补 `-Pkernel=ijk` 门禁 + `tools/docs-check.ps1` 19 项自检 + README 瘦身；无 app 源码改动）** + **R73 冒烟扩展（S0~S11 十二项：平板两栏 / release 包 / 历史落盘 / 断点续播 + 脚本跨平台化；无 app 源码改动）** + **R74 历史标题修复（`MediaTitleResolver` 贯通历史/收藏/队列，存量数字标题显示修复）+ `PlayerDialogs` 拆解（648→92 行门面 + 6 实现文件 + 纯逻辑单测 28 例）** |
```

**B4 ROADMAP「待验证」**

```text
- [ ] **待验证**（R64 复核：V-01/V-02'/V-13 需 Gitee 流水线页面，V-06/V-09 需 GMS 真机+Chromecast 仍开放；
  **V-03 ijk 起播 ✅、V-04 平板两栏 ✅**（R64 模拟器实测）；V-05 TV banner 需 TV 镜像、
  V-07/V-08 需 ijk 弱网场景，R65 可用模拟器继续；另有 R64 新候选：平板右栏溢出（P2）、
  onStop 落盘读数（候选 P1），见 notes/r64-emulator-regression.md §三）
```

**B5 09 页首数据口径与增量行（第 4~8 行）**

```text
> 数据口径：**2026-12-18 R74 复测**（代码 **8217 行 / 58 文件**；MainActivity **846 行**；单测 **20 文件 187 用例**；lint baseline **68 处**），
> 已同步 R63~R74 增量（`PollingPolicy` 纯函数收口轮询启停 / 下载对话框异步化 / `layout-sw600dp` 两栏比例修正 / R65 十六项走查修复 / R67 八项复核修复 / R70 MainActivity 拆解 / R71 三内核轮询骨架 `KernelPollingDriver` / R72 文档自检与分支 CI 补齐 / R73 冒烟扩展 S0~S11 十二项 / R74 历史标题解析 `MediaTitleResolver` + `PlayerDialogs` 拆解），
> 演进账本见 §六（拆解轨迹）/ §八（遗留清单）/ 文末迭代记录。
> 适用场景：接手改代码前先看 §二（模块地图）与 §五（测试地图）；查历史决策看 §六（拆解轨迹）与文末笔记索引。
> **行数口径**：`find app/src/main -name "*.kt" | xargs wc -l` 逐文件求和（**物理行，含注释与空行**）。
```

**B6 [r74](r74-player-dialogs-and-titles.md) §四**

```text
- 仍未做：全仓 219 处硬编码中文（日志/异常/用户可见混杂）系统性资源化；Linux 跨平台冒烟实跑；Gitee 流水线实核。
```
