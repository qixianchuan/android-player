#requires -Version 7.0
<#
.SYNOPSIS
  AndroidPlayer 模拟器冒烟脚本（R69 建立，R73/R78 扩展，R79 完成 B2）：把 R64/R65 的手工上机验证固化为一条命令。

.DESCRIPTION
  一条命令跑完：启动/复用 AVD → 安装 APK → 清数据并预授权限 → 冷启动（记录 am start TotalTime）
  → 主界面布局断言（含 R64-F-3 localList 高度回归 + 平板/TV/横屏两栏不重叠校验）→ 刷新本地库并点播自带 20s 测试片
  → Media3 分支：media_session 断言 PLAYING 且进度推进 → HOME 后台播放仍推进并返回前台
  → 媒体键暂停/恢复 → HOME 落盘 + force-stop 杀进程 + 重启验证历史与断点仍在（R73）
  → 刷新本地库点播验证断点续播（R73）→ 明文 HTTP（本机临时 Python 服务器 + 10.0.2.2）/ HLS 轨道切换 / 小窗循环（R79）
  → 无崩溃扫描 → TV 模拟器追加 Leanback 入口 + 遥控器 OK 键断言（R78）
  → 证据归档到 build/emulator-smoke/<时间戳>/（gitignored）。
  任一断言失败退出码为 1，全过为 0。

  R78 双内核 / TV 扩面：
  - APK 内是否含 libijk*.so 自动判定内核；ijk 包无 MediaSession，走精简分支：
    起播/暂停/恢复/播完用 logcat 原生标记（FFP_MSG_VIDEO_RENDERING_START / ijkmp_pause / ijkmp_start /
    FFP_MSG_COMPLETED）验证进度确实走完 20s 样片（S0~S8，9 项）。
  - 运行在 Android TV 镜像（feature android.software.leanback）时，S4 校验横屏两栏（layout-land），
    走 TV 精简分支（S0~S8，9 项）：S6 本地播放后追加 S7「Leanback 入口可解析 + 遥控器 OK 键暂停/恢复」。
  - 手机 / 平板 Media3 全量分支 R79 起为 S0~S14（15 项）：在 S0~S10 基础上追加
    S11 明文 HTTP 起播（需本机 python3/python/py -3 启动临时静态服务器，URL 走 10.0.2.2）、
    S12 HLS 轨道对话框（内置 HLS 测试流，校验不同分辨率 + 选档后恢复 PLAYING）、
    S13 小窗循环（开小窗 → HOME 悬浮窗保留且 PLAYING → 点小窗回主界面且 playerView 复位）。

  跨平台（R73）：pwsh 7 在 Windows / Linux（macOS 未验证）均可运行——adb/emulator/gradlew 按平台取后缀，
  AVD 目录分别取 %USERPROFILE%\.android / $HOME/.android；adb 路径用 Join-Path 拼接。

  环境事实（R64/R65 沉淀，脚本已内建）：
  - 无窗口跑法：-no-window -gpu host -no-snapshot-save（swiftshader 的 c2 解码会挂起，别用）；
  - 每次先 am force-stop 再单次启动（反复 am start 会叠多个 MainActivity 实例，制造假象）；
  - 会话状态按 package=com.atomcode.androidplayer 过滤，不取 dumpsys 的第一条；
  - 本地列表冷启动为空是设计，脚本会先点「本地」刷新再找条目；
  - 模拟器上 PlayerView(SurfaceView) 播放时截图是黑帧（合成缺陷），故播放判定走
    media_session 状态 + 进度推进，不靠截图。

.PARAMETER Avd
  要启动的 AVD 名，默认 ap_phone_api35（Pixel 6 / API 35）。已有模拟器在线时直接复用。
  平板两栏校验用 ap_tablet_sw600dp；Android TV 镜像用 ap_tv_api34（sw540dp，命中 layout-land 两栏 + TV 分支）。

.PARAMETER Serial
  仅允许指定标准模拟器 adb serial（如 emulator-5554）；不传则自动选第一台在线模拟器或启动 -Avd。

.PARAMETER Apk
  指定 APK 路径；不传用 app/build/outputs/apk/debug/app-debug.apk（媒体 3 内核的 debug 包）。

.PARAMETER Build
  先跑 gradlew :app:assembleDebug 再测（默认：APK 不存在时才构建）。

.PARAMETER KeepEmulator
  测完不关掉模拟器（默认：仅当脚本自己启动的模拟器会被 adb emu kill 正常关闭）。

.PARAMETER KeepAppData
  安装冲突时停止，不卸载；首次启动与 S13 均不清数据。已有播放历史可能影响断点断言；仍会授权和写入测试历史。

.PARAMETER SdkDir / ArtifactsDir / BootTimeoutSec
  SDK 目录（默认读 local.properties）、证据目录、等待开机超时（秒）。

.NOTES
  Media3 手机 / 平板：S0~S14（15 项；S11~S13 为 R79 B2：明文 HTTP / HLS 轨道 / 小窗循环，需本机 Python）。
  ijk 内核（无 MediaSession）：自动走精简分支 S0~S8（9 项：安装/布局/本地刷新/原生渲染起播/暂停恢复与播完/无崩溃）。
  Android TV 镜像（Media3）：走 TV 精简分支 S0~S8（9 项；S4 校验 layout-land 两栏、S7 验 Leanback 入口与遥控器 OK 键）。
  Cast 真机投屏、弱网仍是手工验证项（见 09 §八）。

.EXAMPLE
  pwsh tools/emulator-smoke.ps1
  pwsh tools/emulator-smoke.ps1 -Build -KeepEmulator
  pwsh tools/emulator-smoke.ps1 -Avd ap_tablet_sw600dp
  pwsh tools/emulator-smoke.ps1 -Avd ap_tv_api34
  pwsh tools/emulator-smoke.ps1 -Apk app/build/outputs/apk/release/app-release.apk
#>
[CmdletBinding()]
param(
    [string]$Avd = 'ap_phone_api35',
    [ValidatePattern('\Aemulator-[0-9]+\z')]
    [string]$Serial = '',
    [string]$Apk = '',
    [switch]$Build,
    [switch]$KeepEmulator,
    [switch]$KeepAppData,
    [string]$SdkDir = '',
    [string]$ArtifactsDir = '',
    [int]$BootTimeoutSec = 180
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
# R73：统一 UTF-8 控制台/管道编码——adb exec-out 的 UI XML 含中文，Windows 默认代码页会误解码导致 [xml] 解析失败
try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $OutputEncoding = [System.Text.Encoding]::UTF8
} catch { }

$Pkg = 'com.atomcode.androidplayer'
$Activity = "$Pkg/.MainActivity"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$ExeSuffix = if ($IsWindows) { '.exe' } else { '' }
$GradlewName = if ($IsWindows) { 'gradlew.bat' } else { 'gradlew' }
$Stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
if (-not $ArtifactsDir) { $ArtifactsDir = Join-Path (Join-Path (Join-Path $RepoRoot 'build') 'emulator-smoke') $Stamp }
New-Item -ItemType Directory -Force -Path $ArtifactsDir | Out-Null
$SampleMp4 = Join-Path $PSScriptRoot 'smoke-sample.mp4'
$DeviceMp4 = 'androidplayer-smoke.mp4'
$DeviceMp4Path = "/sdcard/Movies/$DeviceMp4"
$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)

$script:Adb = $null
$script:Serial = $Serial
$script:EmulatorProc = $null
$script:Results = [System.Collections.Generic.List[object]]::new()
$script:LastApk = ''
$script:HttpServerProc = $null

function Write-Log([string]$msg) {
    Write-Host ("[{0}] {1}" -f (Get-Date -Format 'HH:mm:ss'), $msg) -ForegroundColor DarkGray
}

function Add-Result([string]$id, [string]$name, [bool]$ok, [string]$detail) {
    $res = if ($ok) { 'PASS' } else { 'FAIL' }
    $script:Results.Add([pscustomobject]@{ Id = $id; Step = $name; Result = $res; Detail = $detail })
    $color = if ($ok) { 'Green' } else { 'Red' }
    Write-Host ("  [{0}] {1} {2} — {3}" -f $res, $id, $name, $detail) -ForegroundColor $color
}

