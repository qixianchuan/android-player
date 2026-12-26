# Offline regression tests. Load selected functions only; never execute the device driver.
param([string]$ToolsDir = $PSScriptRoot)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$source = [IO.File]::ReadAllText((Join-Path $ToolsDir 'emulator-smoke.ps1'))
$errorsFound = $null; $tokens = $null
$ast = [Management.Automation.Language.Parser]::ParseInput($source, [ref]$tokens, [ref]$errorsFound)
if ($errorsFound) { throw ($errorsFound -join '; ') }
foreach ($name in 'Install-SmokeApk','Reset-SmokeAppData','Start-AppFresh','Test-SampleGet','Test-TrackChoices') {
    $fn = $ast.Find({param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name}, $true)
    . ([scriptblock]::Create($fn.Extent.Text))
}
$script:checks = 0
function Check([bool]$ok, [string]$label) {
    if (-not $ok) { throw "FAIL: $label" }
    $script:checks++
}
$Pkg = 'test.app'; $Activity = 'test.app/.MainActivity'
$calls = [Collections.Generic.List[string]]::new()
function Invoke-Adb {
    $calls.Add(($args -join ' '))
    if ($args[0] -eq 'install') { if ($calls.Count -eq 1) { return $installResult }; return 'Success' }
    if ($args[0] -eq 'shell' -and $args[2] -eq 'start') { return 'Status: ok' }
}
function Adb-Shell($command) { $calls.Add($command); return $clearResult }
function Write-Log {}
function Start-Sleep {}
function Wait-ResumedActivity { return $true }
function Get-UiXml { return 'UI' }
$clearResult = 'Success'
foreach ($KeepAppData in $true,$false) {
    foreach ($installResult in 'INSTALL_FAILED_VERSION_DOWNGRADE','INSTALL_FAILED_UPDATE_INCOMPATIBLE','Success') {
        $calls.Clear(); $blocked = $false
        try { Install-SmokeApk 'test.apk' } catch { if ($_.Exception.Message -notlike '*-KeepAppData*') { throw }; $blocked = $true }
        $conflict = $installResult -ne 'Success'
        Check ($blocked -eq ($conflict -and $KeepAppData)) "conflict $installResult keep=$KeepAppData"
        $expected = if ($conflict -and -not $KeepAppData) { 'install -r -t test.apk;uninstall test.app;install -r -t test.apk' } else { 'install -r -t test.apk' }
        Check (($calls -join ';') -eq $expected) 'install command sequence'
    }
    $calls.Clear(); Reset-SmokeAppData; $null = Start-AppFresh -ClearData
    $expectedCount = if ($KeepAppData) { 0 } else { 2 }
    Check (@($calls | Where-Object { $_ -eq 'pm clear test.app' }).Count -eq $expectedCount) "clear keep=$KeepAppData"
}
$KeepAppData = $false; $clearResult = 'Failed'; $blocked = $false
try { Reset-SmokeAppData } catch { $blocked = $_.Exception.Message -like '*pm clear*' }
Check $blocked 'failed clear aborts'
foreach ($status in 200,206,404,500) {
    Check ((Test-SampleGet ('"GET /a.mp4 HTTP/1.1" ' + $status + ' -') 'a.mp4') -eq ($status -in 200,206)) "HTTP $status"
}
Check (-not (Test-SampleGet '"GET /a.mp4.bak HTTP/1.1" 200 -' 'a.mp4')) 'exact URL'
Check (Test-TrackChoices @('auto','640x360','1280x720')) 'distinct sizes'
Check (-not (Test-TrackChoices @('auto','640x360','640x360'))) 'duplicates'
Check (-not (Test-TrackChoices @('640x360','1280x720'))) 'too few labels'
$bind = [scriptblock]::Create($ast.ParamBlock.Extent.Text + "`n return `$Serial")
Check ((& $bind) -eq '') 'automatic selection'
Check ((& $bind -Serial 'emulator-5554') -eq 'emulator-5554') 'valid serial'
foreach ($serialValue in '', 'physical123', 'emulator-5554 extra') {
    $blocked = $false
    try { $null = & $bind -Serial $serialValue } catch [Management.Automation.ParameterBindingException] { $blocked = $true }
    Check $blocked "invalid serial: $serialValue"
}
Write-Host "PASS=$checks"
