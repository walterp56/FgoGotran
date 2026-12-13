# Planning is read-only. -Run is deliberately separate from device installation.
[CmdletBinding()]
param(
    [ValidateSet('quick', 'full', 'release', 'report')]
    [string]$Mode = 'quick',
    [ValidateSet('core', 'ui', 'ocr', 'story', 'voice', 'subtitles', 'translation')]
    [string]$Area,
    [string]$CompareTo,
    [string]$SignedApk,
    [string]$DeviceSerial,
    [switch]$InstallDebug,
    [string]$RunDir,
    [switch]$Run,
    [string]$Python
)

$ErrorActionPreference = 'Stop'
if (-not $Python) {
    $bundled = Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe'
    if (Test-Path -LiteralPath $bundled) {
        $Python = $bundled
    } else {
        $Python = (Get-Command python -CommandType Application -ErrorAction Stop).Source
    }
}
$cli = @('-B', '-X', 'utf8', (Join-Path $PSScriptRoot 'qa\app_qa.py'), '--mode', $Mode.ToLowerInvariant())
if ($Area) { $cli += @('--area', $Area.ToLowerInvariant()) }
if ($CompareTo) { $cli += @('--compare-to', $CompareTo) }
if ($SignedApk) { $cli += @('--signed-apk', $SignedApk) }
if ($DeviceSerial) { $cli += @('--device-serial', $DeviceSerial) }
if ($InstallDebug) { $cli += '--install-debug' }
if ($Run) { $cli += '--run' }
if ($RunDir) { $cli += @('--run-dir', $RunDir) }

& $Python @cli
exit $LASTEXITCODE