function Resolve-SdkDir([string]$Given) {
    $cands = [System.Collections.Generic.List[string]]::new()
    if ($Given) { $cands.Add($Given) }
    $lp = Join-Path $RepoRoot 'local.properties'
    if (Test-Path -LiteralPath $lp) {
        $line = Get-Content -LiteralPath $lp | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($line) {
            $raw = ($line -replace '^\s*sdk\.dir\s*=\s*', '').Trim()
            $raw = $raw -replace '\\\\', '\' -replace '\\:', ':' -replace '\\=', '='
            $cands.Add($raw)
        }
    }
    if ($env:ANDROID_HOME) { $cands.Add($env:ANDROID_HOME) }
    if ($env:ANDROID_SDK_ROOT) { $cands.Add($env:ANDROID_SDK_ROOT) }
    if ($IsWindows) {
        if ($env:LOCALAPPDATA) { $cands.Add((Join-Path $env:LOCALAPPDATA 'Android\Sdk')) }
    } elseif ($HOME) {
        $cands.Add((Join-Path $HOME 'Android/Sdk'))
    }
    foreach ($c in $cands) {
        if ($c -and (Test-Path -LiteralPath (Join-Path (Join-Path $c 'platform-tools') "adb$ExeSuffix"))) {
            return (Resolve-Path -LiteralPath $c).Path
        }
    }
    throw '找不到 Android SDK（local.properties sdk.dir / ANDROID_HOME）'
}

function Invoke-Adb {
    & $script:Adb -s $script:Serial @args
}

function Adb-Shell([string]$Command) {
    (& $script:Adb -s $script:Serial shell $Command 2>&1 | Out-String).Trim()
}

function Get-EmulatorSerials {
    $lines = & $script:Adb devices 2>$null
    return @($lines | Select-String -Pattern '^(emulator-\d+)\s+device' | ForEach-Object { $_.Matches[0].Groups[1].Value })
}

function Wait-EmulatorBoot([string]$Ser, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $bc = ((& $script:Adb -s $Ser shell getprop sys.boot_completed 2>$null) -join '').Trim()
        if ($bc -eq '1') {
            $ba = ((& $script:Adb -s $Ser shell getprop init.svc.bootanim 2>$null) -join '').Trim()
            if ($ba -eq 'stopped' -or -not $ba) { return $true }
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

function Initialize-Device {
    # 解锁 + 常亮 + 关闭动画（减少 uiautomator 取 dump 时的空闲态抖动）
    Invoke-Adb shell input keyevent 82 | Out-Null
    Invoke-Adb shell wm dismiss-keyguard | Out-Null
    Invoke-Adb shell svc power stayon true | Out-Null
    foreach ($k in 'window_animation_scale', 'transition_animation_scale', 'animator_duration_scale') {
        Invoke-Adb shell settings put global $k 0 | Out-Null
    }
}

function Resolve-Apk {
    if ($Apk) {
        if (-not (Test-Path -LiteralPath $Apk)) { throw "APK 不存在: $Apk" }
        return (Resolve-Path -LiteralPath $Apk).Path
    }
    $default = Join-Path $RepoRoot 'app/build/outputs/apk/debug/app-debug.apk'
    $needBuild = $Build -or (-not (Test-Path -LiteralPath $default))
    if ($needBuild) {
        $gradlew = Join-Path $RepoRoot $GradlewName
        $gradleArgs = @('-p', $RepoRoot, ':app:assembleDebug', '--console=plain')
        Write-Log ("构建: gradlew " + ($gradleArgs -join ' '))
        $out = & $gradlew @gradleArgs 2>&1
        $code = $LASTEXITCODE
        [IO.File]::WriteAllText((Join-Path $ArtifactsDir 'gradle-build.log'), (($out | Out-String)), $Utf8NoBom)
        if ($code -ne 0) { throw "assembleDebug 失败（exit=$code，见 gradle-build.log）" }
    }
    if (-not (Test-Path -LiteralPath $default)) { throw "APK 不存在: $default" }
    return $default
}

# R78：APK 内核判定不靠文件名（debug ijk 的 versionName 无 -ijk 后缀）——直接看 zip 里有没有 libijk*.so。
# media3 包 packaging.jniLibs.excludes 排除了 libijk*.so；ijk 包三种 ABI 的 so 都在。
function Test-IjkApk([string]$Path) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
        $hit = @($zip.Entries | Where-Object { $_.FullName -match '^lib/[^/]+/libijk.*\.so$' })
        return ($hit.Count -gt 0)
    } finally {
        $zip.Dispose()
    }
}

# R78：ijk 无 MediaSession，且 uiautomator 在 SurfaceView 持续渲染时经常拿不到空闲态（ERROR: could not get idle state，
# dump 文件停留在上一帧）。起播/暂停/恢复/播完一律用 ijk native 日志标记；按钮坐标用点播前稳定 dump 的节点 bounds。
function Wait-LogcatPattern([string]$Pattern, [int]$TimeoutSec = 12) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $log = ((& $script:Adb -s $script:Serial logcat -d -v brief 2>$null) -join "`n")
        if ($log -match $Pattern) { return $true }
        Start-Sleep -Milliseconds 400
    }
    return $false
}

function Get-UiXml {
    $last = $null
    for ($i = 1; $i -le 5; $i++) {
        try {
            # 先删旧文件：播放中 uiautomator 常报 ERROR: could not get idle state，旧 dump 会被误当新树
            Invoke-Adb shell 'rm -f /sdcard/uidump.xml' *> $null
            $dump = ((Invoke-Adb shell uiautomator dump /sdcard/uidump.xml 2>&1) -join "`n")
            if ($dump -match 'ERROR' -or $dump -notmatch 'dumped to') {
                $last = ($dump -replace '\s+', ' ').Trim()
                Start-Sleep -Milliseconds 500
                continue
            }
            $raw = ((& $script:Adb -s $script:Serial exec-out cat /sdcard/uidump.xml 2>$null) -join "`n")
            if ($raw -match '<hierarchy') { return [xml]$raw }
            $last = 'uidump.xml 无 hierarchy'
        } catch { $last = $_.Exception.Message }
        Start-Sleep -Milliseconds 500
    }
    throw "uiautomator dump 失败: $last"
}

# 留证场景（播放/暂停中 SurfaceView 会让 uiautomator 偶发拿不到 idle）：失败则复用最近一次成功树
function Get-UiXmlBestEffort {
    try { return Get-UiXml } catch {
        Write-Log ("uiautomator 取不到 idle，本次 UI 留证跳过: {0}" -f $_.Exception.Message)
        return $null
    }
}

# 轨道对话框是独立窗口（AppCompat AlertDialog）；对话框打开时应用窗口数 2、关闭后回到 1
function Get-AppWindowCount {
    $w = ((& $script:Adb -s $script:Serial shell dumpsys window 2>$null) -join "`n")
    return ([regex]::Matches($w, 'Window #\d+: WindowStateAnimator\{[^\n]*com\.atomcode\.androidplayer[^\n]*\}')).Count
}

function Wait-AppWindowCount([int]$Expected, [int]$TimeoutSec = 5) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if ((Get-AppWindowCount) -eq $Expected) { return $true }
        Start-Sleep -Milliseconds 300
    }
    return $false
}

function Save-UiXml($Doc, [string]$Name) {
    if ($null -eq $Doc) { return }
    [IO.File]::WriteAllText((Join-Path $ArtifactsDir $Name), $Doc.OuterXml, $Utf8NoBom)
}

function Find-ById($Doc, [string]$Id) {
    foreach ($n in $Doc.SelectNodes('//node')) {
        if (([string]$n.'resource-id').EndsWith(":id/$Id")) { return $n }
    }
    return $null
}

function Find-ByText($Doc, [string]$Pattern) {
    foreach ($n in $Doc.SelectNodes('//node')) {
        if ([string]$n.text -match $Pattern) { return $n }
    }
    return $null
}

