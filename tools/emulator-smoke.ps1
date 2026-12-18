#requires -Version 7.0
<#
.SYNOPSIS
  AndroidPlayer 模拟器冒烟脚本（R69 建立，R73 扩展）：把 R64/R65 的手工上机验证固化为一条命令。

.DESCRIPTION
  一条命令跑完：启动/复用 AVD → 安装 APK → 清数据并预授权限 → 冷启动（记录 am start TotalTime）
  → 主界面布局断言（含 R64-F-3 localList 高度回归 + 平板两栏不重叠校验）→ 刷新本地库并点播自带 20s 测试片
  → media_session 断言 PLAYING 且进度推进 → HOME 后台播放仍推进并返回前台
  → 媒体键暂停/恢复 → HOME 落盘 + force-stop 杀进程 + 重启验证历史与断点仍在（R73）
  → 刷新本地库点播验证断点续播（R73）→ 无崩溃扫描 → 证据归档到 build/emulator-smoke/<时间戳>/（gitignored）。
  任一断言失败退出码为 1，全过为 0。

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
  平板两栏校验用 ap_tablet_sw600dp（脚本会检测 contentScroll 存在时断言 playerContainer 与右栏不重叠）。

.PARAMETER Serial
  直接指定 adb serial（如 emulator-5554）；不传则自动选第一台在线模拟器或启动 -Avd。

.PARAMETER Apk
  指定 APK 路径；不传用 app/build/outputs/apk/debug/app-debug.apk（媒体 3 内核的 debug 包）。

.PARAMETER Build
  先跑 gradlew :app:assembleDebug 再测（默认：APK 不存在时才构建）。

.PARAMETER KeepEmulator
  测完不关掉模拟器（默认：仅当脚本自己启动的模拟器会被 adb emu kill 正常关闭）。

.PARAMETER KeepAppData
  不清应用数据（默认 pm clear：保证每次从干净状态出发；权限随后重新授予）。

.PARAMETER SdkDir / ArtifactsDir / BootTimeoutSec
  SDK 目录（默认读 local.properties）、证据目录、等待开机超时（秒）。

.NOTES
  本脚本只覆盖 Media3 主内核的 APK（debug 或已签名 release 均可，经 -Apk 指定）。
  ijk 内核（无 MediaSession，状态不在 dumpsys media_session 里）、Cast 真机投屏、TV 镜像、
  HLS 轨道/明文 HTTP/小窗循环/弱网仍是手工验证项（见 09 §八）。

.EXAMPLE
  pwsh tools/emulator-smoke.ps1
  pwsh tools/emulator-smoke.ps1 -Build -KeepEmulator
  pwsh tools/emulator-smoke.ps1 -Avd ap_tablet_sw600dp
  pwsh tools/emulator-smoke.ps1 -Apk app/build/outputs/apk/release/app-release.apk
#>
[CmdletBinding()]
param(
    [string]$Avd = 'ap_phone_api35',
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

function Get-UiXml {
    $last = $null
    for ($i = 1; $i -le 4; $i++) {
        try {
            Invoke-Adb shell uiautomator dump /sdcard/uidump.xml *> $null
            $raw = ((& $script:Adb -s $script:Serial exec-out cat /sdcard/uidump.xml 2>$null) -join "`n")
            if ($raw -match '<hierarchy') { return [xml]$raw }
        } catch { $last = $_.Exception.Message }
        Start-Sleep -Milliseconds 800
    }
    throw "uiautomator dump 失败: $last"
}

function Save-UiXml($Doc, [string]$Name) {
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
    $apkItem = Get-Item -LiteralPath $apk
    Add-Result 'S0' '测试对象' $true ("{0} ({1:N1}MB, {2})" -f $apkItem.Name, ($apkItem.Length / 1MB), $apkItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm'))

    # ---------- 模拟器 ----------
    $existing = @(Get-EmulatorSerials)
    if ($script:Serial) {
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
    Add-Result 'S1' '模拟器就绪' $true ("{0} · Android {1} · API {2}" -f $script:Serial, (Adb-Shell 'getprop ro.build.version.release'), (Adb-Shell 'getprop ro.build.version.sdk'))
    Initialize-Device

    # ---------- 安装 & 清场 ----------
    $instOut = ((& $script:Adb -s $script:Serial install -r -t $apk 2>&1) -join "`n")
    if ($instOut -notmatch '(?m)^Success') {
        if ($instOut -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|INSTALL_FAILED_VERSION_DOWNGRADE') {
            Write-Log '安装冲突，尝试卸载旧包后重装'
            & $script:Adb -s $script:Serial uninstall $Pkg *> $null
            $instOut = ((& $script:Adb -s $script:Serial install -r -t $apk 2>&1) -join "`n")
        }
    }
    if ($instOut -notmatch '(?m)^Success') { throw "adb install 失败: $instOut" }
    $ver = (Adb-Shell "dumpsys package $Pkg") | Select-String -Pattern 'versionName=(\S+)' | Select-Object -First 1
    Add-Result 'S2' '安装 APK' $true ("Success · {0}" -f $(if ($ver) { $ver.Matches[0].Groups[1].Value } else { 'versionName ?' }))

    Invoke-Adb shell am force-stop $Pkg | Out-Null
    if (-not $KeepAppData) {
        $clearOut = Adb-Shell "pm clear $Pkg"
        if ($clearOut -notmatch 'Success') { Write-Log ("pm clear 返回: $clearOut（继续）") }
    }
    # pm clear 会重置运行时权限：必须先清后授
    foreach ($perm in 'android.permission.READ_MEDIA_VIDEO', 'android.permission.POST_NOTIFICATIONS') {
        try { Invoke-Adb shell pm grant $Pkg $perm *> $null } catch { }
    }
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
            throw ("平板两栏重叠：playerContainer 右缘 {0} > contentScroll 左缘 {1}" -f $pcRect.Right, $csRect.Left)
        }
        $layoutNote = ("两栏(playerContainer 右缘 {0} ≤ contentScroll 左缘 {1})" -f $pcRect.Right, $csRect.Left)
    }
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
    Save-UiXml (Get-UiXml) '03-playing.xml'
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
    Save-UiXml (Get-UiXml) '05-resume.xml'
    Save-Screenshot '05-resume.png' | Out-Null
    Add-Result 'S10' '断点续播' $true ("从断点续播 · 历史断点 {0}s → PLAYING pos={1}ms" -f $histSec, $sres.Position)

    # ---------- 无崩溃（含杀进程重启后）----------
    $log = Get-LogcatText
    $crashed = $log -match '(?s)FATAL EXCEPTION.{0,600}com\.atomcode\.androidplayer'
    $pidEnd = (Adb-Shell "pidof $Pkg")
    if ($crashed) { throw 'logcat 捕获到 FATAL EXCEPTION（见 logcat.txt）' }
    if (-not $pidEnd) { throw '收尾时进程已不存在' }
    Save-Screenshot '06-final.png' | Out-Null
    Add-Result 'S11' '无崩溃/进程存活' $true ("logcat 无 FATAL EXCEPTION · pid=$pidEnd")

    $exitCode = 0
}
catch {
    Add-Result 'XX' '中断' $false $_.Exception.Message
    $exitCode = 1
}
finally {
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