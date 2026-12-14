# Host-only QA. Without -Run even local builds and reports are disabled.
[CmdletBinding()]
param(
    [ValidateSet('quick', 'full', 'release', 'report')]
    [string]$Mode = 'quick',
    [ValidateSet('core', 'ui', 'ocr', 'story', 'voice', 'subtitles', 'translation', 'analytics')]
    [string]$Area,
    [string]$CompareTo,
    [string]$SignedApk,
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
if ($Run) { $cli += '--run' }
if ($RunDir) { $cli += @('--run-dir', $RunDir) }

& $Python @cli
exit $LASTEXITCODE