function Get-NodeCenter($Node) {
    if ($null -eq $Node) { return $null }
    if (([string]$Node.bounds) -match '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$') {
        return @(
            [int](([int]$Matches[1] + [int]$Matches[3]) / 2),
            [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
        )
    }
    return $null
}

function Get-NodeSize($Node) {
    if ($null -eq $Node) { return $null }
    if (([string]$Node.bounds) -match '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$') {
        return @(([int]$Matches[3] - [int]$Matches[1]), ([int]$Matches[4] - [int]$Matches[2]))
    }
    return $null
}

function Get-NodeRect($Node) {
    if ($null -eq $Node) { return $null }
    if (([string]$Node.bounds) -match '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$') {
        return [pscustomobject]@{
            Left   = [int]$Matches[1]
            Top    = [int]$Matches[2]
            Right  = [int]$Matches[3]
            Bottom = [int]$Matches[4]
        }
    }
    return $null
}

function Invoke-TapNode($Node) {
    $c = Get-NodeCenter $Node
    if ($null -eq $c) { throw '节点没有 bounds，无法点击' }
    Invoke-Adb shell input tap $c[0] $c[1] | Out-Null
    return $c
}

function Get-MediaState {
    $ms = ((& $script:Adb -s $script:Serial shell dumpsys media_session 2>$null) -join "`n")
    $lines = $ms -split "`r?`n"
    $inApp = $false
    for ($i = 0; $i -lt $lines.Length; $i++) {
        $l = $lines[$i]
        if ($l -match 'package=com\.atomcode\.androidplayer') { $inApp = $true; continue }
        if ($inApp -and $l -match 'state=PlaybackState \{state=([A-Z]+)\((\d+)\), position=(-?\d+)') {
            return [pscustomobject]@{
                State    = $Matches[1]
                Code     = [int]$Matches[2]
                Position = [long]$Matches[3]
                Raw      = $l.Trim()
            }
        }
        if ($inApp -and $l -match '^\s*(Media session|Sessions Stack|volume)') { $inApp = $false }
    }
    return $null
}

function Format-MediaState($s) {
    if ($null -eq $s) { return '未找到该 App 的 media_session' }
    return ("{0}({1}) pos={2}ms" -f $s.State, $s.Code, $s.Position)
}

function Wait-MediaState([string[]]$Want, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $s = Get-MediaState
        if ($null -ne $s -and ($Want -contains $s.State)) { return $s }
        Start-Sleep -Milliseconds 500
    }
    return $null
}

# media_session 的 PlaybackState 位置不是逐帧刷新的：实测 ExoPlayer/MediaSession 约每 3s 才推一次
# （position + updated 同步变化）。所以「进度推进」必须轮询等它变，而不是固定 sleep 1.5s 后读一次。
function Wait-PositionAdvance([long]$From, [int]$TimeoutSec = 7) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $s = Get-MediaState
        if ($null -ne $s -and $s.State -eq 'PLAYING' -and $s.Position -gt $From) { return $s }
        Start-Sleep -Milliseconds 400
    }
    return $null
}

function Wait-ResumedActivity([string]$TimeoutSec = 8) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $d = ((& $script:Adb -s $script:Serial shell dumpsys activity activities 2>$null) -join "`n")
        if ($d -match 'topResumedActivity=.*com\.atomcode\.androidplayer/\.MainActivity') { return $true }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

# R78：TV 上 Activity 回到前台 ≠ 窗口拿到焦点；焦点未落定时注入按键会被系统丢掉（S8 首次 TV 实跑复现）。
function Wait-WindowFocused([int]$TimeoutSec = 8) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        # Android 15 起 `dumpsys window windows` 不再输出 mCurrentFocus，直接从 `dumpsys window` 读
        $d = ((& $script:Adb -s $script:Serial shell dumpsys window 2>$null) -join "`n")
        if ($d -match 'mCurrentFocus=.*com\.atomcode\.androidplayer/[^\s}]*MainActivity') { return $true }
        Start-Sleep -Milliseconds 300
    }
    return $false
}

# ---------- R79（B2）辅助：小窗 / 控制器横滚 / 临时 HTTP 服务器 / 重启 ----------

# 悬浮窗由 FloatWindowController 固定 320x180dp、Gravity TOP|END、x=16dp、y=96dp；按屏幕尺寸与密度算中心点
function Get-OverlayTapPoint {
    $sizeText = Adb-Shell 'wm size'
    $ms = [regex]::Matches($sizeText, '(\d+)x(\d+)')
    if ($ms.Count -eq 0) { throw "wm size 解析失败: $sizeText" }
    $lastSize = $ms[$ms.Count - 1]
    $screenW = [int]$lastSize.Groups[1].Value
    $densityText = Adb-Shell 'wm density'
    $dm = [regex]::Matches($densityText, '(\d+)')
    if ($dm.Count -eq 0) { throw "wm density 解析失败: $densityText" }
    $density = [int]$dm[$dm.Count - 1].Groups[1].Value
    $scale = $density / 160.0
    $winW = [int][Math]::Round(320 * $scale)
    $winH = [int][Math]::Round(180 * $scale)
    $marginX = [int][Math]::Round(16 * $scale)
    $top = [int][Math]::Round(96 * $scale)
    return @(
        [int]($screenW - $marginX - $winW / 2),
        [int]($top + $winH / 2)
    )
}

function Test-FloatOverlay {
    $w = ((& $script:Adb -s $script:Serial shell dumpsys window 2>$null) -join "`n")
    return ($w -match 'Sys\d+:com\.atomcode\.androidplayer/' -or $w -match 'mAlertWindowSurfaces=\{[^}]*com\.atomcode\.androidplayer')
}

function Wait-FloatOverlay([bool]$Present, [int]$TimeoutSec = 6) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if ((Test-FloatOverlay) -eq $Present) { return $true }
        Start-Sleep -Milliseconds 400
    }
    return $false
}

# 控制栏第二行是 HorizontalScrollView：小窗按钮在手机竖屏默认藏在右侧，先横向滑动直到节点进入无障碍树
function Find-ControllerButton([string]$Id, [int]$MaxScrolls = 4) {
    $doc = Get-UiXml
    $node = Find-ById $doc $Id
    if ($null -ne $node) {
        $r = Get-NodeRect $node
        if ($null -ne $r -and ($r.Right - $r.Left) -gt 0 -and ($r.Bottom - $r.Top) -gt 0) { return $node }
    }
    if ($null -eq (Find-ById $doc 'bottomBar')) {
        $pc = Find-ById $doc 'playerContainer'
        if ($null -ne $pc) {
            Invoke-TapNode $pc | Out-Null
            Start-Sleep -Milliseconds 600
            $doc = Get-UiXml
            $node = Find-ById $doc $Id
            if ($null -ne $node) {
                $r = Get-NodeRect $node
                if ($null -ne $r -and ($r.Right - $r.Left) -gt 0) { return $node }
            }
        }
    }
    for ($i = 0; $i -lt $MaxScrolls; $i++) {
        $sv = $null
        foreach ($n in $doc.SelectNodes('//node')) {
            if (([string]$n.class -eq 'android.widget.HorizontalScrollView') -and ([string]$n.scrollable -eq 'true')) {
                $sv = $n
                break
            }
        }
        if ($null -eq $sv) { break }
        $r = Get-NodeRect $sv
        if ($null -eq $r) { break }
        $y = [int](($r.Top + $r.Bottom) / 2)
        $x1 = $r.Right - [int](($r.Right - $r.Left) * 0.15)
        $x2 = $r.Left + [int](($r.Right - $r.Left) * 0.15)
        Invoke-Adb shell input swipe $x1 $y $x2 $y 300 | Out-Null
        Start-Sleep -Milliseconds 600
        $doc = Get-UiXml
        $node = Find-ById $doc $Id
        if ($null -ne $node) {
            $nr = Get-NodeRect $node
            if ($null -ne $nr -and ($nr.Right - $nr.Left) -gt 0) { return $node }
        }
    }
    throw "控制器中未找到按钮 $Id（已尝试横向滚动 $MaxScrolls 次）"
}

function Resolve-Python {
    if ($IsWindows) {
        $py = Get-Command 'py' -ErrorAction SilentlyContinue
        if ($null -ne $py -and $py.Source -and (Test-Path -LiteralPath $py.Source)) {
            return @{ Exe = $py.Source; Prefix = @('-3') }
        }
    }
    foreach ($name in 'python3', 'python') {
        $cmd = Get-Command $name -ErrorAction SilentlyContinue
        if ($null -ne $cmd -and $cmd.Source -and (Test-Path -LiteralPath $cmd.Source)) {
            return @{ Exe = $cmd.Source; Prefix = @() }
        }
    }
    throw '找不到 python3 / python（或 Windows py -3）：S11 明文 HTTP 冒烟需要本机 Python 启动临时静态服务器'
}

function Start-SmokeHttpServer([string]$Directory) {
    $py = Resolve-Python
    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $port = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port
    $listener.Stop()

    $outLog = Join-Path $ArtifactsDir 'http-server.out.log'
    $errLog = Join-Path $ArtifactsDir 'http-server.err.log'
    $dirArg = if ($Directory -match '\s') { '"' + $Directory + '"' } else { $Directory }
    $argList = @()
    if ($py.Prefix.Count -gt 0) { $argList += $py.Prefix }
    $argList += @('-u', '-m', 'http.server', "$port", '--bind', '127.0.0.1', '--directory', $dirArg)
    $spArgs = @{
        FilePath               = $py.Exe
        ArgumentList           = $argList
        PassThru               = $true
        RedirectStandardOutput = $outLog
        RedirectStandardError  = $errLog
    }
    if ($IsWindows) { $spArgs['WindowStyle'] = 'Hidden' }
    $proc = Start-Process @spArgs
    $deadline = (Get-Date).AddSeconds(8)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) { throw "临时 HTTP 服务器提前退出（exit=$($proc.ExitCode)，见 http-server.err.log）" }
        try {
            $client = [System.Net.Sockets.TcpClient]::new()
            $client.Connect('127.0.0.1', $port)
            $client.Close()
            $ready = $true
            break
        } catch { Start-Sleep -Milliseconds 300 }
    }
    if (-not $ready) {
        try { Stop-Process -Id $proc.Id -Force } catch { }
        throw "临时 HTTP 服务器未在 8s 内监听端口 $port"
    }
    return [pscustomobject]@{ Process = $proc; Port = $port; ErrLog = $errLog; OutLog = $outLog }
}

