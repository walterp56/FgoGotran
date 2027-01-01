<#
.SYNOPSIS
  Temporary Windows keep-awake helper for overnight Story Library translation runs.

.DESCRIPTION
  Prevents Windows from entering system sleep while a long chapter translation runs
  overnight, WITHOUT keeping the display awake (monitor still turns off normally to
  save power) and WITHOUT modifying permanent Windows power plans or requiring
  Administrator privileges.

  Uses native kernel32.dll SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED)
  and always releases the execution state in a finally block on completion, timeout,
  or Ctrl+C.

.EXAMPLE
  # Keep PC awake for up to 10 hours; auto-release once event-80472 finishes all 3 locales:
  .\scripts\keep-awake.ps1 -ChapterId event-80472 -MaxHours 10

.EXAMPLE
  # Keep PC awake for 6 hours unconditionally (screen still turns off):
  .\scripts\keep-awake.ps1 -MaxHours 6
#>
[CmdletBinding()]
param(
  [Parameter()]
  [ValidateRange(0.1, 48)]
  [double]$MaxHours = 10,

  [Parameter()]
  [string]$ChapterId = '',

  [Parameter()]
  [ValidateRange(10, 600)]
  [int]$PollSeconds = 60,

  [Parameter()]
  [switch]$KeepDisplayOn,

  [Parameter()]
  [string]$WorkDir = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $WorkDir) {
  $WorkDir = Join-Path $repoRoot 'story_builder\work'
}

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class FgoKeepAwake {
    [DllImport("kernel32.dll", CharSet = CharSet.Auto, SetLastError = true)]
    public static extern uint SetThreadExecutionState(uint esFlags);
}
"@

$ES_CONTINUOUS       = [uint32]0x80000000
$ES_SYSTEM_REQUIRED  = [uint32]0x00000001
$ES_DISPLAY_REQUIRED = [uint32]0x00000002

$flags = $ES_CONTINUOUS -bor $ES_SYSTEM_REQUIRED
if ($KeepDisplayOn) {
  $flags = $flags -bor $ES_DISPLAY_REQUIRED
}

function Get-AppliedSnapshot([string]$chapterWorkDir) {
  $snap = @{}
  foreach ($loc in @('cn', 'tw', 'en')) {
    $p = Join-Path $chapterWorkDir "translation\$loc\applied.json"
    if (Test-Path -LiteralPath $p) {
      $snap[$loc] = (Get-Item -LiteralPath $p).LastWriteTimeUtc.Ticks
    } else {
      $snap[$loc] = 0
    }
  }
  return $snap
}

function Test-AllLocalesApplied([string]$chapterWorkDir, [hashtable]$initialSnap, [bool]$hadAllInitially) {
  $cur = Get-AppliedSnapshot $chapterWorkDir
  foreach ($loc in @('cn', 'tw', 'en')) {
    if ($cur[$loc] -le 0) { return $false }
    if ($hadAllInitially -and $cur[$loc] -le $initialSnap[$loc]) { return $false }
  }
  return $true
}

$startUtc = [DateTime]::UtcNow
$deadlineUtc = $startUtc.AddHours($MaxHours)
$chapterWorkDir = if ($ChapterId) { Join-Path $WorkDir $ChapterId } else { '' }
$initialSnap = if ($chapterWorkDir) { Get-AppliedSnapshot $chapterWorkDir } else { @{} }
$hadAllInitially = if ($chapterWorkDir) {
  ($initialSnap['cn'] -gt 0) -and ($initialSnap['tw'] -gt 0) -and ($initialSnap['en'] -gt 0)
} else { $false }

$res = [FgoKeepAwake]::SetThreadExecutionState($flags)
if ($res -eq 0) {
  throw 'SetThreadExecutionState failed to acquire system keep-awake lock.'
}

$displayMode = if ($KeepDisplayOn) { 'system + display awake' } else { 'system awake (screen may turn off normally)' }
Write-Host ("[{0}] Keep-awake ACTIVE: {1}" -f (Get-Date -Format 'HH:mm:ss'), $displayMode)
Write-Host ("[{0}] Auto-release deadline: {1} (MaxHours={2})" -f (Get-Date -Format 'HH:mm:ss'), $deadlineUtc.ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss'), $MaxHours)
if ($ChapterId) {
  $watchNote = if ($hadAllInitially) { 'all 3 locales re-applied (newer applied.json)' } else { 'all 3 locales applied (cn/tw/en applied.json present)' }
  Write-Host ("[{0}] Watching chapter {1}: will auto-release once {2}." -f (Get-Date -Format 'HH:mm:ss'), $ChapterId, $watchNote)
}
Write-Host 'Press Ctrl+C at any time to release immediately.'

$lastHeartbeatUtc = $startUtc
$releaseReason = 'deadline reached'

try {
  while ([DateTime]::UtcNow -lt $deadlineUtc) {
    # Refresh execution state each poll so Windows Modern Standby stays suppressed.
    [void][FgoKeepAwake]::SetThreadExecutionState($flags)

    if ($chapterWorkDir -and (Test-AllLocalesApplied $chapterWorkDir $initialSnap $hadAllInitially)) {
      $releaseReason = "all 3 locales applied for $ChapterId"
      break
    }

    $nowUtc = [DateTime]::UtcNow
    if (($nowUtc - $lastHeartbeatUtc).TotalMinutes -ge 15) {
      $remMin = [math]::Max(0, [math]::Round(($deadlineUtc - $nowUtc).TotalMinutes))
      Write-Host ("[{0}] Keep-awake heartbeat: ~{1} min remaining before auto-release." -f (Get-Date -Format 'HH:mm:ss'), $remMin)
      $lastHeartbeatUtc = $nowUtc
    }

    $sleepSec = [math]::Min($PollSeconds, [math]::Max(1, [int][math]::Ceiling(($deadlineUtc - [DateTime]::UtcNow).TotalSeconds)))
    Start-Sleep -Seconds $sleepSec
  }
} finally {
  [void][FgoKeepAwake]::SetThreadExecutionState($ES_CONTINUOUS)
  Write-Host ("[{0}] Keep-awake RELEASED ({1}). Normal Windows sleep policy restored." -f (Get-Date -Format 'HH:mm:ss'), $releaseReason)
}
