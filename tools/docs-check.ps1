#!/usr/bin/env pwsh
<#
.SYNOPSIS
  R72 文档自检脚本：把 R68 笔记里的手工自检清单固化成一条命令，可本地/CI 复用。

.DESCRIPTION
  检查六类容易漂移的文档口径（全部只读，不改任何文件）：
    1. 全仓 Markdown 本地相对链接可解析（忽略 http/mailto/# 锚点）
    2. notes 索引覆盖：每篇 docs/notes/*.md 都出现在 notes/README 与 learning/09 §七，且 09 篇数与实际一致
    3. 09 数据口径：源码行数/文件数、MainActivity 行数、单测文件数/用例数（取 test-results XML，若已跑过测试）、
       lint baseline 条目数，以及 §一 代码规模/最大文件、§五 测试地图标题
    4. README：无超长单行（默认 ≤400 字符）；测试口径数字与实际一致
    5. 轮次台账一致性：04 最大 R 行 = 09「同步至 Rxx」= CHANGELOG 顶部段（未发版或 vX.Y 版本段）的 Rxx
    6. CI 门禁对齐：MasterPipeline 与 BranchPipeline 都包含门禁五 `-Pkernel=ijk`

.PARAMETER RepoRoot
  仓库根目录；默认取脚本所在目录的上一级（tools/..）。

.PARAMETER MaxReadmeLineLen
  README 单行最大字符数（默认 400）。

.EXAMPLE
  pwsh tools/docs-check.ps1
#>
param(
    [string]$RepoRoot = '',
    [int]$MaxReadmeLineLen = 400
)

$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($RepoRoot)) { $RepoRoot = Split-Path -Parent $PSScriptRoot }
$RepoRoot = (Resolve-Path -LiteralPath $RepoRoot).Path

$script:Pass = 0
$script:Fail = 0
$script:Skip = 0

function Add-Result([string]$status, [string]$name, [string]$detail = '') {
    switch ($status) {
        'PASS' { $script:Pass++ }
        'FAIL' { $script:Fail++ }
        'SKIP' { $script:Skip++ }
    }
    if ($detail) { Write-Host ("[{0}] {1} — {2}" -f $status, $name, $detail) }
    else { Write-Host ("[{0}] {1}" -f $status, $name) }
}

function Read-Text([string]$relativePath) {
    $p = Join-Path $RepoRoot $relativePath
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少文件: $relativePath" }
    return [IO.File]::ReadAllText($p)
}

function Check-Equal([string]$name, [string]$actual, [string]$expected) {
    if ($actual -eq $expected) { Add-Result 'PASS' $name ("实际=$actual") }
    else { Add-Result 'FAIL' $name ("文档记=$expected，实际=$actual") }
}

# ---------- 0. 实际口径采集 ----------

$mainRoot = Join-Path $RepoRoot 'app/src/main/java'
$mainKt = @(Get-ChildItem -LiteralPath $mainRoot -Recurse -Filter '*.kt' -File)
$srcLines = 0
foreach ($f in $mainKt) { $srcLines += (Get-Content -Encoding UTF8 -LiteralPath $f.FullName).Count }
$srcFiles = $mainKt.Count

$mainActivityPath = Join-Path $mainRoot 'com/atomcode/androidplayer/MainActivity.kt'
$mainActivityLines = (Get-Content -Encoding UTF8 -LiteralPath $mainActivityPath).Count

$testRoot = Join-Path $RepoRoot 'app/src/test/java'
$testKt = @(Get-ChildItem -LiteralPath $testRoot -Recurse -Filter '*.kt' -File)
$testFiles = $testKt.Count

# 用例数取 build/test-results 实测（含 Robolectric 多 SDK 展开）；未跑测试时为 $null → SKIP
$testCases = $null
$xmlDir = Join-Path $RepoRoot 'app/build/test-results/testDebugUnitTest'
if (Test-Path -LiteralPath $xmlDir) {
    $xmls = @(Get-ChildItem -LiteralPath $xmlDir -Filter 'TEST-*.xml' -File)
    if ($xmls.Count -gt 0) {
        $testCases = 0
        foreach ($x in $xmls) {
            [xml]$doc = Get-Content -Encoding UTF8 -LiteralPath $x.FullName
            $testCases += [int]$doc.testsuite.tests
        }
    }
}

$baselineXml = Read-Text 'app/lint-baseline.xml'
$baselineCount = [regex]::Matches($baselineXml, '(?s)<issue\s').Count

# ---------- 1. 本地 Markdown 链接 ----------

$mdFiles = @(Get-ChildItem -LiteralPath $RepoRoot -Recurse -Filter '*.md' -File |
    Where-Object { $_.FullName -notmatch '[\\/](\.git|build|\.gradle|\.kotlin)[\\/]' })
$totalLinks = 0
$broken = [System.Collections.Generic.List[string]]::new()
foreach ($f in $mdFiles) {
    $text = [IO.File]::ReadAllText($f.FullName)
    foreach ($m in [regex]::Matches($text, '\[[^\]]*\]\(([^)]+)\)')) {
        $target = $m.Groups[1].Value.Trim()
        if ($target -match '^(https?:|mailto:|#)') { continue }
        $totalLinks++
        $pathPart = $target.Split('#')[0]
        if ([string]::IsNullOrWhiteSpace($pathPart)) { continue }
        $full = Join-Path $f.DirectoryName $pathPart
        if (-not (Test-Path -LiteralPath $full)) {
            $relFile = $f.FullName.Substring($RepoRoot.Length).TrimStart('\', '/')
            $broken.Add("$relFile -> $target")
        }
    }
}
if ($broken.Count -eq 0) {
    Add-Result 'PASS' '本地 Markdown 链接' ("$($mdFiles.Count) 个 md / $totalLinks 条本地链接，0 失效")
} else {
    Add-Result 'FAIL' '本地 Markdown 链接' ("失效 $($broken.Count) 条：" + (($broken | Select-Object -First 5) -join '；'))
}

# ---------- 2. notes 索引覆盖 ----------

$notesDir = Join-Path $RepoRoot 'docs/notes'
$notes = @(Get-ChildItem -LiteralPath $notesDir -Filter '*.md' -File | Where-Object { $_.Name -ne 'README.md' })
$notesReadme = Read-Text 'docs/notes/README.md'
$arch09 = Read-Text 'docs/learning/09-架构总览与模块地图.md'

$missingInNotesIndex = @($notes | Where-Object { $notesReadme -notmatch [regex]::Escape($_.Name) })
$missingIn09 = @($notes | Where-Object { $arch09 -notmatch [regex]::Escape($_.Name) })
if ($missingInNotesIndex.Count -eq 0 -and $missingIn09.Count -eq 0) {
    Add-Result 'PASS' 'notes 索引覆盖' ("$($notes.Count) 篇，notes/README 与 09 §七 均无漏项")
} else {
    Add-Result 'FAIL' 'notes 索引覆盖' ("notes/README 漏 $($missingInNotesIndex.Count) 篇：" +
        (($missingInNotesIndex | ForEach-Object Name) -join ',') + "；09 漏 $($missingIn09.Count) 篇：" +
        (($missingIn09 | ForEach-Object Name) -join ','))
}

$mNotesCount = [regex]::Match($arch09, 'notes/ \*\*(\d+) 篇正文\*\*')
if ($mNotesCount.Success) {
    Check-Equal '09 notes 篇数' $mNotesCount.Groups[1].Value $notes.Count.ToString()
} else {
    Add-Result 'FAIL' '09 notes 篇数' '09 未找到「notes/ **N 篇正文**」口径'
}

# ---------- 3. 09 数据口径 ----------

$mData = [regex]::Match($arch09,
    '数据口径：\*\*[^*]*\*\*（代码 \*\*(\d+) 行 / (\d+) 文件\*\*；MainActivity \*\*(\d+) 行\*\*；单测 \*\*(\d+) 文件 (\d+) 用例\*\*；lint baseline \*\*(\d+) 处\*\*')
if (-not $mData.Success) {
    Add-Result 'FAIL' '09 数据口径行' '未匹配到「数据口径：**…**（代码 **N 行 / N 文件**；MainActivity **N 行**；单测 **N 文件 N 用例**；lint baseline **N 处**）」'
} else {
    Check-Equal '09 口径·源码行数' $srcLines.ToString() $mData.Groups[1].Value
    Check-Equal '09 口径·源码文件数' $srcFiles.ToString() $mData.Groups[2].Value
    Check-Equal '09 口径·MainActivity 行数' $mainActivityLines.ToString() $mData.Groups[3].Value
    Check-Equal '09 口径·单测文件数' $testFiles.ToString() $mData.Groups[4].Value
    if ($null -ne $testCases) {
        Check-Equal '09 口径·单测用例数' $testCases.ToString() $mData.Groups[5].Value
    } else {
        Add-Result 'SKIP' '09 口径·单测用例数' '未找到 app/build/test-results/testDebugUnitTest/TEST-*.xml，先跑 testDebugUnitTest 再复核'
    }
    Check-Equal '09 口径·lint baseline' $baselineCount.ToString() $mData.Groups[6].Value
}

$mScale = [regex]::Match($arch09, '(?m)^\| 代码规模 \| Kotlin \*\*(\d+) 行 / (\d+) 文件\*\*')
if ($mScale.Success) {
    Check-Equal '09 §一 代码规模行数' $srcLines.ToString() $mScale.Groups[1].Value
    Check-Equal '09 §一 代码规模文件数' $srcFiles.ToString() $mScale.Groups[2].Value
} else {
    Add-Result 'FAIL' '09 §一 代码规模' '未匹配到「| 代码规模 | Kotlin **N 行 / N 文件**」'
}

$mMax = [regex]::Match($arch09, '(?m)^\| 最大文件 \| .MainActivity. (\d+) 行')
if ($mMax.Success) {
    Check-Equal '09 §一 最大文件·MainActivity' $mainActivityLines.ToString() $mMax.Groups[1].Value
} else {
    Add-Result 'FAIL' '09 §一 最大文件' '未匹配到「| 最大文件 | `MainActivity` N 行」'
}

$mTestMap = [regex]::Match($arch09, '## 五、测试地图（(\d+) 文件 / (\d+) 用例')
if ($mTestMap.Success) {
    Check-Equal '09 §五 测试地图·文件数' $testFiles.ToString() $mTestMap.Groups[1].Value
    if ($null -ne $testCases) {
        Check-Equal '09 §五 测试地图·用例数' $testCases.ToString() $mTestMap.Groups[2].Value
    } else {
        Add-Result 'SKIP' '09 §五 测试地图·用例数' '无 test-results XML'
    }
} else {
    Add-Result 'FAIL' '09 §五 测试地图标题' '未匹配到「## 五、测试地图（N 文件 / N 用例」'
}

# ---------- 4. README 行宽与测试口径 ----------

$readmeLines = [IO.File]::ReadAllLines((Join-Path $RepoRoot 'README.md'))
$maxLen = 0; $maxLineNo = 0
for ($i = 0; $i -lt $readmeLines.Count; $i++) {
    if ($readmeLines[$i].Length -gt $maxLen) { $maxLen = $readmeLines[$i].Length; $maxLineNo = $i + 1 }
}
if ($maxLen -le $MaxReadmeLineLen) {
    Add-Result 'PASS' 'README 行宽' ("最长第 $maxLineNo 行 = $maxLen 字符（上限 $MaxReadmeLineLen）")
} else {
    Add-Result 'FAIL' 'README 行宽' ("第 $maxLineNo 行 = $maxLen 字符，超过上限 $MaxReadmeLineLen")
}

$readmeText = [IO.File]::ReadAllText((Join-Path $RepoRoot 'README.md'))
$mReadmeTests = [regex]::Match($readmeText, '\*\*(\d+) 文件 (\d+) 用例\*\*')
if (-not $mReadmeTests.Success) {
    Add-Result 'FAIL' 'README 测试口径' 'README 未找到「**N 文件 N 用例**」'
} else {
    Check-Equal 'README 测试·文件数' $testFiles.ToString() $mReadmeTests.Groups[1].Value
    if ($null -ne $testCases) {
        Check-Equal 'README 测试·用例数' $testCases.ToString() $mReadmeTests.Groups[2].Value
    } else {
        Add-Result 'SKIP' 'README 测试·用例数' '无 test-results XML'
    }
}

# ---------- 5. 轮次台账一致性 ----------

$plan04 = Read-Text 'docs/learning/04-10轮学习迭代计划.md'
$changelog = Read-Text 'CHANGELOG.md'

$r04 = 0
foreach ($m in [regex]::Matches($plan04, '(?m)^\| R(\d+) \|')) {
    $v = [int]$m.Groups[1].Value
    if ($v -gt $r04) { $r04 = $v }
}
$mSync = [regex]::Match($arch09, '同步至 R(\d+)')
$mChg = [regex]::Match($changelog, '(?m)^## (?:未发版|v[\d.]+)（R(\d+)')

$latest04 = if ($r04 -gt 0) { "R$r04" } else { '(未找到)' }
$latest09 = if ($mSync.Success) { "R$($mSync.Groups[1].Value)" } else { '(未找到)' }
$latestChg = if ($mChg.Success) { "R$($mChg.Groups[1].Value)" } else { '(未找到)' }
if ($r04 -gt 0 -and $latest04 -eq $latest09 -and $latest09 -eq $latestChg) {
    Add-Result 'PASS' '轮次台账一致性' ("04 最大=$latest04，09 同步=$latest09，CHANGELOG 顶部=$latestChg")
} else {
    Add-Result 'FAIL' '轮次台账一致性' ("04 最大=$latest04，09 同步=$latest09，CHANGELOG 顶部=$latestChg")
}

# ---------- 6. CI 门禁对齐 ----------

$masterYml = Read-Text '.workflow/MasterPipeline.yml'
$branchYml = Read-Text '.workflow/BranchPipeline.yml'
$masterIjk = $masterYml -match 'assembleRelease\s+-Pkernel=ijk'
$branchIjk = $branchYml -match 'assembleRelease\s+-Pkernel=ijk'
if ($masterIjk -and $branchIjk) {
    Add-Result 'PASS' 'CI 门禁对齐' 'MasterPipeline 与 BranchPipeline 均含门禁五 -Pkernel=ijk'
} else {
    Add-Result 'FAIL' 'CI 门禁对齐' ("MasterPipeline 含 ijk 门禁=$masterIjk；BranchPipeline 含 ijk 门禁=$branchIjk")
}

# ---------- 汇总 ----------

Write-Host ''
Write-Host ("===== docs-check 结果: PASS={0} FAIL={1} SKIP={2} =====" -f $script:Pass, $script:Fail, $script:Skip)
if ($script:Fail -gt 0) { exit 1 }
exit 0