function Stop-SmokeHttpServer {
    if ($null -ne $script:HttpServerProc) {
        try {
            if (-not $script:HttpServerProc.HasExited) {
                Stop-Process -Id $script:HttpServerProc.Id -Force
            }
        } catch { }
        $script:HttpServerProc = $null
    }
}

# Start-Process 重定向的日志文件仍被 python 持有写句柄，读取必须共享 ReadWrite
function Read-SharedText([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return '' }
    $fs = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        $sr = [IO.StreamReader]::new($fs)
        try { return $sr.ReadToEnd() } finally { $sr.Dispose() }
    } finally { $fs.Dispose() }
}

# 安装冲突和多次冷启共用保留策略，不能仅在第一次清场时检查开关。
function Install-SmokeApk([string]$Path) {
    $out = ((Invoke-Adb install -r -t $Path 2>&1) -join "`n")
    if ($out -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|INSTALL_FAILED_VERSION_DOWNGRADE') {
        if ($KeepAppData) { throw "-KeepAppData 禁止卸载旧包，安装已中止: $out" }
        Write-Log '安装冲突，尝试卸载旧包后重装'
        Invoke-Adb uninstall $Pkg *> $null
        $out = ((Invoke-Adb install -r -t $Path 2>&1) -join "`n")
    }
    if ($out -notmatch '(?m)^Success\s*$') { throw "adb install 失败: $out" }
}

function Reset-SmokeAppData {
    if ($KeepAppData) { return }
    $out = Adb-Shell "pm clear $Pkg"
    if ($out -cne 'Success') { throw "pm clear 失败，不能假定测试初始状态干净: $out" }
}

function Test-TrackChoices([string[]]$Labels) {
    $sizes = @($Labels | Where-Object { $_ -match '^\d+x\d+$' } | Sort-Object -Unique)
    return $Labels.Count -ge 3 -and $sizes.Count -ge 2
}

function Test-SampleGet([string]$LogText, [string]$FileName) {
    # Python http.server 的访问日志：必须是完整样片路径且响应成功，不能把 404 当作证据。
    return $LogText -cmatch ('(?m)"GET /' + [regex]::Escape($FileName) + ' HTTP/\d+\.\d+" (?:200|206)\s')
}

function Start-AppFresh([switch]$ClearData) {
    Invoke-Adb shell am force-stop $Pkg | Out-Null
    if ($ClearData -and -not $KeepAppData) {
        Reset-SmokeAppData
        foreach ($perm in 'android.permission.READ_MEDIA_VIDEO', 'android.permission.POST_NOTIFICATIONS') {
            try { Invoke-Adb shell pm grant $Pkg $perm *> $null } catch { }
        }
        try { Invoke-Adb shell appops set $Pkg SYSTEM_ALERT_WINDOW allow *> $null } catch { }
    }
    Start-Sleep -Milliseconds 400
    $out = ((Invoke-Adb shell am start -W -n $Activity 2>&1) | Out-String)
    if ($out -notmatch 'Status: ok') { throw "重启失败: $out" }
    if (-not (Wait-ResumedActivity 10)) { throw '重启后 10s 内未见 MainActivity 前台' }
    Start-Sleep -Seconds 2
    return Get-UiXml
}

function Wait-TracksDialog([int]$TimeoutSec = 10) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $d = Get-UiXml
            $title = Find-ById $d 'alertTitle'
            if ($null -ne $title -and [string]$title.text -eq '轨道') { return $d }
        } catch { }
        Start-Sleep -Milliseconds 400
    }
    return $null
}

function Save-Screenshot([string]$Name) {
    $path = Join-Path $ArtifactsDir $Name
    Start-Process -FilePath $script:Adb -ArgumentList @('-s', $script:Serial, 'exec-out', 'screencap', '-p') `
        -RedirectStandardOutput $path -NoNewWindow -Wait | Out-Null
    return $path
}

function Save-Diagnostics {
    try {
        $ms = ((& $script:Adb -s $script:Serial shell dumpsys media_session 2>$null) -join "`n")
        [IO.File]::WriteAllText((Join-Path $ArtifactsDir 'media_session.txt'), $ms, $Utf8NoBom)
        $act = ((& $script:Adb -s $script:Serial shell dumpsys activity activities 2>$null) -join "`n")
        [IO.File]::WriteAllText((Join-Path $ArtifactsDir 'activity.txt'), $act, $Utf8NoBom)
    } catch { }
}

function Get-LogcatText {
    $log = ((& $script:Adb -s $script:Serial logcat -d -v brief 2>$null) -join "`n")
    [IO.File]::WriteAllText((Join-Path $ArtifactsDir 'logcat.txt'), $log, $Utf8NoBom)
    return $log
}

function Stop-StartedEmulator {
    if ($null -ne $script:EmulatorProc) {
        if (-not $KeepEmulator) {
            try { & $script:Adb -s $script:Serial emu kill 2>$null | Out-Null } catch { }
            try { $null = $script:EmulatorProc.WaitForExit(30000) } catch { }
            Write-Log '已通过 adb emu kill 关闭脚本启动的模拟器'
        } else {
            Write-Log ("-KeepEmulator: 模拟器保留运行，serial={0}" -f $script:Serial)
        }
    }
}

$exitCode = 1
$startedAt = Get-Date

try {
    # ---------- 环境 ----------
    $SdkDir = Resolve-SdkDir $SdkDir
    $script:Adb = Join-Path (Join-Path $SdkDir 'platform-tools') "adb$ExeSuffix"
    $emulatorExe = Join-Path (Join-Path $SdkDir 'emulator') "emulator$ExeSuffix"
    if (-not (Test-Path -LiteralPath $SampleMp4)) { throw "缺少测试素材: $SampleMp4" }
    Write-Log ("SDK: {0} | 证据目录: {1}" -f $SdkDir, $ArtifactsDir)

    $apk = Resolve-Apk
    $script:LastApk = $apk
    $isIjk = Test-IjkApk $apk
    $kernelLabel = if ($isIjk) { 'ijk' } else { 'media3' }
    $apkItem = Get-Item -LiteralPath $apk
    Add-Result 'S0' '测试对象' $true ("{0} ({1:N1}MB, {2}) · kernel={3}" -f $apkItem.Name, ($apkItem.Length / 1MB), $apkItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm'), $kernelLabel)

    # ---------- 模拟器 ----------
    $existing = @(Get-EmulatorSerials)
    if ($script:Serial) {
        if ($existing -cnotcontains $script:Serial) { throw "指定的模拟器不在线: $script:Serial" }
        Write-Log ("使用指定 serial: {0}" -f $script:Serial)
    } elseif ($existing.Count -gt 0) {
        $script:Serial = $existing[0]
        Write-Log ("复用在线模拟器: {0}" -f $script:Serial)
    } else {
        if (-not (Test-Path -LiteralPath $emulatorExe)) { throw "缺 emulator: $emulatorExe" }
        $avdHome = if ($env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME } else {
            $androidHome = if ($IsWindows) { Join-Path $env:USERPROFILE '.android' } else { Join-Path $HOME '.android' }
            Join-Path $androidHome 'avd'
        }
        $avdDir = Join-Path $avdHome "$Avd.avd"
        if (-not (Test-Path -LiteralPath $avdDir)) { throw "AVD 不存在: $Avd（$avdDir）" }
        $emuArgs = @('-avd', $Avd, '-no-snapshot-save', '-no-boot-anim', '-gpu', 'host', '-no-window')
        Write-Log ("启动模拟器: emulator " + ($emuArgs -join ' '))
        $spArgs = @{
            FilePath               = $emulatorExe
            ArgumentList           = $emuArgs
            PassThru               = $true
            RedirectStandardOutput = (Join-Path $ArtifactsDir 'emulator-stdout.log')
            RedirectStandardError  = (Join-Path $ArtifactsDir 'emulator-stderr.log')
        }
        if ($IsWindows) { $spArgs['WindowStyle'] = 'Hidden' }
        $script:EmulatorProc = Start-Process @spArgs
        $deadline = (Get-Date).AddSeconds($BootTimeoutSec)
        while ((Get-Date) -lt $deadline -and -not $script:Serial) {
            $s = @(Get-EmulatorSerials)
            if ($s.Count -gt 0) { $script:Serial = $s[0] }
            elseif ($script:EmulatorProc.HasExited) { throw "模拟器提前退出（exit=$($script:EmulatorProc.ExitCode)）" }
            else { Start-Sleep -Seconds 2 }
        }
        if (-not $script:Serial) { throw "等待模拟器上线超时（${BootTimeoutSec}s）" }
    }
    if (-not (Wait-EmulatorBoot $script:Serial $BootTimeoutSec)) { throw "模拟器未在 ${BootTimeoutSec}s 内完成开机" }
    $isTv = ((Adb-Shell 'pm list features') -match 'android\.software\.leanback')
    $deviceTag = if ($isTv) { ' · Android TV' } else { '' }
    Add-Result 'S1' '模拟器就绪' $true ("{0} · Android {1} · API {2}{3}" -f $script:Serial, (Adb-Shell 'getprop ro.build.version.release'), (Adb-Shell 'getprop ro.build.version.sdk'), $deviceTag)
    Initialize-Device

    # ---------- 安装 & 清场 ----------
    Install-SmokeApk $apk
    $ver = (Adb-Shell "dumpsys package $Pkg") | Select-String -Pattern 'versionName=(\S+)' | Select-Object -First 1
    Add-Result 'S2' '安装 APK' $true ("Success · {0}" -f $(if ($ver) { $ver.Matches[0].Groups[1].Value } else { 'versionName ?' }))

    Invoke-Adb shell am force-stop $Pkg | Out-Null
    Reset-SmokeAppData
    # pm clear 会重置运行时权限：必须先清后授
    foreach ($perm in 'android.permission.READ_MEDIA_VIDEO', 'android.permission.POST_NOTIFICATIONS') {
        try { Invoke-Adb shell pm grant $Pkg $perm *> $null } catch { }
    }
    # 小窗悬浮窗权限（API 23+ 走 AppOps；pm clear 后需重授，R78 预置给后续小窗断言用）
    try { Invoke-Adb shell appops set $Pkg SYSTEM_ALERT_WINDOW allow *> $null } catch { }
    # 推送自带 20s 测试片并触发媒体库扫描
    Invoke-Adb push $SampleMp4 $DeviceMp4Path *> $null
    Invoke-Adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d ("file://" + $DeviceMp4Path) *> $null
    Start-Sleep -Seconds 1
    Invoke-Adb logcat -c | Out-Null

    # ---------- 冷启动 ----------
    $startOut = ((Invoke-Adb shell am start -W -n $Activity 2>&1) | Out-String)
    if ($startOut -notmatch 'Status: ok') { throw "am start 失败: $startOut" }
    $coldTotalTime = if ($startOut -match 'TotalTime:\s*(\d+)') { $Matches[1] } else { '?' }
    Start-Sleep -Seconds 2
    $doc = Get-UiXml
    # 权限弹窗兜底（正常情况下 pm grant 已授予，不会出现；低版本/异常时自动点允许）
    $allowBtn = $null
    foreach ($n in $doc.SelectNodes('//node')) {
        if (([string]$n.'resource-id') -match 'permission_allow_button$') { $allowBtn = $n; break }
    }
    if ($null -ne $allowBtn) {
        Invoke-TapNode $allowBtn | Out-Null
        Start-Sleep -Milliseconds 1500
        $doc = Get-UiXml
    }
    if (-not (Wait-ResumedActivity 8)) { throw "启动后 8s 内未见 MainActivity 处于前台" }
    $pidOut = (Adb-Shell "pidof $Pkg")
    if (-not $pidOut) { throw "进程不存在（pidof 为空）" }
    Save-UiXml $doc '01-launch.xml'
    Save-Screenshot '01-launch.png' | Out-Null
    Add-Result 'S3' '冷启动' $true ("MainActivity 前台 · pid=$pidOut · am start TotalTime=${coldTotalTime}ms")

    # ---------- 主界面布局（R64-F-3 回归：localList 必须有高度；R73：平板两栏不重叠）----------
    $missing = @()
    foreach ($id in 'playerContainer', 'controllerView', 'etUrl', 'btnPlayUrl', 'localList', 'btnRefreshLocal') {
        if ($null -eq (Find-ById $doc $id)) { $missing += $id }
    }
    if ($missing.Count -gt 0) { throw ("主界面缺少节点: " + ($missing -join ', ')) }
    $listNode = Find-ById $doc 'localList'
    $listSize = Get-NodeSize $listNode
    if ($null -eq $listSize -or $listSize[1] -lt 40) { throw ("localList 高度异常（{0}x{1}，R64-F-3 回归）" -f $listSize[0], $listSize[1]) }
    $layoutNote = '单栏'
    $contentScroll = Find-ById $doc 'contentScroll'
    if ($null -ne $contentScroll) {
        $pcRect = Get-NodeRect (Find-ById $doc 'playerContainer')
        $csRect = Get-NodeRect $contentScroll
        if ($null -eq $pcRect -or $null -eq $csRect) { throw '平板两栏节点 bounds 解析失败' }
        if ($pcRect.Right -gt $csRect.Left) {
            throw ("两栏重叠：playerContainer 右缘 {0} > contentScroll 左缘 {1}" -f $pcRect.Right, $csRect.Left)
        }
        $layoutTag = if ($isTv) { 'TV 横屏两栏' } else { '两栏' }
        $layoutNote = ("{0}(playerContainer 右缘 {1} ≤ contentScroll 左缘 {2})" -f $layoutTag, $pcRect.Right, $csRect.Left)
    }
    if ($isTv -and $null -eq $contentScroll) { throw 'TV 布局未命中两栏（缺 contentScroll，layout-land 未生效？）' }
    Add-Result 'S4' '主界面布局' $true ("关键节点 6/6 · localList {0}x{1}px · {2}" -f $listSize[0], $listSize[1], $layoutNote)

    # ---------- 本地库刷新 → 找到测试片 ----------
    Invoke-TapNode (Find-ById $doc 'btnRefreshLocal') | Out-Null
    $item = $null
    $deadline = (Get-Date).AddSeconds(10)
    while ((Get-Date) -lt $deadline -and $null -eq $item) {
        Start-Sleep -Seconds 1
        $doc = Get-UiXml
        $item = Find-ByText $doc ([regex]::Escape($DeviceMp4))
    }
    if ($null -eq $item) { throw "刷新本地库后 10s 内未列出 $DeviceMp4" }
    Save-UiXml $doc '02-local-list.xml'
    Add-Result 'S5' '本地库刷新' $true ("找到条目: {0}" -f $item.text)

    # ================= 分支 A：ijk 内核（无 MediaSession，native 日志 + 按钮文案断言，S0~S8 共 9 项） =================
    if ($isIjk) {
        # ---------- ijk 点播：清日志后点条目，等 ijk native 渲染标记 ----------
        Invoke-Adb logcat -c | Out-Null
        Invoke-TapNode $item | Out-Null
        $videoStarted = Wait-LogcatPattern 'FFP_MSG_VIDEO_RENDERING_START|MEDIA_INFO_VIDEO_RENDERING_START' 12
        if (-not $videoStarted) { throw 'ijk 点播后 12s 内未见 VIDEO_RENDERING_START（见 logcat.txt）' }
        Save-Screenshot '03-ijk-playing.png' | Out-Null
        Add-Result 'S6' 'ijk 基础起播' $true "FFP_MSG_VIDEO_RENDERING_START（ijk native 首帧渲染）"

        # ---------- ijk 界面暂停/恢复：点 btnPlayPause（native 日志 ijkmp_pause/ijkmp_start）----------
        # 按钮节点用点播前 S5 的稳定 dump（播放中 uiautomator 可能取不到空闲态）；点击前先拍中心坐标
        $ppNode = Find-ById $doc 'btnPlayPause'
        if ($null -eq $ppNode) { throw 'S5 UI dump 中缺少 btnPlayPause（无法做暂停/恢复）' }
        $ppCenter = Get-NodeCenter $ppNode
        if ($null -eq $ppCenter) { throw 'btnPlayPause 无 bounds' }

        Invoke-Adb logcat -c | Out-Null
        Invoke-Adb shell input tap $ppCenter[0] $ppCenter[1] | Out-Null
        $paused = Wait-LogcatPattern 'ijkmp_pause\(\)' 6
        if (-not $paused) { throw 'ijk 点暂停后 6s 内未见 ijkmp_pause()（见 logcat.txt）' }

        Invoke-Adb logcat -c | Out-Null
        Invoke-Adb shell input tap $ppCenter[0] $ppCenter[1] | Out-Null
        $resumed = Wait-LogcatPattern 'ijkmp_start\(\)' 6
        if (-not $resumed) { throw 'ijk 点播放后 6s 内未见 ijkmp_start()（见 logcat.txt）' }
        # 恢复后等 20s 样片播到片尾（FFP_MSG_COMPLETED）——证明 ijk 进度确实持续推进走完全片
        $completed = Wait-LogcatPattern 'FFP_MSG_COMPLETED' 30
        if (-not $completed) { throw 'ijk 恢复后 30s 内未播到片尾（未见 FFP_MSG_COMPLETED）' }
        Add-Result 'S7' 'ijk 暂停/恢复与完整播放' $true ("界面按钮 暂停→播放→暂停 · native: ijkmp_pause → ijkmp_start → FFP_MSG_COMPLETED")

        # ---------- 无崩溃/进程存活 ----------
        $log = Get-LogcatText
        if ($log -match '(?s)FATAL EXCEPTION.{0,600}com\.atomcode\.androidplayer') { throw 'logcat 捕获到 FATAL EXCEPTION（见 logcat.txt）' }
        $pidEnd = (Adb-Shell "pidof $Pkg")
        if (-not $pidEnd) { throw '收尾时进程已不存在' }
        Save-Screenshot '06-final.png' | Out-Null
        Add-Result 'S8' '无崩溃/进程存活' $true ("logcat 无 FATAL EXCEPTION · pid=$pidEnd")
        $exitCode = 0
    } elseif ($isTv) {
        # ================= 分支 B：Android TV 镜像（Media3，S0~S8 共 9 项） =================
        # 不在 TV 上跑 HOME 后台/断点/媒体键全链：TV 镜像的 SurfaceView 在 HOME 销毁时
        # 会触发 MediaCodecVideoRenderer BufferQueue abandoned（模拟器解码器缺陷，非业务断言范围）。
        Invoke-TapNode $item | Out-Null
        $s1 = Wait-MediaState @('PLAYING') 12
        if ($null -eq $s1) { throw ("点播后 12s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
        $p1 = $s1.Position
        $s2 = Wait-PositionAdvance $p1 7
        if ($null -eq $s2) { throw ("PLAYING 后 7s 内进度未推进（起点 {0}ms，当前: {1}）" -f $p1, (Format-MediaState (Get-MediaState))) }
        Add-Result 'S6' '本地播放' $true ("PLAYING · pos {0}ms → {1}ms" -f $p1, $s2.Position)

        # TV 镜像：Leanback 入口可解析 + 遥控器方向键退出 touch mode 后 OK 键暂停/恢复
        $lean = Adb-Shell 'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER'
        if ($lean -notmatch [regex]::Escape("$Pkg/.MainActivity")) {
            throw ("TV Leanback 入口未解析到 MainActivity：{0}" -f $lean)
        }
        Invoke-Adb shell input keyevent 20 | Out-Null
        Start-Sleep -Milliseconds 300
        Invoke-Adb shell input keyevent 23 | Out-Null
        $tvP = Wait-MediaState @('PAUSED') 6
        if ($null -eq $tvP) { throw ("TV 遥控器 OK 键未暂停（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
        Invoke-Adb shell input keyevent 23 | Out-Null
        $tvR = Wait-MediaState @('PLAYING') 6
        if ($null -eq $tvR) { throw ("TV 遥控器 OK 键未恢复播放（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
        Save-Screenshot '03-tv-remote.png' | Out-Null
        Add-Result 'S7' 'TV 镜像（Leanback 入口 + 遥控器 OK 键）' $true ("LEANBACK_LAUNCHER 可解析 · DPAD_CENTER PAUSED→PLAYING（pos {0}ms → {1}ms）" -f $tvP.Position, $tvR.Position)

        # 无崩溃/进程存活
        $log = Get-LogcatText
        if ($log -match '(?s)FATAL EXCEPTION.{0,600}com\.atomcode\.androidplayer') { throw 'logcat 捕获到 FATAL EXCEPTION（见 logcat.txt）' }
        $pidEnd = (Adb-Shell "pidof $Pkg")
        if (-not $pidEnd) { throw '收尾时进程已不存在' }
        Save-Screenshot '06-final.png' | Out-Null
        Add-Result 'S8' '无崩溃/进程存活' $true ("logcat 无 FATAL EXCEPTION · pid=$pidEnd")
        $exitCode = 0
    } else {
    # ================= 分支 C：手机 / 平板 Media3 全量（S0~S14 共 15 项） =================
    # ---------- 点播 → PLAYING + 进度推进 ----------
    Invoke-TapNode $item | Out-Null
    $s1 = Wait-MediaState @('PLAYING') 12
    if ($null -eq $s1) { throw ("点播后 12s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    $p1 = $s1.Position
    $s2 = Wait-PositionAdvance $p1 7
    if ($null -eq $s2) { throw ("PLAYING 后 7s 内进度未推进（起点 {0}ms，当前: {1}）" -f $p1, (Format-MediaState (Get-MediaState))) }
    Add-Result 'S6' '本地播放' $true ("PLAYING · pos {0}ms → {1}ms" -f $p1, $s2.Position)

    # ---------- HOME 后台播放（放在截图/暂停之前：20s 样片的时间预算最充裕）----------
    $before = Get-MediaState
    if ($null -eq $before -or $before.State -ne 'PLAYING') { throw ("后台测试前未处于 PLAYING（当前: {0}）" -f (Format-MediaState $before)) }
    Invoke-Adb shell input keyevent 3 | Out-Null
    Start-Sleep -Milliseconds 800
    $after = Wait-PositionAdvance $before.Position 7
    if ($null -eq $after) { throw ("按 HOME 后 7s 内未保持 PLAYING 且进度推进（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    Invoke-Adb shell am start -n $Activity 2>&1 | Out-Null
    if (-not (Wait-ResumedActivity 8)) { throw '从后台返回后未见 MainActivity 前台' }
    if (-not (Wait-WindowFocused 8)) { throw '从后台返回后 8s 内窗口未获得焦点（TV 注入按键会被丢）' }
    Start-Sleep -Milliseconds 300
    Add-Result 'S7' 'HOME 后台播放' $true ("后台仍 PLAYING · pos {0}ms → {1}ms · 返回前台正常" -f $before.Position, $after.Position)

    # ---------- 媒体键暂停/恢复 ----------
    Invoke-Adb shell input keyevent 85 | Out-Null
    $sp = Wait-MediaState @('PAUSED') 6
    if ($null -eq $sp) { throw ("媒体键暂停失败（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    Invoke-Adb shell input keyevent 85 | Out-Null
    $sr = Wait-MediaState @('PLAYING') 6
    if ($null -eq $sr) { throw ("媒体键恢复失败（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    Add-Result 'S8' '媒体键暂停/恢复' $true ("PAUSED → PLAYING（pos {0}ms）" -f $sr.Position)

    # 留证前先暂停：模拟器上 uiautomator dump + 截图较慢（实测可耗 ~9s），继续播会把 20s 样片推到
    # 片尾 >95% → 断点按完成规则被清掉，后续「历史/断点续播」断言将不稳定（R73 实测踩到）
    Invoke-Adb shell input keyevent 85 | Out-Null
    $spPaused = Wait-MediaState @('PAUSED') 6
    if ($null -eq $spPaused) { throw ("留证前暂停失败（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }

    # 截图留证（模拟器上 SurfaceView 播放画面是黑帧，只作 UI 附件；播放判定已在 S6/S7 用会话状态做过）
    Save-UiXml (Get-UiXmlBestEffort) '03-playing.xml'
    Save-Screenshot '03-playing.png' | Out-Null

    # ---------- 历史与断点落盘（R73）：HOME 触发 onStop 落盘 → force-stop 杀进程 → 重启后历史仍在 ----------
    Invoke-Adb shell input keyevent 3 | Out-Null
    Start-Sleep -Milliseconds 3000   # onStop saveProgressNow + SharedPreferences.apply 留足落盘时间
    Invoke-Adb shell am force-stop $Pkg | Out-Null
    Start-Sleep -Milliseconds 500
    $startOut2 = ((Invoke-Adb shell am start -W -n $Activity 2>&1) | Out-String)
    if ($startOut2 -notmatch 'Status: ok') { throw "重启失败: $startOut2" }
    if (-not (Wait-ResumedActivity 10)) { throw '重启后 10s 内未见 MainActivity 前台' }
    Start-Sleep -Seconds 2
    $doc2 = Get-UiXml
    $histSec = -1
    $histText = ''
    $deadline = (Get-Date).AddSeconds(8)
    while ((Get-Date) -lt $deadline -and $histSec -lt 0) {
        foreach ($n in $doc2.SelectNodes('//node')) {
            $txt = [string]$n.text
            # R74：历史标题已修为 MediaStore DISPLAY_NAME（文件名），断言同时锁文件名 + 断点；
            # 此前 R73 因历史显示数字 id 只能只匹「（断点 M:SS）」，现回归锁死
            if ($txt -match ([regex]::Escape($DeviceMp4) + '（断点\s*(\d+):(\d{2})）')) {
                $histSec = [int]$Matches[1] * 60 + [int]$Matches[2]
                $histText = $txt
                break
            }
        }
        if ($histSec -ge 0) { break }
        Start-Sleep -Milliseconds 700
        $doc2 = Get-UiXml
    }
    if ($histSec -lt 2) {
        Save-UiXml $doc2 '04-history.xml'
        throw ("重启后历史列表未见断点记录（同文件名条目: '{0}'，断点秒={1}）" -f $histText, $histSec)
    }
    Save-UiXml $doc2 '04-history.xml'
    Save-Screenshot '04-history.png' | Out-Null
    Add-Result 'S9' '历史与断点落盘' $true ("进程重启后历史仍在：{0}（断点 {1}s）" -f $histText, $histSec)

    # ---------- 断点续播（R73）：冷启动后刷新本地库（列表冷启动为空是设计）再点同一片 ----------
    Invoke-TapNode (Find-ById $doc2 'btnRefreshLocal') | Out-Null
    $localItem = $null
    $deadline = (Get-Date).AddSeconds(10)
    while ((Get-Date) -lt $deadline -and $null -eq $localItem) {
        Start-Sleep -Milliseconds 800
        $doc2 = Get-UiXml
        $localItem = Find-ByText $doc2 ([regex]::Escape($DeviceMp4) + '（\d{2}:\d{2} ·')
    }
    if ($null -eq $localItem) { throw "重启刷新本地库后 10s 内未找到本地条目 $DeviceMp4" }
    Invoke-TapNode $localItem | Out-Null
    $sres = Wait-MediaState @('PLAYING') 12
    if ($null -eq $sres) { throw ("续播后 12s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    $minResumeMs = [long]$histSec * 1000 - 2500
    if ($sres.Position -lt $minResumeMs) {
        throw ("未从断点续播：期望 pos ≥ {0}ms，实际 pos={1}ms（历史断点 {2}s）" -f $minResumeMs, $sres.Position, $histSec)
    }
    # 留证前暂停：播放中 uiautomator 可能拿不到 idle state（R79 实测）
    Invoke-Adb shell input keyevent 85 | Out-Null
    $pausedForResumeShot = Wait-MediaState @('PAUSED') 4
    if ($null -eq $pausedForResumeShot) { Write-Log 'S10 留证前媒体键暂停未生效（继续留证）' }
    Start-Sleep -Milliseconds 300
    Save-UiXml (Get-UiXmlBestEffort) '05-resume.xml'
    Save-Screenshot '05-resume.png' | Out-Null
    Add-Result 'S10' '断点续播' $true ("从断点续播 · 历史断点 {0}s → PLAYING pos={1}ms" -f $histSec, $sres.Position)

    # ---------- S11 明文 HTTP 起播（R79，B2）：本机临时 Python 服务器 + 模拟器 10.0.2.2 ----------
    $httpSrv = Start-SmokeHttpServer $PSScriptRoot
    $script:HttpServerProc = $httpSrv.Process
    $httpFile = Split-Path -Leaf $SampleMp4
    $httpUrl = "http://10.0.2.2:$($httpSrv.Port)/$httpFile"
    try {
        $docHttp = Start-AppFresh
        $etUrl = Find-ById $docHttp 'etUrl'
        $btnPlayUrl = Find-ById $docHttp 'btnPlayUrl'
        if ($null -eq $etUrl -or $null -eq $btnPlayUrl) { throw 'S11 UI 缺少 etUrl / btnPlayUrl' }
        Invoke-TapNode $etUrl | Out-Null
        Start-Sleep -Milliseconds 500
        Invoke-Adb shell input text $httpUrl | Out-Null
        Start-Sleep -Milliseconds 500
        Invoke-TapNode $btnPlayUrl | Out-Null
        $sh1 = Wait-MediaState @('PLAYING') 15
        if ($null -eq $sh1) { throw ("明文 HTTP 起播后 15s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
        $sh2 = Wait-PositionAdvance $sh1.Position 7
        if ($null -eq $sh2) { throw ("明文 HTTP PLAYING 后 7s 内进度未推进（起点 {0}ms，当前: {1}）" -f $sh1.Position, (Format-MediaState (Get-MediaState))) }
        $serverLog = ''
        for ($i = 0; $i -lt 6; $i++) {
            $serverLog = Read-SharedText $httpSrv.ErrLog
            if (Test-SampleGet $serverLog $httpFile) { break }
            Start-Sleep -Milliseconds 300
        }
        if (-not (Test-SampleGet $serverLog $httpFile)) {
            throw "播放成功但临时 HTTP 服务器日志未见成功的 GET /$httpFile（见 http-server.err.log）"
        }
        Save-Screenshot '06-http.png' | Out-Null
        Add-Result 'S11' '明文 HTTP 起播' $true ("10.0.2.2 本地 HTTP · PLAYING pos {0}ms → {1}ms · 服务器日志确认 GET /{2}" -f $sh1.Position, $sh2.Position, $httpFile)
    } finally {
        Stop-SmokeHttpServer
    }

    # ---------- S12 HLS 轨道切换（R79，B2）：内置 HLS 测试流 → 轨道对话框 → 选清晰度 ----------
    $docHls = Start-AppFresh
    $btnHls = Find-ById $docHls 'btnPlayHls'
    if ($null -eq $btnHls) { throw 'S12 UI 缺少 btnPlayHls' }
    Invoke-TapNode $btnHls | Out-Null
    $hs1 = Wait-MediaState @('PLAYING') 20
    if ($null -eq $hs1) { throw ("HLS 起播后 20s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    $hs2 = Wait-PositionAdvance $hs1.Position 7
    if ($null -eq $hs2) { throw ("HLS PLAYING 后 7s 内进度未推进（起点 {0}ms，当前: {1}）" -f $hs1.Position, (Format-MediaState (Get-MediaState))) }
    # 开轨道对话框前先暂停（播放中 uiautomator 可能拿不到 idle state）；选档后媒体键恢复验证播放链路
    Invoke-Adb shell input keyevent 85 | Out-Null
    $hlsPaused = Wait-MediaState @('PAUSED') 5
    if ($null -eq $hlsPaused) { throw ("HLS 媒体键暂停失败（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    $btnTracks = Find-ById $docHls 'btnTracks'
    if ($null -eq $btnTracks) { throw 'S12 UI 缺少 btnTracks' }
    Invoke-TapNode $btnTracks | Out-Null
    $dlgDoc = Wait-TracksDialog 6
    if ($null -eq $dlgDoc) { throw '点轨道后 6s 内未见「轨道」对话框（HLS 轨道可能为空或被错误 Toast 替代）' }
    Save-UiXml $dlgDoc '07-hls-track.xml'
    Save-Screenshot '07-hls-track.png' | Out-Null
    $trackTexts = @()
    $resNodes = @()
    foreach ($n in $dlgDoc.SelectNodes('//node')) {
        if (([string]$n.'resource-id') -eq 'android:id/text1') {
            $t = [string]$n.text
            if ($t) {
                $trackTexts += $t
                if ($t -match '^\d+x\d+$') { $resNodes += $n }
            }
        }
    }
    if (-not (Test-TrackChoices $trackTexts)) {
        throw ("HLS 轨道对话框选项不足：{0}（期望至少 3 项且含 2 档以上清晰度）" -f ($trackTexts -join ' / '))
    }
    $pickNode = $null
    foreach ($n in $resNodes) {
        if ([string]$n.text -eq '1920x1080') { $pickNode = $n; break }
    }
    if ($null -eq $pickNode) { $pickNode = $resNodes[0] }
    $pickLabel = [string]$pickNode.text
    Invoke-TapNode $pickNode | Out-Null
    if (-not (Wait-AppWindowCount 1 5)) { throw ("选择轨道后对话框未关闭（应用窗口数={0}）" -f (Get-AppWindowCount)) }
    Invoke-Adb shell input keyevent 85 | Out-Null
    $hs3 = Wait-MediaState @('PLAYING') 15
    if ($null -eq $hs3) { throw ("选轨道 {0} 并恢复后 15s 内未回到 PLAYING（当前: {1}）" -f $pickLabel, (Format-MediaState (Get-MediaState))) }
    $hs4 = Wait-PositionAdvance $hs3.Position 7
    if ($null -eq $hs4) { throw ("选轨道 {0} 恢复后进度未推进（起点 {1}ms，当前: {2}）" -f $pickLabel, $hs3.Position, (Format-MediaState (Get-MediaState))) }
    Save-Screenshot '07-hls-playing.png' | Out-Null
    Add-Result 'S12' 'HLS 轨道切换' $true ("轨道对话框 {0} 项（{1}）· 选 {2} 后恢复 PLAYING pos {3}ms→{4}ms" -f $trackTexts.Count, ($trackTexts -join ' / '), $pickLabel, $hs3.Position, $hs4.Position)

    # ---------- S13 小窗循环（R79，B2）：开小窗 → HOME → 悬浮窗保留且 PLAYING → 点小窗回主界面 ----------
    $docFloat = Start-AppFresh -ClearData
    Invoke-TapNode (Find-ById $docFloat 'btnRefreshLocal') | Out-Null
    $floatItem = $null
    $deadline = (Get-Date).AddSeconds(10)
    while ((Get-Date) -lt $deadline -and $null -eq $floatItem) {
        Start-Sleep -Milliseconds 800
        $docFloat = Get-UiXml
        $floatItem = Find-ByText $docFloat ([regex]::Escape($DeviceMp4))
    }
    if ($null -eq $floatItem) { throw 'S13 重启后刷新本地库 10s 内未列出测试片' }
    # 开播前在空闲态把控制栏横向滚到「小窗」并记下中心坐标（播放中 uiautomator 可能无法取 idle）
    $btnFloat = Find-ControllerButton 'btnFloat' 4
    $btnFloatCenter = Get-NodeCenter $btnFloat
    if ($null -eq $btnFloatCenter) { throw 'S13 btnFloat 无 bounds' }
    Invoke-TapNode $floatItem | Out-Null
    $fs1 = Wait-MediaState @('PLAYING') 12
    if ($null -eq $fs1) { throw ("S13 点播后 12s 内未见 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    $fs2 = Wait-PositionAdvance $fs1.Position 5
    if ($null -eq $fs2) { throw ("S13 PLAYING 后 5s 内进度未推进（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }
    Invoke-Adb shell input tap $btnFloatCenter[0] $btnFloatCenter[1] | Out-Null
    if (-not (Wait-FloatOverlay $true 6)) { throw '点小窗后 6s 内未见悬浮窗（SYSTEM_ALERT_WINDOW 权限或入口异常）' }
    $fBeforeHome = Wait-MediaState @('PLAYING') 4
    if ($null -eq $fBeforeHome) { throw ("开小窗后未保持 PLAYING（当前: {0}）" -f (Format-MediaState (Get-MediaState))) }

    Invoke-Adb shell input keyevent 3 | Out-Null
    Start-Sleep -Milliseconds 800
    if (-not (Wait-FloatOverlay $true 3)) { throw '按 HOME 后悬浮窗消失（onStop 误释放？）' }
    $fHome1 = Get-MediaState
    $fHome2 = Wait-PositionAdvance $fHome1.Position 5
    if ($null -eq $fHome2) { throw ("HOME 后悬浮窗未保持 PLAYING 且进度推进（起点 {0}ms，当前: {1}）" -f $fHome1.Position, (Format-MediaState (Get-MediaState))) }
    Save-Screenshot '08-float-home.png' | Out-Null

    $overlayPoint = Get-OverlayTapPoint
    Invoke-Adb shell input tap $overlayPoint[0] $overlayPoint[1] | Out-Null
    if (-not (Wait-ResumedActivity 8)) { throw '点悬浮窗后 8s 内未见 MainActivity 回到前台' }
    if (-not (Wait-FloatOverlay $false 6)) { throw '回到主界面后悬浮窗未移除（exitFloat 未执行？）' }
    # 回主界面后若仍在播，先暂停再检查（避免 uiautomator/截图干扰）
    $returnState = Get-MediaState
    if ($null -ne $returnState -and $returnState.State -eq 'PLAYING') {
        Invoke-Adb shell input keyevent 85 | Out-Null
        Wait-MediaState @('PAUSED') 4 | Out-Null
    }
    Start-Sleep -Milliseconds 300
    # 播放态 uiautomator 取不到 idle：改用 dumpsys activity top 的 View 层级确认 playerView 可见
    $topDump = ((& $script:Adb -s $script:Serial shell dumpsys activity top 2>$null) -join "`n")
    [IO.File]::WriteAllText((Join-Path $ArtifactsDir '08-float-return-views.txt'), $topDump, $Utf8NoBom)
    $pvLine = $null
    foreach ($line in ($topDump -split "`n")) {
        if ($line -match 'androidx\.media3\.ui\.PlayerView\{[0-9a-f]+ V[^}]*app:id/playerView\}') { $pvLine = $line.Trim(); break }
    }
    if ($null -eq $pvLine) { throw '回到主界面后 playerView 不可见（dumpsys activity top 未见可见 PlayerView）' }
    $pvRectMatch = [regex]::Match($pvLine, ' (\d+),(\d+)-(\d+),(\d+) ')
    if (-not $pvRectMatch.Success -or ([int]$pvRectMatch.Groups[3].Value -le [int]$pvRectMatch.Groups[1].Value) -or ([int]$pvRectMatch.Groups[4].Value -le [int]$pvRectMatch.Groups[2].Value)) {
        throw "回到主界面后 playerView 尺寸为 0：$pvLine"
    }
    Save-Screenshot '08-float-return.png' | Out-Null
    Add-Result 'S13' '小窗循环' $true ("开小窗 PLAYING pos={0}ms → HOME 后悬浮窗保留 pos {1}ms→{2}ms → 点小窗回主界面且 playerView 复位" -f $fBeforeHome.Position, $fHome1.Position, $fHome2.Position)

    # ---------- 无崩溃（含多次重启/小窗切换后）----------
    $log = Get-LogcatText
    $crashed = $log -match '(?s)FATAL EXCEPTION.{0,600}com\.atomcode\.androidplayer'
    $pidEnd = (Adb-Shell "pidof $Pkg")
    if ($crashed) { throw 'logcat 捕获到 FATAL EXCEPTION（见 logcat.txt）' }
    if (-not $pidEnd) { throw '收尾时进程已不存在' }
    Save-Screenshot '09-final.png' | Out-Null
    Add-Result 'S14' '无崩溃/进程存活' $true ("logcat 无 FATAL EXCEPTION · pid=$pidEnd")

    $exitCode = 0
    }
}
catch {
    Add-Result 'XX' '中断' $false $_.Exception.Message
    $exitCode = 1
}
finally {
    try { Stop-SmokeHttpServer } catch { }
    try { Save-Diagnostics } catch { }
    try {
        if ($script:Adb -and $script:Serial) {
            Get-LogcatText | Out-Null
        }
    } catch { }
    try { Stop-StartedEmulator } catch { }
}

# ---------- 汇总 ----------
$elapsed = [int]((Get-Date) - $startedAt).TotalSeconds
$passCount = @($script:Results | Where-Object { $_.Result -eq 'PASS' }).Count
$failCount = @($script:Results | Where-Object { $_.Result -eq 'FAIL' }).Count
$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add("AndroidPlayer emulator smoke · $Stamp")
$lines.Add("AVD=$Avd  serial=$($script:Serial)  apk=$($script:LastApk)")
$lines.Add("结果: PASS=$passCount FAIL=$failCount 用时=${elapsed}s")
foreach ($r in $script:Results) {
    $lines.Add(("[{0}] {1} {2} — {3}" -f $r.Result, $r.Id, $r.Step, $r.Detail))
}
$lines.Add("证据目录: $ArtifactsDir")
[IO.File]::WriteAllLines((Join-Path $ArtifactsDir 'summary.txt'), $lines, $Utf8NoBom)
Write-Host ''
Write-Host ("===== 模拟器冒烟结果: PASS={0} FAIL={1} 用时={2}s =====" -f $passCount, $failCount, $elapsed) -ForegroundColor $(if ($exitCode -eq 0) { 'Green' } else { 'Red' })
$lines | ForEach-Object { Write-Host $_ }
exit $exitCode